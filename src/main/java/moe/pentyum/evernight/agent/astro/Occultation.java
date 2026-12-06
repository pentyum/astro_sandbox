package moe.pentyum.evernight.agent.astro;

import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.LimbProjection.*;
import static moe.pentyum.evernight.agent.astro.Photometry.ObjectAt;
import static moe.pentyum.evernight.agent.astro.SystemModel.Body;

/** Visibility of one finite source from one point, including the union of foreground silhouettes. */
final class Occultation {
    private Occultation(){}
    static final double ROUND_OFF=16*ulp(1.);
    private static final double[] NODES={.1252334085114689,.3678314989981802,.5873179542866175,.7699026741943047,.9041172563704749,.9815606342467192};
    private static final double[] WEIGHTS={.2491470458134028,.2334925365383548,.2031674267230659,.1600783285433462,.1069393259953184,.04717533638651183};

    record Horizon(Vec normal,double offset){
        // Undo aberration on the horizon as a whole. Apply the resulting small circle to geometric rays.
        static Horizon at(Vec up,Vec velocity){
            Vec beta=velocity.mul(1/Vec.C);
            double g=1/sqrt(1-beta.dot(beta)),k=beta.dot(up);
            return new Horizon(up.mul(1/g).add(beta.mul(k*g/(g+1))),k);
        }
        double height(Vec direction){
            double n=normal.len();
            return asin(Vec.bound(normal.dot(direction)/n,-1,1))+asin(Vec.bound(offset/n,-1,1));
        }
        boolean above(Vec ray){return normal.dot(ray)+offset*ray.len()>0;}
        Conic boundary(LimbProjection frame){
            double o=normal.dot(frame.centre()),x=normal.dot(frame.x()),y=normal.dot(frame.y());
            if(offset==0)return new Conic(0,0,0,x,y,o);
            return new Conic(x*x,2*x*y,y*y,2*x*o,2*y*o,o*o).minus(Conic.gram(
                    frame.centre().mul(offset),frame.x().mul(offset),frame.y().mul(offset)));
        }
    }

    // Conservative bounding-sphere filter only. The cone may approach the near plane for close observers.
    static boolean candidate(Vec sight,Vec direction,double distance,double sinRadius,double cosRadius,double radius){
        double along=sight.dot(direction),range=sight.len(),slack=ROUND_OFF*(range+radius);
        if(range-radius>distance+slack || along < -radius-slack)return false;
        return sight.sub(direction.mul(along)).len()*cosRadius-along*sinRadius<=radius+slack;
    }

    static double visible(Vec eye,Vec target,double radius,List<ObjectAt> bodies,Body source,Body support,Horizon horizon){
        return region(eye,target,radius,bodies,source,support,horizon).fraction();
    }
    interface Region{
        double fraction();
        default boolean exposed(){return fraction()>0;}
    }
    enum Uniform implements Region{
        FULL,DARK;
        public double fraction(){return this==FULL?1:0;}
    }
    static Region region(Vec eye,Vec target,double radius,List<ObjectAt> bodies,Body source,Body support,Horizon horizon){
        Vec offset=target.sub(eye);
        double distance=offset.len();
        if(distance==0)return Uniform.FULL;
        Vec direction=offset.mul(1/distance);
        // A radius of zero explicitly requests visibility of an individual surface point.
        double bound=radius>0 && source!=null && source.shape()!=null?source.shape().aKm():radius;
        double sinRadius=min(1,bound/distance),cosRadius=sqrt(max(0,(1-sinRadius)*(1+sinRadius)));
        if(horizon!=null && bound<distance){
            double height=horizon.height(direction),angle=asin(sinRadius);
            if(height<=-angle)return Uniform.DARK;
            if(height>=angle)horizon=null;
        }
        Figure targetFigure=null;
        List<Figure> foreground=null;
        for(var body:bodies){
            if(body.body()==source){
                if(radius>0 && body.body().shape()!=null && !body.body().shape().spherical())
                    targetFigure=new Figure(offset,body.body().shape(),body.axes());
                continue;
            }
            if(body.body()==support)continue;
            Vec sight=body.p().sub(eye);
            if(bound<distance && !candidate(sight,direction,distance+bound,sinRadius,cosRadius,body.boundRadius()))continue;
            Figure figure=Figure.of(eye,body);
            if(radius==0){if(figure.blocksPoint(offset))return Uniform.DARK;continue;}
            if(foreground==null)foreground=new ArrayList<>();
            foreground.add(figure);
        }
        if(radius==0)return horizon==null||horizon.above(offset)?Uniform.FULL:Uniform.DARK;
        if(foreground==null&&horizon==null)return Uniform.FULL;
        if(targetFigure==null)targetFigure=new Figure(offset,Ellipsoid.sphere(radius),null);
        if(targetFigure.scaled(offset).len()<=1)return Uniform.FULL;
        return new Coverage(targetFigure,foreground==null?List.of():foreground,horizon);
    }

    /** All intersections and vertical tangents partition the disk into topologically constant open slabs.
     * A surviving sliver is found before quadrature, independently of its size relative to a pixel or sample grid. */
    interface SurfaceSample{void accept(Vec relativePoint,Vec normal,double weight);}
    static final class Coverage implements Region{
        final Figure source;
        final LimbProjection frame;
        final Hit target;
        final List<Hit> masks=new ArrayList<>();
        final List<Conic> boundaries=new ArrayList<>();
        final List<Double> columns=new ArrayList<>(List.of(-1.,1.));
        final Horizon horizon;
        Coverage(Figure source,List<Figure> foreground,Horizon horizon){
            this.source=source;this.horizon=horizon;
            frame=source.frame();
            var sourceHit=source.project(frame);
            // In its own frame the source discriminant is exactly k*(1-x²-y²).
            double k=sourceHit.limb().c();
            target=new Hit(new Conic(-k,0,-k,0,0,k),sourceHit.base(),sourceHit.dx(),sourceHit.dy());
            for(var figure:foreground){
                Hit hit=figure.project(frame);
                if(hit!=null){masks.add(hit);boundaries.add(hit.limb().unit());}
            }
            if(horizon!=null)boundaries.add(horizon.boundary(frame).unit());
            for(int i=0;i<boundaries.size();i++){
                var a=boundaries.get(i);a.extrema(columns);a.intersections(Conic.DISK,columns);
                for(int j=0;j<i;j++)a.intersections(boundaries.get(j),columns);
            }
            Collections.sort(columns);
        }
        boolean clear(double x,double y){
            if(horizon!=null&&!horizon.above(frame.ray(x,y)))return false;
            double depth=target.front(x,y);
            for(var mask:masks)if(mask.front(x,y)>depth)return false;
            return true;
        }
        record Slice(double visible,double blocked){}
        Slice slice(double x,SurfaceSample visitor,double columnWeight){
            double edge=sqrt(max(0,(1-x)*(1+x)));
            var cuts=new ArrayList<Double>();cuts.add(-edge);cuts.add(edge);
            for(var boundary:boundaries)boundary.ordinates(x,-edge,edge,cuts);
            Collections.sort(cuts);
            double open=0,blocked=0;
            for(int i=1;i<cuts.size();i++){
                double a=cuts.get(i-1),b=cuts.get(i);
                if(b-a<=ROUND_OFF)continue;
                double mid=(a+b)/2,half=(b-a)/2;
                if(clear(x,mid)){
                    open+=b-a;
                    if(visitor!=null)for(int j=0;j<NODES.length;j++){
                        double delta=half*NODES[j],weight=columnWeight*half*WEIGHTS[j]/PI;
                        sample(x,mid-delta,weight,visitor);sample(x,mid+delta,weight,visitor);
                    }
                }else blocked+=b-a;
            }
            return new Slice(open,blocked);
        }
        private void sample(double x,double y,double weight,SurfaceSample visitor){
            Vec point=frame.ray(x,y).mul(1/target.front(x,y)).sub(source.offset());
            visitor.accept(point,source.normal(point),weight);
        }
        public double fraction(){return integrate(null);}
        public boolean exposed(){
            for(int i=1;i<columns.size();i++){
                double left=columns.get(i-1),right=columns.get(i);
                if(right-left>ROUND_OFF && slice((left+right)/2,null,0).visible>0)return true;
            }
            return false;
        }
        double integrate(SurfaceSample visitor){
            double openArea=0,blockedArea=0;boolean anyOpen=false,anyCovered=false;
            for(int i=1;i<columns.size();i++){
                double a=columns.get(i-1),b=columns.get(i);
                if(b-a<=ROUND_OFF)continue;
                var sample=slice((a+b)*.5,null,0);
                anyCovered|=sample.blocked>0;
                anyOpen|=sample.visible>0;
                // Change variables at both ends to smooth square-root contacts for the area quadrature.
                double middle=(a+b)*.5,half=(b-a)*.5;
                for(int j=0;j<NODES.length;j++){
                    double theta=NODES[j]*PI/2,delta=half*sin(theta);
                    double weight=WEIGHTS[j]*half*cos(theta)*PI/2;
                    var left=length(middle-delta,sample,visitor,weight);
                    var right=length(middle+delta,sample,visitor,weight);
                    openArea+=(left.visible+right.visible)*weight;
                    blockedArea+=(left.blocked+right.blocked)*weight;
                }
            }
            if(!anyOpen)return 0;
            if(!anyCovered)return 1;
            double fraction=openArea<blockedArea?openArea/PI:1-blockedArea/PI;
            return max(Double.MIN_NORMAL,min(nextDown(1.),fraction));
        }
        private Slice length(double x,Slice interior,SurfaceSample visitor,double weight){
            double width=2*sqrt(max(0,(1-x)*(1+x)));
            if(interior.visible==0)return new Slice(0,width);
            if(interior.blocked==0 && visitor==null)return new Slice(width,0);
            return slice(x,visitor,weight);
        }
    }
}

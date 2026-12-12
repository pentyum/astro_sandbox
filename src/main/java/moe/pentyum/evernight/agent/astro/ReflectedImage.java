package moe.pentyum.evernight.agent.astro;

import java.util.ArrayList;
import java.util.List;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Photometry.Reflection;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Trace detector rays through the visible ellipsoid and distribute the scalar photometry
 * over its projected surface. No surface geometry is exposed in the FITS product. */
final class ReflectedImage {
    record Frame(Reflection reflection,Vec velocity,double x,double y,double extent){
        boolean overlaps(int size,double guard){
            double edge=extent+guard;
            return x>=-edge && y>=-edge && x<=size+edge && y<=size+edge;
        }
        int batchSize(double seconds){
            // Bound the number of large rasters for long exposures, not the flux samples.
            double pixels=min(4*extent*extent,(double)ImageDetector.SIZE*ImageDetector.SIZE);
            return max(1,(int)ceil(pixels*seconds/2/24_000_000));
        }
    }

    static Frame frame(Reflection r,Vec velocity,double x,double y,double depth,double focal){
        double bound=r.target().boundRadius(),distance=r.target().p().sub(r.observer()).len();
        double beta=velocity.len()/C;
        double angle=asin(min(1,bound/distance))*sqrt((1+beta)/(1-beta));
        // Largest gnomonic magnification is along the radius away from the lens axis.
        double far=depth*cos(angle)-sqrt(max(0,1-depth*depth))*sin(angle);
        double extent=far>0?focal*sin(angle)/(depth*far):Double.POSITIVE_INFINITY;
        return new Frame(r,velocity,x,y,extent);
    }

    private final Vec observer;
    private final LimbProjection.Figure figure;
    private final LimbProjection limb;
    private final LimbProjection.Hit hit;
    private final Occultation.Coverage clip;
    private final Vec uAxis,vAxis,denominator;
    private final List<SurfaceLight> lamps=new ArrayList<>();

    private ReflectedImage(Reflection r,CatalogDetector.Band band){
        observer=r.observer();
        clip=r.region() instanceof Occultation.Coverage c?c:null;
        figure=clip==null?LimbProjection.Figure.of(r.observer(),r.target()):clip.source;
        limb=clip==null?figure.frame():clip.frame;
        hit=clip==null?figure.project(limb):clip.target;
        // Inverse of the source's perspective frame, up to a common scale.
        uAxis=limb.y().cross(limb.centre());
        vAxis=limb.centre().cross(limb.x());
        denominator=limb.x().cross(limb.y());
        for(var l:r.lighting().lamps()){
            double irradiance=l.incident()[band.ordinal()];
            if(!(irradiance>0))continue;
            Vec offset=l.p().sub(r.target().p());
            var light=SurfaceLight.from(r.target(),l.object(),l.radius(),irradiance*offset.dot(offset),r.scene());
            lamps.add(l.stellar()?light:light.distantReflection(r.target()));
        }
    }

    private double brightness(double u,double v){
        if(u*u+v*v>1 || clip!=null&&!clip.clear(u,v))return 0;
        double front=hit.front(u,v);
        if(!(front>0))return 0;
        Vec ray=limb.ray(u,v).mul(1/front);
        Vec normal=figure.normal(ray.sub(figure.offset()));
        return irradiance(ray,normal);
    }

    private double irradiance(Vec ray,Vec normal){
        Vec point=observer.add(ray);
        double sum=0;
        for(var lamp:lamps)sum+=lamp.irradiance(point,normal);
        return sum;
    }

    private double at(Vec ray,Vec reverseVelocity){
        double len=ray.len();
        Vec direction=aberrate(ray.mul(1/len),reverseVelocity);
        double d=direction.dot(denominator);
        if(d<=0)return 0;
        double radiance=brightness(direction.dot(uAxis)/d,direction.dot(vAxis)/d);
        return radiance/(len*len*len); // gnomonic solid-angle Jacobian
    }

    // A nearby planet can be much larger than the entire detector. Normalize such
    // cutouts in source coordinates, using equal projected-area quadrature.
    private double wholeDisk(double focal,Vec velocity){
        double integral=0;
        int samples=32768;
        for(int i=0;i<samples;i++){
            double radius=sqrt((i+.5)/samples),angle=i*2.399963229728653;
            double u=radius*cos(angle),v=radius*sin(angle);
            Vec ray=limb.ray(u,v);
            double length=ray.len(),scale=1+ray.dot(velocity)/(length*C);
            integral+=brightness(u,v)/(length*length*length*scale*scale);
        }
        return PI*abs(denominator.dot(limb.centre()))*focal*focal*
                (1-velocity.dot(velocity)/(C*C))*integral/samples;
    }

    static void render(ImagePlane plane,Sky.Square field,Frame frame,double dx,double dy,
                       CatalogDetector.Band band,double light){
        int n=plane.size(),halo=plane.halo();
        double focal=n/(2*field.slope()),cx=(n-1)*.5+dx,cy=(n-1)*.5+dy;
        double x=frame.x+dx,y=frame.y+dy,r=frame.extent;
        int left=(int)floor(x-r),right=(int)ceil(x+r);
        int bottom=(int)floor(y-r),top=(int)ceil(y+r);
        if(left>=n+halo||right< -halo||bottom>=n+halo||top< -halo)return;
        boolean cutout=2*r>n+2*halo;
        if(cutout){
            left=max(-halo,left);right=min(n+halo-1,right);
            bottom=max(-halo,bottom);top=min(n+halo-1,top);
        }
        var disk=new ReflectedImage(frame.reflection,band);
        int nx=right-left+1,ny=top-bottom+1;
        var stamp=new double[nx*ny];
        // Supersample small resolved disks. The large ones are sampled at native pixels.
        int sub=r<4?12:r<12?6:r<40?3:r<110?2:1;
        Vec backwards=frame.velocity.mul(-1);
        double sum=0;
        for(int j=0;j<ny;j++)for(int sy=0;sy<sub;sy++){
            double b=(bottom+j+(sy+.5)/sub-.5-cy)/focal;
            Vec line=field.aim().add(field.up().mul(b));
            for(int i=0;i<nx;i++)for(int sx=0;sx<sub;sx++){
                double a=(left+i+(sx+.5)/sub-.5-cx)/focal;
                double v=disk.at(line.add(field.right().mul(a)),backwards);
                stamp[j*nx+i]+=v;
                sum+=v;
            }
        }
        if(sum==0){
            // A very narrow crescent or unocculted strip may miss all sample centres.
            // A cutout, in contrast, may genuinely lie entirely on the night side.
            if(!cutout)disk.sliver(plane,field,frame.velocity,cx,cy,focal,light);
            return;
        }
        double norm=cutout?disk.wholeDisk(focal,frame.velocity)*sub*sub:sum;
        if(!(norm>0))return;
        double scale=light/max(norm,sum);
        for(int j=0;j<ny;j++)for(int i=0;i<nx;i++)
            plane.surfacePixel(left+i,bottom+j,stamp[j*nx+i]*scale);
    }

    private void sampleRim(Occultation.SurfaceSample sample){
        if(clip!=null){
            clip.integrate(sample);
            return;
        }
        // In the unresolved-width limit, sample just inside the apparent limb.
        int steps=1024;
        for(int i=0;i<steps;i++){
            double theta=2*PI*i/steps,u=.999999999*cos(theta),v=.999999999*sin(theta);
            double front=hit.front(u,v);
            if(front<=0)continue;
            Vec offset=limb.ray(u,v).mul(1/front).sub(figure.offset());
            sample.accept(offset,figure.normal(offset),1d/steps);
        }
    }

    private void sliver(ImagePlane plane,Sky.Square field,Vec velocity,double cx,double cy,double focal,double flux){
        double[] total={0};
        sampleRim((offset,normal,weight)->total[0]+=weight*irradiance(figure.offset().add(offset),normal));
        if(!(total[0]>0))return;
        sampleRim((offset,normal,weight)->{
            Vec ray=figure.offset().add(offset);
            Vec direction=aberrate(ray.unit(),velocity);
            double z=direction.dot(field.aim());
            if(z<=0)return;
            int x=(int)round(cx+focal*direction.dot(field.right())/z);
            int y=(int)round(cy+focal*direction.dot(field.up())/z);
            plane.surfacePixel(x,y,flux*weight*irradiance(ray,normal)/total[0]);
        });
    }
}

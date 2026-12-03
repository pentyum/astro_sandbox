package moe.pentyum.evernight.agent.astro;

import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Uniform stellar disks and Lambert spheres; flux is accumulated independently in G, BP, RP and Johnson V. */
final class Photometry {
    record ObjectAt(Body body,Vec p,Vec v){}
    record Result(double[] flux,double phase){}
    record Lamp(Vec p,double radius,double[] incident,ObjectAt object,boolean stellar){}
    record Circle(double x,double y,double r){}
    private static final int SAMPLES=384;
    private static final double[] DX=new double[SAMPLES],DY=new double[SAMPLES],DZ=new double[SAMPLES];
    static {for(int j=0;j<SAMPLES;j++){double q=sqrt((j+.5)/SAMPLES),a=j*PI*(3-sqrt(5));DX[j]=q*cos(a);DY[j]=q*sin(a);DZ[j]=sqrt(1-q*q);}}
    static double lambert(double alpha){if(alpha<=0)return 1;if(alpha>=PI)return 0;return max(0,(sin(alpha)+(PI-alpha)*cos(alpha))/PI);}
    static double overlap(double r,double s,double d){
        if(d>=r+s)return 0;if(d<=abs(r-s))return PI*pow(min(r,s),2);
        double a=acos(clamp((d*d+r*r-s*s)/(2*d*r),-1,1)),b=acos(clamp((d*d+s*s-r*r)/(2*d*s),-1,1));
        return r*r*a+s*s*b-.5*sqrt(max(0,(-d+r+s)*(d+r-s)*(d-r+s)*(d+r+s)));
    }
    static double[] direct(Body star,double distance){
        double scale=pow(10*PC_KM/distance,2);
        return new double[]{Bands.flux(star.absG())*scale,Bands.flux(star.absBP())*scale,Bands.flux(star.absRP())*scale,
                star.absV()==null?Double.NaN:Bands.flux(star.absV())*scale};
    }
    static double[] shifted(double[] flux,double[] spectrum,Vec sight,Vec sourceVelocity,Vec observerVelocity){
        double source=sourceVelocity.dot(sight),observer=observerVelocity.dot(sight);
        for(int k=0;k<Bands.COUNT;k++){
            double response=spectrum[k+Bands.COUNT];
            flux[k]*=exp(((response-2)*observer-response*source)/C);
        }return flux;
    }
    static List<ObjectAt> scene(World w,Stars.Star host,double t){
        Map<String,State> states=states(w,host,t);
        return w.bodies().stream().map(b->new ObjectAt(b,states.get(b.key()).p(),states.get(b.key()).v())).toList();
    }
    static Vec east(Vec n){return (abs(n.z())<.9?Z:X).cross(n).unit();}
    // Angular disk intersections on the local sky; disjoint foreground disks are combined by union.
    static double visible(Vec from,Vec target,double radius,List<ObjectAt> bodies,Body source,Body support){
        Vec ray=target.sub(from);double d=ray.len();if(d<=radius)return 1;
        Vec u=ray.mul(1/d);double r=asin(clamp(radius/d,0,1));List<Circle> partial=null;
        for(ObjectAt b:bodies){
            if(b.body==source||b.body==support)continue;
            Vec q=b.p.sub(from);double f=q.dot(u),R=b.body.radiusKm();
            if(f<=0||f>=d||q.sub(u.mul(f)).len()>R+f*tan(r))continue;
            double bd=q.len();if(bd<=R)continue;
            Vec v=q.mul(1/bd);double s=asin(clamp(R/bd,0,1)),sep=angle(u,v);
            if(sep>=s+r)continue;if(s>=sep+r||r<1.e-14)return 0;
            if(partial==null)partial=new ArrayList<>();
            Vec ex=east(u),ey=u.cross(ex);double a=atan2(v.dot(ey),v.dot(ex));
            partial.add(new Circle(sep*cos(a),sep*sin(a),s));
        }
        if(partial==null)return 1;
        if(partial.size()==1){Circle c=partial.get(0);return clamp(1-overlap(r,c.r,hypot(c.x,c.y))/(PI*r*r),0,1);}
        int open=0;
        for(int i=0;i<SAMPLES;i++){boolean hit=false;for(Circle c:partial)if(hypot(DX[i]*r-c.x,DY[i]*r-c.y)<=c.r){hit=true;break;}if(!hit)open++;}
        return (double)open/SAMPLES;
    }
    static double backgroundVisible(Vec from,Vec ray,double diameter,List<ObjectAt> bodies,Body support){
        // A distant unit disk. Its radius is expressed in km at this artificial projection distance.
        double range=1.e16;
        return visible(from,from.add(ray.mul(range)),sin(diameter*RAD/7200)*range,bodies,null,support);
    }
    static List<ObjectAt> incidentScene(ObjectAt receiver,List<ObjectAt> simultaneous){
        List<ObjectAt> apparent=new ArrayList<>();
        for(ObjectAt s:simultaneous){
            if(s.body==receiver.body){apparent.add(receiver);continue;}
            double delay=s.p.sub(receiver.p).len()/C;
            double refined=s.p.sub(s.v.mul(delay)).sub(receiver.p).len()/C;
            apparent.add(new ObjectAt(s.body,s.p.sub(s.v.mul(refined)),s.v));
        }return apparent;
    }
    static double incomingBolometric(ObjectAt o,List<ObjectAt> scene){
        scene=incidentScene(o,scene);double sum=0;for(ObjectAt s:scene)if(s.body.star()&&s.body!=o.body){
            double dist=s.p.sub(o.p).len();
            sum+=s.body.luminosity()*pow(AU_KM/dist,2)*visible(o.p,s.p,s.body.radiusKm(),scene,s.body,o.body);
        }return sum;
    }
    private static boolean shadowEdge(ObjectAt o,ObjectAt star,List<ObjectAt> scene){
        Vec ray=star.p.sub(o.p);double d=ray.len();Vec u=ray.mul(1/d);
        for(ObjectAt b:scene){if(b.body==o.body||b.body==star.body)continue;
            Vec q=b.p.sub(o.p);double f=q.dot(u);if(f<=0||f>=d)continue;
            double pen=b.body.radiusKm()+o.body.radiusKm()+f*star.body.radiusKm()/d;
            if(q.sub(u.mul(f)).len()<=pen)return true;
        }return false;
    }
    static Result reflected(ObjectAt o,Vec obs,Body support,List<ObjectAt> scene){
        return reflected(o,obs,ZERO,support,scene,scene);
    }
    static Result reflected(ObjectAt o,Vec obs,Vec observerVelocity,Body support,List<ObjectAt> scene,List<ObjectAt> foreground){
        Vec line=obs.sub(o.p);double dist=line.len();Vec view=line.mul(1/dist);
        List<Lamp> lamps=new ArrayList<>();boolean nearShadow=false;
        for(ObjectAt s:scene)if(s.body.star()){
            Vec to=s.p.sub(o.p);double d=to.len();double[] spectrum=Bands.spectrum(s.body.tempK());
            double[] f=shifted(direct(s.body,d),spectrum,to.mul(1/d),s.v,o.v);
            shifted(f,spectrum,view.mul(-1),o.v,observerVelocity);
            lamps.add(new Lamp(s.p,s.body.radiusKm(),f,s,true));
            nearShadow|=shadowEdge(o,s,scene);
        }
        int stellarCount=lamps.size();double phaseFloor=lamps.stream().mapToDouble(l->l.incident[0]).max().orElse(0)*1e-5;
        // One interreflection: a neighbouring planet or moon can light the nominal night side.
        for(ObjectAt other:scene){
            if(other.body.star()||other.body==o.body)continue;
            double d=o.p.sub(other.p).len(),weight=other.body.albedo()*pow(other.body.radiusKm()/d,2);
            if(weight<1e-10)continue;
            double[] f=new double[Bands.COUNT];Vec towards=o.p.sub(other.p).unit();
            for(int i=0;i<stellarCount;i++){
                Lamp s=lamps.get(i);Vec to=s.p.sub(other.p);
                double factor=weight*lambert(angle(to.unit(),towards))*visible(other.p,s.p,s.radius,scene,s.object.body,other.body);
                if(factor==0)continue;double[] spectrum=Bands.spectrum(s.object.body.tempK());
                double[] inc=shifted(direct(s.object.body,to.len()),spectrum,to.unit(),s.object.v,other.v);
                shifted(inc,spectrum,towards.mul(-1),other.v,o.v);shifted(inc,spectrum,view.mul(-1),o.v,observerVelocity);
                for(int k=0;k<Bands.COUNT;k++)f[k]+=factor*inc[k];
            }
            if(f[0]>0)lamps.add(new Lamp(other.p,other.body.radiusKm(),f,other,false));
        }
        double[] out=new double[Bands.COUNT];double refl=o.body.albedo()*pow(o.body.radiusKm()/dist,2);
        double transmission=visible(obs,o.p,o.body.radiusKm(),foreground,o.body,support);
        if(transmission==0)return new Result(out,0);
        if(!nearShadow && transmission>=1 && stellarCount==1){
            double phase=0;
            for(Lamp l:lamps){
                double alpha=angle(view,l.p.sub(o.p).unit());double v=visible(o.p,l.p,l.radius,scene,l.object.body,o.body);
                double factor=refl*lambert(alpha)*v;if(factor==0)continue;for(int k=0;k<Bands.COUNT;k++)out[k]+=l.incident[k]*factor;
                if(l.stellar)phase=(1+cos(alpha))*.5*v;
            }return new Result(out,phase);
        }
        Vec ex=east(view),ey=view.cross(ex);double litArea=0,openArea=0;
        for(int i=0;i<SAMPLES;i++){
            Vec normal=ex.mul(DX[i]).add(ey.mul(DY[i])).add(view.mul(DZ[i]));
            Vec p=o.p.add(normal.mul(o.body.radiusKm()));
            if(transmission<1&&visible(obs,p,0,foreground,o.body,support)==0)continue;
            openArea++;double lit=0;
            for(Lamp lamp:lamps){
                Vec dir=lamp.p.sub(p);double mu=normal.dot(dir.unit());if(mu<=0)continue;
                double v=visible(p,lamp.p,lamp.radius,scene,lamp.object.body,o.body);
                if(lamp.stellar&&lamp.incident[0]>=phaseFloor)lit=max(lit,v);
                double factor=1.5*refl/SAMPLES*mu*v;if(factor==0)continue;
                for(int k=0;k<Bands.COUNT;k++)out[k]+=factor*lamp.incident[k];
            }litArea+=lit;
        }
        return new Result(out,openArea>0?litArea/openArea:0);
    }
}

package moe.pentyum.evernight.agent.astro;

import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Uniform stellar disks and Lambert spheres; flux is accumulated independently in G, BP, RP and Johnson V. */
final class Photometry {
    record ObjectAt(Body body,Vec p,Vec v,Axes axes,double epoch,Stars.Star host){
        ObjectAt(Body body,Vec p,Vec v,Axes axes){this(body,p,v,axes,Double.NaN,null);}
        ObjectAt(Body body,Vec p,Vec v){this(body,p,v,null);}
        Vec fixed(Vec direction){return new Vec(direction.dot(axes.x()),direction.dot(axes.y()),direction.dot(axes.z()));}
        double diskRadius(Vec sight){
            if(axes==null)return body.shape()==null?body.radiusKm():body.shape().aKm();
            var e=body.shape();
            return sqrt(e.aKm()*e.bKm()*e.cKm()*e.unscale(fixed(sight.unit())).len());
        }
        double boundRadius(){return body.shape()==null?body.radiusKm():body.shape().aKm();}
    }
    record Result(double[] flux,double phase){}
    record Lamp(Vec p,double radius,double[] incident,ObjectAt object,boolean stellar){}
    private static final int SAMPLES=384;
    private static final double[] DX=new double[SAMPLES],DY=new double[SAMPLES],DZ=new double[SAMPLES];
    static {for(int j=0;j<SAMPLES;j++){double q=sqrt((j+.5)/SAMPLES),a=j*PI*(3-sqrt(5));DX[j]=q*cos(a);DY[j]=q*sin(a);DZ[j]=sqrt(1-q*q);}}
    static double lambert(double alpha){if(alpha<=0)return 1;if(alpha>=PI)return 0;return max(0,(sin(alpha)+(PI-alpha)*cos(alpha))/PI);}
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
        return w.bodies().stream().map(b->new ObjectAt(b,states.get(b.key()).p(),states.get(b.key()).v(),
                b.shape()==null||b.shape().spherical()?null:bodyAxes(b,t,poleFrame(b,t,host)),t,host)).toList();
    }
    static Vec east(Vec n){return (abs(n.z())<.9?Z:X).cross(n).unit();}
    static double visible(Vec from,Vec target,double radius,List<ObjectAt> bodies,Body source,Body support){
        return Occultation.visible(from,target,radius,bodies,source,support,null);
    }
    static double backgroundVisible(Vec from,Vec ray,double diameter,double distance,List<ObjectAt> bodies,Body support,Occultation.Horizon horizon){
        double range=Double.isFinite(distance)?distance:1e22;
        return Occultation.visible(from,from.add(ray.mul(range)),sin(diameter*RAD/7200)*range,bodies,null,support,horizon);
    }
    static List<ObjectAt> incidentScene(ObjectAt receiver,List<ObjectAt> simultaneous){
        List<ObjectAt> apparent=new ArrayList<>();
        for(ObjectAt s:simultaneous){
            if(s.body==receiver.body){apparent.add(receiver);continue;}
            double delay=s.p.sub(receiver.p).len()/C;
            double refined=s.p.sub(s.v.mul(delay)).sub(receiver.p).len()/C;
            double epoch=s.epoch-refined;
            var axes=s.axes!=null && Double.isFinite(epoch)?bodyAxes(s.body,epoch,poleFrame(s.body,epoch,s.host)):s.axes;
            apparent.add(new ObjectAt(s.body,s.p.sub(s.v.mul(refined)),s.v,axes,epoch,s.host));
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
        double receiverRadius=o.boundRadius(),stellarRadius=star.boundRadius();
        double slope=clamp((stellarRadius-receiverRadius)/d,-1,1),cosine=sqrt((1-slope)*(1+slope));
        for(ObjectAt b:scene){if(b.body==o.body||b.body==star.body)continue;
            Vec q=b.p.sub(o.p);double f=q.dot(u),mask=b.boundRadius();
            if(f< -receiverRadius-mask||f>d+stellarRadius+mask)continue;
            if(q.sub(u.mul(f)).len()*cosine-f*slope<=receiverRadius+mask)return true;
        }return false;
    }
    static Result reflected(ObjectAt o,Vec obs,Body support,List<ObjectAt> scene){
        return reflected(o,obs,ZERO,support,scene,scene,null);
    }
    static Result reflected(ObjectAt o,Vec obs,Vec observerVelocity,Body support,List<ObjectAt> scene,List<ObjectAt> foreground,Occultation.Horizon horizon){
        return reflection(o,obs,observerVelocity,support,scene,foreground,horizon).total();
    }

    // A single retarded scene and the same visibility solution feed both instruments.
    record Reflection(ObjectAt target,Vec observer,List<ObjectAt> scene,Occultation.Region region,
                      Illumination lighting,Result total){}
    static Reflection reflection(ObjectAt o,Vec obs,Vec observerVelocity,Body support,List<ObjectAt> scene,
                                 List<ObjectAt> foreground,Occultation.Horizon horizon){
        Vec view=obs.sub(o.p).unit();
        var region=Occultation.region(obs,o.p,o.diskRadius(view),foreground,o.body,support,horizon);
        double transmission=region.fraction();
        if(transmission==0)return new Reflection(o,obs,scene,region,new Illumination(List.of(),0,false),new Result(new double[Bands.COUNT],0));
        var lighting=illumination(o,scene,view,observerVelocity);
        return new Reflection(o,obs,scene,region,lighting,reflectedDisk(o,obs,scene,region,transmission,lighting,null));
    }

    record Illumination(List<Lamp> lamps,int stellarCount,boolean nearShadow){}
    // For horizontal illumination the field is in the system rest frame and is reusable across sites.
    static Illumination illumination(ObjectAt o,List<ObjectAt> scene,Vec view,Vec observerVelocity){
        List<Lamp> lamps=new ArrayList<>();boolean nearShadow=false;
        for(ObjectAt s:scene)if(s.body.star() && (observerVelocity!=null || s.body.luminosity()>0)){
            Vec to=s.p.sub(o.p);double d=to.len();double[] f=direct(s.body,d);
            if(observerVelocity!=null){
                double[] spectrum=Bands.spectrum(s.body.tempK());
                shifted(f,spectrum,to.mul(1/d),s.v,o.v);shifted(f,spectrum,view.mul(-1),o.v,observerVelocity);
            }
            lamps.add(new Lamp(s.p,s.body.radiusKm(),f,s,true));
            nearShadow|=shadowEdge(o,s,scene);
        }
        int stellarCount=lamps.size();
        // One interreflection: a neighbouring planet or moon can light the nominal night side.
        for(ObjectAt other:scene){
            if(other.body.star()||other.body==o.body)continue;
            Vec offset=o.p.sub(other.p);
            double d=offset.len(),otherRadius=other.diskRadius(offset),weight=other.body.albedo()*pow(otherRadius/d,2);
            if(weight<1e-10)continue;
            double[] f=new double[Bands.COUNT];Vec towards=o.p.sub(other.p).unit();
            for(int i=0;i<stellarCount;i++){
                Lamp s=lamps.get(i);Vec to=s.p.sub(other.p);
                double factor=weight*lambert(angle(to.unit(),towards))*visible(other.p,s.p,s.radius,scene,s.object.body,other.body);
                if(factor==0)continue;
                double[] inc=direct(s.object.body,to.len());
                if(observerVelocity!=null){
                    double[] spectrum=Bands.spectrum(s.object.body.tempK());
                    shifted(inc,spectrum,to.unit(),s.object.v,other.v);
                    shifted(inc,spectrum,towards.mul(-1),other.v,o.v);shifted(inc,spectrum,view.mul(-1),o.v,observerVelocity);
                }
                for(int k=0;k<Bands.COUNT;k++)f[k]+=factor*inc[k];
            }
            if(f[0]>0)lamps.add(new Lamp(other.p,otherRadius,f,other,false));
        }
        return new Illumination(lamps,stellarCount,nearShadow);
    }
    static Result reflectedDisk(ObjectAt o,Vec obs,List<ObjectAt> scene,Occultation.Region region,double transmission,Illumination illumination,Vec up){
        Vec line=obs.sub(o.p);double dist=line.len();Vec view=line.mul(1/dist);
        double radius=o.diskRadius(view);
        var lamps=illumination.lamps();
        double phaseFloor=lamps.stream().filter(Lamp::stellar).mapToDouble(l->l.incident[0]).max().orElse(0)*1e-5;
        double[] out=new double[Bands.COUNT];double refl=o.body.albedo()*pow(radius/dist,2);
        if(!illumination.nearShadow() && transmission>=1 && illumination.stellarCount()==1 && (up==null || radius/dist<.01)){
            double phase=0;
            for(Lamp l:lamps){
                double alpha=angle(view,l.p.sub(o.p).unit());double v=visible(o.p,l.p,l.radius,scene,l.object.body,o.body);
                double factor=refl*lambert(alpha)*v;
                if(up!=null)factor*=max(0,-view.dot(up));
                if(factor==0)continue;for(int k=0;k<Bands.COUNT;k++)out[k]+=l.incident[k]*factor;
                if(l.stellar){
                    if(o.axes!=null){
                        var shape=o.body.shape();
                        alpha=angle(shape.unscale(o.fixed(view)),shape.unscale(o.fixed(l.p.sub(o.p))));
                    }
                    phase=(1+cos(alpha))*.5*v;
                }
            }return new Result(out,phase);
        }
        double[] litArea={0};
        Occultation.SurfaceSample sample=(offset,normal,weight)->{
            Vec p=o.p.add(offset);double lit=0;
            for(Lamp lamp:lamps){
                Vec dir=lamp.p.sub(p);double mu=normal.dot(dir.unit());if(mu<=0)continue;
                double v=visible(p,lamp.p,lamp.radius,scene,lamp.object.body,o.body);
                if(lamp.stellar && lamp.incident[0]>=phaseFloor)lit=max(lit,v);
                double factor=1.5*refl*weight*mu*v;
                if(up!=null)factor*=max(0,p.sub(obs).unit().dot(up));
                for(int k=0;k<Bands.COUNT;k++)out[k]+=factor*lamp.incident[k];
            }
            litArea[0]+=weight*lit;
        };
        if(transmission<1 && region instanceof Occultation.Coverage clipped){
            // Integrate the surviving strips themselves: a subpixel crescent can miss every full-disk sample.
            clipped.integrate(sample);
        }else{
            Vec face=o.axes==null?view:o.body.shape().unscale(o.fixed(view)).unit();
            Vec ex=east(face),ey=face.cross(ex);
            for(int i=0;i<SAMPLES;i++){
                Vec u=ex.mul(DX[i]).add(ey.mul(DY[i])).add(face.mul(DZ[i]));
                Vec normal=o.axes==null?u:o.axes.apply(o.body.shape().unscale(u).unit());
                Vec offset=o.axes==null?u.mul(radius):o.axes.apply(o.body.shape().stretch(u));
                sample.accept(offset,normal,1d/SAMPLES);
            }
        }
        return new Result(out,clamp(litArea[0]/transmission,0,1));
    }
}

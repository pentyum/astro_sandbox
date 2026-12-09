package moe.pentyum.evernight.agent.astro;

import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Photometry.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Horizontal Gaia G irradiance relative to the unobscured Sun at 1 AU on a sun-facing plane. */
final class SurfaceDaylight {
    static final double THRESHOLD=.00032;
    private static final double SOLAR_G_FLUX=Bands.flux(4.67)*pow(10*PC_KM/AU_KM,2);
    private final World world;
    private final Stars.Star host;
    private final ObjectAt station;
    private final Axes axes;
    private final List<ObjectAt> apparent;
    private final List<Sun> suns=new ArrayList<>();
    private List<Reflector> mirrors;
    private double[] remainingCeilings;

    private record Sun(ObjectAt body,double power,List<ObjectAt> masks){}
    private record Reflector(ObjectAt body,List<ObjectAt> scene,Illumination lighting,double ceiling){}
    SurfaceDaylight(World world,Stars.Star host,double t){
        this.world=world;this.host=host;
        var now=scene(world,host,t);
        station=now.stream().filter(o->o.body().key().equals(world.stationKey())).findFirst().orElseThrow();
        axes=bodyAxes(station.body(),t,poleFrame(station.body(),t,host));
        apparent=incidentScene(station,now);
        for(var source:apparent)if(source.body().star() && source.body().luminosity()>0 && source.body()!=station.body()){
            var line=source.p().sub(station.p());double d=line.len(),radius=source.boundRadius();
            double sinRadius=min(1,radius/d),cosRadius=sqrt(1-sinRadius*sinRadius);
            // A ray to the disk from anywhere on the support passes within one support radius of the central cone.
            var masks=apparent.stream().filter(o->o.body()!=source.body() && o.body()!=station.body()
                    && Occultation.candidate(o.p().sub(station.p()),line.unit(),d+radius+station.boundRadius(),
                    sinRadius,cosRadius,o.boundRadius()+station.boundRadius())).toList();
            suns.add(new Sun(source,Bands.flux(source.body().absG()-4.67)*AU_KM*AU_KM,masks));
        }
    }
    private void prepareReflection(){
        mirrors=new ArrayList<>();
        for(var o:apparent){
            if(o.body()==station.body()||o.body().star()||o.body().albedo()<=0)continue;
            var incoming=incidentScene(o,scene(world,host,o.epoch()));
            var lighting=illumination(o,incoming,null,null);
            double maxIncident=lighting.lamps().stream().mapToDouble(l->l.incident()[0]).sum()/SOLAR_G_FLUX;
            double near=max(o.boundRadius(),o.p().sub(station.p()).len()-station.boundRadius());
            // Lambert disk integral has coefficient 3/2 and all incidence, elevation and transmission factors are <= 1.
            double ceiling=1.500001*o.body().albedo()*pow(o.boundRadius()/near,2)*maxIncident;
            if(ceiling>0)mirrors.add(new Reflector(o,incoming,lighting,ceiling));
        }
        mirrors.sort(Comparator.comparingDouble(Reflector::ceiling).reversed());
        remainingCeilings=new double[mirrors.size()+1];
        for(int i=mirrors.size()-1;i>=0;i--)remainingCeilings[i]=remainingCeilings[i+1]+mirrors.get(i).ceiling;
    }
    private static double sunlight(Sun sun,Vec eye,Vec up){
        var ray=sun.body.p().sub(eye);double d=ray.len(),mu=up.dot(ray)/d,sinRadius=sun.body.boundRadius()/d;
        if(mu<=-sinRadius)return 0;
        double flux=sun.power/(d*d);
        if(mu>=sinRadius && sun.masks.isEmpty())return flux*mu;
        var region=Occultation.region(eye,sun.body.p(),sun.body.boundRadius(),sun.masks,sun.body.body(),null,new Occultation.Horizon(up,0));
        if(region==Occultation.Uniform.FULL)return flux*max(0,mu);
        if(region==Occultation.Uniform.DARK)return 0;
        var clipped=(Occultation.Coverage)region;
        double[] cosine={0};
        clipped.integrate((offset,normal,weight)->cosine[0]+=weight*max(0,up.dot(ray.add(offset).unit())));
        return flux*cosine[0];
    }
    boolean isDay(Vec fixedNormal,double threshold){
        var up=axes.apply(fixedNormal);
        var eye=station.p().add(axes.apply(station.body().surface().position(fixedNormal)));
        double sum=0;
        for(var sun:suns){sum+=sunlight(sun,eye,up);if(sum>=threshold)return true;}
        if(mirrors==null)prepareReflection();
        for(int i=0;i<mirrors.size();i++){
            if(sum+remainingCeilings[i]<threshold)return false;
            var mirror=mirrors.get(i);
            var target=mirror.body;var ray=target.p().sub(eye);
            if(up.dot(ray)<=-target.boundRadius())continue;
            var region=Occultation.region(eye,target.p(),target.diskRadius(ray),apparent,target.body(),station.body(),new Occultation.Horizon(up,0));
            double fraction=region.fraction();
            if(fraction>0){
                var result=reflectedDisk(target,eye,mirror.scene,region,fraction,mirror.lighting,up);
                sum+=result.flux()[0]/SOLAR_G_FLUX;
                if(sum>=threshold)return true;
            }
        }
        return false;
    }

    // Geodetic normal grid, from the south pole and Greenwich, with a periodic longitude seam.
    record Grid(int width,int height,byte[] dayBits,byte[] edgeCuts){}
    private static final int WIDTH=120, HEIGHT=61;
    private static final Vec[] NORMALS=new Vec[WIDTH*HEIGHT];
    static {
        for(int y=0;y<HEIGHT;y++)for(int x=0;x<WIDTH;x++)
            NORMALS[y*WIDTH+x]=y==0?Z.mul(-1):y==HEIGHT-1?Z:polar(x*2*PI/WIDTH,-PI/2+y*PI/(HEIGHT-1));
    }
    Grid grid(double threshold){
        var bits=new byte[(NORMALS.length+7)/8];
        var day=new boolean[NORMALS.length];
        for(int i=0;i<NORMALS.length;i++){
            day[i]=isDay(NORMALS[i],threshold);
            if(day[i])bits[i>>>3]|=(byte)(1<<(i&7));
        }
        // Each cell uses the SW–NE diagonal. Only sign-changing edges need a stored intersection.
        var cuts=new java.io.ByteArrayOutputStream();
        for(int y=0;y<HEIGHT;y++)for(int x=0;x<WIDTH;x++){
            int i=y*WIDTH+x,next=y*WIDTH+(x+1)%WIDTH;
            if(day[i]!=day[next])cuts.write(crossing(x,y,1,0,day[i],threshold));
            if(y+1==HEIGHT)continue;
            if(day[i]!=day[i+WIDTH])cuts.write(crossing(x,y,0,1,day[i],threshold));
            if(day[i]!=day[next+WIDTH])cuts.write(crossing(x,y,1,1,day[i],threshold));
        }
        return new Grid(WIDTH,HEIGHT,bits,cuts.toByteArray());
    }
    private int crossing(int x,int y,int dx,int dy,boolean start,double threshold){
        double lo=0,hi=1;
        for(int j=0;j<6;j++){
            double mid=(lo+hi)*.5;
            var normal=polar((x+dx*mid)*2*PI/WIDTH,(y+dy*mid)*PI/(HEIGHT-1)-PI/2);
            if(isDay(normal,threshold)==start)lo=mid;else hi=mid;
        }
        return (int)round((lo+hi)*.5*255);
    }
}

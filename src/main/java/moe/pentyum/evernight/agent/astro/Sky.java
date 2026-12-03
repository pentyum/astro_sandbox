package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.springframework.stereotype.Service;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Photometry.*;

@Service
final class Sky {
    static final double PHASE_LIMIT=1; // arcseconds
    final Stars stars;
    Sky(Stars stars){this.stars=stars;}
    record Row(String id,double az_deg,double alt_deg,double mag_g,Double mag_bp,Double mag_rp,Double mag_v,double angular_diameter_arcsec,Double illuminated_fraction,String spectral_type,Double radial_velocity_kms){}
    record Snapshot(String frame,double t_seconds,double station_lat_deg,double station_lon_deg,int count,List<Row> sources,boolean allow_station_move){
        Snapshot withRule(boolean movable){return new Snapshot(frame,t_seconds,station_lat_deg,station_lon_deg,count,sources,movable);}
    }
    static double horizonFraction(double altitude,double radius){
        if(altitude>=radius)return 1;if(altitude<=-radius)return 0;
        double x=clamp(altitude/radius,-1,1);return (acos(-x)+x*sqrt(1-x*x))/PI;
    }
    static Vec enu(Vec ray,Site site){return new Vec(ray.dot(site.north()),ray.dot(site.east()),ray.dot(site.up()));}
    record Observation(World world,Body station,Site site,Vec obs,Stars.Eye eye,double skyTime,
                       List<ObjectAt> foreground,Map<String,List<ObjectAt>> scattering){}
    record Direction(String id,Double az_deg,Double alt_deg,Double l_deg,Double b_deg,String visibility,
                     Double mag_g,Double mag_bp,Double mag_rp,Double mag_v,String spectral_type){}
    Observation context(World w,double t,double lat,double lon){
        GalaxyApi.finite(t,"时刻");GalaxyApi.range(lat,-90,90,"站点纬度");GalaxyApi.finite(lon,"站点经度");
        Body station=w.station();Stars.Star host=stars.keys.get(w.hostKey());List<ObjectAt> now=scene(w,host,t);
        ObjectAt place=now.stream().filter(o->o.body().key().equals(station.key())).findFirst().orElseThrow();
        Site site=site(station,new State(place.p(),place.v()),t,lat,lon,host);Vec obs=site.state().p();
        double skyTime=t-16*YEAR;
        Vec anchor=Stars.propagated(host,skyTime),bulk=host.v;
        if(!host.sun){
            // The measured source is the primary component. Anchor the system barycentre to its catalogue position and tangent at the reference epoch.
            double ref=(host.epoch-2000)*YEAR;State primaryRef=states(w,host,ref).get("primary");
            anchor=anchor.sub(primaryRef.p().add(primaryRef.v().mul(t-ref)).mul(1/PC_KM));
            bulk=bulk.sub(primaryRef.v());
        }
        Stars.Eye eye=new Stars.Eye(anchor.add(obs.mul(1/PC_KM)),bulk.add(site.state().v()),host.sun?ZERO:host.p);
        GalaxyApi.range(eye.p().len(),0,Stars.RANGE,"该时刻地面站的日心距离 (pc)");
        List<ObjectAt> foreground=new ArrayList<>();Map<String,List<ObjectAt>> scattering=new HashMap<>();
        for(int i=0;i<now.size();i++){
            ObjectAt target=now.get(i);List<ObjectAt> simultaneous=now;
            if(target.body()!=station){
                for(int j=0;j<3;j++){
                    double emit=t-target.p().sub(obs).len()/C;
                    simultaneous=scene(w,host,emit);target=simultaneous.get(i);
                }
            }
            foreground.add(target);scattering.put(target.body().key(),simultaneous);
        }
        return new Observation(w,station,site,obs,eye,skyTime,foreground,scattering);
    }
    Snapshot at(World w,double t,double lat,double lon,double az,double alt,double radius,double mag){
        return at(w,t,lat,lon,az,alt,radius,mag,null);
    }
    Snapshot at(World w,double t,double lat,double lon,double az,double alt,double radius,double mag,Map<String,String> refs){
        GalaxyApi.angles(az,alt,radius,mag);
        return catalogue(context(w,t,lat,lon),t,lat,lon,az,alt,radius,mag,refs);
    }
    Observation observingSite(World w,double t,double lat,double lon,boolean allowDaylight){
        Observation c=context(w,t,lat,lon);
        if(!allowDaylight && Daylight.at(c.obs,c.site.up(),c.site.state().v(),c.station,c.foreground))
            throw WorldFactory.bad("本站在该时刻仍有母恒星亮面可见，本局禁止白天观测。");
        return c;
    }
    Snapshot catalogue(Observation c,double t,double lat,double lon,double az,double alt,double radius,double mag,Map<String,String> refs){
        Vec aim=pointing(c.site,az,alt);double edge=cos(radius*RAD);
        List<Row> rows=new ArrayList<>();
        background(c,aim,edge,mag,refs,rows::add);
        local(c,aim,edge,mag,refs,rows::add);
        rows.sort(Comparator.comparingDouble(Row::mag_g));
        return new Snapshot("horizontal",t,lat,lon,rows.size(),rows,true);
    }
    static Vec pointing(Site site,double az,double alt){
        Vec h=polar(az*RAD,alt*RAD);
        return site.north().mul(h.x()).add(site.east().mul(h.y())).add(site.up().mul(h.z()));
    }
    void background(Observation c,Vec aim,double edge,double mag,Map<String,String> refs,java.util.function.Consumer<Row> accept){
        background(c,stars.all,aim,edge,mag,refs,accept);
    }
    void background(Observation c,Iterable<Stars.Star> candidates,Vec aim,double edge,double mag,Map<String,String> refs,java.util.function.Consumer<Row> accept){
        Set<String> excluded=new HashSet<>(c.world.backgroundExclusions());
        for(Stars.Light light:stars.observe(candidates,c.eye,c.skyTime,mag,
                ray->ray.dot(c.site.up())>=0 && ray.dot(aim)>=edge-1e-14,excluded)){
            Row row=backgroundRow(c,light,mag);
            if(row!=null){accept.accept(row);if(refs!=null)refs.put(row.id,"star:"+light.source().key);}
        }
    }
    void local(Observation c,Vec aim,double edge,double mag,Map<String,String> refs,java.util.function.Consumer<Row> accept){
        for(ObjectAt target:c.foreground){
            if(target.body()==c.station)continue;
            Vec direction=localDirection(c,target);
            if(direction.dot(aim)<edge-1e-14)continue;
            Row row=localRow(c,target,enu(direction,c.site),mag);
            if(row!=null){accept.accept(row);if(refs!=null)refs.put(row.id,"body:"+target.body().key());}
        }
    }
    private Row backgroundRow(Observation c,Stars.Light light,double mag){
        Vec h=enu(light.dir(),c.site),geo=aberrate(light.dir(),c.eye.v().mul(-1));
        double open=backgroundVisible(c.obs,geo,light.diameter(),c.foreground,c.station);
        if(open<=0)return null;
        double dm=Bands.mag(open);if(light.g()+dm>mag)return null;
        return new Row(WorldStore.opaque(c.world.salt(),light.source().key),h.lon(),h.lat(),light.g()+dm,
                light.bp()==null?null:light.bp()+dm,light.rp()==null?null:light.rp()+dm,light.johnsonV()==null?null:light.johnsonV()+dm,light.diameter(),null,light.source().spec,light.radialVelocity());
    }
    private Vec localDirection(Observation c,ObjectAt target){
        return aberrate(target.p().sub(c.obs).unit(),c.site.state().v());
    }
    private Row localRow(Observation c,ObjectAt target,Vec h,double mag){
        Body b=target.body();Vec ray=target.p().sub(c.obs);double distance=ray.len();
        if(distance<=b.radiusKm())return null;
        double ang=asin(clamp(b.radiusKm()/distance,0,1)),height=asin(clamp(h.z(),-1,1));
        if(height+ang<=0)return null;
        double horizon=horizonFraction(height,ang),diam=2*ang/RAD*3600;double[] f;Double phase=null;String sp=null;
        if(b.star()){
            if(!Daylight.starVisible(c.obs,c.site.up(),c.site.state().v(),c.station,c.foreground,target))return null;
            double open=visible(c.obs,target.p(),b.radiusKm(),c.foreground,b,c.station);
            f=shifted(direct(b,distance),Bands.spectrum(b.tempK()),ray.mul(1/distance),target.v(),c.site.state().v());
            for(int k=0;k<Bands.COUNT;k++)f[k]*=open;
            if(b.key().equals("primary"))sp=stars.keys.get(c.world.hostKey()).spec;
        }else{
            Result lit=reflected(target,c.obs,c.site.state().v(),c.station,incidentScene(target,c.scattering.get(b.key())),c.foreground);
            f=lit.flux();if(diam>=PHASE_LIMIT)phase=lit.phase();
        }
        if(f[0]*horizon<=0)return null;
        double g=Bands.mag(f[0]*horizon);if(g>mag)return null;
        double rv=target.v().sub(c.site.state().v()).dot(ray.unit());
        return new Row(WorldStore.opaque(c.world.salt(),"local/"+b.key()),h.lon(),h.lat(),g,Bands.mag(f[1]*horizon),Bands.mag(f[2]*horizon),f[3]>0?Bands.mag(f[3]*horizon):null,diam,phase,sp,rv);
    }
    TargetAstrometry astrometry(Observation c,String ref){
        if(ref.startsWith("star:")){
            var s=stars.keys.get(ref.substring(5));
            if(s==null||c.world.backgroundExclusions().contains(s.key))throw WorldFactory.bad("本局没有这个恒星目标");
            return stars.astrometry(s,c.eye,c.skyTime);
        }
        var target=c.foreground.stream().filter(o->ref.equals("body:"+o.body().key())).findFirst()
                .orElseThrow(()->WorldFactory.bad("本局没有这个系统天体"));
        return TargetAstrometry.local(target.body(),target.p().sub(c.obs),
                target.v().sub(c.site.state().v()),stars.keys.get("SUN").g);
    }
    Direction locate(Observation c,String ref){
        Vec dir;Row row;String id,spectrum=null;
        if(ref.startsWith("star:")){
            Stars.Star s=stars.keys.get(ref.substring(5));
            if(s==null||c.world.backgroundExclusions().contains(s.key))throw WorldFactory.bad("本局没有这个恒星目标");
            var matches=stars.observe(List.of(s),c.eye,c.skyTime,Double.POSITIVE_INFINITY,v->true,Set.of());
            spectrum=s.spec;
            if(matches.isEmpty())return new Direction(null,null,null,null,null,"视方向未定义",null,null,null,null,spectrum);
            var light=matches.get(0);dir=light.dir();row=backgroundRow(c,light,Double.POSITIVE_INFINITY);
            id=WorldStore.opaque(c.world.salt(),s.key);
        }else{
            ObjectAt b=c.foreground.stream().filter(o->ref.equals("body:"+o.body().key())).findFirst().orElseThrow(()->WorldFactory.bad("本局没有这个系统天体"));
            id=WorldStore.opaque(c.world.salt(),"local/"+b.body().key());
            if(b.body()==c.station){
                dir=c.site.up().mul(-1);
                return new Direction(id,null,-90d,dir.lon(),dir.lat(),"当前落点 · 体心在天底",null,null,null,null,null);
            }
            if("primary".equals(b.body().key()))spectrum=stars.keys.get(c.world.hostKey()).spec;
            dir=localDirection(c,b);row=localRow(c,b,enu(dir,c.site),Double.POSITIVE_INFINITY);
        }
        Vec h=enu(dir,c.site);
        String state=h.z()<0&& (row==null||ref.startsWith("star:"))?"地平线下":
                row==null?"被遮掩或无可见光":row.mag_g()>Stars.LIMIT?"低于亮度阈值":"可观测";
        if(h.z()<0&&ref.startsWith("star:"))row=null;
        return new Direction(id,hypot(h.x(),h.y())<1e-12?null:h.lon(),h.lat(),dir.lon(),dir.lat(),state,
                row==null?null:row.mag_g(),row==null?null:row.mag_bp(),row==null?null:row.mag_rp(),row==null?null:row.mag_v(),spectrum);
    }
}

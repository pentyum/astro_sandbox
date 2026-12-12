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
    final GaiaCatalogue gaia;
    Sky(Stars stars,GaiaCatalogue gaia){this.stars=stars;this.gaia=gaia;}
    record Row(String id,double az_deg,double alt_deg,double mag_g,Double mag_bp,Double mag_rp,Double mag_v,double angular_diameter_arcsec,Double illuminated_fraction,String spectral_type,Double radial_velocity_kms){}
    record Snapshot(String frame,double t_seconds,double station_lat_deg,double station_lon_deg,int count,List<Row> sources){}
    static Vec enu(Vec ray,Site site){return new Vec(ray.dot(site.north()),ray.dot(site.east()),ray.dot(site.up()));}
    record Observation(World world,Body station,Site site,Vec obs,Stars.Eye eye,double time,
                       List<ObjectAt> foreground,Map<String,List<ObjectAt>> scattering,Map<String,Stars.Light> stellarLight){}
    record Direction(String id,Double az_deg,Double alt_deg,Double l_deg,Double b_deg,String visibility,
                     Double mag_g,Double mag_bp,Double mag_rp,Double mag_v,String spectral_type){}
    Observation context(World w,double t,double lat,double lon){
        Validation.finite(t,"时刻");Validation.range(lat,-90,90,"站点纬度");Validation.finite(lon,"站点经度");
        Body station=w.station();Stars.Star host=stars.keys.get(w.hostKey());List<ObjectAt> now=scene(w,host,t);
        ObjectAt place=now.stream().filter(o->o.body().key().equals(station.key())).findFirst().orElseThrow();
        Site site=site(station,new State(place.p(),place.v()),t,lat,lon,host);Vec obs=site.state().p();
        State absolute=Stars.physical(host,t);
        ObjectAt primary=now.stream().filter(o->o.body().key().equals("primary")).findFirst().orElseThrow();
        Vec bulk=absolute.v().sub(primary.v());
        Stars.Eye eye=new Stars.Eye(absolute.p().add(obs.sub(primary.p())).mul(1/PC_KM),
                bulk.add(site.state().v()),host.sun?ZERO:host.p,host);
        var lights=new HashMap<String,Stars.Light>();
        Validation.range(eye.p().len(),0,Stars.RANGE,"该时刻地面站的日心距离 (pc)");
        List<ObjectAt> foreground=new ArrayList<>();Map<String,List<ObjectAt>> scattering=new HashMap<>();
        for(int i=0;i<now.size();i++){
            ObjectAt target=now.get(i);List<ObjectAt> simultaneous=now;
            var source=stars.keys.get(target.body().starKey());
            if(source!=null && target.body()!=station){
                var observed=stars.observe(List.of(source),eye,t,Double.POSITIVE_INFINITY,v->true,Set.of());
                if(!observed.isEmpty()){
                    var light=observed.getFirst();lights.put(target.body().key(),light);
                    // Express the same apparent ray in the local system frame for limb and horizon tests.
                    Vec localRay=aberrate(light.dir(),site.state().v().mul(-1));
                    target=new ObjectAt(target.body(),obs.add(localRay.mul(light.rangeKm())),target.v(),target.axes(),t,host);
                }
            }else if(target.body()!=station){
                for(int j=0;j<3;j++){
                    double emit=t-target.p().sub(obs).len()/C;
                    simultaneous=scene(w,host,emit);target=simultaneous.get(i);
                }
            }
            foreground.add(target);scattering.put(target.body().key(),simultaneous);
        }
        return new Observation(w,station,site,obs,eye,t,foreground,scattering,lights);
    }
    Snapshot at(World w,double t,double lat,double lon,double az,double alt,double radius,double mag){
        return at(w,t,lat,lon,az,alt,radius,mag,null);
    }
    Snapshot at(World w,double t,double lat,double lon,double az,double alt,double radius,double mag,Map<String,String> refs){
        Validation.angles(az,alt,radius,mag,Stars.LIMIT);
        return catalogue(context(w,t,lat,lon),t,lat,lon,az,alt,radius,mag,refs);
    }
    Observation observingSite(World w,double t,double lat,double lon,boolean allowDaylight){
        return observingSite(w,t,lat,lon,allowDaylight,SurfaceDaylight.THRESHOLD);
    }
    Observation observingSite(World w,double t,double lat,double lon,boolean allowDaylight,Double threshold){
        Observation c=context(w,t,lat,lon);
        if(!allowDaylight){
            if(threshold==null){
                if(Daylight.at(c.obs,c.site.up(),c.site.state().v(),c.station,c.foreground))
                    throw Validation.bad("本站在该时刻仍有母恒星亮面可见，本局禁止白天观测。");
            }else if(new SurfaceDaylight(w,stars.keys.get(w.hostKey()),t).isDay(Vec.polar(lon*RAD,lat*RAD),threshold))
                throw Validation.bad("本站在该时刻的总照度达到白昼阈值，本局禁止白天观测。");
        }
        return c;
    }
    Snapshot catalogue(Observation c,double t,double lat,double lon,double az,double alt,double radius,double mag,Map<String,String> refs){
        var field=cone(c.site,az,alt,radius);
        List<Row> rows=new ArrayList<>();
        background(c,stars.all,field,mag,refs,rows::add);
        local(c,field,mag,refs,rows::add);
        rows.sort(Comparator.comparingDouble(Row::mag_g));
        return new Snapshot("horizontal",t,lat,lon,rows.size(),rows);
    }
    static Vec pointing(Site site,double az,double alt){
        Vec h=polar(az*RAD,alt*RAD);
        return site.north().mul(h.x()).add(site.east().mul(h.y())).add(site.up().mul(h.z()));
    }
    static Stars.Filter cone(Site site,double az,double alt,double radius){
        Vec aim=pointing(site,az,alt);
        double edge=cos(radius*RAD);
        return ray->ray.dot(aim)>=edge-1e-14;
    }
    // Gnomonic projection. The axes are fixed at shutter open, including at the zenith.
    record Square(Vec aim,Vec right,Vec up,double slope) implements Stars.Filter {
        public boolean accept(Vec ray){return contains(ray,slope);}
        boolean contains(Vec ray,double edge){
            double depth=ray.dot(aim);
            return depth>0 && max(abs(ray.dot(right)),abs(ray.dot(up)))<=depth*edge+1e-14;
        }
    }
    static Square square(Site site,double az,double alt,double width){
        return new Square(pointing(site,az,alt),pointing(site,az+90,0),pointing(site,az,alt+90),tan(width*RAD/2));
    }
    void background(Observation c,Iterable<Stars.Star> candidates,Stars.Filter field,double mag,Map<String,String> refs,java.util.function.Consumer<Row> accept){
        Set<String> excluded=new HashSet<>(c.world.backgroundExclusions());
        var horizon=Occultation.Horizon.at(c.site.up(),c.site.state().v());
        for(Stars.Light light:stars.observe(candidates,c.eye,c.time,mag,
                field,excluded,Occultation.Horizon.at(c.site.up(),c.eye.v()))){
            Row row=backgroundRow(c,light,mag,horizon);
            if(row!=null){accept.accept(row);if(refs!=null)refs.put(row.id,"star:"+light.source().key);}
        }
    }
    void local(Observation c,Stars.Filter field,double mag,Map<String,String> refs,java.util.function.Consumer<Row> accept){
        localSamples(c,field,mag,refs,(row,reflection)->accept.accept(row));
    }
    void localSamples(Observation c,Stars.Filter field,double mag,Map<String,String> refs,
                      java.util.function.BiConsumer<Row,Reflection> accept){
        for(ObjectAt target:c.foreground){
            if(target.body()==c.station)continue;
            Vec direction=localDirection(c,target);
            if(!field.accept(direction))continue;
            var sample=localSample(c,target,enu(direction,c.site),mag);
            if(sample!=null){
                accept.accept(sample.row,sample.reflection);
                if(refs!=null)refs.put(sample.row.id,"body:"+target.body().key());
            }
        }
    }
    private Row backgroundRow(Observation c,Stars.Light light,double mag,Occultation.Horizon horizon){
        Vec h=enu(light.dir(),c.site),geo=aberrate(light.dir(),c.site.state().v().mul(-1));
        double open=backgroundVisible(c.obs,geo,light.diameter(),light.rangeKm(),c.foreground,c.station,horizon);
        if(open<=0)return null;
        double dm=Bands.mag(open);if(light.g()+dm>mag)return null;
        return stellarRow(Digests.opaque(c.world.salt(),light.source().key),light,h,dm);
    }
    private static Row stellarRow(String id,Stars.Light light,Vec h,double dm){
        return new Row(id,h.lon(),h.lat(),light.g()+dm,
                light.bp()==null?null:light.bp()+dm,light.rp()==null?null:light.rp()+dm,light.johnsonV()==null?null:light.johnsonV()+dm,light.diameter(),null,light.source().spec,light.radialVelocity());
    }
    private Vec localDirection(Observation c,ObjectAt target){
        var light=c.stellarLight.get(target.body().key());
        return light!=null?light.dir():aberrate(target.p().sub(c.obs).unit(),c.site.state().v());
    }
    // Never serialize lamp positions or a private body's shape in the public row.
    private record LocalSample(Row row,Reflection reflection){}
    private LocalSample localSample(Observation c,ObjectAt target,Vec h,double mag){
        Body b=target.body();Vec ray=target.p().sub(c.obs);double distance=ray.len();
        double diskRadius=target.diskRadius(ray);
        if(distance<=target.boundRadius() && LimbProjection.Figure.of(c.obs,target).scaled(ray).len()<=1)return null;
        double diam=2*asin(clamp(diskRadius/distance,0,1))/RAD*3600;double[] f;Double phase=null;
        if(b.star()){
            var light=c.stellarLight.get(b.key());
            if(light==null)return null;
            double open=Daylight.fraction(c.obs,c.site.up(),c.site.state().v(),c.station,c.foreground,target);
            if(open<=0)return null;
            double dm=Bands.mag(open);
            if(light.g()+dm>mag)return null;
            return new LocalSample(stellarRow(Digests.opaque(c.world.salt(),"local/"+b.key()),light,h,dm),null);
        }
        var reflection=Photometry.reflection(target,c.obs,c.site.state().v(),c.station,incidentScene(target,c.scattering.get(b.key())),c.foreground,Occultation.Horizon.at(c.site.up(),c.site.state().v()));
        f=reflection.total().flux();if(diam>=PHASE_LIMIT)phase=reflection.total().phase();
        if(f[0]<=0)return null;
        double g=Bands.mag(f[0]);if(g>mag)return null;
        double rv=target.v().sub(c.site.state().v()).dot(ray.unit());
        Row row=new Row(Digests.opaque(c.world.salt(),"local/"+b.key()),h.lon(),h.lat(),g,Bands.mag(f[1]),Bands.mag(f[2]),f[3]>0?Bands.mag(f[3]):null,diam,phase,null,rv);
        return new LocalSample(row,reflection);
    }
    TargetAstrometry astrometry(Observation c,String ref){
        if(ref.startsWith("star:")){
            var s=gaia.find(ref.substring(5));
            if(s==null||c.world.backgroundExclusions().contains(s.key))throw Validation.bad("本局没有这个恒星目标");
            return stars.astrometry(s,c.eye,c.time);
        }
        var target=c.foreground.stream().filter(o->ref.equals("body:"+o.body().key())).findFirst()
                .orElseThrow(()->Validation.bad("本局没有这个系统天体"));
        var source=stars.keys.get(target.body().starKey());
        if(source!=null)return stars.astrometry(source,c.eye,c.time);
        return TargetAstrometry.local(target.body(),target.p().sub(c.obs),
                target.v().sub(c.site.state().v()),stars.keys.get("SUN").g);
    }
    Direction locate(Observation c,String ref){
        Vec dir;Row row;String id,spectrum=null;
        if(ref.startsWith("star:")){
            Stars.Star s=gaia.find(ref.substring(5));
            if(s==null||c.world.backgroundExclusions().contains(s.key))throw Validation.bad("本局没有这个恒星目标");
            var matches=stars.observe(List.of(s),c.eye,c.time,Double.POSITIVE_INFINITY,v->true,Set.of());
            spectrum=s.spec;
            if(matches.isEmpty())return new Direction(null,null,null,null,null,"视方向未定义",null,null,null,null,spectrum);
            var light=matches.get(0);dir=light.dir();row=backgroundRow(c,light,Double.POSITIVE_INFINITY,Occultation.Horizon.at(c.site.up(),c.site.state().v()));
            id=Digests.opaque(c.world.salt(),s.key);
        }else{
            ObjectAt b=c.foreground.stream().filter(o->ref.equals("body:"+o.body().key())).findFirst().orElseThrow(()->Validation.bad("本局没有这个系统天体"));
            id=Digests.opaque(c.world.salt(),"local/"+b.body().key());
            if(b.body()==c.station){
                dir=c.site.up().mul(-1);
                return new Direction(id,null,-90d,dir.lon(),dir.lat(),"当前落点 · 体心在天底",null,null,null,null,null);
            }
            var star=stars.keys.get(b.body().starKey());if(star!=null)spectrum=star.spec;
            dir=localDirection(c,b);
            var sample=localSample(c,b,enu(dir,c.site),Double.POSITIVE_INFINITY);
            row=sample==null?null:sample.row;
        }
        Vec h=enu(dir,c.site);
        String state=h.z()<0 && row==null?"地平线下":
                row==null?"被遮掩或无可见光":row.mag_g()>Stars.LIMIT?"超出全天预览亮度范围":"可观测";
        return new Direction(id,hypot(h.x(),h.y())<1e-12?null:h.lon(),h.lat(),dir.lon(),dir.lat(),state,
                row==null?null:row.mag_g(),row==null?null:row.mag_bp(),row==null?null:row.mag_rp(),row==null?null:row.mag_v(),spectrum);
    }
}

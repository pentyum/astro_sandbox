package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.springframework.core.env.Environment;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Shared presentation of a fixed world snapshot, without a database transaction. */
@org.springframework.stereotype.Service
final class WorldView {
    private final WorldFactory factory;
    private final Sky sky;
    private final Environment env;
    private final String publicUrl;

    WorldView(WorldFactory factory,Sky sky,Environment env){
        this.factory=factory;
        this.sky=sky;
        this.env=env;
        this.publicUrl=env.getProperty("ASTRO_WEB_PUBLIC_URL","").strip();
    }
    Map<String,Object> describe(ObservationWorld.Game game){
        World w=game.world();Stars.Star h=sky.stars.keys.get(w.hostKey());
        Map<String,List<Vec>> tracks=new LinkedHashMap<>();
        for(Body b:w.bodies())if(b.orbit()!=null){
            var star=sky.stars.keys.get(b.starKey());
            List<Vec> path=new ArrayList<>();
            for(int i=0;i<=180;i++){
                double phase=b.orbit().periodDays()*DAY*i/180;
                path.add(star!=null&&star.track!=null?star.track.componentOrbit().at(phase).p():orbit(b.orbit(),phase,frame(b.orbit(),h)).p());
            }
            tracks.put(b.key(),path);
        }
        Map<String,String> skyKeys=new HashMap<>();for(Body b:w.bodies())skyKeys.put(Digests.opaque(w.salt(),"local/"+b.key()),b.key());
        int port=env.getProperty("local.server.port",Integer.class,env.getRequiredProperty("server.port",Integer.class));
        return Map.ofEntries(Map.entry("stationRule",game.rule()),Map.entry("disputed",factory.disputed(w)),Map.entry("agentPort",port),Map.entry("agentPublicUrl",publicUrl),Map.entry("skyKeys",skyKeys),Map.entry("title",w.title()),Map.entry("solar",w.solar()),Map.entry("stationKey",w.stationKey()),Map.entry("hostPc",h.p),Map.entry("bodies",w.bodies()),Map.entry("tracksKm",tracks),
                Map.entry("rangePc",Stars.RANGE),Map.entry("limitingG",Stars.LIMIT),Map.entry("confirmedHosts",factory.confirmedHosts()));
    }
    Object scene(ObservationWorld.Game game,double t,Double lat,Double lon){
        Validation.finite(t,"时刻");var coords=game.rule().resolve(lat,lon);World w=game.world();var objects=Photometry.scene(w,sky.stars.keys.get(w.hostKey()),t);
        Map<String,Vec> positions=new LinkedHashMap<>();positions.put("bary",ZERO);double sunlight=0;
        for(var o:objects){positions.put(o.body().key(),o.p());if(o.body().key().equals(w.stationKey()))sunlight=Photometry.incomingBolometric(o,objects);}
        Map<String,Vec> stellarTrackOrigins=new HashMap<>();
        for(var o:objects){
            var star=sky.stars.keys.get(o.body().starKey());
            if(star!=null&&star.track!=null){
                var offset=star.track.componentOrbit().at(t+star.track.centre().lightSeconds()).p();
                stellarTrackOrigins.put(o.body().key(),o.p().sub(offset));
            }
        }
        Map<String,Axes> surfaceAxes=new HashMap<>();
        for(var o:objects)if(o.axes()!=null)surfaceAxes.put(o.body().key(),o.axes());
        Body s=w.station();double eq=temp(sunlight,s.bond(),0);
        var apparent=sky.context(w,t,coords.lat(),coords.lon());
        Site site=apparent.site();
        var horizon=Occultation.Horizon.at(site.up(),site.state().v());
        Map<String,Object> discs=new HashMap<>();
        for(var obj:apparent.foreground()){
            if(obj.body()==s)continue;Vec ray=obj.p().sub(site.state().p());double dist=ray.len(),angular=asin(clamp(obj.boundRadius()/dist,0,1));
            if(angular/RAD*3600<.5)continue;Vec dir=ray.mul(1/dist),enu=Sky.enu(dir,site);double az=enu.lon()*RAD;
            Vec right=site.east().mul(cos(az)).sub(site.north().mul(sin(az))),up=right.cross(dir).unit();
            double span=tan(angular);
            var frame=new LimbProjection(dir,right.mul(span),up.mul(span));
            var limb=LimbProjection.Figure.of(apparent.obs(),obj).project(frame);
            if(limb==null)continue;
            var masks=new ArrayList<LimbProjection.Hit>();
            List<Map<String,Double>> lamps=new ArrayList<>();
            var incident=Photometry.incidentScene(obj,apparent.scattering().get(obj.body().key()));
            for(var other:incident){if(other.body()==obj.body())continue;
                if(other.body().star()&&!obj.body().star()){
                    Vec lightRay=other.p().sub(obj.p());double d=lightRay.len();Vec l=lightRay.mul(1/d);
                    double vis=Photometry.visible(obj.p(),other.p(),other.body().radiusKm(),incident,other.body(),obj.body());
                    lamps.add(Map.of("x",l.dot(right),"y",l.dot(up),"z",-l.dot(dir),"weight",vis*other.body().luminosity()*pow(AU_KM/d,2)));
                }
            }
            for(var other:apparent.foreground()){
                if(other.body()==s || other.body()==obj.body())continue;
                Vec sight=other.p().sub(apparent.obs());
                if(!Occultation.candidate(sight,dir,dist+obj.boundRadius(),sin(angular),cos(angular),other.boundRadius()))continue;
                var mask=LimbProjection.Figure.of(apparent.obs(),other).project(frame);
                if(mask!=null)masks.add(mask);
            }
            double equiv=asin(clamp(obj.diskRadius(ray)/dist,0,1));
            var disc=new HashMap<String,Object>(Map.of("lamps",lamps,"masks",masks,"distanceKm",dist,"limb",limb,
                    "span",span,"boundScale",span/tan(equiv),"angularDiameterArcsec",2*equiv/RAD*3600));
            if(horizon.height(dir)<angular)disc.put("horizon",new double[]{horizon.normal().dot(dir),
                    horizon.normal().dot(frame.x()),horizon.normal().dot(frame.y()),horizon.offset()});
            if(obj.axes()!=null){
                var shape=obj.body().shape();double bound=shape.aKm();
                Vec x=shape.unscale(obj.fixed(right)).mul(bound),y=shape.unscale(obj.fixed(up)).mul(bound);
                Vec z=shape.unscale(obj.fixed(dir.mul(-1))).mul(bound);
                disc.put("quad",new double[]{x.dot(x),y.dot(y),z.dot(z),x.dot(y),x.dot(z),y.dot(z)});
            }
            discs.put(obj.body().key(),disc);
        }
        if(s.star())return Map.of("discs",discs,"surfaceAxes",surfaceAxes,"positionsKm",positions,"stellarTrackOriginsKm",stellarTrackOrigins);
        return Map.of("stationFacts",StationFacts.at(w,sky.stars.keys.get(w.hostKey()),t),"discs",discs,"surfaceAxes",surfaceAxes,"positionsKm",positions,"stellarTrackOriginsKm",stellarTrackOrigins,"equilibriumK",eq,"surfaceEstimateK",eq+s.greenhouse(),"incidentEarthFlux",sunlight);
    }
}

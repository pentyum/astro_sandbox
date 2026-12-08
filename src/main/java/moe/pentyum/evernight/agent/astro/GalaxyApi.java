package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@RestController
final class GalaxyApi {
    private final Stars stars;private final WorldStore sessions;
    private final TargetIndex targets;
    GalaxyApi(Stars stars,WorldStore sessions,TargetIndex targets){this.stars=stars;this.sessions=sessions;this.targets=targets;}
    static void range(double x,double lo,double hi,String name){
        if(!Double.isFinite(x)||x<lo||x>hi)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,name+" 超出有效范围");
    }
    static void finite(double x,String name){if(!Double.isFinite(x))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,name+" 需要有限数值");}
    static void angles(double lon,double lat,double radius,double mag){
        angles(lon,lat,radius,mag,Stars.LIMIT);
    }
    static void angles(double lon,double lat,double radius,double mag,double maxMag){
        finite(lon,"经度");range(lat,-90,90,"纬度");range(radius,0.001,180,"天区半径");range(mag,-30,maxMag,"极限星等");
    }
    record GalacticRow(String id,String display_name,String designation,String searchTerms,Double radial_velocity_kms,double l_deg,double b_deg,double mag_g,Double mag_bp,Double mag_rp,Double mag_v,double angular_diameter_arcsec,String spectral_type,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String starLabel){}
    @GetMapping("/api/explorer/galactic") Object galactic(@RequestHeader(value="X-Owner-Key",required=false) String owner,@RequestParam(defaultValue="0") double x,@RequestParam(defaultValue="0") double y,
        @RequestParam(defaultValue="0") double z,@RequestParam(defaultValue="0") double t,
        @RequestParam(defaultValue="0") double l,@RequestParam(defaultValue="0") double b,
        @RequestParam(defaultValue="180") double radius,@RequestParam(defaultValue="6") double mag){
        sessions.owner(owner);return catalogue(x,y,z,t,l,b,radius,mag);
    }
    @GetMapping("/api/watch/galactic")
    Object survey(@RequestParam double x,@RequestParam double y,@RequestParam double z,@RequestParam double t){
        return catalogue(x,y,z,t,0,0,180,Stars.LIMIT);
    }
    @GetMapping("/api/watch/galactic/target")
    TargetAstrometry target(@RequestParam String id,@RequestParam double x,@RequestParam double y,@RequestParam double z,@RequestParam double t){
        var star=stars.keys.get(id);
        if(star==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"恒星不存在");
        return stars.astrometry(star,eye(x,y,z,t),t);
    }
    private Stars.Eye eye(double x,double y,double z,double t){
        Vec origin=new Vec(x,y,z);
        range(origin.len(),0,Stars.RANGE+8*Math.ulp(Stars.RANGE),"日心距离 (pc)");finite(t,"时刻");
        return new Stars.Eye(origin,ZERO,origin);
    }
    private Object catalogue(double x,double y,double z,double t,double l,double b,double radius,double mag){
        var eye=eye(x,y,z,t);angles(l,b,radius,mag);
        Vec centre=polar(l*RAD,b*RAD);double cut=Math.cos(radius*RAD);
        var rows=stars.observe(eye,t,mag,v->centre.dot(v)>=cut,Set.of()).stream()
            .map(q->{
                var name=targets.star(q.source().key);
                return new GalacticRow(q.source().key,name.name(),name.designation(),targets.searchTerms(q.source().key),q.radialVelocity(),
                        q.dir().lon(),q.dir().lat(),q.g(),q.bp(),q.rp(),q.johnsonV(),q.diameter(),q.source().spec,TargetIndex.brightStarLabel(name.name(),q.g()));
            })
            .sorted(Comparator.comparingDouble(GalacticRow::mag_g)).toList();
        return Map.of("frame","galactic","t_seconds",t,"position_pc",eye.p(),"count",rows.size(),"sources",rows);
    }
}

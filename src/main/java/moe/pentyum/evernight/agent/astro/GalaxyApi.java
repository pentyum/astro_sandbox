package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@RestController
@RequestMapping("/api/explorer")
final class GalaxyApi {
    private final Stars stars;private final WorldStore sessions;
    GalaxyApi(Stars stars,WorldStore sessions){this.stars=stars;this.sessions=sessions;}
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
    record GalacticRow(String id,double l_deg,double b_deg,double mag_g,Double mag_bp,Double mag_rp,Double mag_v,double angular_diameter_arcsec,String spectral_type){}
    @GetMapping("/galactic") Object galactic(@RequestHeader(value="X-Owner-Key",required=false) String owner,@RequestParam(defaultValue="0") double x,@RequestParam(defaultValue="0") double y,
        @RequestParam(defaultValue="0") double z,@RequestParam(defaultValue="0") double t,
        @RequestParam(defaultValue="0") double l,@RequestParam(defaultValue="0") double b,
        @RequestParam(defaultValue="180") double radius,@RequestParam(defaultValue="6") double mag){
        sessions.owner(owner);Vec origin=new Vec(x,y,z);range(origin.len(),0,Stars.RANGE+8*Math.ulp(Stars.RANGE),"日心距离 (pc)");finite(t,"时刻");angles(l,b,radius,mag);
        Vec centre=polar(l*RAD,b*RAD);double cut=Math.cos(radius*RAD);
        var rows=stars.observe(new Stars.Eye(origin,ZERO,origin),t,mag,v->centre.dot(v)>=cut,Set.of()).stream()
            .map(q->new GalacticRow(q.source().key,q.dir().lon(),q.dir().lat(),q.g(),q.bp(),q.rp(),q.johnsonV(),q.diameter(),q.source().spec))
            .sorted(Comparator.comparingDouble(GalacticRow::mag_g)).toList();
        return Map.of("frame","galactic","t_seconds",t,"position_pc",origin,"count",rows.size(),"sources",rows);
    }
}

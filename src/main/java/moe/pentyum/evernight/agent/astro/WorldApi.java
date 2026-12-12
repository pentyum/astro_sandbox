package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@RestController
@RequestMapping("/api")
final class WorldApi {
    private final WorldView view;
    private final WorldStore store;
    private final Sky sky;
    private final Population population;
    private final TargetIndex targets;
    private final String publicUrl;
    WorldApi(WorldView view,WorldStore store,Sky sky,Population population,TargetIndex targets,Environment env){
        this.view=view;this.store=store;this.sky=sky;this.population=population;this.targets=targets;
        this.publicUrl=env.getProperty("ASTRO_WEB_PUBLIC_URL","").strip();
    }
    @PostMapping("/admin/archives/{id}/world") WorldStore.Keys manageRun(@PathVariable UUID id){return store.manageRun(id.toString());}
    @GetMapping("/observe/endpoint") Map<String,Object> endpoint(jakarta.servlet.http.HttpServletRequest req){
        return Map.of("agentPort",req.getLocalPort(),"agentPublicUrl",publicUrl,"adminLoginAvailable",true);
    }
    @GetMapping("/population") Population.Info population(@RequestHeader("X-Owner-Key") String token){store.owner(token);return population.info();}
    @PostMapping("/population/regenerate") Population.Info regenerate(@RequestHeader("X-Owner-Key") String token,@RequestBody GenerationRules rules){store.owner(token);return population.regenerate(rules);}
    @GetMapping("/world") Object info(@RequestHeader("X-Owner-Key") String key){
        var result=new LinkedHashMap<>(view.describe(store.ownerGame(key)));
        result.put("match",store.adminMatch(key));
        return result;
    }
    @GetMapping("/world/scene") Object state(@RequestHeader("X-Owner-Key") String key,@RequestParam(defaultValue="0") double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon){
        return view.scene(store.ownerGame(key),t,lat,lon);
    }
    @GetMapping("/world/sky") Object ownerSky(@RequestHeader("X-Owner-Key") String token,
            @RequestParam(defaultValue="0") double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon){
        var game=store.ownerGame(token);var c=game.rule().resolve(lat,lon);Map<String,String> refs=new HashMap<>();
        var snap=sky.at(game.world(),t,c.lat(),c.lon(),0,0,180,Stars.LIMIT,refs);
        return Map.of("frame",snap.frame(),"t_seconds",t,"station_lat_deg",c.lat(),"station_lon_deg",c.lon(),"count",snap.count(),"sources",snap.sources(),"refs",refs);
    }
    @GetMapping("/world/targets") List<TargetIndex.Target> search(@RequestHeader("X-Owner-Key") String token,@RequestParam String q){
        return targets.search(store.owner(token),q);
    }
    @GetMapping("/world/target") Object locate(@RequestHeader("X-Owner-Key") String token,@RequestParam String ref,
            @RequestParam(defaultValue="0") double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon,
            @RequestParam(required=false) Double x,@RequestParam(required=false) Double y,@RequestParam(required=false) Double z){
        var game=store.ownerGame(token);var c=game.rule().resolve(lat,lon);
        var target=targets.get(game.world(),ref);
        var context=sky.context(game.world(),t,c.lat(),c.lon());
        var result=new LinkedHashMap<String,Object>();
        result.put("target",target);result.put("direction",sky.locate(context,ref));
        if(x==null&&y==null&&z==null)result.put("astrometry",sky.astrometry(context,ref));
        else{
            if(x==null||y==null||z==null)throw Validation.bad("银道观测位置需要三个坐标");
            var origin=new Vec(x,y,z);Validation.range(origin.len(),0,Stars.RANGE+8*Math.ulp(Stars.RANGE),"日心距离 (pc)");
            String key=ref.startsWith("star:")?ref.substring(5):game.world().body(ref.substring(5)).starKey();
            var star=sky.stars.keys.get(key);
            if(star!=null)result.put("astrometry",sky.stars.astrometry(star,new Stars.Eye(origin,Vec.ZERO,origin),t));
        }
        return result;
    }
    record Revision(String stationKey,String bodyKey,Map<String,Double> values){}
    @PostMapping("/world/revise") WorldStore.Keys revise(@RequestHeader("X-Owner-Key") String token,@RequestBody Revision req){
        var game=revised(store.ownerGame(token),req);
        return store.save(game.world(),game.rule());
    }
    static ObservationWorld.Game revised(ObservationWorld.Game game,Revision req){
        World w=game.world();String station=req.stationKey()==null?w.stationKey():req.stationKey();
        if(w.isEarth(station))throw Validation.bad("地球不能作为开局落点");
        if(!game.rule().allowStationMove()&&!station.equals(w.stationKey()))throw Validation.bad("本局已锁定观测天体和站点");
        if(w.bodies().stream().noneMatch(b->b.key().equals(station)&&!b.star()))throw Validation.bad("落点必须为本局行星或卫星");
        List<Body> out=new ArrayList<>(w.bodies());var v=req.values();
        if(v!=null&&!v.isEmpty()){
            Body b=w.bodies().stream().filter(q->q.key().equals(req.bodyKey())&&!q.star()).findFirst().orElseThrow(()->Validation.bad("请选择可配置的行星或卫星"));
            Set<String> allowed=Set.of("aKm","e","inc","node","peri","mean","spinDays","tilt","spinNode","phase","precessionYears","albedo","bond","greenhouse","radiusKm","massEarth");
            if(!allowed.containsAll(v.keySet())||v.values().stream().anyMatch(n->n==null||!Double.isFinite(n)))throw Validation.bad("存在无效的天体参数");
            double mass=get(v,"massEarth",b.massEarth(),1e-12,10000),radius=get(v,"radiusKm",b.radiusKm(),.05,150000);
            double a=get(v,"aKm",b.orbit().aKm(),1,3e11),e=get(v,"e",b.orbit().e(),0,.95);
            Body parent=w.bodies().stream().filter(q->q.key().equals(b.parent())).findFirst().orElse(null);
            double central=parent==null?w.bodies().stream().filter(Body::star).mapToDouble(Body::massEarth).sum():parent.massEarth();
            if(parent!=null&&a*(1-e)<parent.surface().aKm()+b.surface().aKm()*(radius/b.radiusKm()))throw Validation.bad("近心点位于母体表面以内");
            if(b.kind().equals("moon")&&parent!=null&&parent.orbit()!=null&&(v.containsKey("aKm")||v.containsKey("e"))){
                double centralStar=w.bodies().stream().filter(Body::star).mapToDouble(Body::massEarth).sum();
                double hill=parent.orbit().aKm()*(1-parent.orbit().e())*cbrt(parent.massEarth()/(3*centralStar));
                if(a*(1+e)>=hill)throw Validation.bad("卫星远心点超出母行星希尔球");
            }
            Orbit old=b.orbit();double P=v.containsKey("aKm")||v.containsKey("massEarth")?period(a,central+mass):old.periodDays();
            Orbit orb=new Orbit(a,e,get(v,"inc",old.inc(),0,180),get(v,"node",old.node(),-720,720),get(v,"peri",old.peri(),-720,720),get(v,"mean",old.mean(),-720,720),P,old.plane());
            Spin s=b.spin();double days=get(v,"spinDays",s.days(),-1e5,1e5);if(abs(days)<.01)throw Validation.bad("自转周期绝对值至少为 0.01 天");
            Spin spin=new Spin(days,get(v,"tilt",s.tilt(),0,180),get(v,"spinNode",s.node(),-720,720),get(v,"phase",s.phase(),-720,720),
                get(v,"precessionYears",s.precessionYears(),-1e8,1e8),v.containsKey("tilt")?null:s.poleRa(),v.containsKey("tilt")?null:s.poleDec(),s.raRate(),s.decRate());
            Body changed=new Body(b.key(),b.name(),b.kind(),b.parent(),"customized","基于原局参数的自定义版本",mass,radius,0,0,0,0,0,get(v,"albedo",b.albedo(),0,2),
                get(v,"bond",b.bond(),0,1),get(v,"greenhouse",b.greenhouse(),0,500),b.colour(),orb,spin)
                    .withShape(b.surface().scaled(radius/b.radiusKm()));
            out.set(out.indexOf(b),changed);
        }
        var revised=new World(new java.security.SecureRandom().nextLong(),w.hostKey(),w.title(),station,w.solar(),w.backgroundExclusions(),out);
        return new ObservationWorld.Game(revised,game.rule().forRevisedWorld(revised));
    }
    static double get(Map<String,Double> v,String key,double fallback,double lo,double hi){
        if(!v.containsKey(key))return fallback;double x=v.get(key);Validation.range(x,lo,hi,key);return x;
    }
}
@RestControllerAdvice
class ApiErrors{
    @ExceptionHandler(moe.pentyum.evernight.agent.media.VisualIdentityLibrary.PortraitException.class)
    public ResponseEntity<?> portrait(moe.pentyum.evernight.agent.media.VisualIdentityLibrary.PortraitException e){
        return ResponseEntity.status(e.status()).body(Map.of("error",e.getMessage()));
    }
    @ExceptionHandler(moe.pentyum.evernight.agent.media.tts.TtsException.class)
    ResponseEntity<Map<String,String>> speech(moe.pentyum.evernight.agent.media.tts.TtsException e){
        return ResponseEntity.status(e.status()).body(Map.of("error",e.getMessage()));
    }
    @ExceptionHandler(ResponseStatusException.class) ResponseEntity<Map<String,String>> status(ResponseStatusException e){
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("error",Objects.toString(e.getReason(),"请求失败")));
    }
}

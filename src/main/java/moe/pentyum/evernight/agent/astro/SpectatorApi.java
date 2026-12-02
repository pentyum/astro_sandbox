package moe.pentyum.evernight.agent.astro;

import java.time.*;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

@RestController
class SpectatorApi {
    private final WorldApi worlds;
    private final RunJournal journal;
    private final JdbcTemplate db;
    private final JsonMapper json;
    private final LiveFeed feed;
    private final WorldStore.Game earth;
    private static final Instant J2000=Instant.parse("2000-01-01T12:00:00Z");
    static final double HANGZHOU_LAT=30.2741,HANGZHOU_LON=120.1551;
    SpectatorApi(WorldApi worlds,RunJournal journal,JdbcTemplate db,JsonMapper json,LiveFeed feed){
        this.worlds=worlds;this.journal=journal;this.db=db;this.json=json;this.feed=feed;
        var solar=worlds.population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var w=new World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        earth=new WorldStore.Game(w,new WorldStore.StationRule(true,HANGZHOU_LAT,HANGZHOU_LON,false));
    }
    @GetMapping(value="/watch",produces="text/html")
    ClassPathResource page(){return new ClassPathResource("pages/watch.html");}
    @GetMapping("/api/watch/runs") List<Map<String,Object>> active(){
        return db.queryForList("""
            SELECT r.id,r.agent_name AS agentName,h.harness,h.model,r.step_count AS steps,
                   LEFT(HEX(r.owner_hash),12) AS gameTag,w.settings->>'$.title' AS systemName,
                   station.name AS stationName,station.kind AS stationKind,parent.name AS parentName,
                   s.kind AS lastType,COALESCE(JSON_VALUE(s.event,'$.t' RETURNING DOUBLE),0) AS t,
                   COALESCE(JSON_VALUE(s.event,'$.lat' RETURNING DOUBLE),
                            JSON_VALUE(w.settings,'$.stationRule.lat' RETURNING DOUBLE),0) AS lat,
                   COALESCE(JSON_VALUE(s.event,'$.lon' RETURNING DOUBLE),
                            JSON_VALUE(w.settings,'$.stationRule.lon' RETURNING DOUBLE),0) AS lon
            FROM observatory_run r
            JOIN observatory_world w ON w.owner_hash=r.owner_hash
            LEFT JOIN observatory_run_identity h ON h.run_id=r.id
            LEFT JOIN observatory_step s ON s.run_id=r.id AND s.step_no=r.step_count
            LEFT JOIN JSON_TABLE(w.settings,'$.bodies[*]' COLUMNS(
                bodyKey VARCHAR(255) PATH '$.key',name VARCHAR(255) PATH '$.name',
                kind VARCHAR(16) PATH '$.kind',parentKey VARCHAR(255) PATH '$.parent'
            )) station ON station.bodyKey=w.settings->>'$.stationKey'
            LEFT JOIN JSON_TABLE(w.settings,'$.bodies[*]' COLUMNS(
                bodyKey VARCHAR(255) PATH '$.key',name VARCHAR(255) PATH '$.name'
            )) parent ON station.kind='moon' AND parent.bodyKey=station.parentKey
            WHERE r.finished=FALSE ORDER BY r.created_at,r.id""");
    }
    private static ResponseStatusException ended(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"这次运行当前未在直播");}
    @GetMapping(value="/api/watch/runs/{id}/stream",produces="text/event-stream;charset=UTF-8")
    SseEmitter stream(@PathVariable UUID id,jakarta.servlet.http.HttpServletRequest request){
        if(db.queryForObject("SELECT COUNT(*) FROM observatory_run WHERE id=? AND finished=FALSE",Integer.class,id.toString())==0)throw ended();
        var session=request.getSession(false);
        boolean allowAdmin=request.getLocalPort()!=worlds.webPort;
        return feed.subscribe(id.toString(),()->PlayerAccess.canWatch(session,allowAdmin));
    }
    @GetMapping("/api/watch/runs/{id}")
    @Transactional(readOnly=true)
    public Object live(@PathVariable UUID id){
        String run=id.toString();
        var rows=db.queryForList("SELECT owner_hash,step_count FROM observatory_run WHERE id=? AND NOT finished",run);
        if(rows.isEmpty())throw ended();
        var row=rows.get(0);
        var game=worlds.store.runWorld((byte[])row.get("owner_hash"));
        int step=((Number)row.get("step_count")).intValue();
        RunJournal.Event event=null;
        if(step>0)event=json.readValue(db.queryForObject("SELECT event FROM observatory_step WHERE run_id=? AND step_no=?",String.class,run,step),RunJournal.Event.class);
        double t=event==null?0:event.t(),lat=event==null?game.rule().lat():event.lat(),lon=event==null?game.rule().lon():event.lon();
        var observations=db.queryForList("SELECT step_no FROM observatory_step WHERE run_id=? AND kind='observation' ORDER BY step_no DESC LIMIT 1",Integer.class,run);
        var stars=observations.isEmpty()?stars(game,t,lat,lon):journal.frame(run,observations.get(0));
        var result=snapshot(game,t,lat,lon,stars);
        result.put("step",event==null?null:feed.visible(event));
        return result;
    }
    @GetMapping("/api/watch/earth")
    Object earth(@RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon){
        double time=t==null?Duration.between(J2000,Instant.now()).getSeconds():t;
        var site=earth.rule().resolve(lat,lon);GalaxyApi.finite(time,"时刻");
        return snapshot(earth,time,site.lat(),site.lon(),stars(earth,time,site.lat(),site.lon()));
    }
    private RunJournal.Truth[] stars(WorldStore.Game game,double t,double lat,double lon){
        var ids=new HashMap<String,String>();var w=game.world();
        return worlds.sky.at(w,t,lat,lon,0,0,180,Stars.LIMIT,ids).sources().stream().map(s->{
            String ref=ids.get(s.id());
            return new RunJournal.Truth(s.az_deg(),s.alt_deg(),s.mag_g(),worlds.targets.get(w,ref).name(),ref,null);
        }).toArray(RunJournal.Truth[]::new);
    }
    private Map<String,Object> snapshot(WorldStore.Game game,double t,double lat,double lon,RunJournal.Truth[] stars){
        var result=new LinkedHashMap<String,Object>();
        result.put("world",worlds.describe(game));result.put("scene",worlds.scene(game,t,lat,lon));
        result.put("t",t);result.put("lat",lat);result.put("lon",lon);result.put("stars",stars);
        var site=worlds.sky.context(game.world(),t,lat,lon).site();
        result.put("axes",Map.of("north",site.north(),"east",site.east(),"up",site.up()));
        return result;
    }
}

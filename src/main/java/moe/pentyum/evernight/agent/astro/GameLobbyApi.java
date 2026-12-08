package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.interaction.AgentModels;
import java.time.Duration;
import java.util.*;
import jakarta.servlet.http.*;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
final class GameLobbyApi {
    private static final String BASE="/api/watch/games";
    private final WorldStore store;private final Population population;private final RunJournal journal;
    private final JdbcTemplate db;private final ProxySource source;private final Accounts accounts;
    GameLobbyApi(WorldStore store,Population population,RunJournal journal,JdbcTemplate db,ProxySource source,Accounts accounts){
        this.accounts=accounts;
        this.store=store;this.population=population;this.journal=journal;this.db=db;
        this.source=source;
    }
    private static String cookieName(HttpServletRequest req,String id){
        var user=Accounts.current(req.getSession(false));return "ASTRO_GAME_"+(user==null?0:user.id())+"_"+id;
    }
    private static String cookie(HttpServletRequest req,String id){
        if(req.getCookies()!=null)for(Cookie c:req.getCookies())if(c.getName().equals(cookieName(req,id)))return c.getValue();
        return null;
    }
    private void remember(HttpServletRequest req,HttpServletResponse res,String id,String password,Duration age){
        var c=ResponseCookie.from(cookieName(req,id),password).path(BASE+"/"+id).httpOnly(true).sameSite("Strict")
                .secure(source.secureCookie(req)).maxAge(age).build();
        res.addHeader("Set-Cookie",c.toString());
    }
    @GetMapping("/api/watch/rule-definitions") List<ObservationRules.Control> ruleDefinitions(){return ObservationRules.CONTROLS;}
    @GetMapping("/api/watch/management-defaults") ObservatoryBusiness.Config managementDefaults(){return ObservatoryBusiness.DEFAULT;}
    @GetMapping("/api/watch/landings")
    Population.LandingPage landings(@RequestParam(defaultValue="any") String area,@RequestParam(defaultValue="any") String target,
            @RequestParam(defaultValue="false") boolean realOnly,@RequestParam(defaultValue="") String q){
        return population.search(area,target,realOnly,q);
    }
    @GetMapping(BASE) Object games(){
        return db.queryForList("""
            SELECT g.id,w.settings->>'$.title' AS systemName,COALESCE(w.settings->>'$.stationRule.gameMode','classic') AS gameMode,p.stage AS pvpStage,
                   (SELECT COUNT(*) FROM observatory_run r WHERE r.owner_hash=g.owner_hash AND NOT r.finished) AS activeRuns
            FROM observatory_game g JOIN observatory_world w ON w.owner_hash=g.owner_hash LEFT JOIN observatory_pvp p ON p.game_id=g.id
            WHERE g.closed_at IS NULL AND (g.listed OR EXISTS(SELECT 1 FROM observatory_run a
                WHERE a.owner_hash=g.owner_hash AND NOT a.finished))
            ORDER BY w.created_at DESC,g.id""");
    }
    @PostMapping(BASE)
    Object open(@RequestBody(required=false) WorldFactory.Options opts,HttpServletRequest req,HttpServletResponse res){
        return open(opts,req,res,false);
    }
    @PostMapping("/api/worlds")
    Object adminOpen(@RequestBody(required=false) WorldFactory.Options opts,@RequestParam(defaultValue="false") boolean preview,
                     HttpServletRequest req,HttpServletResponse res){
        if(preview)return store.save(population.draw(opts),store.newRule(opts));
        return open(opts,req,res,true);
    }
    private Object open(WorldFactory.Options opts,HttpServletRequest req,HttpServletResponse res,boolean admin){
        return opened(store.open(population.draw(opts),store.newRule(opts),creator(req)),req,res,admin);
    }
    @PostMapping("/api/admin/games/revise")
    Object openRevision(@RequestHeader("X-Owner-Key") String owner,@RequestBody WorldApi.Revision revision,
                        HttpServletRequest req,HttpServletResponse res){
        var revised=WorldApi.revised(store.ownerGame(owner),revision);
        return opened(store.open(revised.world(),revised.rule(),creator(req)),req,res,true);
    }
    private static Long creator(HttpServletRequest req){
        var user=Accounts.current(req.getSession(false));return user==null?null:user.id();
    }
    private Object opened(WorldStore.Opening game,HttpServletRequest req,HttpServletResponse res,boolean admin){
        remember(req,res,game.gameId(),game.gamePassword(),Duration.ofDays(180));
        var result=new LinkedHashMap<String,Object>();
        result.put("gameId",game.gameId());result.put("gamePassword",game.gamePassword());
        result.put("stationRule",game.stationRule().forAgent());
        if(admin)result.put("ownerKey",game.keys().ownerKey());
        return result;
    }
    List<Map<String,Object>> active(byte[] owner){
        var agents=db.queryForList("""
            SELECT r.id,r.agent_name AS agentName,h.harness,h.model,r.step_count AS steps,
                   COALESCE(CAST(JSON_VALUE(s.event,'$.sourceIp') AS CHAR CHARACTER SET ascii),h.registration_ip) AS sourceIp,m.elapsedObservationSeconds,m.totalSpent,
                   COALESCE(m.totalExposureSeconds,0) AS totalExposureSeconds,
                   LEFT(HEX(r.owner_hash),12) AS gameTag,w.settings->>'$.title' AS systemName,
                   station.name AS stationName,station.kind AS stationKind,parent.name AS parentName,
                   s.kind AS lastType,COALESCE(JSON_VALUE(s.event,'$.t' RETURNING DOUBLE),0) AS t,
                   COALESCE(JSON_VALUE(s.event,'$.lat' RETURNING DOUBLE),
                            JSON_VALUE(w.settings,'$.stationRule.lat' RETURNING DOUBLE),0) AS lat,
                   COALESCE(JSON_VALUE(s.event,'$.lon' RETURNING DOUBLE),
                            JSON_VALUE(w.settings,'$.stationRule.lon' RETURNING DOUBLE),0) AS lon
            FROM observatory_run r
            JOIN observatory_world w ON w.owner_hash=r.owner_hash
            JOIN observatory_run_identity h ON h.run_id=r.id
            LEFT JOIN observatory_exposure_metric m ON m.run_id=r.id
            LEFT JOIN observatory_step s ON s.run_id=r.id AND s.step_no=r.step_count
            LEFT JOIN JSON_TABLE(w.settings,'$.bodies[*]' COLUMNS(
                bodyKey VARCHAR(255) PATH '$.key',name VARCHAR(255) PATH '$.name',
                kind VARCHAR(16) PATH '$.kind',parentKey VARCHAR(255) PATH '$.parent'
            )) station ON station.bodyKey=w.settings->>'$.stationKey'
            LEFT JOIN JSON_TABLE(w.settings,'$.bodies[*]' COLUMNS(
                bodyKey VARCHAR(255) PATH '$.key',name VARCHAR(255) PATH '$.name'
            )) parent ON station.kind='moon' AND parent.bodyKey=station.parentKey
            WHERE r.owner_hash=? AND r.finished=FALSE ORDER BY r.created_at,r.id""",owner);
        for(var agent:agents){
            var family=AgentModels.identify((String)agent.get("model"));
            agent.put("modelFamily",family==null?null:family.key());
        }
        return agents;
    }
    @GetMapping(BASE+"/{id}/runs")
    Object roster(@PathVariable UUID id,HttpServletRequest req){
        var room=store.room(id.toString(),false);
        room.requireOpen(WorldStore::closed);
        var agents=active(room.owner());
        if(!agents.isEmpty() && journal.privateLiveRun((String)agents.getFirst().get("id"))){
            var user=Accounts.require(req);
            agents=agents.stream().filter(a->journal.ownerOf((String)a.get("id"))==user.id()).toList();
        }
        return Map.of("runs",agents,"remembered",room.accepts(cookie(req,id.toString())));
    }
    record KeyChoice(UUID keyId){}
    @PostMapping(BASE+"/{id}/invite") Object invite(@PathVariable UUID id,@RequestBody KeyChoice choice,HttpServletRequest req){
        var user=Accounts.require(req);store.room(id.toString(),false).requireOpen(WorldStore::closed);
        if(choice.keyId()==null)throw WorldFactory.bad("请选择平台 API Key");
        return Map.of("gameId",id,"apiKey",accounts.secret(user.id(),choice.keyId().toString()));
    }

    record Close(String gamePassword){}
    @PostMapping(BASE+"/{id}/close")
    Object close(@PathVariable UUID id,@RequestBody(required=false) Close input,HttpServletRequest req,HttpServletResponse res){
        String game=id.toString(),password=input==null||input.gamePassword()==null||input.gamePassword().isEmpty()
                ?cookie(req,game):input.gamePassword();
        journal.closeGame(game,password,source.address(req));
        remember(req,res,game,"",Duration.ZERO);
        return Map.of("gameId",game,"closed",true);
    }
}

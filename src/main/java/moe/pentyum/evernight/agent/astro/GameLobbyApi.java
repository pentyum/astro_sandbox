package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.interaction.AgentModels;
import java.util.*;
import jakarta.servlet.http.*;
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
    @GetMapping("/api/watch/rule-definitions") List<ObservationRules.Control> ruleDefinitions(){return ObservationRules.CONTROLS;}
    @GetMapping("/api/watch/management-defaults") ObservatoryBusiness.Config managementDefaults(){return ObservatoryBusiness.DEFAULT;}
    @GetMapping("/api/watch/landings")
    Landings.LandingPage landings(@RequestParam(defaultValue="any") String area,@RequestParam(defaultValue="any") String target,
            @RequestParam(defaultValue="false") boolean realOnly,@RequestParam(defaultValue="") String q){
        return population.search(area,target,realOnly,q);
    }
    @GetMapping(BASE) Object games(){
        return db.queryForList("""
            SELECT g.id,w.settings->>'$.title' AS systemName,COALESCE(w.settings->>'$.stationRule.gameMode','classic') AS gameMode,
                   COALESCE(w.settings->>'$.stationRule.observationMode','catalog') AS observationMode,p.stage AS pvpStage,
                   (SELECT COUNT(*) FROM observatory_run r WHERE r.owner_hash=g.owner_hash AND NOT r.finished) AS activeRuns
            FROM observatory_game g JOIN observatory_world w ON w.owner_hash=g.owner_hash LEFT JOIN observatory_pvp p ON p.game_id=g.id
            WHERE g.closed_at IS NULL AND (g.listed OR EXISTS(SELECT 1 FROM observatory_run a
                WHERE a.owner_hash=g.owner_hash AND NOT a.finished))
            ORDER BY w.created_at DESC,g.id""");
    }
    @PostMapping(BASE)
    Object open(@RequestBody(required=false) GameOptions opts,HttpServletRequest req){
        return open(opts,req,false);
    }
    @PostMapping("/api/worlds")
    Object adminOpen(@RequestBody(required=false) GameOptions opts,@RequestParam(defaultValue="false") boolean preview,
                     HttpServletRequest req){
        if(preview)return store.save(population.draw(opts),store.newRule(opts));
        return open(opts,req,true);
    }
    private Object open(GameOptions opts,HttpServletRequest req,boolean admin){
        return opened(store.open(population.draw(opts),store.newRule(opts),Accounts.require(req).id()),admin);
    }
    @PostMapping("/api/admin/games/revise")
    Object openRevision(@RequestHeader("X-Owner-Key") String owner,@RequestBody WorldApi.Revision revision,
                        HttpServletRequest req){
        var revised=WorldApi.revised(store.ownerGame(owner),revision);
        return opened(store.open(revised.world(),revised.rule(),Accounts.require(req).id()),true);
    }
    private Object opened(WorldStore.Opening game,boolean admin){
        var result=new LinkedHashMap<String,Object>();
        result.put("gameId",game.gameId());
        result.put("stationRule",game.stationRule().forAgent());
        if(admin)result.put("ownerKey",game.keys().ownerKey());
        return result;
    }
    List<Map<String,Object>> active(byte[] owner,Accounts.User viewer){
        var agents=db.queryForList("""
            SELECT r.id,r.agent_name AS agentName,h.harness,h.model,r.step_count AS steps,
                   CASE WHEN ? OR a.user_id=? THEN
                     COALESCE(CAST(JSON_VALUE(s.event,'$.sourceIp') AS CHAR CHARACTER SET ascii),h.registration_ip)
                   END AS sourceIp,m.elapsedObservationSeconds,m.totalSpent,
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
            JOIN observatory_run_account a ON a.run_id=r.id
            LEFT JOIN observatory_game game ON game.owner_hash=r.owner_hash
            LEFT JOIN observatory_pvp p ON p.game_id=game.id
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
            WHERE r.owner_hash=? AND r.finished=FALSE
            AND (p.game_id IS NULL OR p.stage='closed' OR a.user_id=?)
            ORDER BY r.created_at,r.id""",viewer.admin(),viewer.id(),owner,viewer.id());
        for(var agent:agents){
            if(agent.get("sourceIp")==null)agent.remove("sourceIp");
            var family=AgentModels.identify((String)agent.get("model"));
            agent.put("modelFamily",family==null?null:family.key());
        }
        return agents;
    }
    @GetMapping(BASE+"/{id}/runs")
    Object roster(@PathVariable UUID id,HttpServletRequest req){
        var room=store.room(id.toString(),false);
        room.requireOpen(WorldStore::closed);
        var user=Accounts.require(req);
        var agents=active(room.owner(),user);
        return Map.of("runs",agents,"canClose",room.canManage(user));
    }
    record KeyChoice(UUID keyId){}
    @PostMapping(BASE+"/{id}/invite") Object invite(@PathVariable UUID id,@RequestBody KeyChoice choice,HttpServletRequest req){
        var user=Accounts.require(req);store.room(id.toString(),false).requireOpen(WorldStore::closed);
        if(choice.keyId()==null)throw Validation.bad("请选择平台 API Key");
        return Map.of("gameId",id,"apiKey",accounts.secret(user.id(),choice.keyId().toString()));
    }

    @PostMapping(BASE+"/{id}/close")
    Object close(@PathVariable UUID id,HttpServletRequest req){
        journal.closeGame(id.toString(),Accounts.require(req),source.address(req));
        return Map.of("gameId",id,"closed",true);
    }
}

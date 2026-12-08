package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
final class PvpApi {
    private final Accounts accounts;private final RunJournal journal;private final PvpMatch match;private final ProxySource source;private final JsonMapper json;
    PvpApi(Accounts accounts,RunJournal journal,PvpMatch match,ProxySource source,JsonMapper json){
        this.accounts=accounts;this.journal=journal;this.match=match;this.source=source;this.json=json;
    }
    @PostMapping("/api/watch/games/{id}/start") Object start(@PathVariable UUID id,HttpServletRequest req){
        match.start(id.toString(),Accounts.require(req));return Map.of("started",true);
    }
    @GetMapping("/api/watch/games/{id}/pvp") Object watch(@PathVariable UUID id,@RequestParam(defaultValue="0") int after,HttpServletRequest req){
        return match.watch(id.toString(),Accounts.require(req),after);
    }
    @GetMapping("/api/archives/{id}/pvp") Object history(@PathVariable UUID id,@RequestParam(defaultValue="0") int after,HttpServletRequest req){
        var user=Accounts.require(req);String run=id.toString();
        if(!user.admin() && journal.ownerOf(run)!=user.id())throw Accounts.forbidden();
        return match.history(run,after,user.admin());
    }
    @PostMapping(value="/api/agent/pvp",consumes="application/json") Object submit(@RequestHeader("Authorization") String auth,
            @RequestHeader("X-Astro-Run") String run,@RequestHeader("Idempotency-Key") String key,HttpServletRequest req)throws IOException{
        String actor=journal.agentRun(accounts.agent(auth),run);
        return match.submit(actor,source.address(req),key,AgentRunApi.read(json,req,PvpStore.Command.class));
    }
    @GetMapping("/api/agent/pvp") Object read(@RequestHeader("Authorization") String auth,@RequestHeader("X-Astro-Run") String run,
            @RequestParam(defaultValue="0") int after,@RequestParam(defaultValue="0") int waitSeconds,@RequestParam(required=false) String knownTurn)throws InterruptedException{
        String actor=journal.agentRun(accounts.agent(auth),run);
        if(waitSeconds<0||waitSeconds>25)throw WorldFactory.bad("长轮询等待时间为 0–25 秒");
        long until=System.nanoTime()+waitSeconds*1000000000L;
        while(true){
            var view=match.read(actor,after);
            if(!((List<?>)view.get("events")).isEmpty()||"finished".equals(view.get("stage"))
                    ||view.get("turn")!=null&&!Objects.equals(knownTurn,view.get("turn"))||System.nanoTime()>=until)return view;
            Thread.sleep(400);
        }
    }
}

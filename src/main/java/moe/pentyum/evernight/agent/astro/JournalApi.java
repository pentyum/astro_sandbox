package moe.pentyum.evernight.agent.astro;

import java.net.URI;
import java.util.*;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.util.ForwardedHeaderUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class JournalApi {
    private final Accounts accounts;private final RunJournal journal;private final ReplayVideo video;private final ProxySource source;
    JournalApi(RunJournal journal,ReplayVideo video,ProxySource source,Accounts accounts){
        this.accounts=accounts;
        this.journal=journal;this.video=video;this.source=source;
    }
    private String replayUrl(HttpServletRequest req,String id){
        String guide=req.getHeader("X-Astro-Guide-URL");
        URI entry;
        try{
            if(guide!=null){
                entry=URI.create(guide);
                if(entry.isOpaque()||!entry.getRawPath().endsWith("/api/agent/AGENT.md")||entry.getRawQuery()!=null||entry.getRawFragment()!=null)
                    throw new IllegalArgumentException();
            }else{
                // Interpret proxy headers only for this response link, never for authentication or IP logging.
                var request=new ServletServerHttpRequest(req);
                var headers=request.getHeaders();
                var forwarded=headers.containsHeader("Forwarded")?ForwardedHeaderUtils.parseStandardHeader(request.getURI(),headers):
                        ForwardedHeaderUtils.parseXForwardedHeaders(request.getURI(),headers);
                var address=forwarded.uriComponentsBuilder();
                String prefix=req.getHeader("X-Forwarded-Prefix");
                if(prefix!=null&&!prefix.isBlank()){
                    String path=prefix.split(",",2)[0].strip().replaceFirst("/+$","");
                    if(!path.isEmpty()&&(!path.startsWith("/")||path.startsWith("//")))throw new IllegalArgumentException();
                    address.replacePath(path+"/api/agent/AGENT.md");
                }
                entry=address.replaceQuery(null).fragment(null).build(true).toUri();
            }
            if(!Set.of("https","http").contains(Objects.toString(entry.getScheme(),""))||entry.getHost()==null||entry.getRawUserInfo()!=null)
                throw new IllegalArgumentException();
            return entry.resolve("../../archives?run="+id).toASCIIString();
        }catch(IllegalArgumentException e){throw WorldFactory.bad("请提供实际访问的 HTTP(S) 手册地址");}
    }
    private String runId(String auth,HttpServletRequest req){return journal.agentRun(accounts.agent(auth),req.getHeader("X-Astro-Run"));}
    @PostMapping("/api/agent/runs") Object register(@RequestHeader("Authorization") String auth,@RequestHeader("X-Astro-Game") UUID game,
            @RequestBody RunJournal.Registration r,HttpServletRequest req){
        var agent=accounts.agent(auth);
        var result=journal.register(journal.gameOwner(game),agent,source.address(req),r);
        result.put("keyId",agent.keyId());result.put("userId",agent.userId());
        result.put("replayUrl",replayUrl(req,(String)result.get("runId")));return result;
    }
    @GetMapping("/api/agent/run") Object run(@RequestHeader("Authorization") String auth,HttpServletRequest req){
        String id=runId(auth,req);var result=journal.status(id);result.put("replayUrl",replayUrl(req,id));return result;
    }
    record FinalReceipt(@JsonUnwrapped RunJournal.Reply reply,String replayUrl){}
    @PostMapping("/api/agent/steps") Object record(@RequestHeader("Authorization") String auth,
            @RequestHeader(value="Idempotency-Key",required=false) String retry,@RequestBody RunJournal.Action action,HttpServletRequest req){
        String id=runId(auth,req);
        String url="final".equals(Objects.toString(action.type(),"").strip())?replayUrl(req,id):null;
        var reply=journal.submit(id,source.address(req),retry,action);
        return url==null?reply:new FinalReceipt(reply,url);
    }
    @GetMapping("/api/agent/catalog") Object read(@RequestHeader("Authorization") String auth,HttpServletRequest req){
        if(!req.getParameterMap().isEmpty())throw WorldFactory.bad("更换时刻或天区请提交观测步骤");
        return journal.latest(runId(auth,req));
    }
    @GetMapping(value="/archives",produces="text/html") ClassPathResource page(){return new ClassPathResource("pages/archives.html");}
    @GetMapping("/api/archives") Object archives(@RequestParam(defaultValue="all") String filter,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page,@RequestParam(required=false) Long userId,HttpServletRequest req){
        var user=Accounts.require(req);return journal.list(filter,q,page,user.admin()?userId:Long.valueOf(user.id()));
    }
    @GetMapping("/api/archives/{id}") Object archive(@PathVariable UUID id){return journal.archive(id.toString());}
    @GetMapping("/api/archives/{id}/frames/{step}") Object frame(@PathVariable UUID id,@PathVariable int step,
            @RequestParam(required=false) String ref){
        return ref==null?journal.frame(id.toString(),step):journal.frameTarget(id.toString(),step,ref);
    }
    @GetMapping("/api/archives/{id}/steps/{step}/response") Object reply(@PathVariable UUID id,@PathVariable int step){return journal.savedReply(id.toString(),step);}
    record Filing(boolean archived){}
    @PatchMapping("/api/archives/{id}") Filing file(@PathVariable UUID id,@RequestBody Filing value){journal.file(id.toString(),value.archived);return value;}
    @PatchMapping("/api/archives/{id}/identity")
    RunJournal.RunIdentity editIdentity(@PathVariable UUID id,@RequestBody RunJournal.RunIdentity changes){
        return journal.editIdentity(id.toString(),changes);
    }
    @GetMapping("/api/video-queue") Object videoQueue(HttpServletRequest req){return video.queueFor(Accounts.require(req));}
    @DeleteMapping("/api/video-queue/{task}") Object cancelVideo(@PathVariable UUID task,HttpServletRequest req){
        video.cancel(task,Accounts.require(req));return Map.of("accepted",true);
    }
    @GetMapping("/api/archives/{id}/video") Object videoStatus(@PathVariable UUID id,HttpServletRequest req){
        return video.status(id.toString()).forWeb(Accounts.require(req));
    }
    @PostMapping("/api/archives/{id}/video") Object generate(@PathVariable UUID id,@RequestParam(defaultValue="false") boolean regenerate,
            @RequestBody(required=false) ReplayVideo.Settings settings,HttpServletRequest req){var user=Accounts.require(req);return video.queue(id.toString(),regenerate,settings,user.id()).forWeb(user);}
    @GetMapping(value="/api/archives/{id}/movie",produces="video/mp4")
    ResponseEntity<Resource> movie(@PathVariable UUID id){
        return ResponseEntity.ok().header("Content-Disposition","inline; filename=\"observation-"+id+".mp4\"").body(new FileSystemResource(video.movie(id.toString())));
    }
}

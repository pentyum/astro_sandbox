package moe.pentyum.evernight.agent.astro;

import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class JournalApi {
    private final RunJournal journal;private final ReplayVideo video;private final String publicBase;private final int webPort;
    JournalApi(RunJournal journal,ReplayVideo video,org.springframework.core.env.Environment env){
        this.journal=journal;this.video=video;
        publicBase=env.getProperty("ASTRO_WEB_PUBLIC_URL","").replaceFirst("/+$","");
        int port=env.getProperty("ASTRO_WEB_PORT",Integer.class,8766);
        webPort=port>0?port:env.getProperty("server.port",Integer.class,8765);
    }
    private Object handoff(Map<String,Object> run,HttpServletRequest req){
        String host=req.getLocalAddr();if(host.contains(":")&&!host.startsWith("["))host="["+host+"]";
        String replayUrl=(publicBase.isEmpty()?req.getScheme()+"://"+host+":"+webPort:publicBase)+"/replay";
        var result=new LinkedHashMap<>(run);
        result.put("replayUrl",replayUrl);result.put("userMessage","请立即转交给用户：输入 runKey 即可查看 Agent 视角的运行进度和复盘。登录观众后可查看真值。复盘地址是 "+replayUrl+" ，runKey 是 "+run.get("runKey")+" 。");
        return result;
    }
    @PostMapping("/api/agent/runs") Object register(@RequestHeader(value="Authorization",required=false) String auth,@RequestBody RunJournal.Registration r,HttpServletRequest req){return handoff(journal.register(auth,req.getRemoteAddr(),r),req);}
    @GetMapping("/api/agent/run") Object run(@RequestHeader(value="Authorization",required=false) String auth,HttpServletRequest req){return handoff(journal.status(auth),req);}
    @PostMapping("/api/agent/steps") Object record(@RequestHeader(value="Authorization",required=false) String auth,
            @RequestHeader(value="Idempotency-Key",required=false) String retry,@RequestBody RunJournal.Action action,HttpServletRequest req){return journal.submit(auth,req.getRemoteAddr(),retry,action);}
    @GetMapping("/api/agent/catalog") Object read(@RequestHeader(value="Authorization",required=false) String auth,HttpServletRequest req){
        if(!req.getParameterMap().isEmpty())throw WorldFactory.bad("更换时刻或天区请 POST /api/agent/steps，同时提交 thought 和 reason");
        return journal.latest(auth);
    }
    @GetMapping(value="/archives",produces="text/html") ClassPathResource page(){return new ClassPathResource("pages/archives.html");}
    @GetMapping("/api/archives") Object archives(@RequestParam(defaultValue="all") String filter,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page){return journal.list(filter,q,page);}
    @GetMapping("/api/archives/{id}") Object archive(@PathVariable UUID id){return journal.archive(id.toString());}
    @GetMapping("/api/archives/{id}/frames/{step}") Object frame(@PathVariable UUID id,@PathVariable int step,
            @RequestParam(required=false) String ref){
        return ref==null?journal.frame(id.toString(),step):journal.frameTarget(id.toString(),step,ref);
    }
    @GetMapping("/api/archives/{id}/steps/{step}/response") Object reply(@PathVariable UUID id,@PathVariable int step){return journal.savedReply(id.toString(),step);}
    record Filing(boolean archived){}
    @PatchMapping("/api/archives/{id}") Filing file(@PathVariable UUID id,@RequestBody Filing value){journal.file(id.toString(),value.archived);return value;}
    @GetMapping("/api/archives/{id}/video") Object videoStatus(@PathVariable UUID id){return video.status(id.toString());}
    @PostMapping("/api/archives/{id}/video") Object generate(@PathVariable UUID id,@RequestParam(defaultValue="false") boolean regenerate){return video.queue(id.toString(),regenerate);}
    @GetMapping(value="/api/archives/{id}/movie",produces="video/mp4")
    ResponseEntity<Resource> movie(@PathVariable UUID id){
        return ResponseEntity.ok().header("Content-Disposition","inline; filename=\"observation-"+id+".mp4\"").body(new FileSystemResource(video.movie(id.toString())));
    }
}

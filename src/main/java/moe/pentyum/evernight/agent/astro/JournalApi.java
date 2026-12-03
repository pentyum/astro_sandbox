package moe.pentyum.evernight.agent.astro;

import java.net.URI;
import java.util.*;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.util.ForwardedHeaderUtils;
import org.springframework.web.util.UriComponentsBuilder;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class JournalApi {
    private final RunJournal journal;private final ReplayVideo video;private final int agentPort,webPort;
    JournalApi(RunJournal journal,ReplayVideo video,org.springframework.core.env.Environment env){
        this.journal=journal;this.video=video;
        agentPort=env.getProperty("ASTRO_AGENT_PORT",Integer.class,8768);
        int port=env.getProperty("ASTRO_WEB_PORT",Integer.class,8766);
        webPort=port>0?port:env.getProperty("server.port",Integer.class,8765);
    }
    private String replayUrl(HttpServletRequest req){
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
            URI replay=entry.resolve("../../replay");
            if(req.getLocalPort()==agentPort && entry.getPort()==agentPort)
                replay=UriComponentsBuilder.fromUri(replay).port(webPort).build(true).toUri();
            return replay.toASCIIString();
        }catch(IllegalArgumentException e){throw WorldFactory.bad("请提供实际访问的 HTTP(S) 手册地址");}
    }
    private Object handoff(Map<String,Object> run,String replayUrl){
        var result=new LinkedHashMap<>(run);
        result.put("replayUrl",replayUrl);result.put("userMessage","请立即转交给用户：输入 runKey 即可查看 Agent 视角的运行进度和复盘。登录观众后可查看真值。复盘地址是 "+replayUrl+" ，runKey 是 "+run.get("runKey")+" 。");
        return result;
    }
    @PostMapping("/api/agent/runs") Object register(@RequestHeader(value="Authorization",required=false) String auth,@RequestBody RunJournal.Registration r,HttpServletRequest req){String url=replayUrl(req);return handoff(journal.register(auth,req.getRemoteAddr(),r),url);}
    @GetMapping("/api/agent/run") Object run(@RequestHeader(value="Authorization",required=false) String auth,HttpServletRequest req){return handoff(journal.status(auth),replayUrl(req));}
    record FinalReceipt(@JsonUnwrapped RunJournal.Reply reply,String replayUrl){}
    @PostMapping("/api/agent/steps") Object record(@RequestHeader(value="Authorization",required=false) String auth,
            @RequestHeader(value="Idempotency-Key",required=false) String retry,@RequestBody RunJournal.Action action,HttpServletRequest req){
        String url="final".equals(Objects.toString(action.type(),"").strip())?replayUrl(req):null;
        var reply=journal.submit(auth,req.getRemoteAddr(),retry,action);
        return url==null?reply:new FinalReceipt(reply,url);
    }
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

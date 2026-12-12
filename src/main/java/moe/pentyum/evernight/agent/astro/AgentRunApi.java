package moe.pentyum.evernight.agent.astro;

import java.net.URI;
import java.io.IOException;
import java.util.*;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.ForwardedHeaderUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@RestController
final class AgentRunApi {
    // Includes three 5,000-unit texts even if each UTF-16 unit is JSON-escaped.
    static final int MAX_JSON_BYTES=128*1024;
    private final Accounts accounts;
    private final RunJournal journal;
    private final ProxySource source;
    private final JsonMapper json;
    AgentRunApi(RunJournal journal,ProxySource source,Accounts accounts,JsonMapper json){
        this.accounts=accounts;this.journal=journal;this.source=source;this.json=json;
    }

    static <T> T read(JsonMapper json,HttpServletRequest request,Class<T> type)throws IOException{
        if(request.getContentLengthLong()>MAX_JSON_BYTES)throw tooLarge();
        byte[] bytes=request.getInputStream().readNBytes(MAX_JSON_BYTES+1);
        if(bytes.length>MAX_JSON_BYTES)throw tooLarge();
        try{
            T value=json.readerFor(type).with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(bytes);
            if(value!=null)return value;
        }catch(tools.jackson.core.JacksonException invalid){
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请求体必须是有效的 JSON 对象",invalid);
        }
        throw Validation.bad("缺少 JSON 请求体");
    }
    private static ResponseStatusException tooLarge(){
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Agent JSON 请求体上限为 128 KiB");
    }
    private String replayBase(HttpServletRequest req){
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
            return entry.resolve("../../archives?run=").toASCIIString();
        }catch(IllegalArgumentException e){throw Validation.bad("请提供实际访问的 HTTP(S) 手册地址");}
    }
    private String runId(String auth,HttpServletRequest req){return journal.agentRun(accounts.agent(auth),req.getHeader("X-Astro-Run"));}
    @PostMapping(value="/api/agent/runs",consumes={MediaType.APPLICATION_JSON_VALUE,"application/*+json"}) Object register(@RequestHeader("Authorization") String auth,@RequestHeader("X-Astro-Game") UUID game,
            HttpServletRequest req)throws IOException{
        var agent=accounts.agent(auth);
        String base=replayBase(req);
        var body=read(json,req,RunJournal.Registration.class);
        var result=journal.register(journal.gameOwner(game),agent,source.address(req),body,req.getHeader("Idempotency-Key"));
        result.put("keyId",agent.keyId());result.put("userId",agent.userId());
        result.put("replayUrl",base+result.getOrDefault("archiveId",result.get("runId")));return result;
    }
    @GetMapping("/api/agent/run") Object run(@RequestHeader("Authorization") String auth,HttpServletRequest req){
        String id=runId(auth,req);var result=journal.status(id);result.put("replayUrl",replayBase(req)+result.getOrDefault("archiveId",id));return result;
    }
    record FinalReceipt(@JsonUnwrapped RunProtocol.Reply reply,String replayUrl,Map<String,Object> codeAudit){}
    @GetMapping("/api/agent/rules") AgentRulebook.Page rules(@RequestHeader("Authorization") String auth,
            @RequestParam(defaultValue="overview") String topic,HttpServletRequest req){
        var game=journal.gameForRun(runId(auth,req));
        return AgentRulebook.read(game.rule().forAgent(),topic);
    }
    @PostMapping(value="/api/agent/steps",consumes={MediaType.APPLICATION_JSON_VALUE,"application/*+json"}) Object record(@RequestHeader("Authorization") String auth,
            @RequestHeader(value="Idempotency-Key",required=false) String retry,HttpServletRequest req)throws IOException{
        String id=runId(auth,req);
        var action=read(json,req,RunProtocol.Action.class);
        String url="final".equals(Objects.toString(action.type(),"").strip())?replayBase(req)+id:null;
        var reply=journal.submit(id,source.address(req),retry,action);
        return url==null?reply:new FinalReceipt(reply,url,Map.of("method","PUT","path","code-audit","maxBytes",CodeAuditFiles.MAX_BYTES,"required",true));
    }
    @GetMapping("/api/agent/catalog") Object read(@RequestHeader("Authorization") String auth,HttpServletRequest req){
        var capture=observation(auth,req);
        if(capture.image()!=null)throw Validation.bad("图像局不提供星表，请用 image 下载 FITS");
        return capture;
    }
    @GetMapping("/api/agent/observation")
    Measurement.Capture observation(@RequestHeader("Authorization") String auth,HttpServletRequest req){
        String run=runId(auth,req);
        if(req.getParameterMap().isEmpty())return journal.latest(run);
        if(req.getParameterMap().size()==1 && req.getParameter("step")!=null){
            try{
                var capture=journal.savedReply(run,Integer.parseInt(req.getParameter("step"))).observation();
                if(capture!=null)return capture;
            }catch(NumberFormatException ignored){}
            throw Validation.bad("请选择已完成曝光的操作步号");
        }
        throw Validation.bad("更换时刻或天区请提交观测步骤");
    }
}

package moe.pentyum.evernight.agent.astro;

import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class JournalApi {
    private final RunJournal journal;private final ReplayVideo video;
    JournalApi(RunJournal journal,ReplayVideo video){this.journal=journal;this.video=video;}
    @PostMapping("/api/agent/runs") Object register(@RequestHeader(value="Authorization",required=false) String auth,@RequestBody RunJournal.Registration r,HttpServletRequest req){return journal.register(auth,req.getRemoteAddr(),r);}
    @GetMapping("/api/agent/run") Object run(@RequestHeader(value="Authorization",required=false) String auth){return journal.status(auth);}
    @PostMapping("/api/agent/steps") Object record(@RequestHeader(value="Authorization",required=false) String auth,
            @RequestHeader(value="Idempotency-Key",required=false) String retry,@RequestBody RunJournal.Action action,HttpServletRequest req){return journal.submit(auth,req.getRemoteAddr(),retry,action);}
    @GetMapping("/api/agent/catalog") Object read(@RequestHeader(value="Authorization",required=false) String auth,HttpServletRequest req){
        if(!req.getParameterMap().isEmpty())throw WorldFactory.bad("更换时刻或天区请 POST /api/agent/steps，同时提交 thought 和 reason");
        return journal.latest(auth);
    }
    @GetMapping(value="/archives",produces="text/html") ClassPathResource page(){return new ClassPathResource("pages/archives.html");}
    @GetMapping("/api/archives") Object archives(@RequestParam(defaultValue="all") String filter,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page){return journal.list(filter,q,page);}
    @GetMapping("/api/archives/{id}") Object archive(@PathVariable UUID id){return journal.archive(id.toString());}
    @GetMapping("/api/archives/{id}/frames/{step}") Object frame(@PathVariable UUID id,@PathVariable int step){return journal.frame(id.toString(),step);}
    @GetMapping("/api/archives/{id}/steps/{step}/response") Object reply(@PathVariable UUID id,@PathVariable int step){return journal.savedReply(id.toString(),step);}
    record Filing(boolean archived){}
    @PatchMapping("/api/archives/{id}") Filing file(@PathVariable UUID id,@RequestBody Filing value){journal.file(id.toString(),value.archived);return value;}
    @GetMapping("/api/archives/{id}/video") Object videoStatus(@PathVariable UUID id){return video.status(id.toString());}
    @PostMapping("/api/archives/{id}/video") Object generate(@PathVariable UUID id){return video.queue(id.toString());}
    @GetMapping(value="/api/archives/{id}/movie",produces="video/mp4")
    ResponseEntity<Resource> movie(@PathVariable UUID id){
        return ResponseEntity.ok().header("Content-Disposition","inline; filename=\"observation-"+id+".mp4\"").body(new FileSystemResource(video.movie(id.toString())));
    }
}

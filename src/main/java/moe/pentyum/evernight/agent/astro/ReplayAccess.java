package moe.pentyum.evernight.agent.astro;

import java.util.Map;
import java.util.UUID;
import jakarta.servlet.http.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class ReplayAccess {
    static final String TRUTH_VIEW="observatory.truthView";
    private static final String RUN="observatory.runKeyGrant";
    private final RunJournal journal;
    ReplayAccess(RunJournal journal){this.journal=journal;}

    static String run(HttpServletRequest request){
        var session=request.getSession(false);
        return session==null?null:(String)session.getAttribute(RUN);
    }
    static void clear(HttpSession session){session.removeAttribute(RUN);}
    @GetMapping(value="/replay",produces="text/html")
    ClassPathResource page(HttpServletRequest request){
        return new ClassPathResource(run(request)==null?"pages/replay-key.html":"pages/archives.html");
    }
    @GetMapping(value="/replay-key",produces="text/html")
    ClassPathResource form(){return new ClassPathResource("pages/replay-key.html");}

    record Key(String runKey){}
    @PostMapping("/api/replay/session")
    Object enter(@RequestBody Key body,HttpServletRequest request){
        String id=journal.redeem(body.runKey());
        var session=request.getSession(true);request.changeSessionId();session.setAttribute(RUN,id);
        return Map.of("runId",id);
    }
    @GetMapping("/api/replay/self") Object self(HttpServletRequest request){
        String id=run(request);return Map.of("runId",id==null?"":id,"view",Boolean.TRUE.equals(request.getAttribute(TRUTH_VIEW))?"spectator":"agent",
            "admin",PlayerAccess.loggedIn(request));
    }
    @GetMapping("/api/replay/runs/{id}")
    Object progress(@PathVariable UUID id,@RequestParam(defaultValue="0") int after){
        return journal.agentTimeline(id.toString(),after);
    }
    @GetMapping("/api/replay/runs/{id}/steps/{step}/response")
    Object response(@PathVariable UUID id,@PathVariable int step){return journal.savedReply(id.toString(),step);}
    @PostMapping("/replay/leave")
    ResponseEntity<Void> leave(HttpServletRequest request){
        var session=request.getSession(false);
        if(session!=null)clear(session);
        return ResponseEntity.status(303).header("Location","/watch").build();
    }
}

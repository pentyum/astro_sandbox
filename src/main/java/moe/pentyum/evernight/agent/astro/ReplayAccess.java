package moe.pentyum.evernight.agent.astro;

import java.util.Map;
import jakarta.servlet.http.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class ReplayAccess {
    private static final String RUN="observatory.replayRun";
    private final RunJournal journal;
    ReplayAccess(RunJournal journal){this.journal=journal;}

    static String run(HttpServletRequest request){
        var session=request.getSession(false);
        return session==null?null:(String)session.getAttribute(RUN);
    }
    @GetMapping(value="/replay",produces="text/html")
    ClassPathResource page(HttpServletRequest request){
        return new ClassPathResource(run(request)==null?"pages/replay-key.html":"pages/archives.html");
    }
    @GetMapping(value="/replay-key",produces="text/html")
    ClassPathResource form(){return new ClassPathResource("pages/replay-key.html");}

    record Key(String sessionKey){}
    @PostMapping("/api/replay/session")
    Object enter(@RequestBody Key body,HttpServletRequest request){
        String id=journal.redeem(body.sessionKey());
        var session=request.getSession(true);request.changeSessionId();session.setAttribute(RUN,id);
        return Map.of("runId",id);
    }
    @GetMapping("/api/replay/self") Object self(HttpServletRequest request){
        String id=run(request);return Map.of("runId",id==null?"":id);
    }
    @PostMapping("/replay/leave")
    ResponseEntity<Void> leave(HttpServletRequest request){
        var session=request.getSession(false);
        if(session!=null)session.removeAttribute(RUN);
        return ResponseEntity.status(303).header("Location","/watch").build();
    }
}

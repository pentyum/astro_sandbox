package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
final class ImageApi {
    private final JdbcTemplate db;
    private final RunJournal journal;
    private final RunArchives archives;
    private final Accounts accounts;

    ImageApi(JdbcTemplate db,RunJournal journal,RunArchives archives,Accounts accounts){
        this.db=db;this.journal=journal;this.archives=archives;this.accounts=accounts;
    }
    @GetMapping("/api/agent/image")
    void agent(@RequestHeader("Authorization") String auth,@RequestHeader("X-Astro-Run") String id,
               @RequestParam(required=false) Integer step,HttpServletResponse response)throws IOException{
        send(journal.agentRun(accounts.agent(auth),id),step,response);
    }
    @GetMapping("/api/archives/{id}/steps/{step}/image")
    void archive(@PathVariable UUID id,@PathVariable int step,@RequestParam(required=false) String participant,
                 HttpServletRequest request,HttpServletResponse response)throws IOException{
        send(archives.frameRun(id.toString(),participant,Accounts.require(request)),step,response);
    }
    @GetMapping("/api/watch/runs/{id}/images/{step}")
    void live(@PathVariable UUID id,@PathVariable int step,HttpServletRequest request,HttpServletResponse response)throws IOException{
        if(!RunAccess.canReadLive(journal,Accounts.require(request),id.toString()))throw Accounts.forbidden();
        send(id.toString(),step,response);
    }
    private void send(String run,Integer step,HttpServletResponse response)throws IOException{
        var capture=step==null?journal.latest(run):journal.savedReply(run,step).observation();
        if(capture==null||capture.image()==null)throw Validation.bad("所选步骤没有 FITS 图像");
        var info=capture.image();
        response.setContentType("application/fits");
        response.setContentLength(info.bytes());
        response.setHeader("X-Image-SHA256",info.sha256());
        response.setHeader("X-Observation-Step",Integer.toString(capture.step()));
        response.setHeader("Content-Disposition","attachment; filename=\"observation-"+capture.step()+".fits\"");
        ImageStore.write(db,run,capture.step(),info.bytes(),response.getOutputStream());
    }
}

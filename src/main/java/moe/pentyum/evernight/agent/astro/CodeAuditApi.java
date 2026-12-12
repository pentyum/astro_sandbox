package moe.pentyum.evernight.agent.astro;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/agent/code-audit")
final class CodeAuditApi {
    private final Accounts accounts;
    private final RunJournal journal;
    private final CodeAuditFiles files;

    CodeAuditApi(Accounts accounts, RunJournal journal, CodeAuditFiles files) {
        this.accounts = accounts;
        this.journal = journal;
        this.files = files;
    }

    @GetMapping
    Map<String, Object> status(@RequestHeader("Authorization") String auth, @RequestHeader("X-Astro-Run") String id)
            throws IOException, NoSuchAlgorithmException {
        String run = journal.agentRun(accounts.agent(auth), id);
        return files.status(run);
    }

    @PutMapping(consumes = "application/zip")
    Map<String, Object> upload(@RequestHeader("Authorization") String auth, @RequestHeader("X-Astro-Run") String id,
                               HttpServletRequest request) throws IOException, NoSuchAlgorithmException {
        var agent=accounts.agent(auth);
        String run = journal.agentRun(agent, id);
        journal.requireFinalReport(run);
        return files.save(run, agent.userId(),request);
    }
}

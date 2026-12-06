package moe.pentyum.evernight.agent.astro;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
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
            throws IOException {
        String run = journal.agentRun(accounts.agent(auth), id);
        boolean present = files.available(run);
        return Map.of("runId", run, "uploaded", present, "bytes", present ? Files.size(files.path(run)) : 0);
    }

    @PutMapping(consumes = "application/zip")
    Map<String, Object> upload(@RequestHeader("Authorization") String auth, @RequestHeader("X-Astro-Run") String id,
                               HttpServletRequest request) throws IOException, NoSuchAlgorithmException {
        String run = journal.agentRun(accounts.agent(auth), id);
        journal.requireFinalReport(run);
        return files.save(run, request);
    }
}

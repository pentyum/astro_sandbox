package moe.pentyum.evernight.agent.astro;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentGuideTest {
    @Test void invitationCanFetchThePackagedGuideAndManifestOnTheSharedPort() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new AgentGuideApi())
                .addFilters(new AgentListener().isolateAgent(new MockEnvironment(),org.mockito.Mockito.mock(RunJournal.class)))
                .defaultRequest(get("/").with(req->{req.setLocalPort(8766);return req;})).build();
        var bytes=Files.readAllBytes(Path.of("AGENT.md"));
        mvc.perform(get("/api/agent/AGENT.md").header("Authorization","Bearer example-invite"))
                .andExpect(status().isOk()).andExpect(content().contentType("text/markdown;charset=UTF-8"))
                .andExpect(content().bytes(bytes));
        var client=Files.readAllBytes(Path.of("client","astro.py"));
        mvc.perform(get("/api/agent/astro.py").header("Authorization","Bearer example-invite"))
                .andExpect(status().isOk()).andExpect(content().contentType("text/x-python;charset=UTF-8"))
                .andExpect(content().bytes(client));
        mvc.perform(get("/api/agent/manifest")).andExpect(status().isOk())
                .andExpect(jsonPath("$.files[0].name").value("AGENT.md"))
                .andExpect(jsonPath("$.files[0].size").value(bytes.length))
                .andExpect(jsonPath("$.files[0].sha256").value(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))))
                .andExpect(jsonPath("$.files[1].name").value("astro.py"))
                .andExpect(jsonPath("$.files[1].size").value(client.length))
                .andExpect(jsonPath("$.files[1].sha256").value(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(client))));
        mvc.perform(post("/api/agent/AGENT.md")).andExpect(status().isNotFound());
        mvc.perform(post("/api/agent/astro.py")).andExpect(status().isNotFound());
        mvc.perform(get("/api/agent/README.md")).andExpect(status().isNotFound());
    }
}

package moe.pentyum.evernight.agent.astro;

import java.util.List;
import moe.pentyum.evernight.agent.interaction.ClientDistribution;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
final class AgentGuideApi {
    private final ClientDistribution.Asset handbook = new ClientDistribution.Asset("AGENT.md", ClientDistribution.MARKDOWN,
            () -> ClientDistribution.readTemplate(null, AgentGuideApi.class, "/agent/AGENT.md"));
    private final ClientDistribution.Asset client = new ClientDistribution.Asset("astro.py", ClientDistribution.PYTHON,
            () -> ClientDistribution.readTemplate(null, AgentGuideApi.class, "/agent/astro.py"));
    private final ClientDistribution files = new ClientDistribution(handbook, client);

    @GetMapping(value="/AGENT.md", produces=ClientDistribution.MARKDOWN)
    byte[] guide() { return handbook.read(); }

    @GetMapping(value="/astro.py", produces=ClientDistribution.PYTHON)
    ResponseEntity<byte[]> clientScript() {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"astro.py\"").body(client.read());
    }

    record Manifest(List<ClientDistribution.Descriptor> files) {}
    @GetMapping("/manifest")
    Manifest manifest() { return new Manifest(files.manifest()); }
}

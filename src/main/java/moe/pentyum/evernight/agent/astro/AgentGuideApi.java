package moe.pentyum.evernight.agent.astro;

import java.util.List;
import moe.pentyum.evernight.agent.interaction.ClientDistribution;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
final class AgentGuideApi {
    private final ClientDistribution.Asset handbook = new ClientDistribution.Asset("AGENT.md", ClientDistribution.MARKDOWN,
            () -> ClientDistribution.readTemplate(null, AgentGuideApi.class, "/agent/AGENT.md"));
    private final ClientDistribution files = new ClientDistribution(handbook);

    @GetMapping(value="/AGENT.md", produces=ClientDistribution.MARKDOWN)
    byte[] guide() { return handbook.read(); }

    record Manifest(List<ClientDistribution.Descriptor> files) {}
    @GetMapping("/manifest")
    Manifest manifest() { return new Manifest(files.manifest()); }
}

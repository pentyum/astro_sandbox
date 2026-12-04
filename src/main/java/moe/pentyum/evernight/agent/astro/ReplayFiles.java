package moe.pentyum.evernight.agent.astro;

import java.nio.file.Path;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class ReplayFiles {
    final Path root;

    ReplayFiles(Environment env) {
        root = Path.of(env.getProperty("ASTRO_REPLAY_ROOT", "/mnt/data/yaoyao/astro-observatory-replays")).toAbsolutePath();
    }

    Path movie(String run) {
        return root.resolve(UUID.fromString(run) + ".mp4");
    }

    long publishedBytes(String run, long recordedBytes) {
        if (recordedBytes <= 0) return 0;
        var file = movie(run).toFile();
        return file.isFile() ? file.length() : 0;
    }
}

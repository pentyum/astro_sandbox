package moe.pentyum.evernight.agent.astro;

import java.nio.file.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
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

    Path movie(String run,String version){
        return version==null?movie(run):root.resolve("published").resolve(UUID.fromString(version)+".mp4");
    }

    // Called under worker.lock. Keep old versions for readers which started before the switch.
    void cleanVersions(List<String> versions)throws IOException{
        var dir=root.resolve("published");
        if(!Files.isDirectory(dir))return;
        var active=new HashSet<>(versions);
        var cutoff=Instant.now().minus(1,ChronoUnit.DAYS);
        try(var files=Files.newDirectoryStream(dir,"*.mp4")){
            for(Path file:files){
                String name=file.getFileName().toString();
                if(name.matches("[a-f0-9-]{36}[.]mp4") && !active.contains(name.substring(0,36))
                        && Files.getLastModifiedTime(file,LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff))
                    Files.deleteIfExists(file);
            }
        }
    }
    long publishedBytes(String run, String version,long recordedBytes) {
        if (recordedBytes <= 0) return 0;
        var file = movie(run,version).toFile();
        return file.isFile() ? file.length() : 0;
    }
}

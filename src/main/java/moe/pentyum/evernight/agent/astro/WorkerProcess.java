package moe.pentyum.evernight.agent.astro;

import java.util.List;
import java.util.Set;

/** Only pass settings consumed by our local media and validation tools. */
final class WorkerProcess {
    private static final Set<String> ENV=Set.of("PATH","HOME","LANG","LC_ALL","LC_CTYPE","TZ","TMPDIR",
            "XDG_RUNTIME_DIR","XDG_CACHE_HOME","XDG_CONFIG_HOME","FONTCONFIG_FILE","FONTCONFIG_PATH",
            "SSL_CERT_FILE","SSL_CERT_DIR","CUDA_VISIBLE_DEVICES","NVIDIA_VISIBLE_DEVICES","LIBVA_DRIVER_NAME",
            "ASTRO_VIDEO_BROWSER","ASTRO_VIDEO_ENCODER","ASTRO_TTS_HOME");
    private WorkerProcess(){}
    static ProcessBuilder create(List<String> command){
        var builder=new ProcessBuilder(command);
        builder.environment().keySet().retainAll(ENV);
        return builder;
    }
    static ProcessBuilder create(String... command){return create(List.of(command));}
}

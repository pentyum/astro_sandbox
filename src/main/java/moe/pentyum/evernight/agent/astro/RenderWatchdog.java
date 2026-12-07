package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.Objects;

/** Elapsed time is monotonic. Rewriting an identical progress report does not extend the deadline. */
final class RenderWatchdog {
    private final long timeout;
    private long lastChange;
    private ReplayVideo.Progress last;

    RenderWatchdog(long timeout,long now){this.timeout=timeout;this.lastChange=now;}

    void check(ReplayVideo.Progress progress,long now)throws IOException{
        if(progress!=null && !Objects.equals(progress,last)){
            last=progress;
            lastChange=now;
        }
        if(now-lastChange>=timeout)throw new IOException("视频生成进度长时间停滞，已终止任务");
    }
}

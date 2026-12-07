package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RenderWatchdogTest {
    @Test void aChangedPageOrStageExtendsTheDeadline()throws Exception{
        var watch=new RenderWatchdog(10,0);
        var first=new ReplayVideo.Progress("audio",0,3);
        watch.check(first,8);
        watch.check(new ReplayVideo.Progress("audio",1,3),15);
        var video=new ReplayVideo.Progress("video",0,3);
        watch.check(video,24);
        assertThrows(IOException.class,()->watch.check(video,34));
    }
    @Test void missingInitialProgressAlsoExpires(){
        assertThrows(IOException.class,()->new RenderWatchdog(10,0).check(null,10));
    }
}

package moe.pentyum.evernight.agent.astro;

import java.nio.file.Path;
import java.util.Map;
import moe.pentyum.evernight.agent.interaction.AgentModels;
import moe.pentyum.evernight.agent.media.VisualIdentityLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ObserverPortraitTest {
    @Test void familyAndEditionResolveToPackagedAstrologers(@TempDir Path directory) throws Exception {
        var library=new VisualIdentityLibrary(directory,java.util.List.of("gemma","meta"));
        library.create("custom","custom");
        var png=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(4,8,java.awt.image.BufferedImage.TYPE_INT_ARGB),"png",png);
        library.upload("custom","gemma",png.toByteArray());
        library.upload("custom","meta",png.toByteArray());
        for(var entry:Map.of("google/gemma-3","gemma","gemini-3","gemini","meta/llama-4","meta",
                "muse-spark","muse","deepseek-r1","deepseek-pro","deepseek-v4-pro","deepseek-pro",
                "deepseek-v4-flash","deepseek-flash").entrySet()) {
            String reported=entry.getKey();
            String family=AgentModels.identify(reported).key();
            String portrait=ReplayVideo.observerPortraitModel("custom",family,reported);
            assertEquals(entry.getValue(),portrait,reported);
            assertTrue(library.image(library.resolve("custom",portrait)).exists(),reported);
        }
        assertFalse(library.image("default:gemma").exists());
        assertFalse(library.image("default:meta").exists());
        assertNull(ReplayVideo.observerPortraitModel("default","deepseek","DeepSeek-R1"));
        assertNull(ReplayVideo.observerPortraitModel("custom",null,"unidentified model"));
    }
}

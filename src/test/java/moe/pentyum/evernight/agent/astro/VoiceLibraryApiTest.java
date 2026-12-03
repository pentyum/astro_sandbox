package moe.pentyum.evernight.agent.astro;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class VoiceLibraryApiTest {
    private static final String ROOT = "/api/admin/tts/voices";

    @Test void importedFilesKeepTheirKindAndCanBeManagedAcrossRestarts(@TempDir Path dir) throws Exception {
        var env = new MockEnvironment().withProperty("ASTRO_TTS_LIBRARY", dir.toString());
        var json = JsonMapper.builder().build();
        var speech = new ReplaySpeech(env, json);
        var api = MockMvcBuilders.standaloneSetup(new VoiceLibraryApi(speech)).setControllerAdvice(new ApiErrors()).build();
        byte[] wav = {'R','I','F','F',0,0,0,0,'W','A','V','E'};
        byte[] pt = {'P','K',3,4};
        api.perform(multipart(ROOT).file(new MockMultipartFile("file","test.wav","audio/wav",wav))
                        .param("name","录音").param("referenceText","你好"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("audio"));
        api.perform(multipart(ROOT).file(new MockMultipartFile("file","test.PT","application/octet-stream",pt))
                        .param("name","音色"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("pt"));
        api = MockMvcBuilders.standaloneSetup(new VoiceLibraryApi(new ReplaySpeech(env, json))).setControllerAdvice(new ApiErrors()).build();
        api.perform(get(ROOT)).andExpect(jsonPath("$.length()").value(2));
        api.perform(get(ROOT + "/file").param("preset","audio:录音").param("preview","true"))
                .andExpect(content().contentType("audio/wav")).andExpect(content().bytes(wav));
        api.perform(get(ROOT + "/file").param("preset","qwen3:音色"))
                .andExpect(content().contentType("application/octet-stream")).andExpect(content().bytes(pt));
        api.perform(put(ROOT + "/reference").contentType("application/json")
                        .content("{\"preset\":\"audio:录音\",\"referenceText\":\"新的原文\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.referenceText").value("新的原文"));
        api.perform(delete(ROOT).param("preset","qwen3:音色")).andExpect(status().isNoContent());
        api.perform(get(ROOT + "/file").param("preset","qwen3:音色")).andExpect(status().isNotFound());
        api.perform(get(ROOT)).andExpect(jsonPath("$[0].preset").value("audio:录音"));
    }
}

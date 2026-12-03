package moe.pentyum.evernight.agent.astro;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ReplaySpeechTest {
    @Test void savedAddressesArePerEngineAndJobsCanOnlyUseServerConfiguredEndpoints(@TempDir Path dir)throws Exception{
        var env=new MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString());
        var json=JsonMapper.builder().build();
        var speech=new ReplaySpeech(env,json);
        assertFalse(speech.options("volcengine").available());
        assertEquals("none",speech.configuration().cloudKeySource());
        var legacy=json.readValue("{\"fps\":20,\"speechSpeed\":1,\"transitionSeconds\":0.85}",ReplayVideo.Settings.class);
        assertEquals(ReplayVideo.Settings.DEFAULT,legacy);
        assertEquals(legacy,speech.bind(legacy.withEndpoint("http://client.invalid")));
        assertThrows(ResponseStatusException.class,()->speech.bind(new ReplayVideo.Settings(1,20,.85,"cosyvoice","cosyvoice:预设","http://client.invalid")));
        assertThrows(ResponseStatusException.class,()->speech.setEndpoint("cosyvoice","https://user:password@example.org"));
        speech.setEndpoint("cosyvoice","http://example.org/gradio/");
        assertEquals("http://example.org/gradio",new ReplaySpeech(env,json).configuration().endpoints().get("cosyvoice"));
        assertEquals("",speech.configuration().endpoints().get("index-tts"));
        speech.setEndpoint("cosyvoice","");
        assertFalse(speech.options("cosyvoice").available());
    }
}

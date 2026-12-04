package moe.pentyum.evernight.agent.astro;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ReplaySpeechTest {
    @Test void jobsUseOnlyTheConfiguredService(@TempDir Path dir)throws Exception{
        var env=new MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString());
        var json=JsonMapper.builder().build();
        var speech=new ReplaySpeech(env,json);
        assertFalse(speech.options("volcengine").available());
        assertEquals("none",speech.configuration().cloudKeySource());
        var legacy=json.readValue("{\"fps\":20,\"speechSpeed\":1,\"transitionSeconds\":0.85}",ReplayVideo.Settings.class);
        assertEquals(new ReplayVideo.Settings(1,20,.85),legacy);
        assertEquals(30,ReplayVideo.Settings.DEFAULT.fps());
        assertEquals(30,json.readValue("{\"speechSpeed\":1,\"transitionSeconds\":0.85}",ReplayVideo.Settings.class).fps());
        var untrusted=new ReplayVideo.Voice("melo","melo:default","http://client.invalid");
        assertEquals(legacy,speech.bind(new ReplayVideo.Settings(1,20,.85,"melo","melo:default","http://client.invalid",untrusted)));
        var oldVoice=json.readValue("{\"fps\":20,\"speechSpeed\":1,\"transitionSeconds\":0.85,\"provider\":\"qwen3-tts\",\"preset\":\"qwen3:原音色\"}",ReplayVideo.Settings.class);
        assertEquals(oldVoice.observer(),oldVoice.narrator());
        var invalidNarrator=new ReplayVideo.Voice("cosyvoice","cosyvoice:预设","http://client.invalid");
        assertThrows(ResponseStatusException.class,()->speech.bind(new ReplayVideo.Settings(1,20,.85,"melo","melo:default","",invalidNarrator)));
        assertThrows(ResponseStatusException.class,()->speech.bind(new ReplayVideo.Settings(1,20,.85,"cosyvoice","cosyvoice:预设","http://client.invalid",null)));
        assertThrows(ResponseStatusException.class,()->speech.setEndpoint("https://user:password@example.org"));
        speech.setEndpoint("http://example.org/gradio/");
        assertEquals("http://example.org/gradio",new ReplaySpeech(env,json).configuration().endpoint());
        speech.setEndpoint("");
        assertFalse(speech.options("cosyvoice").available());
    }

    @Test void savedSpeedIsConvertedOnceAndNewJobsUseDurationFactor(){
        var json=JsonMapper.builder().build();
        var legacy=json.readValue("{\"speechSpeed\":1.25,\"transitionSeconds\":0.85}",ReplayVideo.Settings.class);
        assertEquals(0.8,legacy.durationFactor());
        var stored=json.valueToTree(legacy);
        assertEquals(0.8,stored.get("durationFactor").asDouble());
        assertFalse(stored.has("speechSpeed"));
        assertEquals(legacy,json.treeToValue(stored,ReplayVideo.Settings.class));
        var current=json.readValue("{\"durationFactor\":2,\"speechSpeed\":2,\"transitionSeconds\":0.85}",ReplayVideo.Settings.class);
        assertEquals(2.0,current.durationFactor());
        var invalid=json.readValue("{\"durationFactor\":0,\"transitionSeconds\":0.85}",ReplayVideo.Settings.class);
        assertThrows(ResponseStatusException.class,invalid::validate);
    }

    @Test void migratesUniqueLegacyAddressAndRespectsExplicitDisable(@TempDir Path dir)throws Exception{
        var settings=Files.createDirectories(dir.resolve(".settings"));
        Files.writeString(settings.resolve("qwen3-tts.url"),"http://localhost:7860/");
        Files.writeString(settings.resolve("index-tts.url"),"http://localhost:7860");
        var env=new MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString());
        var json=JsonMapper.builder().build();
        var speech=new ReplaySpeech(env,json);
        assertEquals("http://localhost:7860",speech.configuration().endpoint());
        assertFalse(speech.configuration().needsEndpointChoice());
        speech.setEndpoint("");
        assertEquals("",new ReplaySpeech(env,json).endpoint());
    }

    @Test void detectsConfiguredGradioByProtocolAndBindsBothVoices(@TempDir Path dir)throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/config",exchange->{
            byte[] bytes="""
                    {"components":[],"dependencies":[{"api_name":"save_prompt"},{"api_name":"load_prompt_and_gen"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            var env=new MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString());
            var speech=new ReplaySpeech(env,JsonMapper.builder().build());
            String endpoint=speech.setEndpoint("http://127.0.0.1:"+server.getAddress().getPort());
            assertEquals("qwen3-tts",speech.detectGradio(endpoint).provider());
            assertEquals("qwen3-tts",speech.options("auto").provider());
            speech.backends.voices.upload("旁白",new byte[]{'P','K',3,4},"voice.pt","");
            var narrator=new ReplayVideo.Voice("qwen3-tts","qwen3:旁白","http://client.invalid");
            var bound=speech.bind(new ReplayVideo.Settings(1,30,.85,"melo","melo:default","http://client.invalid",narrator));
            assertEquals(endpoint,bound.narrator().endpoint());
            assertEquals("",bound.observer().endpoint());
        }finally{server.stop(0);}
    }

    @Test void conflictingLegacyAddressesRequireOneChoice(@TempDir Path dir)throws Exception{
        var settings=Files.createDirectories(dir.resolve(".settings"));
        Files.writeString(settings.resolve("qwen3-tts.url"),"http://localhost:7860");
        Files.writeString(settings.resolve("cosyvoice.url"),"http://localhost:7861");
        var env=new MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString());
        var speech=new ReplaySpeech(env,JsonMapper.builder().build());
        assertTrue(speech.configuration().needsEndpointChoice());
        assertEquals("",speech.endpoint());
        speech.setEndpoint("http://localhost:7861");
        assertFalse(speech.configuration().needsEndpointChoice());
        assertEquals("http://localhost:7861",speech.endpoint());
    }
}

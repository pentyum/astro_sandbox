package moe.pentyum.evernight.agent.astro;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
final class ReplaySpeechApi {
    private final ReplaySpeech speech;
    ReplaySpeechApi(ReplaySpeech speech){this.speech=speech;}

    @GetMapping(value="/admin/tts",produces="text/html")
    ResponseEntity<Void> services(){
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create("/archives#speech-settings")).build();
    }
    @GetMapping("/api/archives/{id}/voices")
    ReplaySpeech.Options voices(@PathVariable UUID id,@RequestParam String provider)throws IOException{return speech.options(provider);}
    @GetMapping("/api/admin/tts")
    ReplaySpeech.Configuration config()throws IOException{return speech.configuration();}
    record Server(String endpoint){}
    record SavedServer(String endpoint,ReplaySpeech.Detection detection){}
    @PostMapping("/api/admin/tts/server")
    SavedServer server(@RequestBody Server body)throws IOException{
        String address=speech.setEndpoint(body.endpoint());
        return new SavedServer(address,speech.detectGradio(address));
    }
    record Credential(@JsonProperty(access=JsonProperty.Access.WRITE_ONLY) String key){
        @Override public String toString(){return "Credential[redacted]";}
    }
    @PostMapping("/api/admin/tts/cloud-key")
    Map<String,String> key(@RequestBody Credential body){
        speech.backends.verifier.testKey(body.key(),true);
        return Map.of("source",speech.backends.credentials.source());
    }
}

package moe.pentyum.evernight.agent.astro;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import jakarta.servlet.http.HttpServletRequest;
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
    ReplaySpeech.Options voices(@PathVariable UUID id,@RequestParam String provider,HttpServletRequest req)throws IOException{return speech.forUser(Accounts.require(req).id()).options(provider);}
    @GetMapping("/api/account/tts")
    ReplaySpeech.Configuration config(HttpServletRequest req)throws IOException{return speech.forUser(Accounts.require(req).id()).configuration();}
    record Server(String endpoint){}
    record SavedServer(String endpoint,ReplaySpeech.Detection detection){}
    @PostMapping("/api/account/tts/server")
    SavedServer server(@RequestBody Server body,HttpServletRequest req)throws IOException{
        var speech=this.speech.forUser(Accounts.require(req).id());
        String address=speech.setEndpoint(body.endpoint());
        return new SavedServer(address,speech.detectGradio(address));
    }
    record Credential(@JsonProperty(access=JsonProperty.Access.WRITE_ONLY) String key){
        @Override public String toString(){return "Credential[redacted]";}
    }
    @PostMapping("/api/account/tts/cloud-key")
    Map<String,String> key(@RequestBody Credential body,HttpServletRequest req)throws IOException{
        var speech=this.speech.forUser(Accounts.require(req).id());
        return Map.of("source",speech.saveCloudKey(body.key()));
    }
}

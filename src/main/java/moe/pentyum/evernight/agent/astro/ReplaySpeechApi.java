package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import moe.pentyum.evernight.agent.media.tts.LocalVoices;
import moe.pentyum.evernight.agent.media.tts.QwenVoices;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
final class ReplaySpeechApi {
    private final ReplaySpeech speech;
    ReplaySpeechApi(ReplaySpeech speech){this.speech=speech;}

    @GetMapping("/api/archives/{id}/voices")
    ReplaySpeech.Options voices(@PathVariable UUID id,@RequestParam String provider)throws IOException{return speech.options(provider);}
    @GetMapping("/api/admin/tts")
    ReplaySpeech.Configuration config()throws IOException{return speech.configuration();}
    record Server(String provider,String endpoint){}
    @PostMapping("/api/admin/tts/server")
    ReplaySpeech.Configuration server(@RequestBody Server body)throws IOException{
        speech.setEndpoint(body.provider(),body.endpoint());return speech.configuration();
    }
    record Credential(String key){}
    @PostMapping("/api/admin/tts/cloud-key")
    Map<String,String> key(@RequestBody Credential body){
        speech.backends.verifier.testKey(body.key(),true);
        return Map.of("source",speech.backends.credentials.source());
    }
    @PostMapping("/api/admin/tts/voices")
    void upload(@RequestParam String name,@RequestParam String provider,@RequestParam(defaultValue="") String referenceText,
                @RequestParam MultipartFile file)throws IOException,InterruptedException{
        if(file.isEmpty()||file.getSize()>QwenVoices.MAX_BYTES)throw WorldFactory.bad("请选择不超过 32 MB 的音色文件");
        String filename=java.util.Objects.toString(file.getOriginalFilename(),"");
        if("qwen3-tts".equals(provider)){
            String extension=filename.substring(filename.lastIndexOf('.')+1).toLowerCase(java.util.Locale.ROOT);
            if(extension.equals("pt"))speech.backends.qwen.importVoice(name,file.getBytes());
            else{
                String endpoint=speech.endpoint(provider);
                if(endpoint.isBlank())throw WorldFactory.bad("请先保存 Qwen3-TTS 服务地址");
                speech.backends.qwen.cloneVoice(endpoint,name,file.getBytes(),extension,referenceText,false);
            }
        }else{
            if(!ReplaySpeech.GRADIO.contains(provider))throw WorldFactory.bad("请选择支持参考音频的配音引擎");
            speech.backends.audio.save(name,file.getBytes(),filename,referenceText);
            speech.backends.audio.settings(new LocalVoices.Settings(true,true));
        }
    }
}

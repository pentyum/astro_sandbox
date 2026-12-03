package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import moe.pentyum.evernight.agent.media.tts.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
final class VoiceLibraryApi {
    private static final String ROOT = "/api/admin/tts/voices";
    private final ReplaySpeech speech;
    private final VoiceLibrary voices;

    VoiceLibraryApi(ReplaySpeech speech) {
        this.speech = speech;
        this.voices = speech.backends.voices;
    }

    @GetMapping(value="/admin/voices", produces="text/html")
    ClassPathResource page() { return new ClassPathResource("pages/voices.html"); }

    @GetMapping(ROOT)
    List<VoiceLibrary.Entry> list() { return voices.list(); }

    @PostMapping(value=ROOT, consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    VoiceLibrary.Entry upload(@RequestParam String name, @RequestParam(defaultValue="") String provider,
            @RequestParam(defaultValue="") String referenceText, @RequestParam MultipartFile file) throws IOException {
        VoiceLibrary.checkUploadSize(file.getSize());
        String filename = Objects.toString(file.getOriginalFilename(), "");
        if (!provider.isBlank() && !ReplaySpeech.GRADIO.contains(provider)) throw WorldFactory.bad("请选择本地配音引擎");
        if (TtsProvider.QWEN3_TTS.equals(provider) && !filename.toLowerCase(Locale.ROOT).endsWith(".pt")) {
            return voices.cloneVoice(gradio(), name, file.getBytes(), filename, referenceText, false);
        }
        var entry = voices.upload(name, file.getBytes(), filename, referenceText);
        if (entry.kind().equals("audio")) speech.backends.audio.settings(new LocalVoices.Settings(true,true));
        return entry;
    }

    private String gradio() throws IOException {
        String endpoint = speech.endpoint();
        if (endpoint.isEmpty()) throw WorldFactory.bad("请先在「管理配音服务」中保存 Gradio 地址");
        return endpoint;
    }

    record Reference(String preset, String referenceText) {}
    @PutMapping(ROOT + "/reference")
    VoiceLibrary.Entry reference(@RequestBody Reference input) { return voices.reference(input.preset(), input.referenceText()); }

    @GetMapping(ROOT + "/file")
    ResponseEntity<byte[]> file(@RequestParam String preset, @RequestParam(defaultValue="false") boolean preview) {
        var asset = voices.file(preset, preview);
        var disposition = preview ? ContentDisposition.inline() : ContentDisposition.attachment();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(asset.contentType())).header(HttpHeaders.CONTENT_DISPOSITION,
                disposition.filename(asset.name(), StandardCharsets.UTF_8).build().toString()).body(asset.bytes());
    }

    @PostMapping(value=ROOT + "/sample", produces="audio/wav")
    byte[] sample(@RequestParam String preset) throws IOException {
        if (!preset.startsWith(QwenVoices.PREFIX)) throw WorldFactory.bad("请选择 Qwen3 音色");
        try {
            return speech.backends.qwen.synthesize(new TtsProvider.Request(gradio(), preset, "这里是长夜月原星观测台。今晚的观测即将开始。", 1, ""));
        } catch (IOException e) {
            throw new TtsException(502, "试听合成失败：" + TtsException.message(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TtsException(503, "试听已中断");
        }
    }

    @DeleteMapping(ROOT)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@RequestParam String preset) { voices.delete(preset); }

    @GetMapping(ROOT + "/cloud")
    VolcengineSpeakerCatalog.View cloud() { return speech.backends.catalog.view(); }

    @PostMapping(ROOT + "/cloud/refresh")
    VolcengineSpeakerCatalog.View refresh() { return speech.backends.catalog.refresh(); }

    record Visibility(List<String> ids, Boolean hidden) {}
    @PatchMapping(ROOT + "/cloud")
    VolcengineSpeakerCatalog.View visibility(@RequestBody Visibility input) {
        if (input.hidden() == null) throw WorldFactory.bad("请选择音色是否可见");
        return speech.backends.catalog.setHidden(input.ids(), input.hidden());
    }
}

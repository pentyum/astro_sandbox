package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import moe.pentyum.evernight.agent.media.MeloSpeech;
import moe.pentyum.evernight.agent.media.tts.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
final class ReplaySpeech {
    static final String MELO="melo", LOCAL="melo:default";
    static final Set<String> GRADIO=Set.of(TtsProvider.INDEX_TTS,TtsProvider.COSYVOICE,TtsProvider.BREEZE_TTS,TtsProvider.QWEN3_TTS);
    record Options(String provider,boolean available,List<String> presets,Map<String,String> labels,String message){}
    record Configuration(String endpoint,String cloudKeySource,boolean needsEndpointChoice){}
    final SpeechBackends backends;
    private final Path directory;
    private final Path addressFile;
    private final boolean conflictingLegacyAddresses;
    private final String cloudKey;
    private final MeloSpeech melo;

    ReplaySpeech(Environment env,JsonMapper json)throws IOException{
        directory=Path.of(env.getProperty("ASTRO_TTS_LIBRARY", Path.of(System.getProperty("user.home"),
                ".local","share","astro-observatory","speech").toString())).toAbsolutePath();
        addressFile=directory.resolve(".settings/gradio.url");
        conflictingLegacyAddresses=migrateEndpoint();
        cloudKey=env.getProperty("VOLCENGINE_TTS_API_KEY","");
        melo=new MeloSpeech(Path.of(env.getProperty("ASTRO_TTS_HOME","/mnt/data/yaoyao/astro-catalog-import/replay-tts")));
        var config=new TtsConfig.Paths("", directory.toString(),directory.resolve(".cache").toString(),"ffmpeg");
        backends=new SpeechBackends(config,json,new VolcengineVoices(List.of()),cloudKey);
    }
    private boolean migrateEndpoint() throws IOException {
        if (Files.exists(addressFile)) return false;
        Set<String> previous = new HashSet<>();
        for (String provider : GRADIO) {
            Path legacy = addressFile.resolveSibling(provider + ".url");
            if (Files.isRegularFile(legacy)) {
                String address = Files.readString(legacy).strip().replaceFirst("/+$", "");
                if (!address.isEmpty()) previous.add(address);
            }
        }
        if (previous.size() == 1) setEndpoint(previous.iterator().next());
        return previous.size() > 1;
    }

    String endpoint() throws IOException {
        return Files.isRegularFile(addressFile) ? Files.readString(addressFile).strip() : "";
    }

    synchronized String setEndpoint(String value)throws IOException{
        if(value==null)throw WorldFactory.bad("缺少 Gradio 服务地址");
        String address=value.strip();
        if(!address.isEmpty()){
            try {
                URI url=URI.create(address);
                if(!Set.of("http","https").contains(Objects.toString(url.getScheme(),""))||url.getHost()==null||
                        url.getUserInfo()!=null||url.getQuery()!=null||url.getFragment()!=null||address.length()>2048)
                    throw new IllegalArgumentException();
            } catch(IllegalArgumentException invalid){throw WorldFactory.bad("请输入 HTTP(S) 服务地址，可包含部署路径");}
        }
        Files.createDirectories(addressFile.getParent());
        Path tmp=Files.createTempFile(addressFile.getParent(),"endpoint-",".tmp");
        address=address.replaceFirst("/+$","");
        try{
            Files.writeString(tmp,address);
            Files.move(tmp,addressFile,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
        return address;
    }
    Configuration configuration()throws IOException{
        return new Configuration(endpoint(),backends.credentials.source(),conflictingLegacyAddresses && !Files.exists(addressFile));
    }
    record Detection(String provider,String message){}
    Detection detectGradio(String address){
        if(address.isBlank())return new Detection(null,"Gradio 服务地址已清除。");
        var info=backends.gradio.probe(address);
        if(info.ok() && info.compatible())return new Detection(info.provider(),"已识别 "+TtsProvider.displayName(info.provider())+"。");
        return new Detection(null,Objects.requireNonNullElse(info.error(),"无法识别此 Gradio 配音服务。"));
    }
    Options options(String provider)throws IOException{
        if("auto".equals(provider)){
            String address=endpoint();
            if(!address.isBlank()){
                var info=backends.gradio.probe(address);
                if(info.ok() && info.compatible())return choices(info.provider(),info);
            }
            provider=MELO;
        }
        if(MELO.equals(provider)){
            boolean available=melo.available();
            return new Options(MELO,available,List.of(LOCAL),Map.of(LOCAL,"默认普通话"),available?"":"未安装本地 MeloTTS 模型");
        }
        return options(provider,GRADIO.contains(provider)?endpoint():"");
    }
    private Options options(String provider,String endpoint){
        var backend=backends.provider(provider);
        if(GRADIO.contains(provider)&&endpoint.isBlank())return new Options(provider,false,List.of(),Map.of(),"管理员尚未配置此服务地址");
        return choices(provider,backend.probe(endpoint));
    }
    private Options choices(String provider,TtsProvider.Info info){
        var presets=info.presets()==null?List.<String>of():info.presets();
        boolean available=info.ok()&&info.compatible()&&!presets.isEmpty();
        return new Options(provider,available,presets,info.presetLabels()==null?Map.of():info.presetLabels(),
                available?"":Objects.requireNonNullElse(info.error(),"服务没有可用音色，请先导入音色或检查 WebUI 类型"));
    }
    ReplayVideo.Settings bind(ReplayVideo.Settings settings)throws IOException{
        var observer=settings.observer();
        var narrator=settings.narrator();
        String gradio=GRADIO.contains(observer.provider()) || GRADIO.contains(narrator.provider()) ? endpoint() : "";
        Map<String,Options> probed=new HashMap<>();
        observer=bindVoice(observer,gradio,probed);
        narrator=bindVoice(narrator,gradio,probed);
        return new ReplayVideo.Settings(settings.speechSpeed(),settings.fps(),settings.transitionSeconds(),
                observer.provider(),observer.preset(),observer.endpoint(),narrator);
    }
    private ReplayVideo.Voice bindVoice(ReplayVideo.Voice voice,String gradio,Map<String,Options> probed){
        String provider=voice.provider(),preset=voice.preset();
        String trusted=GRADIO.contains(provider)?gradio:"";
        if(MELO.equals(provider)){
            if(!LOCAL.equals(preset))throw WorldFactory.bad("请选择 MeloTTS 默认音色");
        }else{
            var available=probed.computeIfAbsent(provider,id->options(id,trusted));
            if(!available.available())throw WorldFactory.bad(available.message());
            if(preset==null||!available.presets().contains(preset))throw WorldFactory.bad("所选音色已不可用，请刷新音色列表");
        }
        return new ReplayVideo.Voice(provider,preset,trusted);
    }
    void workerEnvironment(Map<String,String> env){
        env.put("EVERNIGHT_TTS_DIRECTORY",directory.toString());
        if(!cloudKey.isBlank())env.put("VOLCENGINE_TTS_API_KEY",cloudKey);
    }
}

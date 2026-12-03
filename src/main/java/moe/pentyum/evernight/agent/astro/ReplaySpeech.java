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
    record Options(boolean available,List<String> presets,Map<String,String> labels,String message){}
    record Configuration(Map<String,String> endpoints,String cloudKeySource){}
    final SpeechBackends backends;
    private final Path directory;
    private final String cloudKey;
    private final MeloSpeech melo;

    ReplaySpeech(Environment env,JsonMapper json)throws IOException{
        directory=Path.of(env.getProperty("ASTRO_TTS_LIBRARY", Path.of(System.getProperty("user.home"),
                ".local","share","astro-observatory","speech").toString())).toAbsolutePath();
        cloudKey=env.getProperty("VOLCENGINE_TTS_API_KEY","");
        melo=new MeloSpeech(Path.of(env.getProperty("ASTRO_TTS_HOME","/mnt/data/yaoyao/astro-catalog-import/replay-tts")));
        var config=new TtsConfig.Paths("", directory.toString(),directory.resolve(".cache").toString(),"ffmpeg");
        backends=new SpeechBackends(config,json,new VolcengineVoices(List.of()),cloudKey);
    }
    private Path addressFile(String provider){
        if(provider==null||!GRADIO.contains(provider))throw WorldFactory.bad("请选择 Gradio 配音引擎");
        return directory.resolve(".settings").resolve(provider+".url");
    }
    String endpoint(String provider)throws IOException{
        Path file=addressFile(provider);
        return Files.exists(file)?Files.readString(file).strip():"";
    }
    synchronized void setEndpoint(String provider,String value)throws IOException{
        Path file=addressFile(provider);
        String address=value==null?"":value.strip();
        if(address.isEmpty()){Files.deleteIfExists(file);return;}
        try{
            URI url=URI.create(address);
            if(!Set.of("http","https").contains(Objects.toString(url.getScheme(),""))||url.getHost()==null||
                    url.getUserInfo()!=null||url.getQuery()!=null||url.getFragment()!=null||address.length()>2048)
                throw new IllegalArgumentException();
        }catch(IllegalArgumentException invalid){throw WorldFactory.bad("请输入 HTTP(S) 服务地址，可包含部署路径");}
        Files.createDirectories(file.getParent());
        Path tmp=Files.createTempFile(file.getParent(),"endpoint-",".tmp");
        try{
            Files.writeString(tmp,address.replaceFirst("/+$",""));
            Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    Configuration configuration()throws IOException{
        Map<String,String> endpoints=new TreeMap<>();
        for(String p:GRADIO)endpoints.put(p,endpoint(p));
        return new Configuration(endpoints,backends.credentials.source());
    }
    Options options(String provider)throws IOException{
        if(MELO.equals(provider)){
            boolean available=melo.available();
            return new Options(available,List.of(LOCAL),Map.of(LOCAL,"默认普通话"),available?"":"未安装本地 MeloTTS 模型");
        }
        return options(provider,GRADIO.contains(provider)?endpoint(provider):"");
    }
    private Options options(String provider,String endpoint){
        var backend=backends.provider(provider);
        if(GRADIO.contains(provider)&&endpoint.isBlank())return new Options(false,List.of(),Map.of(),"管理员尚未配置此服务地址");
        var info=backend.probe(endpoint);
        var presets=info.presets()==null?List.<String>of():info.presets();
        boolean available=info.ok()&&info.compatible()&&!presets.isEmpty();
        return new Options(available,presets,info.presetLabels()==null?Map.of():info.presetLabels(),
                available?"":Objects.requireNonNullElse(info.error(),"服务没有可用音色，请先导入音色或检查 WebUI 类型"));
    }
    ReplayVideo.Settings bind(ReplayVideo.Settings settings)throws IOException{
        String provider=settings.provider(),preset=settings.preset();
        if(MELO.equals(provider)){
            if(!LOCAL.equals(preset))throw WorldFactory.bad("请选择 MeloTTS 默认音色");
            return settings.withEndpoint("");
        }
        String trusted=GRADIO.contains(provider)?endpoint(provider):"";
        var available=options(provider,trusted);
        if(!available.available())throw WorldFactory.bad(available.message());
        if(!available.presets().contains(preset))throw WorldFactory.bad("所选音色已不可用，请刷新音色列表");
        return settings.withEndpoint(trusted);
    }
    void workerEnvironment(Map<String,String> env){
        env.put("EVERNIGHT_TTS_DIRECTORY",directory.toString());
        if(!cloudKey.isBlank())env.put("VOLCENGINE_TTS_API_KEY",cloudKey);
    }
}

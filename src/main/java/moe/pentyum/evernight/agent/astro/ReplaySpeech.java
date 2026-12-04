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
    private final VolcengineCredentials credentials;
    private final VolcengineTtsProvider cloud;
    private final Path directory;
    private final Path addressFile;
    private final boolean conflictingLegacyAddresses;
    private final String cloudKey;
    private final MeloSpeech melo;

    private final Path library;
    private final JsonMapper json;
    private final PublicGradio gateway;
    private final Map<Long,ReplaySpeech> profiles=new HashMap<>();
    ReplaySpeech(Environment env,JsonMapper json)throws IOException{this(env,json,new PublicGradio());}
    @org.springframework.beans.factory.annotation.Autowired
    ReplaySpeech(Environment env,JsonMapper json,PublicGradio gateway)throws IOException{
        this(Path.of(env.getProperty("ASTRO_TTS_LIBRARY",Path.of(System.getProperty("user.home"),".local","share","astro-observatory","speech").toString())).toAbsolutePath(),
                null,env.getProperty("VOLCENGINE_TTS_API_KEY",""),new MeloSpeech(Path.of(env.getProperty("ASTRO_TTS_HOME","/mnt/data/yaoyao/astro-catalog-import/replay-tts"))),json,gateway,null);
    }
    private ReplaySpeech(Path library,Path profile,String key,MeloSpeech melo,JsonMapper json,PublicGradio gateway,SpeechBackends shared)throws IOException{
        this.library=library;this.directory=profile==null?library:profile;this.cloudKey=key;this.melo=melo;this.json=json;this.gateway=gateway;
        addressFile=directory.resolve(".settings/gradio.url");
        if(profile!=null){
            Files.createDirectories(addressFile.getParent());
            for(String name:List.of("qwen3-voices","local-voices",".cache",".settings/volcengine-hidden.txt")){
                Path link=directory.resolve(name);
                try{Files.createSymbolicLink(link,library.resolve(name));}catch(FileAlreadyExistsException exists){
                    if(!Files.isSymbolicLink(link)||!Files.readSymbolicLink(link).equals(library.resolve(name)))throw new IOException("音色库链接无效");
                }
            }
        }
        conflictingLegacyAddresses=profile==null&&migrateEndpoint();
        var config=new TtsConfig.Paths("",directory.toString(),directory.resolve(".cache").toString(),"ffmpeg");
        backends=shared==null?new SpeechBackends(config,json,new VolcengineVoices(List.of()),key):shared;
        credentials=shared==null?backends.credentials:new VolcengineCredentials(config,key);
        cloud=shared==null?backends.volcengine:new VolcengineTtsProvider(credentials,backends.catalog,json);
    }
    synchronized ReplaySpeech forUser(long id)throws IOException{
        if(id==Accounts.INITIAL_ADMIN)return this;
        var profile=profiles.get(id);
        if(profile==null){profile=new ReplaySpeech(library,library.resolve("accounts").resolve(Long.toString(id)),"",melo,json,gateway,backends);profiles.put(id,profile);}
        return profile;
    }
    String route(String endpoint){
        if(directory.equals(library)||endpoint.isBlank())return endpoint;
        try{return gateway.route(endpoint);}catch(IOException e){throw new java.io.UncheckedIOException(e);}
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
        address=address.replaceFirst("/+$","");
        if(!directory.equals(library))PublicGradio.check(address);
        Files.createDirectories(addressFile.getParent());
        Path tmp=Files.createTempFile(addressFile.getParent(),"endpoint-",".tmp");
        try{
            Files.writeString(tmp,address);
            Files.move(tmp,addressFile,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
        return address;
    }
    Configuration configuration()throws IOException{
        return new Configuration(endpoint(),credentials.source(),conflictingLegacyAddresses && !Files.exists(addressFile));
    }
    String saveCloudKey(String key){
        new VolcengineKeyVerifier(credentials,backends.catalog).testKey(key,true);
        return credentials.source();
    }
    record Detection(String provider,String message){}
    Detection detectGradio(String address){
        if(address.isBlank())return new Detection(null,"Gradio 服务地址已清除。");
        var info=backends.gradio.probe(route(address));
        if(info.ok() && info.compatible())return new Detection(info.provider(),"已识别 "+TtsProvider.displayName(info.provider())+"。");
        return new Detection(null,Objects.requireNonNullElse(info.error(),"无法识别此 Gradio 配音服务。"));
    }
    Options options(String provider)throws IOException{
        if("auto".equals(provider)){
            String address=endpoint();
            if(!address.isBlank()){
                var info=backends.gradio.probe(route(address));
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
        var backend=TtsProvider.VOLCENGINE.equals(provider)?cloud:backends.provider(provider);
        if(GRADIO.contains(provider)&&endpoint.isBlank())return new Options(provider,false,List.of(),Map.of(),"请在当前账号的配音设置中保存服务地址");
        return choices(provider,backend.probe(route(endpoint)));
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
        return new ReplayVideo.Settings(settings.durationFactor(),settings.fps(),settings.transitionSeconds(),
                observer.provider(),observer.preset(),observer.endpoint(),narrator,settings.visualGroup());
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
    String cacheIdentity(ReplayVideo.Voice voice,double durationFactor){
        String asset=MELO.equals(voice.provider())?LOCAL:
                (TtsProvider.VOLCENGINE.equals(voice.provider())?cloud:backends.provider(voice.provider())).cacheIdentity(
                        new TtsProvider.Request(voice.endpoint(),voice.preset(),"",durationFactor,"narrator"));
        return json.writeValueAsString(List.of(voice.provider(),voice.preset(),voice.endpoint(),asset));
    }
    void workerEnvironment(Map<String,String> env){
        env.put("EVERNIGHT_TTS_DIRECTORY",directory.toString());
        env.remove("VOLCENGINE_TTS_API_KEY");
        if(!cloudKey.isBlank())env.put("VOLCENGINE_TTS_API_KEY",cloudKey);
    }
}

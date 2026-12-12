package moe.pentyum.evernight.agent.astro;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Path;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/admin/tts/cache")
final class ReplayCacheApi {
    private final Path directory,python;
    private final JsonMapper json;
    ReplayCacheApi(Environment env,ReplayFiles files,JsonMapper json){
        directory=files.root.resolve("speech-cache");
        python=Path.of(env.getProperty("ASTRO_REPLAY_PYTHON","/usr/bin/python3"));
        this.json=json;
    }
    record Usage(long entries,long audioBytes,long diskBytes){}
    @GetMapping Usage stats(HttpServletRequest req)throws IOException{return run(req,"stats");}
    @DeleteMapping Usage clear(HttpServletRequest req)throws IOException{return run(req,"clear");}
    private Usage run(HttpServletRequest req,String operation)throws IOException{
        if(!Accounts.require(req).admin())throw Accounts.forbidden();
        var process=WorkerProcess.create(python.toString(),"tools/replay_audio_cache.py",operation,directory.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try{
            byte[] reply=process.getInputStream().readAllBytes();
            if(process.waitFor()!=0)throw new IOException("配音缓存操作失败");
            return json.readValue(reply,Usage.class);
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();throw new IOException("配音缓存操作已中断",e);
        }finally{if(process.isAlive())process.destroyForcibly();}
    }
}

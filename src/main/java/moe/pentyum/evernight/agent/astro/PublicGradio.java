package moe.pentyum.evernight.agent.astro;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

@Component
final class PublicGradio {
    private Process process;
    private String base;
    static boolean localQwen(String url){return url.equals("http://127.0.0.1:7860")||url.equals("http://localhost:7860");}
    static void check(String url)throws IOException{
        if(url.isEmpty()||localQwen(url))return;
        var process=WorkerProcess.create("/usr/bin/python3",Path.of("tools/gradio_gateway.py").toAbsolutePath().toString(),"--check",url).start();
        try{
            if(!process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)||process.exitValue()!=0)
                throw Validation.bad("请输入可解析的公网 Gradio 地址，或本机 Qwen3 地址 http://127.0.0.1:7860");
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("地址检查已中断",e);}
        finally{if(process.isAlive())process.destroyForcibly();}
    }
    synchronized String route(String url)throws IOException{
        if(url.isEmpty()||localQwen(url))return url;
        if(process==null||!process.isAlive()){
            String token=UUID.randomUUID().toString();
            var builder=WorkerProcess.create("/usr/bin/python3",Path.of("tools/gradio_gateway.py").toAbsolutePath().toString());
            builder.environment().clear();builder.environment().put("ASTRO_GATEWAY_TOKEN",token);
            process=builder.redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try{int port=Integer.parseInt(process.inputReader().readLine());base="http://127.0.0.1:"+port+"/"+token+"/";}
            catch(RuntimeException e){process.destroy();throw new IOException("无法启动公网配音代理",e);}
        }
        return base+Base64.getUrlEncoder().withoutPadding().encodeToString(url.getBytes(StandardCharsets.UTF_8));
    }
    @PreDestroy synchronized void close(){if(process!=null)process.destroy();}
}

package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.media.MediaTool;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@EnableScheduling
final class ReplayVideo {
    record Job(String status,long bytes,String error){}
    private final Path root,renderer,python;private final String version;
    private final JdbcTemplate db;private final JsonMapper json;private final RunJournal journal;
    ReplayVideo(Environment env,JdbcTemplate db,JsonMapper json,RunJournal journal,BuildProperties build)throws IOException{
        this.db=db;this.json=json;this.journal=journal;version=build.getVersion();
        root=Path.of(env.getProperty("ASTRO_REPLAY_ROOT","/mnt/data/yaoyao/astro-observatory-replays")).toAbsolutePath();
        Files.createDirectories(root,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        renderer=Path.of(env.getProperty("ASTRO_REPLAY_RENDERER","tools/render_replay.py")).toAbsolutePath();
        python=Path.of(env.getProperty("ASTRO_REPLAY_PYTHON","/usr/bin/python3"));
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_video (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, state VARCHAR(16) NOT NULL,
            bytes BIGINT NOT NULL DEFAULT 0,error_text VARCHAR(300) NOT NULL DEFAULT '',
            queued_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
            FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
    }
    Job status(String id){
        var jobs=db.query("SELECT state,bytes,error_text FROM observatory_video WHERE run_id=?",(r,n)->new Job(r.getString(1),r.getLong(2),r.getString(3)),id);
        return jobs.isEmpty()?new Job("none",0,""):jobs.get(0);
    }
    Job queue(String id,boolean regenerate){
        var done=db.queryForList("SELECT finished FROM observatory_run WHERE id=?",Boolean.class,id);
        if(done.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"存档不存在");
        if(!done.get(0))throw WorldFactory.bad("本次运行结束后可生成完整视频");
        db.update("INSERT IGNORE INTO observatory_video(run_id,state) VALUES(?,'queued')",id);
        db.update("UPDATE observatory_video SET state='queued',error_text='' WHERE run_id=? AND (state='failed' OR (state='ready' AND ?))",id,regenerate);
        return status(id);
    }
    Path movie(String id){
        if(!status(id).status.equals("ready"))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"视频尚未就绪");
        Path file=root.resolve(UUID.fromString(id).toString()+".mp4");
        if(!Files.isRegularFile(file))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"视频文件不存在");
        return file;
    }
    @Scheduled(fixedDelay=3000)
    void renderNext() throws IOException{
        try(var ch=FileChannel.open(root.resolve("worker.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=ch.tryLock()){
            if(lock==null)return;
            var jobs=db.queryForList("SELECT run_id FROM observatory_video WHERE state IN ('queued','rendering') ORDER BY queued_at LIMIT 1",String.class);
            if(jobs.isEmpty())return;
            String id=jobs.get(0);Path folder=root.resolve(UUID.fromString(id).toString());Files.createDirectories(folder);
            Path manifest=folder.resolve("replay.json"),partial=folder.resolve("render.mp4");
            db.update("UPDATE observatory_video SET state='rendering' WHERE run_id=?",id);
            Process process=null;
            try{
                writeManifest(id,manifest);
                var builder=new ProcessBuilder(python.toString(),renderer.toString(),manifest.toString(),partial.toString())
                        .redirectErrorStream(true).redirectOutput(folder.resolve("render.log").toFile());
                builder.environment().put("ASTRO_MEDIA_COMMAND",json.writeValueAsString(mediaCommand()));
                process=builder.start();
                if(process.waitFor()!=0||!Files.isRegularFile(partial)||Files.size(partial)<1024)throw new IOException("视频编码失败，详见任务日志");
                long size=Files.size(partial);
                moe.pentyum.evernight.agent.media.ReplayEncoder.publish(partial,root.resolve(id+".mp4"));
                db.update("UPDATE observatory_video SET state='ready',bytes=?,error_text='' WHERE run_id=?",size,id);
            }catch(InterruptedException stop){
                if(process!=null){process.descendants().forEach(ProcessHandle::destroy);process.destroy();}
                Thread.currentThread().interrupt();
            }catch(Exception error){
                String msg=Objects.toString(error.getMessage(),"视频生成失败");
                db.update("UPDATE observatory_video SET state='failed',error_text=? WHERE run_id=?",msg.substring(0,Math.min(280,msg.length())),id);
            }finally{Files.deleteIfExists(manifest);Files.deleteIfExists(partial);}
        }
    }
    private static List<String> mediaCommand(){
        String java=Path.of(System.getProperty("java.home"),"bin","java").toString();
        String main=MediaTool.class.getName(),cp=System.getProperty("java.class.path");
        if ("file".equals(MediaTool.class.getProtectionDomain().getCodeSource().getLocation().getProtocol()))
            return List.of(java,"-cp",cp,main);
        return List.of(java,"-Dloader.main="+main,"-cp",cp,"org.springframework.boot.loader.launch.PropertiesLauncher");
    }
    void writeManifest(String id,Path file)throws IOException{
        var archive=journal.godView(id);
        try(BufferedWriter out=Files.newBufferedWriter(file)){
            out.write("{\"renderVersion\":"+json.writeValueAsString(version)+",");
            for(String k:List.of("gameVersion","agentName","harness","model","worldTitle","stationName")){
                out.write(json.writeValueAsString(k)+":"+json.writeValueAsString(archive.state().get(k))+",");
            }
            out.write("\"steps\":[");boolean first=true;
            for(var step:archive.events()){
                ObjectNode node=json.valueToTree(step);
                node.remove("sourceIp");
                if(step.type().equals("observation"))node.set("stars",json.valueToTree(journal.frame(id,step.step())));
                if(!first)out.write(",");first=false;out.write(json.writeValueAsString(node));
            }
            out.write("]}");
        }
    }
}

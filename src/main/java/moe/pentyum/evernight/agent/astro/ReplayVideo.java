package moe.pentyum.evernight.agent.astro;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import moe.pentyum.evernight.agent.media.MediaTool;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@EnableScheduling
final class ReplayVideo {
    record Voice(String provider,String preset,String endpoint){
        Voice{
            if(provider==null)provider=ReplaySpeech.MELO;
            if(preset==null && provider.equals(ReplaySpeech.MELO))preset=ReplaySpeech.LOCAL;
            if(endpoint==null)endpoint="";
        }
    }
    // The original voice fields identify the observer in existing stored jobs.
    record Settings(double durationFactor,Integer fps,double transitionSeconds,String provider,String preset,String endpoint,Voice narrator){
        Settings(double factor,int fps,double transition){this(factor,fps,transition,null,null,null,null);}
        Settings{
            if(fps==null)fps=30;
            Voice observer=new Voice(provider,preset,endpoint);
            provider=observer.provider();
            preset=observer.preset();
            endpoint=observer.endpoint();
            if(narrator==null)narrator=observer;
        }
        @JsonCreator(mode=JsonCreator.Mode.PROPERTIES)
        static Settings fromJson(@JsonProperty("durationFactor") Double durationFactor,
                                 @JsonProperty("speechSpeed") Double legacySpeed,
                                 @JsonProperty("fps") Integer fps,
                                 @JsonProperty("transitionSeconds") double transitionSeconds,
                                 @JsonProperty("provider") String provider,
                                 @JsonProperty("preset") String preset,
                                 @JsonProperty("endpoint") String endpoint,
                                 @JsonProperty("narrator") Voice narrator){
            if(durationFactor==null)durationFactor=legacySpeed==null?1.0:1.0/legacySpeed;
            return new Settings(durationFactor,fps,transitionSeconds,provider,preset,endpoint,narrator);
        }
        Voice observer(){return new Voice(provider,preset,endpoint);}
        static final Settings DEFAULT=new Settings(1,30,0.85);
        static final Settings LEGACY_DEFAULT=new Settings(1,20,0.85);
        void validate(){
            if(!Double.isFinite(durationFactor)||durationFactor<0.5||durationFactor>2)throw WorldFactory.bad("配音时长倍率须在 0.5 至 2 倍之间");
            if(!Set.of(15,20,30).contains(fps))throw WorldFactory.bad("帧率须为 15、20 或 30 fps");
            if(!Double.isFinite(transitionSeconds)||transitionSeconds<0.25||transitionSeconds>2)throw WorldFactory.bad("转场时长须在 0.25 至 2 秒之间");
        }
    }
    record Job(String status,long bytes,String error,Settings settings,String queuedAt){
        Job forWeb(){
            var n=settings.narrator();
            var publicSettings=new Settings(settings.durationFactor(),settings.fps(),settings.transitionSeconds(),
                    settings.provider(),settings.preset(),"",new Voice(n.provider(),n.preset(),""));
            return new Job(status,bytes,error,publicSettings,queuedAt);
        }
    }
    private final ReplaySpeech speech;
    private final Path root,renderer,python;private final String version;
    private final JdbcTemplate db;private final JsonMapper json;private final RunJournal journal;
    ReplayVideo(Environment env,JdbcTemplate db,JsonMapper json,RunJournal journal,BuildProperties build,ReplaySpeech speech)throws IOException{
        this.speech=speech;
        this.db=db;this.json=json;this.journal=journal;version=build.getVersion();
        root=Path.of(env.getProperty("ASTRO_REPLAY_ROOT","/mnt/data/yaoyao/astro-observatory-replays")).toAbsolutePath();
        Files.createDirectories(root,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        renderer=Path.of(env.getProperty("ASTRO_REPLAY_RENDERER","tools/render_replay.py")).toAbsolutePath();
        python=Path.of(env.getProperty("ASTRO_REPLAY_PYTHON","/usr/bin/python3"));
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_video (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, state VARCHAR(16) NOT NULL,
            bytes BIGINT NOT NULL DEFAULT 0,error_text VARCHAR(300) NOT NULL DEFAULT '',
            queued_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), render_settings JSON,billing_user BIGINT NOT NULL DEFAULT 1,
            FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
        if(db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                AND table_name='observatory_video' AND column_name='render_settings'""",Integer.class)==0){
            try{db.execute("ALTER TABLE observatory_video ADD COLUMN render_settings JSON");}
            catch(BadSqlGrammarException e){if(e.getSQLException().getErrorCode()!=1060)throw e;}
        }
        if(db.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='observatory_video' AND column_name='billing_user'",Integer.class)==0)
            db.execute("ALTER TABLE observatory_video ADD COLUMN billing_user BIGINT NOT NULL DEFAULT 1");
    }
    Job status(String id){
        var jobs=db.query("SELECT state,bytes,error_text,render_settings,queued_at FROM observatory_video WHERE run_id=?",(r,n)->{
            String settings=r.getString("render_settings");
            return new Job(r.getString("state"),r.getLong("bytes"),r.getString("error_text"),
                    settings==null?Settings.LEGACY_DEFAULT:json.readValue(settings,Settings.class),r.getTimestamp("queued_at").toInstant().toString());
        },id);
        return jobs.isEmpty()?new Job("none",0,"",Settings.DEFAULT,null):jobs.get(0);
    }
    Job queue(String id,boolean regenerate,Settings settings){return queue(id,regenerate,settings,journal.ownerOf(id));}
    Job queue(String id,boolean regenerate,Settings settings,long billingUser){
        if(settings!=null)settings.validate();
        var done=db.queryForList("SELECT finished FROM observatory_run WHERE id=?",Boolean.class,id);
        if(done.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"存档不存在");
        if(!done.get(0))throw WorldFactory.bad("本次运行结束后可生成完整视频");
        Job previous=status(id);
        if(previous.status().equals("queued")||previous.status().equals("rendering")||previous.status().equals("ready")&&!regenerate)return previous;
        String values;
        try{values=json.writeValueAsString(speech.forUser(billingUser).bind(settings==null?previous.settings():settings));}
        catch(IOException e){throw new UncheckedIOException(e);}
        int inserted=db.update("INSERT IGNORE INTO observatory_video(run_id,state,billing_user,render_settings) VALUES(?,'queued',?,?)",id,billingUser,values);
        if(inserted==0)db.update("""
                UPDATE observatory_video SET state='queued',error_text='',queued_at=CURRENT_TIMESTAMP(6),
                billing_user=?,render_settings=? WHERE run_id=? AND (state='failed' OR (state='ready' AND ?))
                """,billingUser,values,id,regenerate);
        return status(id);
    }
    Path movie(String id){
        if(status(id).bytes()==0)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"视频尚未就绪");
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
                var profile=speech.forUser(db.queryForObject("SELECT billing_user FROM observatory_video WHERE run_id=?",Long.class,id));
                writeManifest(id,manifest,profile);
                var builder=new ProcessBuilder(python.toString(),renderer.toString(),manifest.toString(),partial.toString())
                        .redirectErrorStream(true).redirectOutput(folder.resolve("render.log").toFile());
                builder.environment().put("ASTRO_MEDIA_COMMAND",json.writeValueAsString(mediaCommand()));
                profile.workerEnvironment(builder.environment());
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
    void writeManifest(String id,Path file)throws IOException{writeManifest(id,file,speech);}
    private void writeManifest(String id,Path file,ReplaySpeech profile)throws IOException{
        var archive=journal.godView(id);
        try(BufferedWriter out=Files.newBufferedWriter(file)){
            out.write("{\"renderVersion\":"+json.writeValueAsString(version)+",");
            var s=status(id).settings();var n=s.narrator();
            var render=new Settings(s.durationFactor(),s.fps(),s.transitionSeconds(),s.provider(),s.preset(),profile.route(s.endpoint()),
                    new Voice(n.provider(),n.preset(),profile.route(n.endpoint())));
            out.write("\"settings\":"+json.writeValueAsString(render)+",");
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

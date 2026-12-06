package moe.pentyum.evernight.agent.astro;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import moe.pentyum.evernight.agent.media.MediaTool;
import moe.pentyum.evernight.agent.media.VisualIdentityLibrary;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionTemplate;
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
    record Settings(double durationFactor,Integer fps,double transitionSeconds,String provider,String preset,String endpoint,Voice narrator,String visualGroup){
        Settings(double factor,Integer fps,double transition,String provider,String preset,String endpoint,Voice narrator){
            this(factor,fps,transition,provider,preset,endpoint,narrator,null);
        }
        Settings(double factor,int fps,double transition){this(factor,fps,transition,null,null,null,null);}
        Settings{
            if(fps==null)fps=30;
            visualGroup=VisualIdentityLibrary.group(visualGroup);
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
                                 @JsonProperty("narrator") Voice narrator,
                                 @JsonProperty("visualGroup") String visualGroup){
            if(durationFactor==null)durationFactor=legacySpeed==null?1.0:1.0/legacySpeed;
            return new Settings(durationFactor,fps,transitionSeconds,provider,preset,endpoint,narrator,visualGroup);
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
    private static final Set<String> PENDING=Set.of("queued","rendering","cancelling");
    record Progress(String stage,int completed,int total){}
    record PublicJob(String status,long bytes,String error,Settings settings,String queuedAt,String taskId,Progress progress){}
    record Job(String status,long bytes,String error,Settings settings,String queuedAt,String taskId,long requester,Progress progress){
        PublicJob forWeb(Accounts.User user){
            boolean pending=PENDING.contains(status);
            if(pending && !user.admin() && user.id()!=requester)
                return new PublicJob("other",bytes,"",Settings.DEFAULT,null,null,null);
            var n=settings.narrator();
            var publicSettings=new Settings(settings.durationFactor(),settings.fps(),settings.transitionSeconds(),
                    settings.provider(),settings.preset(),"",new Voice(n.provider(),n.preset(),""),settings.visualGroup());
            return new PublicJob(status,bytes,error,publicSettings,queuedAt,pending?taskId:null,progress);
        }
    }
    private record Task(String runId,String id,long requester){}
    private final TransactionTemplate tx;
    private final ReplaySpeech speech;
    private final VisualIdentityLibrary portraits;
    private final ReplayFiles files;
    private final Path root,renderer,python;private final String version;
    private final JdbcTemplate db;private final JsonMapper json;private final RunJournal journal;
    ReplayVideo(Environment env,ReplayFiles files,VisualIdentityLibrary portraits,JdbcTemplate db,JsonMapper json,RunJournal journal,BuildProperties build,ReplaySpeech speech,TransactionTemplate tx)throws IOException{
        this.speech=speech;this.tx=tx;this.portraits=portraits;
        this.db=db;this.json=json;this.journal=journal;version=build.getVersion();
        this.files=files;root=files.root;
        Files.createDirectories(root,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        renderer=Path.of(env.getProperty("ASTRO_REPLAY_RENDERER","tools/render_replay.py")).toAbsolutePath();
        python=Path.of(env.getProperty("ASTRO_REPLAY_PYTHON","/usr/bin/python3"));
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_video (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, state VARCHAR(16) NOT NULL,
            bytes BIGINT NOT NULL DEFAULT 0,error_text VARCHAR(300) NOT NULL DEFAULT '',
            queued_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), render_settings JSON,billing_user BIGINT NOT NULL DEFAULT 1,
            task_id CHAR(36) CHARACTER SET ascii UNIQUE, FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
        if(db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                AND table_name='observatory_video' AND column_name='render_settings'""",Integer.class)==0){
            try{db.execute("ALTER TABLE observatory_video ADD COLUMN render_settings JSON");}
            catch(BadSqlGrammarException e){if(e.getSQLException().getErrorCode()!=1060)throw e;}
        }
        if(db.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='observatory_video' AND column_name='billing_user'",Integer.class)==0)
            db.execute("ALTER TABLE observatory_video ADD COLUMN billing_user BIGINT NOT NULL DEFAULT 1");
        if(db.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='observatory_video' AND column_name='task_id'",Integer.class)==0)
            db.execute("ALTER TABLE observatory_video ADD COLUMN task_id CHAR(36) CHARACTER SET ascii UNIQUE");
        db.update("UPDATE observatory_video SET task_id=UUID() WHERE task_id IS NULL AND state IN ('queued','rendering')");
    }
    Job status(String id){
        var jobs=db.query("SELECT state,bytes,error_text,render_settings,queued_at,task_id,billing_user FROM observatory_video WHERE run_id=?",(r,n)->{
            String settings=r.getString("render_settings");
            return new Job(r.getString("state"),files.publishedBytes(id,r.getLong("bytes")),r.getString("error_text"),
                    settings==null?Settings.LEGACY_DEFAULT:json.readValue(settings,Settings.class),r.getTimestamp("queued_at").toInstant().toString(),r.getString("task_id"),r.getLong("billing_user"),
                    progress(id,r.getString("task_id"),r.getString("state")));
        },id);
        return jobs.isEmpty()?new Job("none",0,"",Settings.DEFAULT,null,null,0,null):jobs.get(0);
    }
    Job queue(String id,boolean regenerate,Settings settings){return queue(id,regenerate,settings,journal.ownerOf(id));}
    Job queue(String id,boolean regenerate,Settings settings,long billingUser){
        if(settings!=null)settings.validate();
        var done=db.queryForList("SELECT finished FROM observatory_run WHERE id=?",Boolean.class,id);
        if(done.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"存档不存在");
        if(!done.get(0))throw WorldFactory.bad("本次运行结束后可生成完整视频");
        Job previous=status(id);
        if(PENDING.contains(previous.status())||previous.status().equals("ready")&&!regenerate)return previous;
        String values;
        try{values=json.writeValueAsString(speech.forUser(billingUser).bind(settings==null?previous.settings():settings));}
        catch(IOException e){throw new UncheckedIOException(e);}
        String taskId=UUID.randomUUID().toString();
        int inserted=db.update("INSERT IGNORE INTO observatory_video(run_id,state,billing_user,render_settings,task_id) VALUES(?,'queued',?,?,?)",id,billingUser,values,taskId);
        if(inserted==0)db.update("""
                UPDATE observatory_video SET state='queued',error_text='',queued_at=CURRENT_TIMESTAMP(6),
                billing_user=?,render_settings=?,task_id=? WHERE run_id=? AND task_id <=> ? AND state=?
                AND (state IN ('failed','cancelled') OR (state='ready' AND ?))
                """,billingUser,values,taskId,id,previous.taskId(),previous.status(),regenerate);
        return status(id);
    }
    private Path workDir(String run,String task){
        return root.resolve(UUID.fromString(run).toString()).resolve(UUID.fromString(task).toString());
    }
    private Progress progress(String run,String task,String state){
        if(task==null||!state.equals("rendering"))return null;
        var file=workDir(run,task).resolve("progress.json");
        try{return json.readValue(Files.readString(file),Progress.class);}
        catch(IOException e){return null;} // Manifest preparation precedes the first progress report.
    }
    List<Map<String,Object>> queueFor(Accounts.User user){
        return db.query("""
            SELECT v.run_id,v.task_id,v.billing_user,v.state,v.queued_at,a.username,r.agent_name
            FROM observatory_video v JOIN observatory_account a ON a.id=v.billing_user
            JOIN observatory_run r ON r.id=v.run_id
            WHERE v.state IN ('queued','rendering','cancelling')
            ORDER BY (v.state='queued'),v.queued_at,v.run_id
            """,(r,n)->{
                if(!user.admin()&&user.id()!=r.getLong("billing_user"))return Map.of("other",true);
                var item=new LinkedHashMap<String,Object>();
                String state=r.getString("state"),run=r.getString("run_id"),task=r.getString("task_id");
                item.put("taskId",task);item.put("runId",run);item.put("agentName",r.getString("agent_name"));
                item.put("username",r.getString("username"));item.put("status",state);
                item.put("queuedAt",r.getTimestamp("queued_at").toInstant().toString());
                item.put("progress",progress(run,task,state));return item;
            });
    }
    void cancel(UUID taskId,Accounts.User user){
        int updated=db.update("""
            UPDATE observatory_video SET state=CASE WHEN state='queued' THEN 'cancelled' ELSE 'cancelling' END
            WHERE task_id=? AND (billing_user=? OR ?) AND state IN ('queued','rendering')
            """,taskId.toString(),user.id(),user.admin());
        if(updated==0){
            var states=db.queryForList("SELECT state FROM observatory_video WHERE task_id=? AND (billing_user=? OR ?)",
                    String.class,taskId.toString(),user.id(),user.admin());
            if(states.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"任务不存在");
            if(!Set.of("cancelling","cancelled").contains(states.getFirst()))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"任务已结束");
        }
    }
    Path movie(String id){
        if(status(id).bytes()==0)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"视频尚未就绪");
        Path file=files.movie(id);
        if(!Files.isRegularFile(file))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"视频文件不存在");
        return file;
    }
    @Scheduled(fixedDelay=3000)
    void renderNext() throws IOException{
        try(var ch=FileChannel.open(root.resolve("worker.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=ch.tryLock()){
            if(lock==null)return;
            var tasks=db.query("""
                SELECT run_id,task_id,billing_user FROM observatory_video WHERE state IN ('queued','rendering','cancelling')
                ORDER BY (state='queued'),queued_at,run_id LIMIT 1
                """,(r,n)->new Task(r.getString(1),r.getString(2),r.getLong(3)));
            if(tasks.isEmpty())return;
            var task=tasks.getFirst();
            if(task.id()==null)return;
            Path dir=workDir(task.runId(),task.id());
            try{
                db.update("UPDATE observatory_video SET state='rendering' WHERE task_id=? AND state='queued'",task.id());
                if(!rendering(task))return;
                clean(dir);Files.createDirectories(dir);
                render(task,dir);
            }catch(InterruptedException stop){
                Thread.currentThread().interrupt(); // Keep rendering jobs eligible for recovery.
            }catch(Exception error){
                String msg=Objects.toString(error.getMessage(),"视频生成失败");
                db.update("UPDATE observatory_video SET state='failed',error_text=? WHERE task_id=? AND state='rendering'",msg.substring(0,Math.min(280,msg.length())),task.id());
            }finally{
                try{clean(dir);}finally{db.update("UPDATE observatory_video SET state='cancelled' WHERE task_id=? AND state='cancelling'",task.id());}
            }
        }
    }
    private static void clean(Path dir)throws IOException{
        if(!Files.exists(dir))return;
        try(var files=Files.walk(dir)){for(Path path:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
    }
    private boolean rendering(Task task){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM observatory_video WHERE task_id=? AND state='rendering')",Boolean.class,task.id()));
    }
    private void render(Task task,Path dir)throws IOException,InterruptedException{
        Path manifest=dir.resolve("replay.json"),partial=dir.resolve("render.mp4");
        var profile=speech.forUser(task.requester());
        writeManifest(task.runId(),manifest,profile,task);
        if(!rendering(task))return;
        var command=new ArrayList<String>();
        boolean processGroup=Files.isExecutable(Path.of("/usr/bin/setsid"))&&Files.isExecutable(Path.of("/bin/kill"));
        if(processGroup)command.add("/usr/bin/setsid");
        command.addAll(List.of(python.toString(),renderer.toString(),manifest.toString(),partial.toString()));
        var builder=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(dir.getParent().resolve("render.log").toFile());
        Path canvasModule=dir.resolve("sky-canvas.js");
        try(var in=ReplayVideo.class.getResourceAsStream("/static/sky-canvas.js")){
            Files.copy(Objects.requireNonNull(in,"Missing web sky renderer"),canvasModule);
        }
        builder.environment().put("ASTRO_SKY_MODULE",canvasModule.toString());
        try(var in=ReplayVideo.class.getResourceAsStream("/static/site-globe.js")){
            Files.copy(Objects.requireNonNull(in,"Missing site globe renderer"),dir.resolve("site-globe.js"));
        }
        builder.environment().put("ASTRO_MEDIA_COMMAND",json.writeValueAsString(mediaCommand()));
        builder.environment().put("ASTRO_VIDEO_PROGRESS_FILE",dir.resolve("progress.json").toString());
        builder.environment().put("ASTRO_AUDIO_CACHE_DIR",root.resolve("speech-cache").toString());
        builder.environment().put("ASTRO_AUDIO_CACHE_USER",Long.toString(task.requester()));
        profile.workerEnvironment(builder.environment());
        Process process=builder.start();
        try{
            while(!process.waitFor(1,TimeUnit.SECONDS))if(!rendering(task))return;
            if(process.exitValue()!=0||!Files.isRegularFile(partial)||Files.size(partial)<1024)throw new IOException("视频编码失败，详见任务日志");
            long size=Files.size(partial);
            tx.executeWithoutResult(txStatus->{
                var states=db.queryForList("SELECT state FROM observatory_video WHERE task_id=? FOR UPDATE",String.class,task.id());
                if(states.isEmpty()||!states.getFirst().equals("rendering"))return;
                try{moe.pentyum.evernight.agent.media.ReplayEncoder.publish(partial,files.movie(task.runId()));}
                catch(IOException e){throw new UncheckedIOException(e);}
                db.update("UPDATE observatory_video SET state='ready',bytes=?,error_text='' WHERE task_id=?",size,task.id());
            });
        }finally{if(process.isAlive())stopRender(process,processGroup);}
    }
    private static void stopRender(Process process,boolean group)throws IOException,InterruptedException{
        var children=process.descendants().toList();
        try{
            if(group)new ProcessBuilder("/bin/kill","-KILL","--","-"+process.pid()).start().waitFor();
        }finally{
            children.forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();
        }
        process.waitFor();
    }
    private static List<String> mediaCommand(){
        String java=Path.of(System.getProperty("java.home"),"bin","java").toString();
        String main=MediaTool.class.getName(),cp=System.getProperty("java.class.path");
        if ("file".equals(MediaTool.class.getProtectionDomain().getCodeSource().getLocation().getProtocol()))
            return List.of(java,"-cp",cp,main);
        return List.of(java,"-Dloader.main="+main,"-cp",cp,"org.springframework.boot.loader.launch.PropertiesLauncher");
    }
    record StationFrame(double t,WorldStore.Coordinates site,List<Object[]> sources){}
    private StationFrame stationFrame(WorldStore.Game game,double t,WorldStore.Coordinates site){
        var stars=journal.stationSky(game,t,site.lat(),site.lon());
        var sources=new ArrayList<Object[]>(stars.length);
        for(var star:stars){
            var d=star.details();
            Object[] point={star.ref(),star.az(),star.alt(),star.mag(),d.mag_bp(),d.mag_rp(),d.angular_diameter_arcsec()};
            if(star.starLabel()!=null){
                point=Arrays.copyOf(point,8);
                point[7]=star.starLabel();
            }
            sources.add(point);
        }
        return new StationFrame(t,site,sources);
    }
    static String observerPortraitModel(String group,String family,String model) {
        String portrait=VisualIdentityLibrary.portraitModel(family,model);
        if(portrait!=null) return portrait;
        if("deepseek".equals(family) && !VisualIdentityLibrary.DEFAULT.equals(group)) return "deepseek-pro";
        if("gemma".equals(family) || "meta".equals(family)) return family;
        return null;
    }

    void writeManifest(String id,Path file)throws IOException{writeManifest(id,file,speech,null);}
    private void writeManifest(String id,Path file,ReplaySpeech profile,Task task)throws IOException{
        var archive=journal.godView(id);
        var game=journal.gameForRun(id);
        var site=new WorldStore.Coordinates(game.rule().lat(),game.rule().lon());
        try(var out=json.createGenerator(file,tools.jackson.core.JsonEncoding.UTF8)){
            out.writeStartObject();
            out.writeStringProperty("renderVersion",version);
            var s=status(id).settings();var n=s.narrator();
            var render=new Settings(s.durationFactor(),s.fps(),s.transitionSeconds(),s.provider(),s.preset(),profile.route(s.endpoint()),
                    new Voice(n.provider(),n.preset(),profile.route(n.endpoint())),s.visualGroup());
            out.writePOJOProperty("settings",render);
            out.writePOJOProperty("speechCacheIdentities",Map.of("observer",profile.cacheIdentity(s.observer(),s.durationFactor()),
                    "narrator",profile.cacheIdentity(n,s.durationFactor())));
            for(String k:List.of("gameVersion","agentName","harness","model","modelFamily","stationRule","worldTitle","stationName"))
                out.writePOJOProperty(k,archive.state().get(k));
            if(archive.state().containsKey("siteFilm")){
                out.writePOJOProperty("siteFilm",archive.state().get("siteFilm"));
                var seeingMap=Seeing.surfaceMap(game);
                if(seeingMap!=null)out.writePOJOProperty("seeingMap",seeingMap);
            }
            var opening=stationFrame(game,0,site);
            out.writePOJOProperty("openingSky",opening);
            var model=observerPortraitModel(s.visualGroup(),(String)archive.state().get("modelFamily"),(String)archive.state().get("model"));
            if(model!=null){
                String ref=portraits.resolve(s.visualGroup(),model);
                var portrait=portraits.image(ref);
                if(portrait.exists()){
                    out.writeStringProperty("observerPortraitRef",ref);
                    out.writePOJOProperty("observerPortrait",portrait.getContentAsByteArray());
                }
            }
            out.writeArrayPropertyStart("steps");
            long lastCheck=System.nanoTime();
            for(var step:archive.events()){
                if(task!=null&&System.nanoTime()-lastCheck>=TimeUnit.MILLISECONDS.toNanos(500)){
                    if(!rendering(task))throw new java.util.concurrent.CancellationException();
                    lastCheck=System.nanoTime();
                }
                out.writeStartObject();
                ObjectNode node=json.valueToTree(step);
                node.remove("sourceIp");
                for(var property:node.properties())out.writePOJOProperty(property.getKey(),property.getValue());
                if(step.type().equals("observation")){
                    if(step.charge()==null||step.charge().activity().equals("survey")){
                        var end=new WorldStore.Coordinates(step.lat(),step.lon());
                        var journey=ReplayJourney.between(site,end,step.move(),game.world().station().surface());
                        site=end;
                        if(journey!=null)writeJourney(out,game,step.t(),journey,opening,task);
                    }
                    out.writePOJOProperty("stars",journal.frame(id,step.step(),game.world()));
                }
                out.writeEndObject();
            }
            out.writeEndArray();out.writeEndObject();
        }
    }
    private void writeJourney(tools.jackson.core.JsonGenerator out,WorldStore.Game game,double t,ReplayJourney journey,
                              StationFrame opening,Task task){
        out.writeName("journey").writeStartObject();
        out.writeNumberProperty("angle",journey.travelAngle());
        out.writeNumberProperty("endPhase",journey.finalPhase());
        out.writeNumberProperty("bearing",journey.bearing());
        if(!journey.track().shape().spherical())out.writePOJOProperty("surfaceTrack",journey.track());
        out.writeArrayPropertyStart("samples");
        for(double phase:journey.phases()){
            if(task!=null&&!rendering(task))throw new java.util.concurrent.CancellationException();
            var at=journey.site(phase);
            var frame=t==0&&at.equals(opening.site())?opening:stationFrame(game,t,at);
            out.writeStartObject().writeNumberProperty("phase",phase).writePOJOProperty("sky",frame).writeEndObject();
        }
        out.writeEndArray();out.writeEndObject();
    }
}

package moe.pentyum.evernight.agent.astro;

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
        Voice observer(){return new Voice(provider,preset,endpoint);}
        static final Settings DEFAULT=new Settings(1,30,0.85);
        void validate(){
            if(!Double.isFinite(durationFactor)||durationFactor<0.5||durationFactor>2)throw Validation.bad("配音时长倍率须在 0.5 至 2 倍之间");
            if(!Set.of(15,20,30).contains(fps))throw Validation.bad("帧率须为 15、20 或 30 fps");
            if(!Double.isFinite(transitionSeconds)||transitionSeconds<0.25||transitionSeconds>2)throw Validation.bad("转场时长须在 0.25 至 2 秒之间");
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
    record Task(String runId,String id,long requester,boolean match){
        String table(){return match?"observatory_match_video":"observatory_video";}
    }
    private final RunArchives archives;
    private final TransactionTemplate tx;
    private final ReplaySpeech speech;
    private final VisualIdentityLibrary portraits;
    private final ReplayFiles files;
    private final Path root,renderer,python;private final String version;
    private final long stallTimeoutNanos;
    private final boolean workerEnabled;
    private long nextCleanup;
    private final JdbcTemplate db;private final JsonMapper json;private final RunJournal journal;
    ReplayVideo(Environment env,ReplayFiles files,VisualIdentityLibrary portraits,JdbcTemplate db,JsonMapper json,RunJournal journal,BuildProperties build,ReplaySpeech speech,TransactionTemplate tx,RunArchives archives)throws IOException{
        this.archives=archives;
        workerEnabled=env.getProperty("ASTRO_REPLAY_WORKER",Boolean.class,true);
        long stallSeconds=env.getProperty("ASTRO_REPLAY_STALL_SECONDS",Long.class,1800L);
        if(stallSeconds<=0)throw new IllegalArgumentException("ASTRO_REPLAY_STALL_SECONDS 须为正数");
        stallTimeoutNanos=TimeUnit.SECONDS.toNanos(stallSeconds);
        this.speech=speech;this.tx=tx;this.portraits=portraits;
        this.db=db;this.json=json;this.journal=journal;version=build.getVersion();
        this.files=files;root=files.root;
        Files.createDirectories(root,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        renderer=Path.of(env.getProperty("ASTRO_REPLAY_RENDERER","tools/render_replay.py")).toAbsolutePath();
        python=Path.of(env.getProperty("ASTRO_REPLAY_PYTHON","/usr/bin/python3"));

    }
    Job status(String id){
        var jobs=db.query("""
                SELECT v.*,p.task_id AS movieVersion FROM observatory_video_queue v
                LEFT JOIN observatory_publication p ON p.run_id=v.run_id WHERE v.run_id=?""",(r,n)->{
            String settings=r.getString("render_settings");
            return new Job(r.getString("state"),files.publishedBytes(id,r.getString("movieVersion"),r.getLong("bytes")),r.getString("error_text"),
                    json.readValue(settings,Settings.class),r.getTimestamp("queued_at").toInstant().toString(),r.getString("task_id"),r.getLong("billing_user"),
                    progress(id,r.getString("task_id"),r.getString("state")));
        },id);
        return jobs.isEmpty()?new Job("none",0,"",Settings.DEFAULT,null,null,0,null):jobs.get(0);
    }
    Job queue(String id,boolean regenerate,Settings settings){return queue(id,regenerate,settings,journal.ownerOf(id));}
    Job queue(String id,boolean regenerate,Settings settings,long billingUser){
        if(settings!=null)settings.validate();
        boolean match=archives.isMatch(id);
        if(!match && archives.matchOf(id)!=null)throw Validation.bad("请在整局 PvP 存档中生成合片");
        String table=match?"observatory_match_video":"observatory_video";
        var done=match?List.of(archives.closed(id)):db.queryForList("SELECT finished FROM observatory_run WHERE id=?",Boolean.class,id);
        if(done.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"存档不存在");
        if(!done.get(0))throw Validation.bad(match?"整局 PvP 结束后可生成合片":"本次运行结束后可生成完整视频");
        if(match && !Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM observatory_game g JOIN observatory_run r USING(owner_hash) WHERE g.id=?)""",Boolean.class,id)))
            throw Validation.bad("本局没有可生成视频的参赛记录");
        Job previous=status(id);
        if(PENDING.contains(previous.status())||previous.status().equals("ready")&&!regenerate)return previous;
        String values;
        try{values=json.writeValueAsString(speech.forUser(billingUser).bind(settings==null?previous.settings():settings));}
        catch(IOException e){throw new UncheckedIOException(e);}
        String taskId=UUID.randomUUID().toString();
        int inserted=db.update("INSERT IGNORE INTO "+table+"(run_id,state,billing_user,render_settings,task_id) VALUES(?,'queued',?,?,?)",id,billingUser,values,taskId);
        if(inserted==0)db.update("""
                UPDATE %s SET state='queued',error_text='',queued_at=CURRENT_TIMESTAMP(6),
                billing_user=?,render_settings=?,task_id=? WHERE run_id=? AND task_id <=> ? AND state=?
                AND (state IN ('failed','cancelled') OR (state='ready' AND ?))
                """.formatted(table),billingUser,values,taskId,id,previous.taskId(),previous.status(),regenerate);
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
            SELECT v.run_id,v.task_id,v.billing_user,v.state,v.queued_at,a.username,COALESCE(r.agent_name,'天文台经营 PvP') AS agent_name
            FROM observatory_video_queue v JOIN observatory_account a ON a.id=v.billing_user
            LEFT JOIN observatory_run r ON r.id=v.run_id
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
        var targets=db.queryForList("SELECT match_video FROM observatory_video_queue WHERE task_id=? AND (billing_user=? OR ?)",Integer.class,taskId.toString(),user.id(),user.admin());
        if(targets.isEmpty())throw Accounts.missing();
        String table=targets.getFirst()==1?"observatory_match_video":"observatory_video";
        int updated=db.update("""
            UPDATE %s SET state=CASE WHEN state='queued' THEN 'cancelled' ELSE 'cancelling' END
            WHERE task_id=? AND (billing_user=? OR ?) AND state IN ('queued','rendering')
            """.formatted(table),taskId.toString(),user.id(),user.admin());
        if(updated==0){
            var states=db.queryForList("SELECT state FROM "+table+" WHERE task_id=? AND (billing_user=? OR ?)",
                    String.class,taskId.toString(),user.id(),user.admin());
            if(states.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"任务不存在");
            if(!Set.of("cancelling","cancelled").contains(states.getFirst()))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"任务已结束");
        }
    }
    Path movie(String id){
        var published=db.query("""
                SELECT p.task_id FROM observatory_video_queue v
                LEFT JOIN observatory_publication p ON p.run_id=v.run_id WHERE v.run_id=? AND v.bytes>0""",
                (rs,n)->files.movie(id,rs.getString(1)),id);
        if(published.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"视频尚未就绪");
        Path file=published.getFirst();
        if(!Files.isRegularFile(file))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"视频文件不存在");
        return file;
    }
    @Scheduled(fixedDelay=3000)
    void renderNext() throws IOException{
        if(!workerEnabled)return;
        try(var ch=FileChannel.open(root.resolve("worker.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=ch.tryLock()){
            if(lock==null)return;
            var tasks=db.query("""
                SELECT run_id,task_id,billing_user,match_video FROM observatory_video_queue WHERE state IN ('queued','rendering','cancelling')
                ORDER BY (state='queued'),queued_at,run_id LIMIT 1
                """,(r,n)->new Task(r.getString(1),r.getString(2),r.getLong(3),r.getBoolean(4)));
            if(tasks.isEmpty()){
                if(System.currentTimeMillis()>=nextCleanup){
                    nextCleanup=System.currentTimeMillis()+TimeUnit.HOURS.toMillis(1);
                    files.cleanVersions(db.queryForList("SELECT task_id FROM observatory_publication",String.class));
                }
                return;
            }
            var task=tasks.getFirst();
            if(task.id()==null)return;
            Path dir=workDir(task.runId(),task.id());
            try{
                db.update("UPDATE "+task.table()+" SET state='rendering' WHERE task_id=? AND state='queued'",task.id());
                if(!rendering(task))return;
                clean(dir);Files.createDirectories(dir);
                render(task,dir);
            }catch(InterruptedException stop){
                Thread.currentThread().interrupt(); // Keep rendering jobs eligible for recovery.
            }catch(Exception error){
                String msg=Objects.toString(error.getMessage(),"视频生成失败");
                db.update("UPDATE "+task.table()+" SET state='failed',error_text=? WHERE task_id=? AND state='rendering'",msg.substring(0,Math.min(280,msg.length())),task.id());
            }finally{
                try{clean(dir);}finally{db.update("UPDATE "+task.table()+" SET state='cancelled' WHERE task_id=? AND state='cancelling'",task.id());}
            }
        }
    }
    private static void clean(Path dir)throws IOException{
        if(!Files.exists(dir))return;
        try(var files=Files.walk(dir)){for(Path path:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
    }
    private boolean rendering(Task task){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM "+task.table()+" WHERE task_id=? AND state='rendering')",Boolean.class,task.id()));
    }
    private void render(Task task,Path dir)throws IOException,InterruptedException{
        Path manifest=dir.resolve("replay.json"),partial=dir.resolve("render.mp4");
        var profile=speech.forUser(task.requester());
        var preparation=java.util.concurrent.Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
        try{
            var prepared=preparation.submit(()->{writeManifest(task.runId(),manifest,profile,task);return true;});
            try{
                prepared.get(stallTimeoutNanos,TimeUnit.NANOSECONDS);
            }catch(java.util.concurrent.TimeoutException e){
                throw new IOException("视频清单准备超时",e);
            }catch(java.util.concurrent.ExecutionException e){
                throw new IOException("视频清单准备失败",e.getCause());
            }finally{prepared.cancel(true);}
        }finally{preparation.shutdownNow();}
        if(!rendering(task))return;
        var command=new ArrayList<String>();
        boolean processGroup=Files.isExecutable(Path.of("/usr/bin/setsid"))&&Files.isExecutable(Path.of("/bin/kill"));
        if(processGroup)command.add("/usr/bin/setsid");
        command.addAll(List.of(python.toString(),renderer.toString(),manifest.toString(),partial.toString()));
        var builder=WorkerProcess.create(command).redirectErrorStream(true).redirectOutput(dir.getParent().resolve("render.log").toFile());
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
            var watchdog=new RenderWatchdog(stallTimeoutNanos,System.nanoTime());
            while(!process.waitFor(1,TimeUnit.SECONDS)){
                if(!rendering(task))return;
                watchdog.check(progress(task.runId(),task.id(),"rendering"),System.nanoTime());
            }
            if(process.exitValue()!=0||!Files.isRegularFile(partial)||Files.size(partial)<1024)throw new IOException("视频编码失败，详见任务日志");
            publish(task,partial);
        }finally{if(process.isAlive())stopRender(process,processGroup);}
    }
    void publish(Task task,Path partial)throws IOException{
        long size=Files.size(partial);
        tx.executeWithoutResult(txStatus->{
            var states=db.queryForList("SELECT state FROM "+task.table()+" WHERE task_id=? AND run_id=? FOR UPDATE",
                    String.class,task.id(),task.runId());
            if(states.isEmpty()||!states.getFirst().equals("rendering"))return;
            // Keep the old file readable. A rollback leaves only an unreferenced candidate.
            Path candidate=files.movie(task.runId(),task.id());
            try{
                Files.createDirectories(candidate.getParent());
                moe.pentyum.evernight.agent.media.ReplayEncoder.publish(partial,candidate);
            }
            catch(IOException e){throw new UncheckedIOException(e);}
            db.update("""
                    INSERT INTO observatory_publication(run_id,task_id) VALUES(?,?) AS fresh
                    ON DUPLICATE KEY UPDATE task_id=fresh.task_id,published_at=CURRENT_TIMESTAMP(6)""",task.runId(),task.id());
            db.update("UPDATE "+task.table()+" SET state='ready',bytes=?,error_text='' WHERE task_id=?",size,task.id());
        });
    }

    private static void stopRender(Process process,boolean group)throws IOException,InterruptedException{
        var children=process.descendants().toList();
        try{
            if(group)WorkerProcess.create("/bin/kill","-KILL","--","-"+process.pid()).start().waitFor();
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
    record StationFrame(double t,ObservationWorld.Coordinates site,List<Object[]> sources){}
    private StationFrame stationFrame(ObservationWorld.Game game,double t,ObservationWorld.Coordinates site){
        var stars=archives.stationSky(game,t,site.lat(),site.lon());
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
        boolean match=archives.isMatch(id);
        var archive=match?archives.match(id,null):archives.archive(id);
        @SuppressWarnings("unchecked")
        Map<String,Map<String,Object>> participants=match?(Map<String,Map<String,Object>>)archive.get("participants"):Map.of();
        var game=journal.gameForRun(match?participants.keySet().iterator().next():id);
        var start=new ObservationWorld.Coordinates(game.rule().lat(),game.rule().lon());
        var film=(SiteFilm)archive.get("siteFilm");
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
                out.writePOJOProperty(k,archive.get(k));
            if(archive.containsKey("siteFilm")){
                out.writePOJOProperty("siteFilm",archive.get("siteFilm"));
                if(game.rule().daylightThreshold()!=null){
                    out.writeObjectPropertyStart("daylightMaps");
                    var epochs=new LinkedHashSet<Double>();
                    for(var moment:film.moments())epochs.add(moment.illumination().brightnessEpoch());
                    for(double epoch:epochs){
                        if(task!=null&&(Thread.currentThread().isInterrupted()||!rendering(task)))throw new java.util.concurrent.CancellationException();
                        out.writePOJOProperty(Double.toString(epoch),archives.daylightMap(game,epoch));
                    }
                    out.writeEndObject();
                }
                var atmosphere=Seeing.atmosphere(game);
                if(atmosphere!=null)out.writePOJOProperty("atmosphere",atmosphere);
                var seeingMap=atmosphere!=null && atmosphere.present()?Seeing.surfaceMap(game):null;
                if(seeingMap!=null)out.writePOJOProperty("seeingMap",seeingMap);
            }
            var opening=stationFrame(game,0,start);
            out.writePOJOProperty("openingSky",opening);
            if(match){
                out.writeObjectPropertyStart("participants");
                for(var entry:participants.entrySet()){
                    out.writeObjectPropertyStart(entry.getKey());
                    var actor=entry.getValue();
                    for(String key:List.of("agentName","model","modelFamily","harness","playerNumber"))out.writePOJOProperty(key,actor.get(key));
                    writePortrait(out,s.visualGroup(),actor);out.writeEndObject();
                }
                out.writeEndObject();
            }else writePortrait(out,s.visualGroup(),archive);
            out.writeArrayPropertyStart("steps");
            long lastCheck=System.nanoTime();
            for(var row:(List<?>)archive.get("steps")){
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                if(task!=null&&System.nanoTime()-lastCheck>=TimeUnit.MILLISECONDS.toNanos(500)){
                    if(!rendering(task))throw new java.util.concurrent.CancellationException();
                    lastCheck=System.nanoTime();
                }
                out.writeStartObject();
                ObjectNode node=row instanceof ObjectNode object?object:json.valueToTree(row);
                node.remove("sourceIp");
                for(var property:node.properties())out.writePOJOProperty(property.getKey(),property.getValue());
                if("observation".equals(node.path("type").asString())){
                    String run=match?node.path("runId").asString():id;
                    int local=node.path(match?"runStep":"step").asInt();
                    var journey=film.journeys().get(node.path("step").asInt());
                    if(journey!=null)writeJourney(out,game,node.path("t").asDouble(),journey,opening,task);
                    if(game.rule().imaging()){
                        var info=journal.savedReply(run,local).observation().image();
                        if(info==null)throw new IOException("第 "+local+" 步缺少存档图像");
                        out.writePOJOProperty("image",ReplayImage.from(info,ImageStore.read(db,run,local,info)));
                    }
                    out.writePOJOProperty("stars",archives.frame(run,local,game.world()));
                }
                out.writeEndObject();
            }
            out.writeEndArray();out.writeEndObject();
        }
    }
    private void writePortrait(tools.jackson.core.JsonGenerator out,String group,Map<String,Object> actor)throws IOException{
        var model=observerPortraitModel(group,(String)actor.get("modelFamily"),(String)actor.get("model"));
        if(model==null)return;
        String ref=portraits.resolve(group,model);var portrait=portraits.image(ref);
        if(portrait.exists()){
            out.writeStringProperty("observerPortraitRef",ref);out.writePOJOProperty("observerPortrait",portrait.getContentAsByteArray());
        }
    }
    private void writeJourney(tools.jackson.core.JsonGenerator out,ObservationWorld.Game game,double t,ReplayJourney journey,
                              StationFrame opening,Task task){
        out.writeName("journey").writeStartObject();
        out.writeNumberProperty("angle",journey.travelAngle());
        out.writeNumberProperty("endPhase",journey.finalPhase());
        out.writeNumberProperty("bearing",journey.bearing());
        if(!journey.track().shape().spherical())out.writePOJOProperty("surfaceTrack",journey.track());
        out.writeArrayPropertyStart("samples");
        for(double phase:journey.phases()){
            if(task!=null&&(Thread.currentThread().isInterrupted()||!rendering(task)))throw new java.util.concurrent.CancellationException();
            var at=journey.site(phase);
            var frame=t==0&&at.equals(opening.site())?opening:stationFrame(game,t,at);
            out.writeStartObject().writeNumberProperty("phase",phase).writePOJOProperty("sky",frame).writeEndObject();
        }
        out.writeEndArray();out.writeEndObject();
    }
}

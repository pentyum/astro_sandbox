package moe.pentyum.evernight.agent.astro;

import static moe.pentyum.evernight.agent.astro.Measurement.*;
import static moe.pentyum.evernight.agent.astro.Validation.required;
import static moe.pentyum.evernight.agent.astro.Digests.hash;

import java.math.BigDecimal;
import java.security.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import moe.pentyum.evernight.agent.astro.CatalogDetector.Band;
import static moe.pentyum.evernight.agent.astro.RunProtocol.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@Service
@org.springframework.context.annotation.DependsOn("journalSchema")
final class RunJournal {
    record Registration(String name,String harness,String model){}
    record RunIdentity(String agentName,String model,String harness){}
    record Entry(String id,byte[] world,String name,String harness,String model,int steps,boolean finished){}
    private final JdbcTemplate db;private final JsonMapper json;private final TransactionTemplate tx;
    private final WorldStore store;
    private final org.springframework.context.ApplicationEventPublisher publisher;
    private final RunSubmissionLocks submissions;
    private final ObservationEngine exposures;
    private final PvpStore pvp;
    private final ObservationHistory history;
    RunJournal(PvpStore pvp,JdbcTemplate db,JsonMapper json,TransactionTemplate tx,WorldStore store,ObservationEngine exposures,org.springframework.context.ApplicationEventPublisher publisher,org.springframework.core.env.Environment env){
        submissions=new RunSubmissionLocks(env.getProperty("ASTRO_EXPOSURE_WORKERS",Integer.class,2),
                env.getProperty("ASTRO_SUBMISSION_WAIT_SECONDS",Long.class,45L));
        this.exposures=exposures;
        this.history=new ObservationHistory(db,json);
        this.publisher=publisher;
        this.pvp=pvp;this.db=db;this.json=json;this.tx=tx;this.store=store;
    }
    record Cost(BigDecimal seconds,Double elapsed,BigDecimal spent){
        void putInto(Map<String,Object> fields){
            fields.put("totalExposureSeconds",seconds);
            fields.put("elapsedObservationSeconds",elapsed);
            if(spent!=null)fields.put("totalSpent",spent);
        }
    }
    Cost cost(String run){
        return db.queryForObject("SELECT totalExposureSeconds,elapsedObservationSeconds,totalSpent FROM observatory_exposure_metric WHERE run_id=?",
                (rs,n)->new Cost(rs.getBigDecimal(1),rs.getObject(2,Double.class),rs.getBigDecimal(3)),run);
    }
    private static ResponseStatusException unauthorized(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"需要对应的 Agent 密钥");}
    Map<String,Object> register(byte[] owner,Accounts.Agent agent,String sourceIp,Registration req){
        return register(owner,agent,sourceIp,req,null);
    }
    Map<String,Object> register(byte[] owner,Accounts.Agent agent,String sourceIp,Registration req,String retry){
        String name=identity(req.name(),"Agent 名称",80);
        String harness=identity(req.harness(),"harness（运行框架）",160);
        String model=identity(req.model(),"模型名",160);
        var rule=store.runWorld(owner).rule();
        validateRetryKey(retry);
        byte[] input = hash(HexFormat.of().formatHex(owner) + "/" + json.writeValueAsString(req));
        String id=tx.execute(ignored->{
            String lock=retry==null?" FOR SHARE":" FOR UPDATE";
            if(agent.keyId()==null||db.queryForList("SELECT id FROM observatory_api_key WHERE id=? AND user_id=?"+lock,String.class,agent.keyId(),agent.userId()).isEmpty())throw unauthorized();
            if(retry!=null){
                var saved=db.queryForList("SELECT run_id,input_hash FROM observatory_registration WHERE key_id=? AND retry_key=?",agent.keyId(),retry);
                if(!saved.isEmpty()){
                    verifyInput(input,(byte[])saved.getFirst().get("input_hash"));
                    return (String)saved.getFirst().get("run_id");
                }
            }
            boolean competitive=rule.management()!=null && rule.management().competitive();
            if(competitive)pvp.checkJoin(owner,agent.keyId());
            store.requireOpen(owner);
            String run=UUID.randomUUID().toString();
            db.update("INSERT INTO observatory_run(id,owner_hash,agent_name) VALUES(?,?,?)",run,owner,name);
            db.update("INSERT INTO observatory_totals(run_id,seconds_total,latest,spent,observations) VALUES(?,0,?,?,0)",
                    run,rule.timeForwardOnly()?0d:null,rule.management()==null?null:BigDecimal.ZERO);
            db.update("INSERT INTO observatory_run_account(run_id,user_id,key_id) VALUES(?,?,?)",run,agent.userId(),agent.keyId());
            db.update("INSERT INTO observatory_run_identity(run_id,harness,model,registration_ip) VALUES(?,?,?,?)",run,harness,model,sourceIp);
            if(competitive)pvp.join(owner,run,name);
            if(retry!=null)db.update("INSERT INTO observatory_registration(key_id,retry_key,input_hash,run_id) VALUES(?,?,?,?)",agent.keyId(),retry,input,run);
            return run;
        });
        var publicRule=rule.forAgent();
        var registered=new LinkedHashMap<String,Object>(Map.of("runId",id,"name",name,"harness",harness,"model",model,"stationRule",publicRule,
                "rulebook",AgentRulebook.read(publicRule,"overview")));
        if(rule.management()!=null)registered.put("operations",ObservatoryBusiness.State.initial(rule).view(rule.management(),BigDecimal.ZERO));
        if(rule.management()!=null && rule.management().competitive())registered.put("archiveId",pvp.gameOf(id));
        new Cost(BigDecimal.ZERO,rule.timeForwardOnly()?0d:null,rule.management()==null?null:BigDecimal.ZERO).putInto(registered);
        return registered;
    }
    private Entry entry(String id,boolean lock){
        return findEntry(id,lock).orElseThrow(RunJournal::unauthorized);
    }
    private Optional<Entry> findEntry(String id,boolean lock){
        return db.query("SELECT id,owner_hash,agent_name,harness,model,step_count,finished FROM observatory_run JOIN observatory_run_identity ON run_id=id WHERE id=?"+(lock?" FOR UPDATE":""),
                (r,n)->new Entry(r.getString(1),r.getBytes(2),r.getString(3),r.getString(4),r.getString(5),r.getInt(6),r.getBoolean(7)),id).stream().findFirst();
    }
    ObservatoryBusiness.State businessState(String run,ObservationWorld.StationRule rule){
        var rows=db.queryForList("SELECT state FROM observatory_business WHERE run_id=?",String.class,run);
        return rows.isEmpty()?ObservatoryBusiness.State.initial(rule):json.readValue(rows.getFirst(),ObservatoryBusiness.State.class);
    }
    ObservatoryBusiness.SurveyPoint surveyPoint(String run,int step){
        var rows=db.queryForList("SELECT event FROM observatory_step WHERE run_id=? AND step_no=? AND kind='observation'",String.class,run,step);
        var event=rows.isEmpty()?null:json.readValue(rows.getFirst(),Event.class);
        if(event==null||event.charge()==null||!"survey".equals(event.charge().activity()))
            throw Validation.bad("surveyStep 必须是本次运行已成功的便携勘测步骤");
        return new ObservatoryBusiness.SurveyPoint(new ObservationWorld.Coordinates(event.lat(),event.lon()),
                Boolean.TRUE.equals(event.siteHidden()),ObservatoryBusiness.shutterEnd(event.t(),event.exposureSeconds()));
    }
    Map<String,Object> status(String runId){
        return tx.execute(ignored->{
            Entry e=entry(runId,false);var cost=cost(e.id);var rule=store.runWorld(e.world).rule();
            var status=new LinkedHashMap<String,Object>(Map.of("runId",e.id,"name",e.name,"harness",e.harness,"model",e.model,"steps",e.steps,"status",e.finished?"finished":"active","stationRule",rule.forAgent()));
            if(rule.management()!=null&&rule.management().competitive())status.put("archiveId",pvp.gameOf(runId));
            putOperations(status,runId,rule,cost);
            cost.putInto(status);return status;
        });
    }
    void putOperations(Map<String,Object> result,String id,ObservationWorld.StationRule rule,Cost cost){
        var cfg=rule.management();
        if(cfg==null)return;
        var summary=businessState(id,rule).view(cfg,cost.spent);
        if(cfg.competitive()){
            var room=pvp.require(pvp.gameOf(id),false);
            var funds=PvpLedger.finances(room,id,cfg);
            result.put("pvpFunds",funds);
            summary=new ObservatoryBusiness.Summary(summary.fundingMode(),(BigDecimal)funds.get("available"),cost.spent,
                    room.players.get(id).seenAt,summary.surveyStep(),summary.surveyAvailableAt(),summary.surveyLat(),summary.surveyLon(),summary.sites());
        }
        result.put("operations",summary);
    }
    ObservationWorld.Game gameForRun(String run){return store.runWorld(entry(run,false).world());}
    boolean privateLiveRun(String run){return pvp.ongoingRun(run);}
    boolean matchParticipant(String id,long uid){
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM observatory_pvp p JOIN observatory_game g ON g.id=p.game_id
             JOIN observatory_run r USING(owner_hash) JOIN observatory_run_account a ON a.run_id=r.id
             WHERE p.game_id=? AND a.user_id=?)""",Boolean.class,id,uid));
    }
    long ownerOf(String id){
        return db.queryForList("SELECT user_id FROM observatory_run_account WHERE run_id=?",Long.class,id).stream().findFirst().orElseThrow(Accounts::missing);
    }
    String agentRun(Accounts.Agent agent,String id){
        if(id==null||!id.matches("[0-9a-f-]{36}")||db.queryForObject("SELECT COUNT(*) FROM observatory_run_account WHERE run_id=? AND user_id=? AND key_id=?",Integer.class,id,agent.userId(),agent.keyId())!=1)
            throw Accounts.missing();
        return id;
    }
    void requireFinalReport(String id){
        if(!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM observatory_step WHERE run_id=? AND kind='final')",Boolean.class,id)))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"提交最终结论后才能上传审计 ZIP");
    }
    byte[] gameOwner(UUID game){return store.room(game.toString(),false).owner();}
    Capture latest(String runId){
        Entry e=entry(runId,false);
        var rows=db.queryForList("SELECT response FROM observatory_step WHERE run_id=? AND kind='observation' ORDER BY step_no DESC LIMIT 1",byte[].class,e.id);
        if(rows.isEmpty())throw Validation.bad("本次运行尚无已完成的曝光");
        return history.unpack(rows.get(0),Reply.class).observation();
    }
    private static String identity(String value,String label,int limit){
        String clean=required(value,label,limit);
        if(clean.chars().anyMatch(Character::isISOControl))throw Validation.bad(label+" 应为单行文本");
        return clean;
    }
    private static String text(String v,String field){return v==null||v.isBlank()?"":required(v,field,5000);}
    Reply savedReply(String id,int step){return history.savedReply(id,step);}
    <T> T unpack(byte[] bytes,Class<T> type){return history.unpack(bytes,type);}
    byte[] zip(Object value){return history.zip(value);}

    private static void validateRetryKey(String key){
        if(key!=null&&!key.matches("[A-Za-z0-9._-]{1,96}"))throw Validation.bad("Idempotency-Key 格式无效");
    }
    private static void verifyInput(byte[] input,byte[] previous){
        if(!MessageDigest.isEqual(input,previous))throw new ResponseStatusException(HttpStatus.CONFLICT,"此重试编号已用于另一个操作");
    }
    Reply submit(String runId,String sourceIp,String retry,Action request){
        validateRetryKey(retry);
        var kind=StepKind.parse(request.type());
        return submissions.withRun(runId,kind==StepKind.OBSERVATION,()->submitSerial(runId,sourceIp,retry,request,kind));
    }
    private Reply submitSerial(String runId,String sourceIp,String retry,Action request,StepKind kind){
        byte[] input=hash(json.writeValueAsString(request));
        while(true){
            // All planning reads share a consistent snapshot. Release the connection before computing the sky.
            var snapshot=tx.execute(s->{
                Entry run=entry(runId,false);
                Reply replay=previousReply(runId,retry,input);
                return replay==null ? new Submission(run,plan(run,sourceIp,request,kind,null,null),null)
                                    : new Submission(run,null,replay);
            });
            if(snapshot.replay()!=null)return snapshot.replay();
            PreparedStep prepared=snapshot.prepare().get();
            boolean committed=tx.execute(s->{
                Entry current=entry(runId,true);
                if(current.steps!=snapshot.run.steps || current.finished!=snapshot.run.finished)return false;
                if(prepared.business()!=null)db.update("INSERT INTO observatory_business(run_id,state) VALUES(?,?) ON DUPLICATE KEY UPDATE state=?",
                        runId,prepared.business(),prepared.business());
                persist(runId,prepared,retry,input);
                return true;
            });
            if(committed)return prepared.reply();
            // Another request advanced or closed the run. Re-evaluate its rules and idempotency key.
        }
    }
    private record Submission(Entry run,java.util.function.Supplier<PreparedStep> prepare,Reply replay){}
    record PreparedStep(Event event,Reply reply,byte[] response,byte[] sky,String business,byte[] fits){}
    private Reply previousReply(String run,String retry,byte[] input){
        if(retry==null)return null;
        var rows=db.queryForList("SELECT input_hash,response FROM observatory_step WHERE run_id=? AND retry_key=?",run,retry);
        if(rows.isEmpty())return null;
        verifyInput(input,(byte[])rows.getFirst().get("input_hash"));
        return history.unpack((byte[])rows.getFirst().get("response"),Reply.class);
    }
    private java.util.function.Supplier<PreparedStep> plan(Entry run,String sourceIp,Action a,StepKind kind,ObservatoryBusiness.Plan scheduled,Double matchTime){
        if(run.finished)throw new ResponseStatusException(HttpStatus.CONFLICT,"这次 Agent 运行已结束");
        String type=kind.wireName();
        boolean observing=kind==StepKind.OBSERVATION,facility=kind.facility();
        String thought=observing||facility?required(a.thought(),"当前假设或观测目的",5000):text(a.thought(),"当前假设");
        String reason=observing||facility?required(a.reason(),"选择理由",5000):text(a.reason(),"理由");
        String statement=observing||facility?text(a.text(),"备注"):required(a.text(),"记录内容",5000);
        if(!observing&&(!facility&&a.t()!=null||a.lat()!=null||a.lon()!=null||a.az()!=null||a.alt()!=null||a.radius()!=null||a.mag()!=null||a.move()!=null||a.band()!=null||a.exposureSeconds()!=null))
            throw Validation.bad("设置时刻、站点、天区、波段或曝光时间请提交 observation 步骤");
        var game=store.runWorld(run.world);var rule=game.rule();
        if(matchTime==null && rule.management()!=null && rule.management().competitive())
            throw Validation.bad("竞技局请在行动阶段使用 /api/agent/pvp 提交指令");
        if(a.surveyStep()!=null&&!"build_site".equals(type))throw Validation.bad("只有建站可指定 surveyStep");
        if((facility||a.siteId()!=null||a.telescope()!=null)&&(rule.management()==null||!observing&&!facility))
            throw Validation.bad("台址和设备参数仅适用于经营模式的观测、建站和换机");
        ObservatoryBusiness.Plan plan=scheduled;
        var previousCost=cost(run.id);
        if(plan==null&&rule.management()!=null&&(observing||facility))
            plan=ObservatoryBusiness.plan(rule,businessState(run.id,rule),previousCost.spent,kind,a,run.steps+1,game.world().station().surface(),
                    a.surveyStep()==null?null:surveyPoint(run.id,a.surveyStep()));
        Event last=history.last(run.id);
        var previous=last==null?new ObservationWorld.Coordinates(rule.lat(),rule.lon()):new ObservationWorld.Coordinates(last.lat(),last.lon());
        boolean hidden=last==null?!rule.revealStartCoordinates():Boolean.TRUE.equals(last.siteHidden());
        var station=plan==null?rule.nextSite(previous,hidden,a.lat(),a.lon(),a.move(),game.world().station().surface()):plan.location();
        if(plan!=null)hidden=plan.hidden();
        else if(a.lat()!=null&&a.lon()!=null)hidden=false;
        double currentTime=last==null?0:last.t();
        double t=plan==null?pick(a.t(),currentTime):plan.time();
        if(plan==null&&rule.management()!=null)t=businessState(run.id,rule).clock();
        Validation.finite(t,"时刻");
        if(matchTime!=null && plan==null)t=matchTime;
        if(matchTime==null && rule.timeForwardOnly() && t<currentTime)
            throw Validation.bad("本局观测时间不可倒退，本次运行的当前时刻为 "+currentTime+" 秒。");
        var refs=history.resolve(run.id,a.references(),String.join("\n",thought,reason,statement));
        var pointing=history.pointing(run.id,a,last,rule,observing?refs:List.of(),
                observing&&plan!=null?plan.charge().telescope():null);
        Band band=a.band()==null?Band.G:a.band();
        boolean portable=plan!=null&&"survey".equals(plan.charge().activity());
        if(portable&&band!=Band.G)throw Validation.bad("便携勘测只支持 G 波段");
        int step=run.steps+1;
        int round=observing?1+db.queryForObject("SELECT observations FROM observatory_totals WHERE run_id=?",Integer.class,run.id):0;
        var operation=plan;
        double time=t;
        boolean siteHidden=hidden;
        return ()->{
            var result=observing?exposures.observe(game,station,time,pointing,siteHidden,band,a.exposureSeconds(),operation,step,round):null;
            var capture=result==null?null:result.capture();
            var event=new Event(step,type,thought,reason,statement,time,station.lat(),station.lon(),pointing.az(),pointing.alt(),pointing.radius(),pointing.mag(),
                    capture==null||capture.count()==null?0:capture.count(),refs,Instant.now().toString(),sourceIp,siteHidden,a.move(),observing?band:null,
                    capture==null?null:capture.exposureSeconds(),operation==null?null:operation.charge(),capture==null?null:capture.seeingArcsec(),pointing.fieldWidthDeg());
            return prepare(event,kind==StepKind.FINAL,capture,previousCost,result==null?null:history.zip(result.truth()),
                    operation==null?null:json.writeValueAsString(operation.next()),result==null?null:result.fits());
        };
    }
    java.util.function.Supplier<PreparedStep> matchStep(String run,String ip,Action action,ObservatoryBusiness.Plan operation,double now){
        return plan(entry(run,false),ip,action,StepKind.parse(action.type()),operation,now);
    }
    void commitMatchStep(String run,PreparedStep step,ObservatoryBusiness.State business){
        if(business!=null)saveBusinessState(run,business);
        persist(run,step,null,null);
    }
    void saveBusinessState(String run,ObservatoryBusiness.State business){
        String serialized=json.writeValueAsString(business);
        db.update("INSERT INTO observatory_business(run_id,state) VALUES(?,?) ON DUPLICATE KEY UPDATE state=?",run,serialized,serialized);
    }
    PreparedStep computeExposure(String run,java.util.function.Supplier<PreparedStep> computation){
        return submissions.withRun(run,true,computation);
    }
    Action freezePointing(String run,Action a,double now,ObservationWorld.StationRule rule,String telescope){
        var refs=history.resolve(run,a.references(),String.join("\n",Objects.toString(a.thought(),""),
                Objects.toString(a.reason(),""),Objects.toString(a.text(),"")));
        var target=history.pointing(run,a,history.last(run),rule,refs,telescope);
        return new Action(a.type(),a.thought(),a.reason(),a.text(),pick(a.t(),now),a.lat(),a.lon(),
                target.az(),target.alt(),target.radius(),target.mag(),
                a.references(),a.move(),a.band(),a.exposureSeconds(),a.siteId(),a.telescope(),a.surveyStep());
    }
    private PreparedStep prepare(Event event,boolean finished,Capture capture,Cost previous,byte[] sky,String business,byte[] fits){
        BigDecimal total=previous.seconds.add(capture==null?BigDecimal.ZERO:capture.exposureSeconds()).stripTrailingZeros();
        Double elapsed=previous.elapsed;
        if(elapsed!=null && capture!=null)elapsed=Math.max(elapsed,event.t());
        var spent=event.charge()==null?previous.spent:event.charge().spent();
        var reply=new Reply(event.step(),event.type(),finished?"finished":"active",capture,total,elapsed,event.charge(),spent);
        return new PreparedStep(event,reply,history.zip(reply),sky,business,fits);
    }
    private void persist(String runId,PreparedStep prepared,String retry,byte[] input){
        var event=prepared.event();
        db.update("INSERT INTO observatory_step(run_id,step_no,kind,retry_key,input_hash,event,response,sky) VALUES(?,?,?,?,?,?,?,?)",
                runId,event.step(),event.type(),retry,input,json.writeValueAsString(event),prepared.response(),prepared.sky());
        if(prepared.fits()!=null)ImageStore.save(db,runId,event.step(),prepared.fits());
        var reply=prepared.reply();
        var capture=reply.observation();
        if(capture!=null){
            db.update("INSERT INTO observatory_round(run_id,round_no,step_no) VALUES(?,?,?)",
                    runId,capture.round(),event.step());
        }
        if(capture!=null || event.charge()!=null){
            int rows=db.update("""
                    UPDATE observatory_totals SET seconds_total=?,latest=?,spent=?,
                    observations=COALESCE(?,observations),last_observation=COALESCE(?,last_observation)
                    WHERE run_id=?""",reply.totalExposureSeconds(),reply.elapsedObservationSeconds(),reply.totalSpent(),
                    capture==null?null:capture.round(),capture==null?null:event.step(),runId);
            if(rows!=1)throw new IllegalStateException("缺少运行汇总");
        }
        db.update("UPDATE observatory_run SET step_count=?,finished=? WHERE id=?",event.step(),"finished".equals(prepared.reply().status()),runId);
        publisher.publishEvent(new LiveFeed.Update(runId,event));
    }
    void closeGame(String id,Accounts.User user,String sourceIp){
        tx.executeWithoutResult(ignored->{
            var room=store.room(id,true);
            if(!room.canManage(user))throw Accounts.forbidden();
            if(room.closed())return;
            pvp.end(id);
            finishRoom(id,room.owner(),sourceIp,user.admin()?"管理员已结束对局。":"建局用户已结束对局。");
        });
    }
    void finishRoom(String id,byte[] owner,String sourceIp,String message){
            var runs=db.queryForList("SELECT id,step_count FROM observatory_run WHERE owner_hash=? AND NOT finished ORDER BY id FOR UPDATE",owner);
            var rule=store.runWorld(owner).rule();
            var competition=rule.management()!=null && rule.management().competitive()?pvp.get(id,false):null;
            for(var run:runs){
                String runId=(String)run.get("id");int count=((Number)run.get("step_count")).intValue();
                Event last=count==0?null:json.readValue(db.queryForObject("SELECT event FROM observatory_step WHERE run_id=? AND step_no=? FOR SHARE",String.class,runId,count),Event.class);
                var end=new Event(count+1,"game_end","","",message,competition==null?(last==null?0:last.t()):competition.now,last==null?rule.lat():last.lat(),
                        last==null?rule.lon():last.lon(),last==null?0:last.az(),last==null?0:last.alt(),last==null?180:last.radius(),
                        last==null?null:last.mag(),0,List.of(),Instant.now().toString(),sourceIp,last==null?!rule.revealStartCoordinates():Boolean.TRUE.equals(last.siteHidden()),null,null,null,null,null,last==null?null:last.fieldWidthDeg());
                persist(runId,prepare(end,true,null,cost(runId),null,null,null),null,null);
            }
            db.update("UPDATE observatory_game SET closed_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
    }
    private static double pick(Double v,double fallback){return v==null?fallback:v;}
    RunIdentity editIdentity(String id,RunIdentity changes){
        if(changes.agentName()==null && changes.model()==null && changes.harness()==null)
            throw Validation.bad("请填写要修改的巡天员名称、模型名或 Harness 名");
        String agentName=changes.agentName()==null?null:identity(changes.agentName(),"巡天员名称",80);
        String model=changes.model()==null?null:identity(changes.model(),"模型名",160);
        String harness=changes.harness()==null?null:identity(changes.harness(),"Harness 名",160);
        return tx.execute(ignored->{
            var current=findEntry(id,true).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这份观测记录"));
            var saved=new RunIdentity(Objects.requireNonNullElse(agentName,current.name()),
                    Objects.requireNonNullElse(model,current.model()),Objects.requireNonNullElse(harness,current.harness()));
            if(agentName!=null && !agentName.equals(current.name()))
                db.update("UPDATE observatory_run SET agent_name=? WHERE id=?",agentName,id);
            if(model!=null || harness!=null){
                db.update("UPDATE observatory_run_identity SET model=?,harness=? WHERE run_id=?",saved.model(),saved.harness(),id);
            }
            return saved;
        });
    }
    void file(String id,boolean archive){
        if(db.update("UPDATE observatory_run SET archived=? WHERE id=?",archive,id)==0 && db.queryForObject("SELECT COUNT(*) FROM observatory_run WHERE id=?",Integer.class,id)==0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这份观测记录");
    }
}

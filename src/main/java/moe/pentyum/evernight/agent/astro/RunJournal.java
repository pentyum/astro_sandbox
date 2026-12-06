package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.interaction.GodView;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import moe.pentyum.evernight.agent.astro.CatalogDetector.Band;
import com.fasterxml.jackson.annotation.JsonInclude;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@Service
@org.springframework.context.annotation.DependsOn("accounts")
final class RunJournal {
    record Registration(String name,String harness,String model){}
    record RunIdentity(String agentName,String model,String harness){}
    record Citation(Integer step,CatalogNumber number){}
    record Action(String type,String thought,String reason,String text,Double t,Double lat,Double lon,
                  Double az,Double alt,Double radius,Double mag,List<Citation> references,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) WorldStore.SurfaceMove move,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Band band,
                  @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal exposureSeconds,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Integer siteId,@JsonInclude(JsonInclude.Include.NON_NULL) String telescope,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Integer surveyStep){
        Action(String type,String thought,String reason,String text,Double t,Double lat,Double lon,Double az,Double alt,
               Double radius,Double mag,List<Citation> references,WorldStore.SurfaceMove move,Band band,BigDecimal exposureSeconds){
            this(type,thought,reason,text,t,lat,lon,az,alt,radius,mag,references,move,band,exposureSeconds,null,null,null);
        }
        Action(String type,String thought,String reason,String text,Double t,Double lat,Double lon,Double az,Double alt,
               Double radius,Double mag,List<Citation> references,WorldStore.SurfaceMove move,Band band){
            this(type,thought,reason,text,t,lat,lon,az,alt,radius,mag,references,move,band,null);
        }
        Action(String type,String thought,String reason,String text,Double t,Double lat,Double lon,Double az,Double alt,
               Double radius,Double mag,List<Citation> references,WorldStore.SurfaceMove move){
            this(type,thought,reason,text,t,lat,lon,az,alt,radius,mag,references,move,null);
        }
        Action(String type,String thought,String reason,String text,Double t,Double lat,Double lon,Double az,Double alt,
               Double radius,Double mag,List<Citation> references){
            this(type,thought,reason,text,t,lat,lon,az,alt,radius,mag,references,null);
        }
    }
    record Reference(int step,CatalogNumber number,String ref,String name,double az,double alt,double t){}
    record Event(int step,String type,String thought,String reason,String text,double t,double lat,double lon,
                 double az,double alt,double radius,double mag,int count,List<Reference> references,String recordedAt,String sourceIp,Boolean siteHidden,WorldStore.SurfaceMove move,Band band,BigDecimal exposureSeconds,
                 @JsonInclude(JsonInclude.Include.NON_NULL) ObservatoryBusiness.Charge charge,
                 @JsonInclude(JsonInclude.Include.NON_NULL) Double seeingArcsec){}
    record Numbered(CatalogNumber number,double az_deg,double alt_deg,Double mag_g,Double mag_bp,Double mag_rp,Double mag_v,
                    Double angular_diameter_arcsec,Double illuminated_fraction,String spectral_type,Double radial_velocity_kms){
        static Numbered measured(CatalogNumber number,Sky.Row row,Band band,double magnitude,double sigma,boolean portable,java.util.random.RandomGenerator rng){
            var position=AstrometricNoise.sample(row.az_deg(),row.alt_deg(),sigma,rng);
            return new Numbered(number,position.az(),position.alt(),
                    band==Band.G?magnitude:null,band==Band.BP?magnitude:null,band==Band.RP?magnitude:null,band==Band.V?magnitude:null,
                    portable?null:row.angular_diameter_arcsec(),portable?null:row.illuminated_fraction(),portable?null:row.spectral_type(),portable?null:row.radial_velocity_kms());
        }
    }
    record Capture(String frame,int step,double t_seconds,Double station_lat_deg,Double station_lon_deg,
                   double az,double alt,double radius,double mag,boolean allow_station_move,int count,List<Numbered> sources,
                   WorldStore.Movement movement_mode,Band band,BigDecimal exposureSeconds,Double limitingMag,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Integer round, @JsonInclude(JsonInclude.Include.NON_NULL) Double positionSigmaArcsec,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Double seeingArcsec){
        Capture {
            if(movement_mode==null)movement_mode=allow_station_move?WorldStore.Movement.coordinates:WorldStore.Movement.fixed;
        }
    }
    record Reply(int step,String type,String status,Capture observation,BigDecimal totalExposureSeconds,Integer unmeteredObservations,Double elapsedObservationSeconds,
                 @JsonInclude(JsonInclude.Include.NON_NULL) ObservatoryBusiness.Charge charge,
                 @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal totalSpent){
        Reply(int step,String type,String status,Capture observation,BigDecimal total,Integer unmetered,Double elapsed){
            this(step,type,status,observation,total,unmetered,elapsed,null,null);
        }
    }
    record Details(Double mag_bp,Double mag_rp,Double mag_v,String spectral_type,Double radial_velocity_kms,
                   Double angular_diameter_arcsec,Double illuminated_fraction){}
    record Truth(double az,double alt,double mag,String name,String ref,CatalogNumber number,Details details,
                 @JsonInclude(JsonInclude.Include.NON_NULL) String starLabel){
        Truth labelled(SystemModel.World world){
            String label=TargetIndex.brightStarLabel(name,mag);
            if(label==null)return this;
            boolean star=ref.startsWith("star:") || world.bodies().stream().anyMatch(b->b.star() && ref.equals("body:"+b.key()));
            return star ? new Truth(az,alt,mag,name,ref,number,details,label) : this;
        }
        static Truth from(Sky.Row row,String name,String ref,CatalogNumber number){
            return new Truth(row.az_deg(),row.alt_deg(),row.mag_g(),name,ref,number,
                    new Details(row.mag_bp(),row.mag_rp(),row.mag_v(),row.spectral_type(),row.radial_velocity_kms(),
                            row.angular_diameter_arcsec(),row.illuminated_fraction()),null);
        }
    }
    record Entry(String id,byte[] world,String name,String harness,String model,int steps,boolean finished){}
    private final JdbcTemplate db;private final JsonMapper json;private final TransactionTemplate tx;
    private final WorldStore store;private final Sky sky;private final TargetIndex names;
    private final org.springframework.context.ApplicationEventPublisher publisher;
    private final ReplayFiles files;
    private final SecureRandom random=new SecureRandom();
    RunJournal(JdbcTemplate db,JsonMapper json,TransactionTemplate tx,WorldStore store,Sky sky,TargetIndex names,ReplayFiles files,org.springframework.context.ApplicationEventPublisher publisher){
        this.files=files;
        this.publisher=publisher;
        this.db=db;this.json=json;this.tx=tx;this.store=store;this.sky=sky;this.names=names;
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_run (
            id CHAR(36) CHARACTER SET ascii PRIMARY KEY, owner_hash BINARY(32) NOT NULL, token_hash BINARY(32) NULL UNIQUE,
            agent_name VARCHAR(100) NOT NULL, step_count INT NOT NULL DEFAULT 0, finished BOOLEAN NOT NULL DEFAULT FALSE,
            archived BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
            updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
            INDEX by_world(owner_hash,created_at), FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash)) ENGINE=InnoDB""");
        if(db.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='observatory_run' AND column_name='token_hash' AND is_nullable='NO'",Integer.class)>0)
            db.execute("ALTER TABLE observatory_run MODIFY token_hash BINARY(32) NULL");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_run_account (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,user_id BIGINT NOT NULL,key_id CHAR(36) CHARACTER SET ascii,
            FOREIGN KEY(run_id) REFERENCES observatory_run(id) ON DELETE CASCADE,
            FOREIGN KEY(user_id) REFERENCES observatory_account(id),FOREIGN KEY(key_id) REFERENCES observatory_api_key(id) ON DELETE SET NULL,
            INDEX by_user(user_id,run_id)) ENGINE=InnoDB""");
        db.update("""
            INSERT IGNORE INTO observatory_run_account(run_id,user_id)
            SELECT r.id,? FROM observatory_run r LEFT JOIN observatory_run_account a ON a.run_id=r.id WHERE a.run_id IS NULL""",Accounts.INITIAL_ADMIN);
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_run_identity (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, harness VARCHAR(160) NOT NULL, model VARCHAR(160) NOT NULL,
            registration_ip VARCHAR(64) CHARACTER SET ascii,
            FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
        if (db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                AND table_name='observatory_run_identity' AND column_name='registration_ip'""",Integer.class)==0) {
            try {
                db.execute("ALTER TABLE observatory_run_identity ADD COLUMN registration_ip VARCHAR(64) CHARACTER SET ascii");
            } catch (BadSqlGrammarException e) {
                // A second instance can finish the same migration during startup.
                if (e.getSQLException().getErrorCode()!=1060) throw e;
            }
        }
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_step (
            run_id CHAR(36) CHARACTER SET ascii NOT NULL, step_no INT NOT NULL, kind VARCHAR(16) NOT NULL,
            retry_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin, input_hash BINARY(32),
            event JSON NOT NULL, response MEDIUMBLOB NOT NULL, sky MEDIUMBLOB, PRIMARY KEY(run_id,step_no),
            UNIQUE KEY retry(run_id,retry_key), INDEX obs(run_id,kind,step_no),
            FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_business (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, state JSON NOT NULL,
            FOREIGN KEY(run_id) REFERENCES observatory_run(id) ON DELETE CASCADE) ENGINE=InnoDB""");
        // Forward-only runs start at t=0, so their maximum accepted shutter start is their elapsed time.
        db.execute("""
            CREATE OR REPLACE SQL SECURITY INVOKER VIEW observatory_exposure_metric AS
            SELECT r.id AS run_id,COALESCE(m.exposure,0) AS totalExposureSeconds,COALESCE(m.unmetered,0) AS unmeteredObservations,
                   CASE WHEN w.settings->>'$.stationRule.timeForwardOnly'='true' THEN COALESCE(m.latest,0) END AS elapsedObservationSeconds,
                   CASE WHEN JSON_TYPE(w.settings->'$.stationRule.management')='OBJECT' THEN COALESCE(m.spent,0) END AS totalSpent
            FROM observatory_run r JOIN observatory_world w ON w.owner_hash=r.owner_hash
            LEFT JOIN (
                SELECT run_id, SUM(JSON_VALUE(event,'$.exposureSeconds' RETURNING DECIMAL(18,3))) AS exposure,
                       COUNT(CASE WHEN kind='observation' THEN 1 END)-COUNT(JSON_VALUE(event,'$.exposureSeconds' RETURNING DECIMAL(18,3))) AS unmetered,
                       MAX(CASE WHEN kind='observation' THEN JSON_VALUE(event,'$.t' RETURNING DOUBLE) END) AS latest,
                       SUM(JSON_VALUE(event,'$.charge.cost' RETURNING DECIMAL(32,2))) AS spent
                FROM observatory_step WHERE kind IN ('observation','build_site','equip') GROUP BY run_id
            ) m ON m.run_id=r.id""");
    }
    private record Cost(BigDecimal seconds,int unmetered,Double elapsed,BigDecimal spent){
        void putInto(Map<String,Object> fields){
            fields.put("totalExposureSeconds",seconds);fields.put("unmeteredObservations",unmetered);
            fields.put("elapsedObservationSeconds",elapsed);
            if(spent!=null)fields.put("totalSpent",spent);
        }
    }
    private Cost cost(String run){
        return db.queryForObject("SELECT totalExposureSeconds,unmeteredObservations,elapsedObservationSeconds,totalSpent FROM observatory_exposure_metric WHERE run_id=?",
                (rs,n)->new Cost(rs.getBigDecimal(1),rs.getInt(2),rs.getObject(3,Double.class),rs.getBigDecimal(4)),run);
    }
    static String bearer(String header){
        if(header==null||!header.startsWith("Bearer "))throw unauthorized();return header.substring(7);
    }
    private static ResponseStatusException unauthorized(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"需要对应的 Agent 密钥");}
    static byte[] hash(String s){
        try{return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    Map<String,Object> register(byte[] owner,Accounts.Agent agent,String sourceIp,Registration req){
        String name=identity(req.name(),"Agent 名称",80);
        String harness=identity(req.harness(),"harness（运行框架）",160);
        String model=identity(req.model(),"模型名",160);
        var rule=store.runWorld(owner).rule();
        String id=UUID.randomUUID().toString();
        tx.executeWithoutResult(ignored->{
            store.requireOpen(owner);
            if(agent.keyId()==null||db.queryForList("SELECT id FROM observatory_api_key WHERE id=? AND user_id=? FOR SHARE",String.class,agent.keyId(),agent.userId()).isEmpty())throw unauthorized();
            db.update("INSERT INTO observatory_run(id,owner_hash,agent_name) VALUES(?,?,?)",id,owner,name);
            db.update("INSERT INTO observatory_run_account(run_id,user_id,key_id) VALUES(?,?,?)",id,agent.userId(),agent.keyId());
            db.update("INSERT INTO observatory_run_identity(run_id,harness,model,registration_ip) VALUES(?,?,?,?)",id,harness,model,sourceIp);
        });
        var publicRule=rule.forAgent();
        var registered=new LinkedHashMap<String,Object>(Map.of("runId",id,"name",name,"harness",harness,"model",model,"stationRule",publicRule,
                "rulebook",AgentRulebook.read(publicRule,"overview")));
        if(rule.management()!=null)registered.put("operations",ObservatoryBusiness.State.initial(rule).view(rule.management(),BigDecimal.ZERO));
        new Cost(BigDecimal.ZERO,0,rule.timeForwardOnly()?0d:null,rule.management()==null?null:BigDecimal.ZERO).putInto(registered);
        return registered;
    }
    private Entry entry(String id,boolean lock){
        return findEntry(id,lock).orElseThrow(RunJournal::unauthorized);
    }
    private Optional<Entry> findEntry(String id,boolean lock){
        return db.query("SELECT id,owner_hash,agent_name,COALESCE(harness,'未记录'),COALESCE(model,'未记录'),step_count,finished FROM observatory_run LEFT JOIN observatory_run_identity ON run_id=id WHERE id=?"+(lock?" FOR UPDATE":""),
                (r,n)->new Entry(r.getString(1),r.getBytes(2),r.getString(3),r.getString(4),r.getString(5),r.getInt(6),r.getBoolean(7)),id).stream().findFirst();
    }
    private ObservatoryBusiness.State businessState(String run,WorldStore.StationRule rule){
        var rows=db.queryForList("SELECT state FROM observatory_business WHERE run_id=?",String.class,run);
        return rows.isEmpty()?ObservatoryBusiness.State.initial(rule):json.readValue(rows.getFirst(),ObservatoryBusiness.State.class);
    }
    private ObservatoryBusiness.SurveyPoint surveyPoint(String run,int step){
        var rows=db.queryForList("SELECT event FROM observatory_step WHERE run_id=? AND step_no=? AND kind='observation'",String.class,run,step);
        var event=rows.isEmpty()?null:json.readValue(rows.getFirst(),Event.class);
        if(event==null||event.charge==null||!"survey".equals(event.charge.activity()))
            throw WorldFactory.bad("surveyStep 必须是本次运行已成功的便携勘测步骤");
        return new ObservatoryBusiness.SurveyPoint(new WorldStore.Coordinates(event.lat,event.lon),
                Boolean.TRUE.equals(event.siteHidden),ObservatoryBusiness.shutterEnd(event.t,event.exposureSeconds));
    }
    Map<String,Object> status(String runId){
        return tx.execute(ignored->{
            Entry e=entry(runId,false);var cost=cost(e.id);var rule=store.runWorld(e.world).rule();
            var status=new LinkedHashMap<String,Object>(Map.of("runId",e.id,"name",e.name,"harness",e.harness,"model",e.model,"steps",e.steps,"status",e.finished?"finished":"active","stationRule",rule.forAgent()));
            if(rule.management()!=null)status.put("operations",businessState(runId,rule).view(rule.management(),cost.spent));
            cost.putInto(status);return status;
        });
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
        if(rows.isEmpty())throw WorldFactory.bad("请先向 /api/agent/steps 提交观测、假设和理由");
        return unpack(rows.get(0),Reply.class).observation;
    }
    private static String identity(String value,String label,int limit){
        String clean=required(value,label,limit);
        if(clean.chars().anyMatch(Character::isISOControl))throw WorldFactory.bad(label+" 应为单行文本");
        return clean;
    }
    static String required(String v,String field,int limit){
        if(v==null||v.isBlank()||v.length()>limit)throw WorldFactory.bad(field+" 不能为空且最多 "+limit+" 字符");
        return v.strip();
    }
    private static String text(String v,String field){return v==null||v.isBlank()?"":required(v,field,5000);}
    byte[] zip(Object obj){
        try{var bytes=new ByteArrayOutputStream();try(var out=new GZIPOutputStream(bytes)){out.write(json.writeValueAsBytes(obj));}return bytes.toByteArray();}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    <T>T unpack(byte[] bytes,Class<T> type){
        try(var stream=new GZIPInputStream(new ByteArrayInputStream(bytes))){return json.readValue(stream,type);}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    Reply submit(String runId,String sourceIp,String retry,Action request){
        if(retry!=null&&!retry.matches("[A-Za-z0-9._-]{1,96}"))throw WorldFactory.bad("Idempotency-Key 格式无效");
        return tx.execute(s->append(entry(runId,true),sourceIp,retry,request));
    }
    private Reply append(Entry run,String sourceIp,String retry,Action a){
        byte[] input=hash(json.writeValueAsString(a));
        if(retry!=null){
            var previous=db.queryForList("SELECT input_hash,response FROM observatory_step WHERE run_id=? AND retry_key=?",run.id,retry);
            if(!previous.isEmpty()){
                if(!MessageDigest.isEqual(input,(byte[])previous.get(0).get("input_hash")))throw new ResponseStatusException(HttpStatus.CONFLICT,"此重试编号已用于另一个操作");
                return unpack((byte[])previous.get(0).get("response"),Reply.class);
            }
        }
        if(run.finished)throw new ResponseStatusException(HttpStatus.CONFLICT,"这次 Agent 运行已结束");
        String type=required(a.type,"步骤类型",16);boolean observing=type.equals("observation");
        boolean facility=ObservatoryBusiness.facility(type);
        if(!facility&&!Set.of("observation","note","conclusion","final").contains(type))throw WorldFactory.bad("未知步骤类型");
        String thought=observing||facility?required(a.thought,"当前假设或观测目的",5000):text(a.thought,"当前假设");
        String reason=observing||facility?required(a.reason,"选择理由",5000):text(a.reason,"理由");
        String statement=observing||facility?text(a.text,"备注"):required(a.text,"记录内容",5000);
        if(!observing&&(!facility&&a.t!=null||a.lat!=null||a.lon!=null||a.az!=null||a.alt!=null||a.radius!=null||a.mag!=null||a.move!=null||a.band!=null||a.exposureSeconds!=null))
            throw WorldFactory.bad("设置时刻、站点、天区、波段或曝光时间请提交 observation 步骤");
        var game=store.runWorld(run.world);var rule=game.rule();
        if(a.surveyStep!=null&&!"build_site".equals(type))throw WorldFactory.bad("只有建站可指定 surveyStep");
        if((facility||a.siteId!=null||a.telescope!=null)&&(rule.management()==null||!observing&&!facility))
            throw WorldFactory.bad("台址和设备参数仅适用于经营模式的观测、建站和换机");
        ObservatoryBusiness.Plan plan=null;
        var previousCost=cost(run.id);
        if(rule.management()!=null&&(observing||facility))
            plan=ObservatoryBusiness.plan(rule,businessState(run.id,rule),previousCost.spent,a,run.steps+1,game.world().station().surface(),
                    a.surveyStep==null?null:surveyPoint(run.id,a.surveyStep));
        var lastRows=db.queryForList("SELECT event FROM observatory_step WHERE run_id=? AND kind='observation' ORDER BY step_no DESC LIMIT 1",String.class,run.id);
        Event last=lastRows.isEmpty()?null:json.readValue(lastRows.get(0),Event.class);
        var previous=last==null?new WorldStore.Coordinates(rule.lat(),rule.lon()):new WorldStore.Coordinates(last.lat,last.lon);
        boolean hidden=last==null?!rule.revealStartCoordinates():Boolean.TRUE.equals(last.siteHidden);
        var station=plan==null?rule.nextSite(previous,hidden,a.lat,a.lon,a.move,game.world().station().surface()):plan.location();
        if(plan!=null)hidden=plan.hidden();
        else if(a.lat!=null&&a.lon!=null)hidden=false;
        double currentTime=last==null?0:last.t;
        double t=plan==null?pick(a.t,currentTime):plan.time();
        if(plan==null&&rule.management()!=null)t=businessState(run.id,rule).clock();
        GalaxyApi.finite(t,"时刻");
        if(rule.timeForwardOnly() && t<currentTime)
            throw WorldFactory.bad("本局观测时间不可倒退，本次运行的当前时刻为 "+currentTime+" 秒。");
        double az=pick(a.az,last==null?0:last.az),alt=pick(a.alt,last==null?0:last.alt),
                radius=pick(a.radius,last==null?180:last.radius),mag=pick(a.mag,last==null?CatalogDetector.QUERY_LIMIT:last.mag);
        if(observing&&plan!=null){
            if(a.radius==null)radius=min(radius,plan.maxRadius());
            if(radius>plan.maxRadius())throw WorldFactory.bad("所选望远镜的视场半径上限为 "+plan.maxRadius()+" 度");
        }
        Band band=a.band==null?Band.G:a.band;
        boolean portable=plan!=null&&"survey".equals(plan.charge().activity());
        if(portable&&band!=Band.G)throw WorldFactory.bad("便携勘测只支持 G 波段");
        GalaxyApi.angles(az,alt,radius,mag,CatalogDetector.QUERY_LIMIT);az=((az%360)+360)%360;
        List<Reference> refs=resolve(run.id,last,a.references,thought+"\n"+reason+"\n"+statement);
        if(observing&&!refs.isEmpty()&&(a.az==null||a.alt==null)){
            var ref=refs.getFirst();
            double measuredAz=ref.az,measuredAlt=ref.alt;
            if(rule.astrometricNoise()){
                var measured=savedReply(run.id,ref.step).observation.sources.get(ref.number.ordinal()-1);
                measuredAz=measured.az_deg;measuredAlt=measured.alt_deg;
            }
            if(a.az==null)az=measuredAz;
            if(a.alt==null)alt=measuredAlt;
        }
        int step=run.steps+1;Capture capture=null;byte[] privateSky=null;
        if(observing){
            BigDecimal exposure=plan==null?Exposure.duration(a.exposureSeconds):plan.exposure();
            double seconds=exposure.doubleValue();
            double area=plan==null?1:plan.lightFactor();
            double effective=seconds*area;
            Double seeing=Seeing.at(game,station);
            double width=Seeing.widthFactor(seeing,area);
            double factor=plan==null?1:plan.noiseFactor();
            double percent=rule.fluxNoisePercent()*factor;
            double positionSigma=rule.astrometricNoise()?rule.astrometrySigmaArcsec()*factor*width*sqrt(60/effective):0;
            var detector=new CatalogDetector(rule.photometricNoise(),percent,effective,width);
            double depth=detector.limitingMagnitude();
            double limit=min(mag,depth);
            var field=Exposure.integrate(sky,game,t,station,seconds,az,alt,radius,band,limit);
            var ordered=new ArrayList<>(field.rows());
            Collections.shuffle(ordered,random);
            // append holds the run row lock. Rejected requests and retries never allocate a round.
            int round=1+db.queryForObject("SELECT COUNT(*) FROM observatory_step WHERE run_id=? AND kind='observation'",Integer.class,run.id);
            var numbers=new HashMap<String,CatalogNumber>();
            var publicRows=new ArrayList<Numbered>();
            var truth=new LinkedHashMap<String,Sky.Row>();
            for(var row:field.midSky())truth.put(row.id(),row);
            for(var row:ordered){
                Double measured=detector.measure(band.magnitude(row),limit,random);
                if(measured==null)continue;
                var number=new CatalogNumber(round,publicRows.size()+1);
                publicRows.add(Numbered.measured(number,row,band,measured,positionSigma,portable,random));
                numbers.put(row.id(),number);
                truth.put(row.id(),row);
            }
            var all=new ArrayList<Truth>();
            for(var row:truth.values()){
                String ref=field.refs().get(row.id());
                all.add(Truth.from(row,names.get(game.world(),ref).name(),ref,numbers.get(row.id())));
            }
            privateSky=zip(all);
            capture=new Capture("horizontal",step,t,hidden?null:station.lat(),hidden?null:station.lon(),az,alt,radius,mag,rule.allowStationMove(),publicRows.size(),publicRows,rule.movementMode(),band,exposure,depth,round,positionSigma,seeing);
        }
        var event=new Event(step,type,thought,reason,statement,t,station.lat(),station.lon(),az,alt,radius,mag,capture==null?0:capture.count,refs,Instant.now().toString(),sourceIp,hidden,a.move,observing?band:null,capture==null?null:capture.exposureSeconds,plan==null?null:plan.charge(),capture==null?null:capture.seeingArcsec());
        if(plan!=null){
            String state=json.writeValueAsString(plan.next());
            db.update("INSERT INTO observatory_business(run_id,state) VALUES(?,?) ON DUPLICATE KEY UPDATE state=?",run.id,state,state);
        }
        return record(run.id,event,type.equals("final"),capture,retry,input,privateSky,previousCost);
    }
    private Reply record(String runId,Event event,boolean finished,Capture capture,String retry,byte[] input,byte[] privateSky,Cost previous){
        BigDecimal total=previous.seconds.add(capture==null?BigDecimal.ZERO:capture.exposureSeconds).stripTrailingZeros();
        Double elapsed=previous.elapsed;
        if(elapsed!=null && capture!=null)elapsed=event.t;
        var spent=event.charge==null?previous.spent:event.charge.spent();
        var reply=new Reply(event.step,event.type,finished?"finished":"active",capture,total,previous.unmetered,elapsed,event.charge,spent);
        db.update("INSERT INTO observatory_step(run_id,step_no,kind,retry_key,input_hash,event,response,sky) VALUES(?,?,?,?,?,?,?,?)",
                runId,event.step,event.type,retry,input,json.writeValueAsString(event),zip(reply),privateSky);
        db.update("UPDATE observatory_run SET step_count=?,finished=? WHERE id=?",event.step,finished,runId);
        publisher.publishEvent(new LiveFeed.Update(runId,event));
        return reply;
    }
    void closeGame(String id,String password,String sourceIp){
        tx.executeWithoutResult(ignored->{
            var room=store.room(id,true);
            if(!room.accepts(password))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"需要正确的本局结束密码");
            if(room.closed())return;
            var runs=db.queryForList("SELECT id,step_count FROM observatory_run WHERE owner_hash=? AND NOT finished ORDER BY id FOR UPDATE",room.owner());
            var rule=store.runWorld(room.owner()).rule();
            for(var run:runs){
                String runId=(String)run.get("id");int count=((Number)run.get("step_count")).intValue();
                Event last=count==0?null:json.readValue(db.queryForObject("SELECT event FROM observatory_step WHERE run_id=? AND step_no=? FOR SHARE",String.class,runId,count),Event.class);
                var end=new Event(count+1,"game_end","","","开局观众已结束对局。",last==null?0:last.t,last==null?rule.lat():last.lat,
                        last==null?rule.lon():last.lon,last==null?0:last.az,last==null?0:last.alt,last==null?180:last.radius,
                        last==null?6:last.mag,0,List.of(),Instant.now().toString(),sourceIp,last==null?!rule.revealStartCoordinates():Boolean.TRUE.equals(last.siteHidden),null,null,null,null,null);
                record(runId,end,true,null,null,null,null,cost(runId));
            }
            db.update("UPDATE observatory_game SET closed_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
        });
    }
    private static double pick(Double v,double fallback){return v==null?fallback:v;}
    // Shared with the replay renderer, which locates the spoken number in the original text.
    private static final Pattern MENTION=loadMentionPattern();
    private static Pattern loadMentionPattern(){
        try(var in=RunJournal.class.getResourceAsStream("/citation-pattern.txt")){
            return Pattern.compile(new String(Objects.requireNonNull(in).readAllBytes(),StandardCharsets.UTF_8).strip());
        }catch(IOException ex){throw new UncheckedIOException(ex);}
    }
    private List<Reference> resolve(String run,Event last,List<Citation> supplied,String words){
        LinkedHashSet<Citation> keys=new LinkedHashSet<>();
        if(supplied!=null)for(Citation c:supplied){if(c==null||c.number==null)throw WorldFactory.bad("无效的目标引用");keys.add(c);}
        Matcher match=MENTION.matcher(words);
        try{while(match.find()){
            String num=match.group(2)!=null?match.group(2):match.group(3)!=null?match.group(3):match.group(4);
            keys.add(new Citation(match.group(1)==null?null:Integer.valueOf(match.group(1)),CatalogNumber.parse(num)));
        }}catch(IllegalArgumentException ex){throw WorldFactory.bad("目标引用格式无效，请使用星表中的完整编号，例如 #2.10");}
        if(keys.size()>32)throw WorldFactory.bad("单步最多引用 32 个目标");
        Map<Integer,Truth[]> skies=new HashMap<>();Map<Integer,Double> times=new HashMap<>();
        Map<Citation,Reference> out=new LinkedHashMap<>();
        Map<Integer,Integer> roundSteps=new HashMap<>();
        for(Citation input:keys){
            int step;
            if(input.number.round()>0){
                step=roundSteps.computeIfAbsent(input.number.round(),round->{
                    var steps=db.queryForList("SELECT step_no FROM observatory_step WHERE run_id=? AND kind='observation' ORDER BY step_no LIMIT 1 OFFSET ?",Integer.class,run,round-1);
                    if(steps.isEmpty())throw WorldFactory.bad("当前运行没有第 "+round+" 轮观测");
                    return steps.getFirst();
                });
                if(input.step!=null && input.step!=step)throw WorldFactory.bad("引用的操作步号与观测轮次不一致");
            }else{
                step=input.step==null?(last==null?0:last.step):input.step;
                if(step<=0)throw WorldFactory.bad("请引用已获得的星表编号，例如 #2.10");
            }
            if(!skies.containsKey(step)){
                var rows=db.queryForList("SELECT sky,event FROM observatory_step WHERE run_id=? AND step_no=? AND kind='observation'",run,step);
                if(rows.isEmpty())throw WorldFactory.bad("引用的观测步骤不存在");
                skies.put(step,unpack((byte[])rows.get(0).get("sky"),Truth[].class));
                times.put(step,json.readValue((String)rows.get(0).get("event"),Event.class).t);
            }
            Truth star=Arrays.stream(skies.get(step)).filter(o->Objects.equals(o.number,input.number)).findFirst()
                    .orElseThrow(()->WorldFactory.bad("第 "+step+" 步星表没有编号 "+input.number.wireValue()+"，请照抄星表中的完整编号"));
            out.put(new Citation(step,input.number),new Reference(step,input.number,star.ref,star.name,star.az,star.alt,times.get(step)));
        }
        return List.copyOf(out.values());
    }
    Map<String,Object> list(String filter,String q,int page,Long userId){
        if(page<0||page>1000000||q.length()>100)throw WorldFactory.bad("无效的存档分页或查询词");
        String condition=switch(filter){
            case "active"->"NOT archived AND NOT finished";case "finished"->"NOT archived AND finished";
            case "archived"->"archived";case "all"->"TRUE";default->throw WorldFactory.bad("无效的存档状态");
        };
        condition+=" AND (LOCATE(?,agent_name)>0 OR LOCATE(?,harness)>0 OR LOCATE(?,model)>0 OR LOCATE(?,CONVERT(r.id USING utf8mb4))>0 OR LOCATE(?,CONVERT(LEFT(HEX(owner_hash),12) USING utf8mb4))>0)";
        var args=new ArrayList<Object>(List.of(q,q,q,q,q));
        if(userId!=null){condition+=" AND ra.user_id=?";args.add(userId);}
        args.add(page*30);
        var items=db.queryForList("SELECT r.id,ac.username,COALESCE(v.bytes,0) AS movieBytes,agent_name AS agentName,COALESCE(harness,'未记录') AS harness,COALESCE(model,'未记录') AS model,step_count AS steps,COALESCE(m.totalExposureSeconds,0) AS totalExposureSeconds,COALESCE(m.unmeteredObservations,0) AS unmeteredObservations,m.elapsedObservationSeconds,m.totalSpent,finished,archived,r.created_at AS createdAt,r.updated_at AS updatedAt,LEFT(HEX(owner_hash),12) AS gameTag FROM observatory_run r JOIN observatory_run_account ra ON ra.run_id=r.id JOIN observatory_account ac ON ac.id=ra.user_id LEFT JOIN observatory_run_identity h ON h.run_id=r.id LEFT JOIN observatory_exposure_metric m ON m.run_id=r.id LEFT JOIN observatory_video v ON v.run_id=r.id WHERE "+condition+
                " ORDER BY r.updated_at DESC,r.id LIMIT 31 OFFSET ?",args.toArray());
        var visible=items.subList(0,Math.min(30,items.size()));
        for(var item:visible){
            long bytes=((Number)item.remove("movieBytes")).longValue();
            item.put("hasVideo",files.publishedBytes((String)item.get("id"),bytes)>0);
        }
        return Map.of("items",visible,"more",items.size()>30,"page",page);
    }
    Reply savedReply(String id,int step){
        var result=db.queryForList("SELECT response FROM observatory_step WHERE run_id=? AND step_no=?",byte[].class,id,step);
        if(result.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"步骤不存在");
        return unpack(result.get(0),Reply.class);
    }
    record AgentStep(int step,String type,String thought,String reason,String text,double t,Double lat,Double lon,
                     double az,double alt,double radius,double mag,int count,List<Citation> references,WorldStore.SurfaceMove move,Band band,BigDecimal exposureSeconds,ObservatoryBusiness.Charge charge,@JsonInclude(JsonInclude.Include.NON_NULL) Double seeingArcsec){
        static AgentStep from(Event e){
            var refs=e.references.stream().map(r->new Citation(r.step,r.number)).toList();
            boolean hidden=Boolean.TRUE.equals(e.siteHidden);
            return new AgentStep(e.step,e.type,e.thought,e.reason,e.text,e.t,hidden?null:e.lat,hidden?null:e.lon,e.az,e.alt,e.radius,e.mag,e.count,refs,e.move,e.band,e.exposureSeconds,e.charge,e.seeingArcsec);
        }
    }
    record AgentTimeline(String id,String agentName,String harness,String model,boolean finished,int totalSteps,List<AgentStep> steps,BigDecimal totalExposureSeconds,int unmeteredObservations,Double elapsedObservationSeconds,
                         @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal totalSpent){}
    AgentTimeline agentTimeline(String id,int after){
        if(after<0)throw WorldFactory.bad("步骤编号不能为负数");
        return db.query("""
            SELECT r.agent_name,h.harness,h.model,r.finished,r.step_count,s.event,COALESCE(m.totalExposureSeconds,0) AS seconds,COALESCE(m.unmeteredObservations,0) AS unmetered,m.elapsedObservationSeconds,m.totalSpent
            FROM observatory_run r LEFT JOIN observatory_run_identity h ON h.run_id=r.id
            LEFT JOIN observatory_exposure_metric m ON m.run_id=r.id
            LEFT JOIN observatory_step s ON s.run_id=r.id AND s.step_no>?
            WHERE r.id=? ORDER BY s.step_no""",rs->{
            if(!rs.next())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这份运行记录");
            var steps=new ArrayList<AgentStep>();
            var timeline=new AgentTimeline(id,rs.getString("agent_name"),rs.getString("harness"),rs.getString("model"),
                    rs.getBoolean("finished"),rs.getInt("step_count"),steps,rs.getBigDecimal("seconds"),rs.getInt("unmetered"),rs.getObject("elapsedObservationSeconds",Double.class),rs.getBigDecimal("totalSpent"));
            do{
                String event=rs.getString("event");
                if(event!=null)steps.add(AgentStep.from(json.readValue(event,Event.class)));
            }while(rs.next());
            return timeline;
        },after,id);
    }
    Map<String,Object> archive(String id){
        var view=godView(id);
        var result=new LinkedHashMap<>(view.state());
        result.put("steps",view.events());
        return result;
    }
    GodView<Map<String,Object>,Event> godView(String id){
        return tx.execute(ignored->readGodView(id));
    }
    private GodView<Map<String,Object>,Event> readGodView(String id){
        var rows=db.queryForList("SELECT owner_hash,agent_name,COALESCE(harness,'未记录') AS harness,COALESCE(model,'未记录') AS model,registration_ip,finished,archived,step_count FROM observatory_run LEFT JOIN observatory_run_identity ON run_id=id WHERE id=?",id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这份观测记录");
        var row=rows.get(0);var game=store.runWorld((byte[])row.get("owner_hash"));var world=game.world();
        var events=db.queryForList("SELECT event FROM observatory_step WHERE run_id=? ORDER BY step_no",String.class,id).stream().map(v->json.readValue(v,Event.class)).toList();
        var details=new LinkedHashMap<String,Object>(Map.of("id",id,"agentName",row.get("agent_name"),"harness",row.get("harness"),"model",row.get("model"),"worldTitle",world.title(),"stationName",world.station().name(),"finished",row.get("finished"),"archived",row.get("archived")));
        details.put("gameVersion",game.gameVersion());
        details.put("stationRule",game.rule());
        var cost=cost(id);
        if(game.rule().management()!=null){
            details.put("operations",businessState(id,game.rule()).view(game.rule().management(),cost.spent));
            details.put("siteFilm",SiteFilm.build(game,sky.stars.keys.get(world.hostKey()),events));
        }
        var family=moe.pentyum.evernight.agent.interaction.AgentModels.identify((String)row.get("model"));
        if(family!=null)details.put("modelFamily",family.key());
        details.put("registrationIp",row.get("registration_ip"));
        cost.putInto(details);
        return new GodView.Snapshot<>(Collections.unmodifiableMap(details),events);
    }
    TargetAstrometry frameTarget(String id,int step,String ref){
        var found=db.queryForList("""
                SELECT r.owner_hash,s.event FROM observatory_step s JOIN observatory_run r ON r.id=s.run_id
                WHERE s.run_id=? AND s.step_no=? AND s.kind='observation'""",id,step);
        if(found.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这一步观测画面");
        var row=found.get(0);var w=store.runWorld((byte[])row.get("owner_hash")).world();
        var event=json.readValue((String)row.get("event"),Event.class);
        double middle=event.t+(event.exposureSeconds==null?0:event.exposureSeconds.doubleValue()/2);
        return sky.astrometry(sky.context(w,middle,event.lat,event.lon),ref);
    }
    WorldStore.Game gameForRun(String run){return store.runWorld(entry(run,false).world());}
    Truth[] stationSky(WorldStore.Game game,double t,double lat,double lon){
        var refs=new HashMap<String,String>();var w=game.world();
        return sky.at(w,t,lat,lon,0,0,180,Stars.LIMIT,refs).sources().stream().map(row->{
            String ref=refs.get(row.id());
            return Truth.from(row,names.get(w,ref).name(),ref,null).labelled(w);
        }).toArray(Truth[]::new);
    }
    Truth[] frame(String id,int step){return frame(id,step,gameForRun(id).world());}
    Truth[] frame(String id,int step,SystemModel.World world){
        var rows=db.queryForList("SELECT sky FROM observatory_step WHERE run_id=? AND step_no=? AND kind='observation'",byte[].class,id,step);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这一步观测画面");
        Truth[] frame=unpack(rows.get(0),Truth[].class);
        if(Arrays.stream(frame).anyMatch(s->s.details()==null||s.number()!=null&&s.details().angular_diameter_arcsec()==null)){
            // Recover fields absent in older private frames from the recorded anonymous observation.
            var measured=new HashMap<CatalogNumber,Details>();
            for(var s:savedReply(id,step).observation().sources())
                measured.put(s.number(),new Details(s.mag_bp(),s.mag_rp(),s.mag_v(),s.spectral_type(),s.radial_velocity_kms(),
                        s.angular_diameter_arcsec(),s.illuminated_fraction()));
            for(int i=0;i<frame.length;i++){
                var s=frame[i];
                var d=measured.get(s.number());
                if(d==null){
                    if(s.details()!=null)continue;
                    String key=s.ref().startsWith("star:")?s.ref().substring(5):null;
                    if("body:primary".equals(s.ref()))
                        key=db.queryForObject("SELECT w.settings->>'$.hostKey' FROM observatory_run r JOIN observatory_world w ON w.owner_hash=r.owner_hash WHERE r.id=?",String.class,id);
                    var star=sky.stars.keys.get(key);
                    d=new Details(null,null,null,star==null?null:star.spec,null,null,null);
                }
                frame[i]=new Truth(s.az(),s.alt(),s.mag(),s.name(),s.ref(),s.number(),d,null);
            }
        }
        for(int i=0;i<frame.length;i++)frame[i]=frame[i].labelled(world);
        return frame;
    }
    RunIdentity editIdentity(String id,RunIdentity changes){
        if(changes.agentName()==null && changes.model()==null && changes.harness()==null)
            throw WorldFactory.bad("请填写要修改的巡天员名称、模型名或 Harness 名");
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
                db.update("""
                    INSERT INTO observatory_run_identity(run_id,model,harness) VALUES(?,?,?)
                    ON DUPLICATE KEY UPDATE model=?,harness=?
                    """,id,saved.model(),saved.harness(),saved.model(),saved.harness());
            }
            return saved;
        });
    }
    void file(String id,boolean archive){
        if(db.update("UPDATE observatory_run SET archived=? WHERE id=?",archive,id)==0 && db.queryForObject("SELECT COUNT(*) FROM observatory_run WHERE id=?",Integer.class,id)==0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这份观测记录");
    }
}

package moe.pentyum.evernight.agent.astro;

import static moe.pentyum.evernight.agent.astro.Measurement.*;

import java.util.*;
import java.math.BigDecimal;
import moe.pentyum.evernight.agent.interaction.GodView;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.RunProtocol.*;

/** Read models for archive search, spectator skies and replay exports. */
@Service
final class RunArchives {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final RunJournal journal;
    private final WorldStore store;
    private final Sky sky;
    private final TargetIndex names;
    private final ReplayFiles files;
    private final PvpStore pvp;

    RunArchives(JdbcTemplate db,TransactionTemplate tx,JsonMapper json,RunJournal journal,
                WorldStore store,Sky sky,TargetIndex names,ReplayFiles files,PvpStore pvp){
        this.db=db;this.tx=tx;this.json=json;this.journal=journal;
        this.store=store;this.pvp=pvp;this.sky=sky;this.names=names;this.files=files;
    }
    Map<String,Object> list(String filter,String q,int page,Long userId){
        return list(filter,q,page,userId,userId);
    }
    Map<String,Object> list(String filter,String q,int page,Long userId,Long viewerId){
        if(page<0||page>1000000||q.length()>100)throw Validation.bad("无效的存档分页或查询词");
        String condition=switch(filter){
            case "active"->"NOT archived AND NOT finished";case "finished"->"NOT archived AND finished";
            case "archived"->"archived";case "all"->"TRUE";default->throw Validation.bad("无效的存档状态");
        };
        var items=db.queryForList("""
            WITH members AS (
             SELECT r.*,a.user_id,u.username,h.harness,h.model,p.game_id,p.stage,COALESCE(p.game_id,r.id) AS archive_id,
               m.totalExposureSeconds,m.elapsedObservationSeconds,m.totalSpent
             FROM observatory_run r JOIN observatory_run_account a ON a.run_id=r.id JOIN observatory_account u ON u.id=a.user_id
             JOIN observatory_run_identity h ON h.run_id=r.id JOIN observatory_game g USING(owner_hash)
             LEFT JOIN observatory_pvp p ON p.game_id=g.id LEFT JOIN observatory_exposure_metric m ON m.run_id=r.id
            ), summaries AS (
             SELECT archive_id AS id,MAX(game_id) IS NOT NULL AS matchReplay,
              IF(MAX(game_id) IS NULL,MAX(agent_name),'天文台经营 PvP') AS agentName,MAX(username) AS username,
              IF(MAX(game_id) IS NULL,MAX(harness),NULL) AS harness,IF(MAX(game_id) IS NULL,MAX(model),NULL) AS model,COUNT(*) AS participants,SUM(step_count) AS steps,
              SUM(totalExposureSeconds) AS totalExposureSeconds,MAX(elapsedObservationSeconds) AS elapsedObservationSeconds,
              SUM(totalSpent) AS totalSpent,IF(MAX(game_id) IS NULL,MIN(finished),MAX(stage)='closed') AS finished,
              MIN(archived) AS archived,MIN(created_at) AS createdAt,MAX(updated_at) AS updatedAt,
              MAX(LEFT(HEX(owner_hash),12)) AS gameTag
             FROM members
             WHERE (game_id IS NULL OR stage='closed' OR ? IS NULL OR user_id=?)
             GROUP BY archive_id
             HAVING MAX(? IS NULL OR user_id=?)>0 AND MAX(LOCATE(?,CONCAT_WS(' ',agent_name,harness,model,id,archive_id,LEFT(HEX(owner_hash),12)))>0
                OR (game_id IS NOT NULL AND LOCATE(?,'天文台经营 PvP')>0))>0
            )
            SELECT s.*,COALESCE(v.bytes,0) AS movieBytes,p.task_id AS movieVersion
            FROM summaries s LEFT JOIN observatory_video_queue v ON v.run_id=s.id
            LEFT JOIN observatory_publication p ON p.run_id=s.id
            WHERE """+" "+condition+
                " ORDER BY updatedAt DESC,id LIMIT 31 OFFSET ?",viewerId,viewerId,userId,userId,q,q,page*30);
        var visible=items.subList(0,Math.min(30,items.size()));
        for(var item:visible){
            long bytes=((Number)item.remove("movieBytes")).longValue();
            item.put("hasVideo",files.publishedBytes((String)item.get("id"),(String)item.remove("movieVersion"),bytes)>0);
        }
        return Map.of("items",visible,"more",items.size()>30,"page",page);
    }
    void fileMatch(String game,boolean archived){
        db.update("UPDATE observatory_run r JOIN observatory_game g USING(owner_hash) SET r.archived=? WHERE g.id=?",archived,game);
    }
    boolean isMatch(String id){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM observatory_pvp WHERE game_id=?)",Boolean.class,id));
    }
    String matchOf(String run){
        return db.queryForList("SELECT p.game_id FROM observatory_pvp p JOIN observatory_game g ON g.id=p.game_id JOIN observatory_run r USING(owner_hash) WHERE r.id=?",String.class,run).stream().findFirst().orElse(null);
    }
    boolean closed(String game){
        return Boolean.TRUE.equals(db.queryForObject("SELECT stage='closed' FROM observatory_pvp WHERE game_id=?",Boolean.class,game));
    }
    Map<String,Object> match(String id,Accounts.User user){return match(id,user,null);}
    Map<String,Object> match(String id,Accounts.User user,String previous){
        return tx.execute(ignored->{
            boolean finished=closed(id);
            var game=store.runWorld(store.room(id,false).owner());
            var members=pvp.seats(id);
            if(user!=null && !user.admin() && members.stream().noneMatch(m->m.userId()==user.id()))throw Accounts.forbidden();
            if(!finished && user==null)throw Validation.bad("PvP 对局结束后可生成整局视频");
            String revision=null;
            if(!finished){
                // The log is append-only. An unchanged room can skip film and timeline assembly.
                var last=db.queryForObject("SELECT COALESCE(MAX(id),0) FROM observatory_pvp_log WHERE game_id=?",Long.class,id);
                revision=HexFormat.of().formatHex(Digests.hash(id+"/"+user.id()+"/"+last));
                if(revision.equals(previous))return Map.<String,Object>of("unchanged",true);
            }
            Map<String,Map<String,Object>> roster=new LinkedHashMap<>();
            List<MatchReplay.Member> tracks=new ArrayList<>();
            BigDecimal exposure=BigDecimal.ZERO,spent=BigDecimal.ZERO;double elapsed=0;
            boolean archived=true;
            for(var member:members){
                if(!finished && member.userId()!=user.id())continue;
                String run=member.run();var view=readGodView(run);var state=view.state();
                var identity=new LinkedHashMap<String,Object>();
                identity.put("playerNumber",member.playerNumber());
                for(String key:List.of("id","agentName","model","harness","modelFamily","pvpFunds","totalExposureSeconds","totalSpent"))
                    if(state.get(key)!=null)identity.put(key,state.get(key));
                roster.put(run,identity);
                exposure=exposure.add((BigDecimal)state.get("totalExposureSeconds"));
                spent=spent.add((BigDecimal)state.get("totalSpent"));elapsed=Math.max(elapsed,((Number)state.get("elapsedObservationSeconds")).doubleValue());
                archived&=Boolean.TRUE.equals(state.get("archived"));
                tracks.add(new MatchReplay.Member(member,(String)state.get("agentName"),(String)state.get("harness"),(String)state.get("model"),
                        (String)state.get("modelFamily"),view.events(),(SiteFilm)state.get("siteFilm")));
            }
            List<PvpStore.Log> logs=List.of();
            if(!tracks.isEmpty()){
                logs=finished?pvp.events(id,null,0,Integer.MAX_VALUE):pvp.accountEvents(id,user.id(),0,Integer.MAX_VALUE);
            }
            var result=new LinkedHashMap<String,Object>();
            if(revision!=null)result.put("revision",revision);
            result.put("id",id);result.put("matchReplay",true);result.put("participants",roster);result.put("agentName","天文台经营 PvP");
            result.put("worldTitle",game.world().title());result.put("stationName",game.world().station().name());result.put("stationRule",game.rule());
            result.put("gameVersion",game.gameVersion());result.put("finished",finished);result.put("archived",archived&&!tracks.isEmpty());
            result.put("totalSpent",spent);result.put("totalExposureSeconds",exposure);result.put("elapsedObservationSeconds",elapsed);
            if(tracks.isEmpty()){result.put("steps",List.of());return result;}
            var merged=MatchReplay.assemble(json,tracks,members,logs,game,sky.stars.keys.get(game.world().hostKey()));
            result.put("steps",merged.steps());result.put("siteFilm",merged.film());
            return result;
        });
    }
    String frameRun(String archive,String member,Accounts.User user){
        if(member==null){
            if(isMatch(archive))throw Validation.bad("请选择参赛者的观测步骤");
            String group=matchOf(archive);
            if(group!=null && !closed(group) && journal.ownerOf(archive)!=user.id())throw Accounts.forbidden();
            return archive;
        }
        if(!archive.equals(matchOf(member)) || (!user.admin()&&!journal.matchParticipant(archive,user.id()))
                || (!closed(archive)&&journal.ownerOf(member)!=user.id()))throw Accounts.forbidden();
        return member;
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
        var rows=db.queryForList("SELECT owner_hash,agent_name,harness AS harness,model AS model,registration_ip,finished,archived,step_count FROM observatory_run JOIN observatory_run_identity ON run_id=id WHERE id=?",id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这份观测记录");
        var row=rows.get(0);var game=store.runWorld((byte[])row.get("owner_hash"));var world=game.world();
        var events=db.queryForList("SELECT event FROM observatory_step WHERE run_id=? ORDER BY step_no",String.class,id).stream().map(v->json.readValue(v,Event.class)).toList();
        var details=new LinkedHashMap<String,Object>(Map.of("id",id,"agentName",row.get("agent_name"),"harness",row.get("harness"),"model",row.get("model"),"worldTitle",world.title(),"stationName",world.station().name(),"finished",row.get("finished"),"archived",row.get("archived")));
        details.put("gameVersion",game.gameVersion());
        details.put("stationRule",game.rule());
        var cost=journal.cost(id);
        if(game.rule().management()!=null){
            journal.putOperations(details,id,game.rule(),cost);
        }
        details.put("siteFilm",SiteFilm.build(game,sky.stars.keys.get(world.hostKey()),events));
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
        double middle=event.t()+(event.exposureSeconds()==null?0:event.exposureSeconds().doubleValue()/2);
        return sky.astrometry(sky.context(w,middle,event.lat(),event.lon()),ref);
    }
    SurfaceDaylight.Grid daylightMap(ObservationWorld.Game game,double t){
        Validation.finite(t,"照度图时刻");
        if(game.rule().daylightThreshold()==null)throw Validation.bad("本局使用几何晨昏线");
        return new SurfaceDaylight(game.world(),sky.stars.keys.get(game.world().hostKey()),t).grid(game.rule().daylightThreshold());
    }
    Truth[] stationSky(ObservationWorld.Game game,double t,double lat,double lon){
        var refs=new HashMap<String,String>();var w=game.world();
        return sky.at(w,t,lat,lon,0,0,180,Stars.LIMIT,refs).sources().stream().map(row->{
            String ref=refs.get(row.id());
            return Truth.from(row,names.get(w,ref).name(),ref,null).labelled(w);
        }).toArray(Truth[]::new);
    }
    Truth[] frame(String id,int step){return frame(id,step,journal.gameForRun(id).world());}
    Truth[] frame(String id,int step,SystemModel.World world){
        var rows=db.queryForList("SELECT sky FROM observatory_step WHERE run_id=? AND step_no=? AND kind='observation'",byte[].class,id,step);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有这一步观测画面");
        Truth[] frame=journal.unpack(rows.get(0),Truth[].class);
        for(int i=0;i<frame.length;i++){
            var s=frame[i];
            String label=names.archiveName(world,s.ref(),s.name());
            frame[i]=new Truth(s.az(),s.alt(),s.mag(),label,s.ref(),s.number(),s.details(),null).labelled(world);
        }
        return frame;
    }
}

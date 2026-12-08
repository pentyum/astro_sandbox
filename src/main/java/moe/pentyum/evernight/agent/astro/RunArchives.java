package moe.pentyum.evernight.agent.astro;

import java.util.*;
import moe.pentyum.evernight.agent.interaction.GodView;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.RunJournal.*;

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

    RunArchives(JdbcTemplate db,TransactionTemplate tx,JsonMapper json,RunJournal journal,
                WorldStore store,Sky sky,TargetIndex names,ReplayFiles files){
        this.db=db;this.tx=tx;this.json=json;this.journal=journal;
        this.store=store;this.sky=sky;this.names=names;this.files=files;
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
        var cost=journal.cost(id);
        if(game.rule().management()!=null){
            details.put("operations",journal.businessState(id,game.rule()).view(game.rule().management(),cost.spent()));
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
        double middle=event.t()+(event.exposureSeconds()==null?0:event.exposureSeconds().doubleValue()/2);
        return sky.astrometry(sky.context(w,middle,event.lat(),event.lon()),ref);
    }
    Truth[] stationSky(WorldStore.Game game,double t,double lat,double lon){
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
        if(Arrays.stream(frame).anyMatch(s->s.details()==null||s.number()!=null&&s.details().angular_diameter_arcsec()==null)){
            // Recover fields absent in older private frames from the recorded anonymous observation.
            var measured=new HashMap<CatalogNumber,Details>();
            for(var s:journal.savedReply(id,step).observation().sources())
                measured.put(s.number(),new Details(s.mag_bp(),s.mag_rp(),s.mag_v(),s.spectral_type(),s.radial_velocity_kms(),
                        s.angular_diameter_arcsec(),s.illuminated_fraction()));
            for(int i=0;i<frame.length;i++){
                var s=frame[i];
                var d=measured.get(s.number());
                if(d==null){
                    if(s.details()!=null)continue;
                    String key=s.ref().startsWith("star:")?s.ref().substring(5):null;
                    if(s.ref().startsWith("body:"))key=world.body(s.ref().substring(5)).starKey();
                    var star=sky.stars.keys.get(key);
                    d=new Details(null,null,null,star==null?null:star.spec,null,null,null);
                }
                frame[i]=new Truth(s.az(),s.alt(),s.mag(),s.name(),s.ref(),s.number(),d,null);
            }
        }
        for(int i=0;i<frame.length;i++){
            var s=frame[i];
            String label=names.archiveName(world,s.ref(),s.name());
            frame[i]=new Truth(s.az(),s.alt(),s.mag(),label,s.ref(),s.number(),s.details(),null).labelled(world);
        }
        return frame;
    }
}

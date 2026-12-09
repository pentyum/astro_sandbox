package moe.pentyum.evernight.agent.astro;

import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

@RestController
class SpectatorApi {
    private final RunArchives archives;
    private final WorldApi worlds;
    private final RunJournal journal;
    private final JdbcTemplate db;
    private final JsonMapper json;
    private final LiveFeed feed;
    private final WorldStore.Game earth;
    private static final Instant J2000=Instant.parse("2000-01-01T12:00:00Z");
    static final double HANGZHOU_LAT=30.2741,HANGZHOU_LON=120.1551;
    SpectatorApi(WorldApi worlds,RunJournal journal,JdbcTemplate db,JsonMapper json,LiveFeed feed,RunArchives archives){
        this.archives=archives;
        this.worlds=worlds;this.journal=journal;this.db=db;this.json=json;this.feed=feed;
        var solar=worlds.population.draw(new WorldFactory.Options("solar","planet",true,null,WorldStore.Movement.coordinates,false));
        var w=new World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        earth=new WorldStore.Game(w,new WorldStore.StationRule(true,HANGZHOU_LAT,HANGZHOU_LON,false));
    }
    private static ResponseStatusException ended(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"这次运行当前未在直播");}
    @GetMapping(value="/api/watch/runs/{id}/stream",produces="text/event-stream;charset=UTF-8")
    SseEmitter stream(@PathVariable UUID id,jakarta.servlet.http.HttpServletRequest request){
        if(db.queryForObject("SELECT COUNT(*) FROM observatory_run WHERE id=? AND finished=FALSE",Integer.class,id.toString())==0)throw ended();
        var session=request.getSession(false);
        return feed.subscribe(id.toString(),()->PlayerAccess.canWatch(session));
    }
    @GetMapping("/api/watch/runs/{id}")
    @Transactional(readOnly=true)
    public Object live(@PathVariable UUID id){
        String run=id.toString();
        var rows=db.queryForList("SELECT owner_hash,step_count FROM observatory_run WHERE id=? AND NOT finished",run);
        if(rows.isEmpty())throw ended();
        var row=rows.get(0);
        var game=worlds.store.runWorld((byte[])row.get("owner_hash"));
        int step=((Number)row.get("step_count")).intValue();
        RunJournal.Event event=null;
        if(step>0)event=json.readValue(db.queryForObject("SELECT event FROM observatory_step WHERE run_id=? AND step_no=?",String.class,run,step),RunJournal.Event.class);
        var observations=db.queryForList("SELECT event FROM observatory_step WHERE run_id=? AND kind='observation' ORDER BY step_no DESC LIMIT 1",String.class,run);
        var observed=observations.isEmpty()?null:json.readValue(observations.getFirst(),RunJournal.Event.class);
        // A purchase or remote dispatch can have a different site and time than the last captured sky.
        double t=observed==null?0:observed.t(),lat=observed==null?game.rule().lat():observed.lat(),lon=observed==null?game.rule().lon():observed.lon();
        var stars=observed==null?archives.stationSky(game,t,lat,lon):archives.frame(run,observed.step(),game.world());
        double middle=t+(observed==null||observed.exposureSeconds()==null?0:observed.exposureSeconds().doubleValue()/2);
        var result=snapshot(game,middle,lat,lon,stars);
        result.put("gameRule",game.rule());
        result.put("step",event==null?null:feed.visible(event));
        return result;
    }
    record LiveObservation(int step,RunJournal.Capture observation){}
    @GetMapping("/api/watch/runs/{id}/observation")
    @Transactional(readOnly=true)
    public LiveObservation liveObservation(@PathVariable UUID id,@RequestParam(defaultValue="0") int after){
        String run=id.toString();
        var steps=db.queryForList("""
                SELECT COALESCE((SELECT MAX(s.step_no) FROM observatory_step s
                    WHERE s.run_id=r.id AND s.kind='observation'),0)
                FROM observatory_run r WHERE r.id=? AND NOT r.finished""",Integer.class,run);
        if(steps.isEmpty())throw ended();
        int step=steps.get(0);
        return new LiveObservation(step,step>after&&step>0?journal.savedReply(run,step).observation():null);
    }
    @PostMapping("/api/admin/games/{id}/world")
    WorldStore.Keys manageGame(@PathVariable UUID id){return worlds.store.manageGame(id);}
    @PostMapping("/api/admin/earth/world")
    WorldStore.Keys manageEarth(jakarta.servlet.http.HttpSession session){
        var keys=(WorldStore.Keys)session.getAttribute("earthManagement");
        if(keys==null){
            keys=worlds.store.earthManagementTemplate(earth.world(),new WorldStore.Coordinates(HANGZHOU_LAT,HANGZHOU_LON));
            session.setAttribute("earthManagement",keys);
        }
        return keys;
    }
    @GetMapping("/api/watch/earth")
    Object earth(@RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon){
        return browse(null,"earth",t,lat,lon);
    }
    record Preview(double t,Double lat,Double lon,List<RunJournal.Numbered> stars,CatalogDetector.Band band){}
    @GetMapping("/api/observe/earth")
    Preview preview(@RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,
                         @RequestParam(required=false) Double lon,@RequestParam(defaultValue="G") CatalogDetector.Band band){
        return preview(earth,browseTime(t,null,null),lat,lon,band);
    }
    @GetMapping("/api/watch/preview")
    @Transactional(readOnly=true)
    public Preview spectatorPreview(@RequestParam(required=false) UUID gameId,@RequestParam(required=false) String body,
            @RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,
            @RequestParam(required=false) Double lon,@RequestParam(defaultValue="G") CatalogDetector.Band band){
        var game=browseSite(browseGame(gameId),body);
        if(!game.rule().revealStartCoordinates() && (lat==null)!=(lon==null))throw WorldFactory.bad("请同时指定经纬度");
        return preview(game,browseTime(t,gameId,body),lat,lon,band);
    }
    private static double browseTime(Double t,UUID gameId,String body){
        if(t!=null)return t;
        return gameId!=null && body==null?0:Duration.between(J2000,Instant.now()).getSeconds();
    }
    private Preview preview(WorldStore.Game game,double time,Double lat,Double lon,CatalogDetector.Band band){
        var site=game.rule().resolve(lat,lon);
        double width=Seeing.widthFactor(Seeing.at(game,site),1);
        var detector=new CatalogDetector(game.rule().photometricNoise(),game.rule().fluxNoisePercent(),CatalogDetector.REFERENCE_SECONDS,width);
        double limit=detector.limitingMagnitude();
        var sky=worlds.sky;
        var context=sky.context(game.world(),time,site.lat(),site.lon());
        var field=sky.catalogue(context,time,site.lat(),site.lon(),0,0,180,detector.candidateGLimit(band,limit),null);
        var shuffled=new ArrayList<>(field.sources());
        var random=java.util.concurrent.ThreadLocalRandom.current();
        Collections.shuffle(shuffled,random);
        // Each free-browsing request is a standalone catalog outside any Agent run.
        var stars=new ArrayList<RunJournal.Numbered>();
        for(var row:shuffled){
            Double magnitude=detector.measure(band.magnitude(row),limit,random);
            if(magnitude!=null)stars.add(RunJournal.Numbered.measured(new CatalogNumber(1,stars.size()+1),row,band,magnitude,game.rule().astrometricNoise()?game.rule().astrometrySigmaArcsec()*width:0,false,random));
        }
        boolean hidden=!game.rule().revealStartCoordinates() && lat==null && lon==null;
        return new Preview(time,hidden?null:site.lat(),hidden?null:site.lon(),stars,band);
    }
    @GetMapping("/api/watch/sky")
    @Transactional(readOnly=true)
    public Map<String,Object> browse(@RequestParam(required=false) UUID gameId,@RequestParam(required=false) String body,
            @RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon){
        var base=browseGame(gameId);
        var game=browseSite(base,body);
        double time=browseTime(t,gameId,body);
        var site=game.rule().resolve(lat,lon);GalaxyApi.finite(time,"时刻");
        var result=snapshot(game,time,site.lat(),site.lon(),archives.stationSky(game,time,site.lat(),site.lon()));
        if(gameId!=null)result.put("gameRule",base.rule());
        return result;
    }
    @GetMapping("/api/watch/target")
    @Transactional(readOnly=true)
    public TargetAstrometry target(@RequestParam(required=false) UUID gameId,@RequestParam String body,
            @RequestParam String ref,@RequestParam double t,@RequestParam double lat,@RequestParam double lon){
        var game=browseSite(browseGame(gameId),body);
        return worlds.sky.astrometry(worlds.sky.context(game.world(),t,lat,lon),ref);
    }
    private WorldStore.Game browseGame(UUID gameId){
        if(gameId==null)return earth;
        var owners=db.queryForList("""
                SELECT g.owner_hash FROM observatory_game g WHERE g.id=? AND g.closed_at IS NULL
                AND (g.listed OR EXISTS(SELECT 1 FROM observatory_run r WHERE r.owner_hash=g.owner_hash AND NOT r.finished))
                """,byte[].class,gameId.toString());
        if(owners.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"该对局已结束或未公开");
        return worlds.store.runWorld(owners.get(0));
    }
    private WorldStore.Game browseSite(WorldStore.Game base,String body){
        var world=base.world();
        String station=body==null?world.stationKey():body;
        if(world.bodies().stream().noneMatch(b->b.key().equals(station)))throw WorldFactory.bad("请选择该恒星系中的天体");
        var siteWorld=new World(world.salt(),world.hostKey(),world.title(),station,world.solar(),world.backgroundExclusions(),world.bodies());
        var rule=base.rule();
        var browseRule=new WorldStore.StationRule(WorldStore.Movement.coordinates,rule.lat(),rule.lon(),false,
                rule.revealStartCoordinates(),rule.allowDaylightObservation(),rule.photometricNoise(),rule.fluxNoisePercent(),rule.allowWebSearch(),rule.revealLandingScope(),rule.landingScope(),rule.astrometricNoise(),rule.astrometrySigmaArcsec(),rule.management(),rule.seeing(),rule.daylightThreshold());
        return new WorldStore.Game(siteWorld,browseRule,base.gameVersion(),base.referenceTemperaturesK());
    }
    private Map<String,Object> snapshot(WorldStore.Game game,double t,double lat,double lon,RunJournal.Truth[] stars){
        var result=new LinkedHashMap<String,Object>();
        result.put("world",worlds.describe(game));result.put("scene",worlds.scene(game,t,lat,lon));
        result.put("t",t);result.put("lat",lat);result.put("lon",lon);result.put("stars",stars);
        var context=worlds.sky.context(game.world(),t,lat,lon);
        var site=context.site();result.put("position_pc",context.eye().p());
        result.put("axes",Map.of("north",site.north(),"east",site.east(),"up",site.up()));
        var terms=new HashMap<String,String>();
        for(var row:stars){
            String key=row.ref().startsWith("star:")?row.ref().substring(5):game.world().body(row.ref().substring(5)).starKey();
            if(key!=null)terms.put(row.ref(),worlds.targets.searchTerms(key));
        }
        result.put("searchTerms",terms);
        return result;
    }
}

package moe.pentyum.evernight.agent.astro;

import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

@RestController
class SpectatorApi {
    private final RunArchives archives;
    private final WorldView worlds;
    private final WorldStore store;
    private final Sky sky;
    private final TargetIndex targets;
    private final PreviewCapacity capacity;
    private final RunJournal journal;
    private final JdbcTemplate db;
    private final JsonMapper json;
    private final LiveFeed feed;
    private final ObservationWorld.Game earth;
    private static final Instant J2000=Instant.parse("2000-01-01T12:00:00Z");
    static final double HANGZHOU_LAT=30.2741,HANGZHOU_LON=120.1551;
    SpectatorApi(WorldView worlds,WorldStore store,Population population,Sky sky,TargetIndex targets,
                 PreviewCapacity capacity,RunJournal journal,JdbcTemplate db,JsonMapper json,LiveFeed feed,RunArchives archives){
        this.archives=archives;
        this.store=store;this.sky=sky;this.targets=targets;this.capacity=capacity;
        this.worlds=worlds;this.journal=journal;this.db=db;this.json=json;this.feed=feed;
        var solar=population.draw(new GameOptions("solar","planet",true,null,ObservationWorld.Movement.coordinates,false));
        var w=new World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        earth=new ObservationWorld.Game(w,new ObservationWorld.StationRule(true,HANGZHOU_LAT,HANGZHOU_LON,false));
    }
    private static ResponseStatusException ended(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"这次运行当前未在直播");}
    @GetMapping(value="/api/watch/runs/{id}/stream",produces="text/event-stream;charset=UTF-8")
    SseEmitter stream(@PathVariable UUID id,jakarta.servlet.http.HttpServletRequest request){
        if(db.queryForObject("SELECT COUNT(*) FROM observatory_run WHERE id=? AND finished=FALSE",Integer.class,id.toString())==0)throw ended();
        var session=request.getSession(false);
        return feed.subscribe(id.toString(),()->PlayerAccess.canWatch(session));
    }
    @GetMapping("/api/watch/runs/{id}")
    public Object live(@PathVariable UUID id){
        String run=id.toString();
        // Get both event IDs in one statement. Worlds and committed frames are immutable.
        var rows=db.queryForList("""
            SELECT r.owner_hash,s.event AS latest,o.event AS observed
              FROM observatory_run r JOIN observatory_totals m ON m.run_id=r.id
              LEFT JOIN observatory_step s ON s.run_id=r.id AND s.step_no=r.step_count
              LEFT JOIN observatory_step o ON o.run_id=r.id AND o.step_no=m.last_observation
              WHERE r.id=? AND NOT r.finished""",run);
        if(rows.isEmpty())throw ended();
        var row=rows.getFirst();
        var game=store.runWorld((byte[])row.get("owner_hash"));
        var event=row.get("latest")==null?null:json.readValue((String)row.get("latest"),RunProtocol.Event.class);
        var observed=row.get("observed")==null?null:json.readValue((String)row.get("observed"),RunProtocol.Event.class);
        double t=observed==null?0:observed.t(),lat=observed==null?game.rule().lat():observed.lat(),lon=observed==null?game.rule().lon():observed.lon();
        var stars=observed==null?capacity.compute(()->archives.stationSky(game,t,lat,lon)):archives.frame(run,observed.step(),game.world());
        double middle=t+(observed==null||observed.exposureSeconds()==null?0:observed.exposureSeconds().doubleValue()/2);
        var result=snapshot(game,middle,lat,lon,stars);
        result.put("gameRule",game.rule());
        result.put("step",event==null?null:feed.visible(event));
        return result;
    }
    record LiveObservation(int step,Measurement.Capture observation){}
    @GetMapping("/api/watch/runs/{id}/observation")
    public LiveObservation liveObservation(@PathVariable UUID id,@RequestParam(defaultValue="0") int after){
        String run=id.toString();
        var steps=db.queryForList("""
                SELECT COALESCE(m.last_observation,0)
                FROM observatory_run r JOIN observatory_totals m ON m.run_id=r.id WHERE r.id=? AND NOT r.finished""",Integer.class,run);
        if(steps.isEmpty())throw ended();
        int step=steps.get(0);
        return new LiveObservation(step,step>after&&step>0?journal.savedReply(run,step).observation():null);
    }
    @PostMapping("/api/admin/games/{id}/world")
    WorldStore.Keys manageGame(@PathVariable UUID id){return store.manageGame(id);}
    @PostMapping("/api/admin/earth/world")
    WorldStore.Keys manageEarth(jakarta.servlet.http.HttpSession session){
        var keys=(WorldStore.Keys)session.getAttribute("earthManagement");
        if(keys==null){
            keys=store.earthManagementTemplate(earth.world(),new ObservationWorld.Coordinates(HANGZHOU_LAT,HANGZHOU_LON));
            session.setAttribute("earthManagement",keys);
        }
        return keys;
    }
    @GetMapping("/api/watch/earth")
    Object earth(@RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon){
        return browse(null,"earth",t,lat,lon);
    }
    record Preview(double t,Double lat,Double lon,List<Measurement.Numbered> stars,CatalogDetector.Band band){}
    @GetMapping("/api/observe/earth")
    Preview preview(@RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,
                         @RequestParam(required=false) Double lon,@RequestParam(defaultValue="G") CatalogDetector.Band band){
        return preview(earth,browseTime(t,null,null),lat,lon,band);
    }
    @GetMapping("/api/watch/preview")
    public Preview spectatorPreview(@RequestParam(required=false) UUID gameId,@RequestParam(required=false) String body,
            @RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,
            @RequestParam(required=false) Double lon,@RequestParam(defaultValue="G") CatalogDetector.Band band){
        var game=browseSite(browseGame(gameId),body);
        if(game.rule().imaging())throw Validation.bad("图像局请跟随一次已完成的观测查看 FITS，无法免费预览星表");
        if(!game.rule().revealStartCoordinates() && (lat==null)!=(lon==null))throw Validation.bad("请同时指定经纬度");
        return preview(game,browseTime(t,gameId,body),lat,lon,band);
    }
    private static double browseTime(Double t,UUID gameId,String body){
        if(t!=null)return t;
        return gameId!=null && body==null?0:Duration.between(J2000,Instant.now()).getSeconds();
    }
    private Preview preview(ObservationWorld.Game game,double time,Double lat,Double lon,CatalogDetector.Band band){
        var site=game.rule().resolve(lat,lon);
        double width=Seeing.widthFactor(Seeing.at(game,site),1);
        var detector=new CatalogDetector(game.rule().photometricNoise(),game.rule().fluxNoisePercent(),CatalogDetector.REFERENCE_SECONDS,width);
        double depth=detector.limitingMagnitude();
        boolean legacy=ObservationWorld.legacyCatalogue(game.rule().management(),game.rule().classicFieldWidthDeg());
        double limit=legacy?Math.min(ObservationWorld.LEGACY_MAX_MAG,depth):depth;
        double cutoff=detector.candidateGLimit(band,limit);
        var key=new PreviewCapacity.Field(game.world().salt(),game.world().stationKey(),time,site.lat(),site.lon(),cutoff);
        var field=capacity.field(key,()->{
            var context=sky.context(game.world(),time,site.lat(),site.lon());
            return sky.catalogue(context,time,site.lat(),site.lon(),0,0,180,cutoff,null);
        });
        var shuffled=new ArrayList<>(field.sources());
        var random=java.util.concurrent.ThreadLocalRandom.current();
        Collections.shuffle(shuffled,random);
        // Each free-browsing request is a standalone catalog outside any Agent run.
        var stars=new ArrayList<Measurement.Numbered>();
        for(var row:shuffled){
            Double magnitude=detector.measure(band.magnitude(row),limit,random);
            if(magnitude!=null)stars.add(Measurement.Numbered.measured(new CatalogNumber(1,stars.size()+1),row,band,magnitude,game.rule().astrometricNoise()?game.rule().astrometrySigmaArcsec()*width:0,false,random));
        }
        boolean hidden=!game.rule().revealStartCoordinates() && lat==null && lon==null;
        return new Preview(time,hidden?null:site.lat(),hidden?null:site.lon(),stars,band);
    }
    @GetMapping("/api/watch/sky")
    public Map<String,Object> browse(@RequestParam(required=false) UUID gameId,@RequestParam(required=false) String body,
            @RequestParam(required=false) Double t,@RequestParam(required=false) Double lat,@RequestParam(required=false) Double lon){
        var base=browseGame(gameId);
        var game=browseSite(base,body);
        double time=browseTime(t,gameId,body);
        var site=game.rule().resolve(lat,lon);Validation.finite(time,"时刻");
        var result=capacity.compute(()->snapshot(game,time,site.lat(),site.lon(),archives.stationSky(game,time,site.lat(),site.lon())));
        if(gameId!=null)result.put("gameRule",base.rule());
        return result;
    }
    @GetMapping("/api/watch/target")
    public TargetAstrometry target(@RequestParam(required=false) UUID gameId,@RequestParam String body,
            @RequestParam String ref,@RequestParam double t,@RequestParam double lat,@RequestParam double lon){
        var game=browseSite(browseGame(gameId),body);
        return sky.astrometry(sky.context(game.world(),t,lat,lon),ref);
    }
    private ObservationWorld.Game browseGame(UUID gameId){
        if(gameId==null)return earth;
        var owners=db.queryForList("""
                SELECT g.owner_hash FROM observatory_game g WHERE g.id=? AND g.closed_at IS NULL
                AND (g.listed OR EXISTS(SELECT 1 FROM observatory_run r WHERE r.owner_hash=g.owner_hash AND NOT r.finished))
                """,byte[].class,gameId.toString());
        if(owners.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"该对局已结束或未公开");
        return store.runWorld(owners.get(0));
    }
    private ObservationWorld.Game browseSite(ObservationWorld.Game base,String body){
        var world=base.world();
        String station=body==null?world.stationKey():body;
        if(world.bodies().stream().noneMatch(b->b.key().equals(station)))throw Validation.bad("请选择该恒星系中的天体");
        var siteWorld=new World(world.salt(),world.hostKey(),world.title(),station,world.solar(),world.backgroundExclusions(),world.bodies());
        var rule=base.rule();
        var browseRule=new ObservationWorld.StationRule(ObservationWorld.Movement.coordinates,rule.lat(),rule.lon(),false,
                rule.revealStartCoordinates(),rule.allowDaylightObservation(),rule.photometricNoise(),rule.fluxNoisePercent(),rule.allowWebSearch(),rule.revealLandingScope(),rule.landingScope(),rule.astrometricNoise(),rule.astrometrySigmaArcsec(),rule.management(),rule.seeing(),rule.daylightThreshold(),rule.classicFieldWidthDeg(),rule.observationMode());
        return new ObservationWorld.Game(siteWorld,browseRule,base.gameVersion(),base.referenceTemperaturesK());
    }
    private Map<String,Object> snapshot(ObservationWorld.Game game,double t,double lat,double lon,Measurement.Truth[] stars){
        var result=new LinkedHashMap<String,Object>();
        result.put("world",worlds.describe(game));result.put("scene",worlds.scene(game,t,lat,lon));
        result.put("t",t);result.put("lat",lat);result.put("lon",lon);result.put("stars",stars);
        var context=sky.context(game.world(),t,lat,lon);
        var site=context.site();result.put("position_pc",context.eye().p());
        result.put("axes",Map.of("north",site.north(),"east",site.east(),"up",site.up()));
        var terms=new HashMap<String,String>();
        for(var row:stars){
            String key=row.ref().startsWith("star:")?row.ref().substring(5):game.world().body(row.ref().substring(5)).starKey();
            if(key!=null)terms.put(row.ref(),targets.searchTerms(key));
        }
        result.put("searchTerms",terms);
        return result;
    }
}

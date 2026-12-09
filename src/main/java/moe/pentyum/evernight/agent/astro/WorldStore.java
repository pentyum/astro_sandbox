package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.interaction.SessionTokens;
import moe.pentyum.evernight.agent.interaction.Match;
import java.security.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.boot.info.BuildProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

@Service
@org.springframework.context.annotation.DependsOn("accounts")
class WorldStore {
    record Keys(String ownerKey,String gameId){}
    private final PvpStore pvp;
    private final JdbcTemplate jdbc;private final JsonMapper json;private final SecureRandom rng=new SecureRandom();
    private final WorldFactory factory;private final String version;
    WorldStore(JdbcTemplate jdbc,JsonMapper json,WorldFactory factory,BuildProperties build,PvpStore pvp){
        this.pvp=pvp;
        this.factory=factory;this.version=build.getVersion();
        this.jdbc=jdbc;this.json=json;
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_world (owner_hash BINARY(32) PRIMARY KEY, settings JSON NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_player_grant (grant_hash BINARY(32) PRIMARY KEY, owner_hash BINARY(32) NOT NULL, FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash) ON DELETE CASCADE) ENGINE=InnoDB");
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS observatory_game (
                id CHAR(36) CHARACTER SET ascii PRIMARY KEY,owner_hash BINARY(32) NOT NULL UNIQUE,
                creator_id BIGINT NULL,listed BOOLEAN NOT NULL,closed_at TIMESTAMP(6) NULL,
                FOREIGN KEY(creator_id) REFERENCES observatory_account(id),
                FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash)) ENGINE=InnoDB""");
    }
    @Transactional
    public Keys manageRun(String id){
        var found=jdbc.queryForList("SELECT owner_hash FROM observatory_run WHERE id=?",byte[].class,id);
        if(found.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"运行不存在");
        return managementKeys(found.get(0));
    }
    @Transactional
    public Keys manageGame(UUID id){return managementKeys(room(id.toString(),false).owner());}
    private Keys managementKeys(byte[] owner){
        String grant=token();
        jdbc.update("INSERT INTO observatory_player_grant(grant_hash,owner_hash) VALUES(?,?)",digest(grant),owner);
        return new Keys(grant,jdbc.queryForObject("SELECT id FROM observatory_game WHERE owner_hash=?",String.class,owner));
    }
    private String token(){return SessionTokens.base64Url(24);}
    private static byte[] digest(String s){
        try{return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    Game runWorld(byte[] ownerHash){
        return decode(jdbc.queryForObject("SELECT settings FROM observatory_world WHERE owner_hash=?",String.class,ownerHash));
    }
    static String opaque(long seed,String id){
        return HexFormat.of().formatHex(digest(seed+"/"+id),0,10);
    }
    record Coordinates(double lat, double lon) {}
    enum Movement { fixed, surface, coordinates }
    record SurfaceMove(Double bearingDeg, Double distanceKm) {
        Coordinates destination(Coordinates from,Ellipsoid shape){
            if(bearingDeg==null || distanceKm==null)
                throw WorldFactory.bad("地表移动需要同时给出方位角 bearingDeg 和距离 distanceKm");
            GalaxyApi.finite(bearingDeg,"移动方位角");
            GalaxyApi.range(distanceKm,0,Double.MAX_VALUE,"移动距离（km）");
            var track=SurfaceTrack.directed(shape,from,bearingDeg);
            double phase=track.phase(distanceKm);
            return phase==0?from:track.site(phase);
        }
    }
    record AgentRule(Movement movementMode,boolean revealStartCoordinates,Double lat,Double lon,boolean timeForwardOnly,
                     boolean allowDaylightObservation,boolean photometricNoise,double fluxNoisePercent,boolean allowWebSearch,
                     boolean revealLandingScope,@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                     Population.LandingScope landingScope, boolean astrometricNoise,double astrometrySigmaArcsec,ObservatoryBusiness.Config management,Seeing.Config seeing,Double daylightThreshold){
        @com.fasterxml.jackson.annotation.JsonProperty public String gameMode(){return management==null?"classic":"management";}
        @com.fasterxml.jackson.annotation.JsonProperty
        public double limitingMag(){return CatalogDetector.limitingMagnitude(fluxNoisePercent);}
    }
    record StationRule(Movement movementMode,double lat,double lon,boolean timeForwardOnly,boolean revealStartCoordinates,
                       boolean allowDaylightObservation,boolean photometricNoise,double fluxNoisePercent,boolean allowWebSearch,boolean revealLandingScope,Population.LandingScope landingScope,
                       boolean astrometricNoise,double astrometrySigmaArcsec,ObservatoryBusiness.Config management,Seeing.Config seeing,Double daylightThreshold) {
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String gameMode(){return management==null?"classic":"management";}
        StationRule(Movement mode,double lat,double lon,boolean forward,boolean reveal,boolean daylight,boolean noise,double sigma,
                    boolean web,boolean disclose,Population.LandingScope scope,boolean astrometric,double positionSigma,
                    ObservatoryBusiness.Config management,Seeing.Config seeing){
            this(mode,lat,lon,forward,reveal,daylight,noise,sigma,web,disclose,scope,astrometric,positionSigma,management,seeing,SurfaceDaylight.THRESHOLD);
        }
        StationRule(Movement mode,double lat,double lon,boolean forward,boolean reveal,boolean daylight,boolean noise,double sigma){
            this(mode,lat,lon,forward,reveal,daylight,noise,sigma,true,false,null,false,0,null,null);
        }
        StationRule(Movement mode,double lat,double lon,boolean timeForwardOnly,boolean revealStartCoordinates,boolean allowDaylightObservation){
            this(mode,lat,lon,timeForwardOnly,revealStartCoordinates,allowDaylightObservation,false,ObservationRules.FLUX_SIGMA.defaultValue());
        }
        StationRule(boolean allow,double lat,double lon,boolean timeForwardOnly){
            this(allow?Movement.coordinates:Movement.fixed,lat,lon,timeForwardOnly,true,false);
        }
        boolean allowStationMove(){return movementMode!=Movement.fixed;}
        StationRule forNewMatch(){
            var model=seeing;
            if(model!=null && model.thermal()==null)
                model=new Seeing.Config(model.correlationDeg(),model.medianArcsec(),model.logScatter(),null,ObservationRules.thermal(null));
            if(management==null && model==seeing && daylightThreshold!=null)return this;
            return new StationRule(management==null?movementMode:Movement.surface,lat,lon,management!=null||timeForwardOnly,
                    management==null&&revealStartCoordinates,management==null&&allowDaylightObservation,photometricNoise,fluxNoisePercent,
                    allowWebSearch,revealLandingScope,landingScope,astrometricNoise,astrometrySigmaArcsec,management,model);
        }
        AgentRule forAgent(){
            return new AgentRule(movementMode,revealStartCoordinates,revealStartCoordinates?lat:null,revealStartCoordinates?lon:null,
                    timeForwardOnly,allowDaylightObservation,photometricNoise,fluxNoisePercent,allowWebSearch,
                    revealLandingScope && landingScope!=null,revealLandingScope?landingScope:null,astrometricNoise,astrometrySigmaArcsec,management,seeing,daylightThreshold);
        }
        StationRule forRevisedWorld(World revised){
            if(landingScope==null)return this;
            boolean applies=landingScope.includes(revised.solar(),revised.station().kind(),revised.station().real());
            if(applies&&Boolean.TRUE.equals(landingScope.catalogueStarsOnly())&&Boolean.TRUE.equals(landingScope.earthExcluded()))return this;
            var scope=applies?new Population.LandingScope(landingScope.area(),landingScope.target(),landingScope.realOnly()):
                    new Population.LandingScope(null,null,false);
            return new StationRule(movementMode,lat,lon,timeForwardOnly,revealStartCoordinates,allowDaylightObservation,
                    photometricNoise,fluxNoisePercent,allowWebSearch,revealLandingScope,scope,astrometricNoise,astrometrySigmaArcsec,management,seeing,daylightThreshold);
        }
        Coordinates nextSite(Coordinates previous,boolean hidden,Double latitude,Double longitude,SurfaceMove move,Ellipsoid shape){
            if(move!=null){
                if(movementMode!=Movement.surface||latitude!=null||longitude!=null)
                    throw WorldFactory.bad("仅按地表距离移动时可使用 move，且不能同时指定 lat 或 lon");
                return move.destination(previous,shape);
            }
            if(latitude==null&&longitude==null)return previous;
            if(movementMode==Movement.surface || movementMode==Movement.fixed&&hidden)
                throw WorldFactory.bad("本局移动规则不接受经纬度");
            if(hidden&&(latitude==null||longitude==null))
                throw WorldFactory.bad("指定新站点时须同时给出 lat 和 lon");
            return resolve(latitude==null?previous.lat():latitude,longitude==null?previous.lon():longitude);
        }
        Coordinates resolve(Double requestedLat, Double requestedLon) {
            double latitude = requestedLat == null ? lat : requestedLat;
            double longitude = requestedLon == null ? lon : requestedLon;
            GalaxyApi.range(latitude, -90, 90, "站点纬度");
            GalaxyApi.finite(longitude, "站点东经");
            if (!allowStationMove()) {
                if (Math.abs(latitude-lat)>1e-9 || Math.abs(Math.IEEEremainder(longitude-lon, 360))>1e-9)
                    throw WorldFactory.bad("本局站点已固定，请使用开局的经纬度。");
                return new Coordinates(lat, lon);
            }
            return new Coordinates(latitude, longitude);
        }
    }
    record Game(World world, StationRule rule,String gameVersion,Map<String,Double> referenceTemperaturesK) {
        Game(World world,StationRule rule){this(world,rule,null,Map.of());}
    }
    StationRule newRule(WorldFactory.Options opts) {
        double lat = Math.toDegrees(Math.asin(2*rng.nextDouble()-1));
        double lon = 360*rng.nextDouble()-180;
        return ObservationRules.startingAt(opts,Math.round(lat*1000)/1000d,Math.round(lon*1000)/1000d);
    }
    record Opening(String gameId,Keys keys,StationRule stationRule){}
    @Transactional
    public Keys save(World w){return save(w,newRule(null));}
    @Transactional
    public Keys save(World w,StationRule rule){
        if(rule.management()!=null && rule.management().competitive())throw WorldFactory.bad("请从新开一局创建 PvP 房间");
        return persist(w,rule,false,null).keys();
    }
    @Transactional
    public Keys earthManagementTemplate(World w,Coordinates site){
        var draft=persist(w,ObservationRules.startingAt(null,site.lat,site.lon),false,null);
        jdbc.update("UPDATE observatory_game SET closed_at=CURRENT_TIMESTAMP(6) WHERE id=?",draft.gameId());
        return draft.keys();
    }
    @Transactional
    public Opening open(World w,StationRule rule,long creator){
        if(w.isEarth(w.stationKey()))throw WorldFactory.bad("地球不能作为开局落点");
        var opening=persist(w,rule,true,creator);
        if(rule.management()!=null && rule.management().competitive()){
            pvp.create(opening.gameId());
        }
        return opening;
    }
    private Opening persist(World w,StationRule rule,boolean listed,Long creator){
        // A new room cloned from a historical archive gets today's mode constraints.
        rule=rule.forNewMatch();
        ObjectNode snapshot=json.valueToTree(w);
        if(rule.seeing()!=null)snapshot.set("referenceTemperaturesK",json.valueToTree(factory.referenceTemperatures(w)));
        snapshot.put("gameVersion",version);
        snapshot.set("stationRule",json.valueToTree(rule));
        String owner=token();
        String id=UUID.randomUUID().toString();byte[] ownerHash=digest(owner);
        jdbc.update("INSERT INTO observatory_world(owner_hash,settings) VALUES(?,?)",
                ownerHash,json.writeValueAsString(snapshot));
        jdbc.update("INSERT INTO observatory_game(id,owner_hash,creator_id,listed) VALUES(?,?,?,?)",id,ownerHash,creator,listed);
        return new Opening(id,new Keys(owner,id),rule);
    }
    void requireOpen(byte[] owner){
        var rows=jdbc.queryForList("SELECT closed_at IS NULL FROM observatory_game WHERE owner_hash=? FOR SHARE",Boolean.class,owner);
        if(rows.isEmpty()||!rows.get(0))throw closed();
    }
    static ResponseStatusException closed(){return new ResponseStatusException(HttpStatus.CONFLICT,"对局已结束");}
    record Room(String id,byte[] owner,Long creatorId,boolean closed) implements Match {
        boolean canManage(Accounts.User user){
            return user.admin() || Objects.equals(creatorId,user.id());
        }
    }
    Room room(String id,boolean lock){
        var rows=jdbc.query("SELECT owner_hash,creator_id,closed_at FROM observatory_game WHERE id=?"+(lock?" FOR UPDATE":""),
                (r,n)->new Room(id,r.getBytes(1),r.getObject(2,Long.class),r.getTimestamp(3)!=null),id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"对局不存在");
        return rows.get(0);
    }
    World owner(String key){return ownerGame(key).world();}
    record AdminMatch(String id,boolean open,boolean listedOrPlayed){}
    AdminMatch adminMatch(String ownerKey){
        byte[] hash=digest(ownerKey);
        return jdbc.queryForObject("""
            SELECT g.id,g.closed_at IS NULL,g.listed OR EXISTS(SELECT 1 FROM observatory_run r WHERE r.owner_hash=g.owner_hash)
            FROM observatory_game g WHERE g.owner_hash=COALESCE((SELECT owner_hash FROM observatory_player_grant WHERE grant_hash=?),?)
            """,(r,n)->new AdminMatch(r.getString(1),r.getBoolean(2),r.getBoolean(3)),hash,hash);
    }
    Game ownerGame(String key){
        if(key==null||!key.matches("[A-Za-z0-9_-]{32}"))throw denied();
        byte[] hash=digest(key);
        var found=jdbc.queryForList("""
                SELECT settings FROM observatory_world WHERE owner_hash=COALESCE(
                    (SELECT owner_hash FROM observatory_player_grant WHERE grant_hash=?),?)
                """,String.class,hash,hash);
        if(found.isEmpty())throw denied();
        return decode(found.get(0));
    }
    private Game decode(String settings){
        ObjectNode node=(ObjectNode)json.readTree(settings);
        var rule=json.treeToValue(node.required("stationRule"),StationRule.class);
        Objects.requireNonNull(rule.movementMode(),"对局缺少移动规则");
        String gameVersion=node.path("gameVersion").asString(null);
        node.remove("gameVersion");node.remove("stationRule");
        var stored=node.remove("referenceTemperaturesK");
        Map<String,Double> temperatures=stored==null?Map.of():json.treeToValue(stored,new tools.jackson.core.type.TypeReference<Map<String,Double>>(){});
        return new Game(factory.withStellarData(json.treeToValue(node,World.class)),rule,gameVersion,Map.copyOf(temperatures));
    }
    private static ResponseStatusException denied(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"需要该局对应的访问密钥");}
}

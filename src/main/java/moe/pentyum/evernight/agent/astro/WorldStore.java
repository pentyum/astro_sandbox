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
class WorldStore {
    record Keys(String ownerKey,String agentKey){}
    private final JdbcTemplate jdbc;private final JsonMapper json;private final SecureRandom rng=new SecureRandom();
    private final WorldFactory factory;private final String version;
    WorldStore(JdbcTemplate jdbc,JsonMapper json,WorldFactory factory,BuildProperties build){
        this.factory=factory;this.version=build.getVersion();
        this.jdbc=jdbc;this.json=json;
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_world (owner_hash BINARY(32) PRIMARY KEY, agent_hash BINARY(32) NOT NULL UNIQUE, settings JSON NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_world_invite (invite_hash BINARY(32) PRIMARY KEY,owner_hash BINARY(32) NOT NULL,FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash) ON DELETE CASCADE) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_player_grant (grant_hash BINARY(32) PRIMARY KEY, owner_hash BINARY(32) NOT NULL, FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash) ON DELETE CASCADE) ENGINE=InnoDB");
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS observatory_game (
                id CHAR(36) CHARACTER SET ascii PRIMARY KEY,owner_hash BINARY(32) NOT NULL UNIQUE,
                close_hash BINARY(32) NOT NULL,listed BOOLEAN NOT NULL,closed_at TIMESTAMP(6) NULL,
                FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash)) ENGINE=InnoDB""");
        jdbc.update("""
            INSERT IGNORE INTO observatory_game(id,owner_hash,close_hash,listed)
            SELECT UUID(),w.owner_hash,w.owner_hash,FALSE FROM observatory_world w
            LEFT JOIN observatory_game g ON g.owner_hash=w.owner_hash WHERE g.id IS NULL""");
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
        String invitation=token();
        jdbc.update("INSERT INTO observatory_world_invite(invite_hash,owner_hash) VALUES(?,?)",digest(invitation),owner);
        return grant(owner,invitation);
    }
    Keys adopt(String agentKey){return grant(inviteOwner(agentKey),agentKey);}
    private Keys grant(byte[] world,String agentKey){
        if(agentKey==null||!agentKey.matches("[A-Za-z0-9_-]{32}"))throw denied();
        String owner=token();
        jdbc.update("INSERT INTO observatory_player_grant(grant_hash,owner_hash) VALUES(?,?)",digest(owner),world);
        return new Keys(owner,agentKey);
    }
    private String token(){return SessionTokens.base64Url(24);}
    private static byte[] digest(String s){
        try{return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    byte[] inviteOwner(String invite){
        if(invite==null||!invite.matches("[A-Za-z0-9_-]{32}"))throw denied();
        var owners=jdbc.queryForList("SELECT owner_hash FROM observatory_world WHERE agent_hash=?",byte[].class,digest(invite));
        if(owners.isEmpty())owners=jdbc.queryForList("SELECT owner_hash FROM observatory_world_invite WHERE invite_hash=?",byte[].class,digest(invite));
        if(owners.isEmpty())throw denied();return owners.get(0);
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
                     Population.LandingScope landingScope, boolean astrometricNoise,double astrometrySigmaArcsec,ObservatoryBusiness.Config management,Seeing.Config seeing){
        @com.fasterxml.jackson.annotation.JsonProperty public String gameMode(){return management==null?"classic":"management";}
        @com.fasterxml.jackson.annotation.JsonProperty
        public double limitingMag(){return CatalogDetector.limitingMagnitude(fluxNoisePercent);}
    }
    record StationRule(Movement movementMode,double lat,double lon,boolean timeForwardOnly,boolean revealStartCoordinates,
                       boolean allowDaylightObservation,boolean photometricNoise,double fluxNoisePercent,boolean allowWebSearch,boolean revealLandingScope,Population.LandingScope landingScope,
                       boolean astrometricNoise,double astrometrySigmaArcsec,ObservatoryBusiness.Config management,Seeing.Config seeing) {
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String gameMode(){return management==null?"classic":"management";}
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
            if(management==null)return this;
            return new StationRule(Movement.surface,lat,lon,true,false,false,photometricNoise,fluxNoisePercent,
                    allowWebSearch,revealLandingScope,landingScope,astrometricNoise,astrometrySigmaArcsec,management,seeing);
        }
        AgentRule forAgent(){
            return new AgentRule(movementMode,revealStartCoordinates,revealStartCoordinates?lat:null,revealStartCoordinates?lon:null,
                    timeForwardOnly,allowDaylightObservation,photometricNoise,fluxNoisePercent,allowWebSearch,
                    revealLandingScope && landingScope!=null,revealLandingScope?landingScope:null,astrometricNoise,astrometrySigmaArcsec,management,seeing);
        }
        StationRule forRevisedWorld(World revised){
            if(landingScope==null)return this;
            boolean applies=landingScope.includes(revised.solar(),revised.station().kind(),revised.station().real());
            if(applies&&Boolean.TRUE.equals(landingScope.catalogueStarsOnly())&&Boolean.TRUE.equals(landingScope.earthExcluded()))return this;
            var scope=applies?new Population.LandingScope(landingScope.area(),landingScope.target(),landingScope.realOnly()):
                    new Population.LandingScope(null,null,false);
            return new StationRule(movementMode,lat,lon,timeForwardOnly,revealStartCoordinates,allowDaylightObservation,
                    photometricNoise,fluxNoisePercent,allowWebSearch,revealLandingScope,scope,astrometricNoise,astrometrySigmaArcsec,management,seeing);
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
    record Game(World world, StationRule rule,String gameVersion) {
        Game(World world,StationRule rule){this(world,rule,null);}
    }
    StationRule newRule(WorldFactory.Options opts) {
        double lat = Math.toDegrees(Math.asin(2*rng.nextDouble()-1));
        double lon = 360*rng.nextDouble()-180;
        return ObservationRules.startingAt(opts,Math.round(lat*1000)/1000d,Math.round(lon*1000)/1000d);
    }
    record Opening(String gameId,String gamePassword,Keys keys,StationRule stationRule){}
    @Transactional
    public Keys save(World w){return save(w,newRule(null));}
    @Transactional
    public Keys save(World w,StationRule rule){return persist(w,rule,false).keys();}
    @Transactional
    public Keys earthManagementTemplate(World w,Coordinates site){
        var draft=persist(w,ObservationRules.startingAt(null,site.lat,site.lon),false);
        jdbc.update("UPDATE observatory_game SET closed_at=CURRENT_TIMESTAMP(6) WHERE id=?",draft.gameId());
        return draft.keys();
    }
    @Transactional
    public Opening open(World w,StationRule rule){
        if(w.isEarth(w.stationKey()))throw WorldFactory.bad("地球不能作为开局落点");
        return persist(w,rule,true);
    }
    private Opening persist(World w,StationRule rule,boolean listed){
        // A new room cloned from a historical archive gets today's mode constraints.
        rule=rule.forNewMatch();
        ObjectNode snapshot=json.valueToTree(factory.withShapes(factory.forNewGame(w)));
        snapshot.put("gameVersion",version);
        snapshot.set("stationRule",json.valueToTree(rule));
        String owner=token(),invite=token(),password=listed?token():owner;
        String id=UUID.randomUUID().toString();byte[] ownerHash=digest(owner);
        jdbc.update("INSERT INTO observatory_world(owner_hash,agent_hash,settings) VALUES(?,?,?)",
                ownerHash,digest(invite),json.writeValueAsString(snapshot));
        jdbc.update("INSERT INTO observatory_game(id,owner_hash,close_hash,listed) VALUES(?,?,?,?)",id,ownerHash,digest(password),listed);
        return new Opening(id,password,new Keys(owner,invite),rule);
    }
    void requireOpen(byte[] owner){
        var rows=jdbc.queryForList("SELECT closed_at IS NULL FROM observatory_game WHERE owner_hash=? FOR SHARE",Boolean.class,owner);
        if(rows.isEmpty()||!rows.get(0))throw closed();
    }
    static ResponseStatusException closed(){return new ResponseStatusException(HttpStatus.CONFLICT,"对局已结束");}
    record Room(String id,byte[] owner,byte[] closeHash,boolean closed) implements Match {
        boolean accepts(String password){
            return password!=null&&password.matches("[A-Za-z0-9_-]{32}")&&MessageDigest.isEqual(closeHash,digest(password));
        }
    }
    Room room(String id,boolean lock){
        var rows=jdbc.query("SELECT owner_hash,close_hash,closed_at FROM observatory_game WHERE id=?"+(lock?" FOR UPDATE":""),
                (r,n)->new Room(id,r.getBytes(1),r.getBytes(2),r.getTimestamp(3)!=null),id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"对局不存在");
        return rows.get(0);
    }
    @Transactional
    public Map<String,Object> invite(String id){
        var room=room(id,false);requireOpen(room.owner());
        String key=token();
        jdbc.update("INSERT INTO observatory_world_invite(invite_hash,owner_hash) VALUES(?,?)",digest(key),room.owner());
        return Map.of("agentKey",key,"stationRule",runWorld(room.owner()).rule().forAgent());
    }
    World owner(String key){return ownerGame(key).world();}
    Game ownerGame(String key){return read(key,true);}
    record AdminMatch(String id,boolean open,boolean listedOrPlayed){}
    AdminMatch adminMatch(String ownerKey){
        byte[] hash=digest(ownerKey);
        return jdbc.queryForObject("""
            SELECT g.id,g.closed_at IS NULL,g.listed OR EXISTS(SELECT 1 FROM observatory_run r WHERE r.owner_hash=g.owner_hash)
            FROM observatory_game g WHERE g.owner_hash=COALESCE((SELECT owner_hash FROM observatory_player_grant WHERE grant_hash=?),?)
            """,(r,n)->new AdminMatch(r.getString(1),r.getBoolean(2),r.getBoolean(3)),hash,hash);
    }
    Game agentGame(String auth){return read(auth!=null&&auth.startsWith("Bearer ")?auth.substring(7):null,false);}
    private Game read(String key,boolean owner){
        if(key==null||!key.matches("[A-Za-z0-9_-]{32}"))throw denied();
        var found=jdbc.queryForList("SELECT settings FROM observatory_world WHERE "+(owner?"owner_hash":"agent_hash")+"=?",String.class,digest(key));
        if(owner&&found.isEmpty())found=jdbc.queryForList("SELECT w.settings FROM observatory_player_grant g JOIN observatory_world w ON g.owner_hash=w.owner_hash WHERE g.grant_hash=?",String.class,digest(key));
        if(found.isEmpty())throw denied();
        return decode(found.get(0));
    }
    private Game decode(String settings){
        ObjectNode node=(ObjectNode)json.readTree(settings);
        var saved=node.get("stationRule");
        if(saved instanceof ObjectNode rules){
            if(rules.get("management") instanceof ObjectNode business && !business.hasNonNull("surveyApertureMm"))
                business.put("surveyApertureMm",ObservatoryBusiness.REFERENCE_APERTURE_MM); // Historical surveys used unit collecting area.
            if(!rules.has("timeForwardOnly"))rules.put("timeForwardOnly",false);
            if(!rules.has("movementMode"))rules.put("movementMode",rules.path("allowStationMove").asBoolean(true)?"coordinates":"fixed");
            if(!rules.has("revealStartCoordinates"))rules.put("revealStartCoordinates",true);
            if(!rules.has("allowDaylightObservation"))rules.put("allowDaylightObservation",true); // Games created before the daylight rule.
            if(!rules.has("revealLandingScope"))rules.put("revealLandingScope",false); // Earlier games did not save their filters.
            if(!rules.has("allowWebSearch"))rules.put("allowWebSearch",true);
            if(!rules.has("astrometricNoise"))rules.put("astrometricNoise",false); // Historical catalogs reported exact directions.
            if(!rules.has("astrometrySigmaArcsec"))rules.put("astrometrySigmaArcsec",0);
            if(!rules.has("photometricNoise"))rules.put("photometricNoise",false);
            if(!rules.has("fluxNoisePercent"))rules.put("fluxNoisePercent",ObservationRules.FLUX_SIGMA.defaultValue());
            rules.remove("allowStationMove");
        }
        StationRule rule=saved==null?new StationRule(Movement.coordinates,0,0,false,true,true):json.treeToValue(saved,StationRule.class);
        String gameVersion=node.path("gameVersion").asString(null);
        node.remove("gameVersion");node.remove("stationRule");
        return new Game(factory.withStellarData(json.treeToValue(node,World.class)),rule,gameVersion);
    }
    private static ResponseStatusException denied(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"需要该局对应的访问密钥");}
}

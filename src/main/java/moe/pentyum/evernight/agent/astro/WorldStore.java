package moe.pentyum.evernight.agent.astro;

import java.security.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

@Service
class WorldStore {
    record Keys(String ownerKey,String agentKey){}
    private final JdbcTemplate jdbc;private final JsonMapper json;private final SecureRandom rng=new SecureRandom();
    WorldStore(JdbcTemplate jdbc,JsonMapper json){
        this.jdbc=jdbc;this.json=json;
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_world (owner_hash BINARY(32) PRIMARY KEY, agent_hash BINARY(32) NOT NULL UNIQUE, settings JSON NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_world_invite (invite_hash BINARY(32) PRIMARY KEY,owner_hash BINARY(32) NOT NULL,FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash) ON DELETE CASCADE) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE IF NOT EXISTS observatory_player_grant (grant_hash BINARY(32) PRIMARY KEY, owner_hash BINARY(32) NOT NULL, FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash) ON DELETE CASCADE) ENGINE=InnoDB");
    }
    @org.springframework.transaction.annotation.Transactional
    public Keys manageRun(String id){
        var found=jdbc.queryForList("SELECT owner_hash FROM observatory_run WHERE id=?",byte[].class,id);
        if(found.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"运行不存在");
        byte[] owner=found.get(0);String invitation=token();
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
    private String token(){byte[] b=new byte[24];rng.nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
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
    record StationRule(boolean allowStationMove, double lat, double lon, boolean timeForwardOnly) {
        Coordinates resolve(Double requestedLat, Double requestedLon) {
            double latitude = requestedLat == null ? lat : requestedLat;
            double longitude = requestedLon == null ? lon : requestedLon;
            GalaxyApi.range(latitude, -90, 90, "站点纬度");
            GalaxyApi.finite(longitude, "站点东经");
            if (!allowStationMove) {
                if (Math.abs(latitude-lat)>1e-9 || Math.abs(Math.IEEEremainder(longitude-lon, 360))>1e-9)
                    throw WorldFactory.bad("本局站点已固定，请使用开局的经纬度。");
                return new Coordinates(lat, lon);
            }
            return new Coordinates(latitude, longitude);
        }
    }
    record Game(World world, StationRule rule) {}
    StationRule newRule(Boolean allow, Boolean timeForwardOnly) {
        double lat = Math.toDegrees(Math.asin(2*rng.nextDouble()-1));
        double lon = 360*rng.nextDouble()-180;
        return new StationRule(!Boolean.FALSE.equals(allow), Math.round(lat*1000)/1000d, Math.round(lon*1000)/1000d,Boolean.TRUE.equals(timeForwardOnly));
    }
    Keys save(World w){return save(w,newRule(true,false));}
    Keys save(World w, StationRule rule) {
        ObjectNode snapshot=json.valueToTree(w);
        snapshot.set("stationRule",json.valueToTree(rule));
        String a=token(),b=token();
        jdbc.update("INSERT INTO observatory_world(owner_hash,agent_hash,settings) VALUES(?,?,?)",
                digest(a),digest(b),json.writeValueAsString(snapshot));
        return new Keys(a,b);
    }
    World owner(String key){return ownerGame(key).world();}
    Game ownerGame(String key){return read(key,true);}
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
        if(saved instanceof ObjectNode rules && !rules.has("timeForwardOnly"))rules.put("timeForwardOnly",false);
        StationRule rule=saved==null?new StationRule(true,0,0,false):json.treeToValue(saved,StationRule.class);
        node.remove("stationRule");
        return new Game(json.treeToValue(node,World.class),rule);
    }
    private static ResponseStatusException denied(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"需要该局对应的访问密钥");}
}

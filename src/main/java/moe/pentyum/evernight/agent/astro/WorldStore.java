package moe.pentyum.evernight.agent.astro;

import static moe.pentyum.evernight.agent.astro.ObservationWorld.*;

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
@org.springframework.context.annotation.DependsOn("journalSchema")
class WorldStore {
    record Keys(String ownerKey,String gameId){}
    private final PvpStore pvp;
    private final JdbcTemplate jdbc;private final JsonMapper json;private final SecureRandom rng=new SecureRandom();
    private final WorldFactory factory;private final String version;
    WorldStore(JdbcTemplate jdbc,JsonMapper json,WorldFactory factory,BuildProperties build,PvpStore pvp){
        this.pvp=pvp;
        this.factory=factory;this.version=build.getVersion();
        this.jdbc=jdbc;this.json=json;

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
        return Digests.hash(s);
    }
    Game runWorld(byte[] ownerHash){
        return decode(jdbc.queryForObject("SELECT settings FROM observatory_world WHERE owner_hash=?",String.class,ownerHash));
    }
    StationRule newRule(GameOptions opts) {
        double lat = Math.toDegrees(Math.asin(2*rng.nextDouble()-1));
        double lon = 360*rng.nextDouble()-180;
        return ObservationRules.startingAt(opts,Math.round(lat*1000)/1000d,Math.round(lon*1000)/1000d);
    }
    record Opening(String gameId,Keys keys,StationRule stationRule){}
    @Transactional
    public Keys save(World w){return save(w,newRule(null));}
    @Transactional
    public Keys save(World w,StationRule rule){
        if(rule.management()!=null && rule.management().competitive())throw Validation.bad("请从新开一局创建 PvP 房间");
        return persist(w,rule,false,null).keys();
    }
    @Transactional
    public Keys earthManagementTemplate(World w,Coordinates site){
        var draft=persist(w,ObservationRules.startingAt(null,site.lat(),site.lon()),false,null);
        jdbc.update("UPDATE observatory_game SET closed_at=CURRENT_TIMESTAMP(6) WHERE id=?",draft.gameId());
        return draft.keys();
    }
    @Transactional
    public Opening open(World w,StationRule rule,long creator){
        if(w.isEarth(w.stationKey()))throw Validation.bad("地球不能作为开局落点");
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
        var station=node.required("stationRule");
        // Before the aperture was configurable, archived surveys implicitly used a 50 mm lens.
        if(station.path("management") instanceof ObjectNode config && !config.hasNonNull("surveyFieldWidthDeg")
                && !config.hasNonNull("surveyApertureMm"))config.put("surveyApertureMm",50);
        var rule=json.treeToValue(station,StationRule.class);
        Objects.requireNonNull(rule.movementMode(),"对局缺少移动规则");
        String gameVersion=node.path("gameVersion").asString(null);
        node.remove("gameVersion");node.remove("stationRule");
        var stored=node.remove("referenceTemperaturesK");
        Map<String,Double> temperatures=stored==null?Map.of():json.treeToValue(stored,new tools.jackson.core.type.TypeReference<Map<String,Double>>(){});
        return new Game(factory.withStellarData(json.treeToValue(node,World.class)),rule,gameVersion,Map.copyOf(temperatures));
    }
    private static ResponseStatusException denied(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"需要该局对应的访问密钥");}
}

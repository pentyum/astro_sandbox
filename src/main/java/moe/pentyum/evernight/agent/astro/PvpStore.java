package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.WorldFactory.bad;

/** The room row serializes admission, sealed batches, telescope reservations and transfers. */
@Component
final class PvpStore {
    static final class Room {
        public String id,stage="lobby";
        public long creator,deadline;
        public int phase;
        public double now;
        public Map<String,Player> players=new TreeMap<>();
        public List<Order> orders=new ArrayList<>();
        public List<Booking> bookings=new ArrayList<>();
        public Map<String,Lease> leases=new LinkedHashMap<>();
    }
    static final class Player {
        public String name,turn;
        public boolean active,finished,wakeMail,wakeBroadcast,wakeRent=true;
        public Double wakeAt;
        public double seenAt;
        public BigDecimal spent=BigDecimal.ZERO,income=BigDecimal.ZERO,rentPaid=BigDecimal.ZERO,leasedSeconds=BigDecimal.ZERO;
    }
    record Terms(Double start,BigDecimal seconds,Double az,Double alt,Double radius,CatalogDetector.Band band){}
    record Command(String type,String turn,String to,String site,String lease,String booking,String text,
                   BigDecimal price,Terms terms,Double expires,Double wakeAt,Boolean wakeMail,Boolean wakeBroadcast,Boolean wakeRent,
                   RunJournal.Action action,Integer priority){}
    record Order(String id,String actor,String ip,Command command){}
    record Booking(String id,String actor,String owner,String resource,String lease,RunJournal.Action action,
                   ObservatoryBusiness.Plan plan,double start,double end,BigDecimal rent,String ip){}
    record Lease(String id,String tenant,String owner,String site,Terms terms,BigDecimal bid,BigDecimal price,Double expires,String state,String telescope,BigDecimal instrumentCost,int priority){}
    record Log(double t,int phase,String type,String sender,String recipient,String orderId,Object data){}
    record Receipt(String orderId,String type,String status){}
    private final JdbcTemplate db;
    final JsonMapper json;
    PvpStore(JdbcTemplate db,JsonMapper json){
        this.db=db;this.json=json;
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_pvp (
              game_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, stage VARCHAR(12) NOT NULL,
              state JSON NOT NULL, due_at BIGINT NOT NULL, INDEX due_rooms(stage,due_at)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_pvp_log (
              id BIGINT PRIMARY KEY AUTO_INCREMENT, game_id CHAR(36) CHARACTER SET ascii NOT NULL,
              sender CHAR(36) CHARACTER SET ascii, recipient CHAR(36) CHARACTER SET ascii,
              event JSON NOT NULL, INDEX by_game(game_id,id),
              FOREIGN KEY(game_id) REFERENCES observatory_pvp(game_id) ON DELETE CASCADE) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_pvp_receipt (
              run_id CHAR(36) CHARACTER SET ascii NOT NULL,retry_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
              input_hash BINARY(32) NOT NULL,receipt JSON NOT NULL,source_ip VARCHAR(64) NOT NULL,
              PRIMARY KEY(run_id,retry_key)) ENGINE=InnoDB""");
    }
    void create(String id,long creator){
        Room r=new Room();r.id=id;r.creator=creator;
        db.update("INSERT INTO observatory_pvp(game_id,stage,state,due_at) VALUES(?,?,?,0)",id,r.stage,json.writeValueAsString(r));
    }
    record Seat(String run,long userId,int playerNumber){
        String siteLabel(int siteId){
            if(siteId<1)throw new IllegalArgumentException("台址编号须从 1 开始");
            var letters=new StringBuilder();
            for(int n=siteId;n>0;n=(n-1)/26)letters.append((char)('a'+(n-1)%26));
            return playerNumber+":观测站"+letters.reverse();
        }
    }
    List<Seat> seats(String game){
        // Include every registered run before applying account visibility or finished-state filters.
        return db.query("""
                SELECT r.id,a.user_id FROM observatory_game g JOIN observatory_run r USING(owner_hash)
                JOIN observatory_run_account a ON a.run_id=r.id WHERE g.id=? ORDER BY r.created_at,r.id""",
                (rs,index)->new Seat(rs.getString(1),rs.getLong(2),index+1),game);
    }
    String gameOf(String run){
        return db.queryForList("""
            SELECT p.game_id FROM observatory_run r JOIN observatory_game g USING(owner_hash)
            JOIN observatory_pvp p ON p.game_id=g.id WHERE r.id=?""",String.class,run).stream().findFirst().orElse(null);
    }
    Room get(String id,boolean lock){
        if(lock && db.queryForList("SELECT id FROM observatory_game WHERE id=? FOR UPDATE",String.class,id).isEmpty())return null;
        var found=db.queryForList("SELECT state FROM observatory_pvp WHERE game_id=?"+(lock?" FOR UPDATE":""),String.class,id);
        return found.isEmpty()?null:json.readValue(found.getFirst(),Room.class);
    }
    Room require(String id,boolean lock){
        if(id==null)throw bad("当前运行不是 PvP 对局");
        Room r=get(id,lock);if(r==null)throw bad("当前房间不是 PvP 对局");return r;
    }
    void save(Room r){
        long dueAt=r.stage.equals("running") && r.players.values().stream().anyMatch(p->p.active)?r.deadline:0;
        db.update("UPDATE observatory_pvp SET stage=?,state=?,due_at=? WHERE game_id=?",r.stage,json.writeValueAsString(r),dueAt,r.id);
    }
    void checkJoin(byte[] owner,String key){
        String id=db.queryForObject("SELECT id FROM observatory_game WHERE owner_hash=? FOR UPDATE",String.class,owner);
        Room room=require(id,true);
        if(!room.stage.equals("lobby"))throw conflict("房间已锁定参赛名单，请用原运行编号恢复");
        if(db.queryForObject("SELECT COUNT(*) FROM observatory_run r JOIN observatory_run_account a ON a.run_id=r.id WHERE owner_hash=? AND a.key_id=?",Integer.class,owner,key)>0)
            throw conflict("同一局每个 Agent 须用独立的平台 API Key");
    }
    void join(byte[] owner,String run,String name){
        Room r=require(gameOf(run),true);Player p=new Player();p.name=name;r.players.put(run,p);save(r);
        event(r,"joined",run,null,null,Map.of("name",name));
    }
    void end(String id){
        Room r=get(id,true);if(r==null||r.stage.equals("closed"))return;
        close(r);save(r);
    }
    void close(Room r){
        for(var b:r.bookings)event(r,"cancelled",b.actor(),b.owner(),b.id(),Map.of("reason","对局结束，预约已释放"));
        for(var o:r.orders)event(r,"cancelled",o.actor(),o.actor(),o.id(),Map.of("reason","对局结束"));
        r.bookings.clear();r.orders.clear();r.leases.clear();r.stage="closed";
        for(var p:r.players.values()){if(!p.finished)p.seenAt=r.now;p.active=false;p.finished=true;}
        event(r,"ended",null,null,null,Map.of());
    }
    List<String> running(){return db.queryForList("SELECT game_id FROM observatory_pvp WHERE stage IN ('running','settling') AND due_at<=?",String.class,System.currentTimeMillis());}
    Map<String,ObservatoryBusiness.State> businessStates(String id){
        Map<String,ObservatoryBusiness.State> states=new TreeMap<>();
        db.query("""
                SELECT b.run_id,b.state FROM observatory_game g JOIN observatory_run r USING(owner_hash)
                JOIN observatory_business b ON b.run_id=r.id WHERE g.id=?""",
                (org.springframework.jdbc.core.RowCallbackHandler)rs->states.put(rs.getString(1),json.readValue(rs.getString(2),ObservatoryBusiness.State.class)),id);
        return states;
    }
    static ResponseStatusException conflict(String msg){return new ResponseStatusException(HttpStatus.CONFLICT,msg);}
    void event(Room r,String type,String from,String to,String id,Object data){
        db.update("INSERT INTO observatory_pvp_log(game_id,sender,recipient,event) VALUES(?,?,?,?)",r.id,from,to,
                json.writeValueAsString(new Log(r.now,r.phase,type,from,to,id,data)));
    }
    List<Log> accountEvents(String id,long account,int after,int limit){
        if(after<0)throw bad("消息游标无效");
        return db.query("""
                SELECT event FROM observatory_pvp_log WHERE game_id=? AND ((recipient IS NULL AND (sender IS NULL OR event->>'$.type'='broadcast'))
                OR sender IN (SELECT run_id FROM observatory_run_account WHERE user_id=?)
                OR recipient IN (SELECT run_id FROM observatory_run_account WHERE user_id=?)) ORDER BY id LIMIT ? OFFSET ?""",
                (rs,n)->json.readValue(rs.getString(1),Log.class),id,account,account,limit,after);
    }
    boolean ongoingRun(String run){
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM observatory_pvp p JOIN observatory_game g ON g.id=p.game_id
             JOIN observatory_run r USING(owner_hash) WHERE r.id=? AND p.stage<>'closed')""",Boolean.class,run));
    }
    List<Log> events(String id,String actor,int after,int limit){
        if(after<0)throw bad("消息游标无效");
        String query="SELECT event FROM observatory_pvp_log WHERE game_id=?";
        List<Object> args=new ArrayList<>();args.add(id);
        if(actor!=null){query+=" AND (recipient IS NULL OR sender=? OR recipient=?)";args.add(actor);args.add(actor);}
        args.add(limit);args.add(after);
        return db.query(query+" ORDER BY id LIMIT ? OFFSET ?",(rs,n)->json.readValue(rs.getString(1),Log.class),args.toArray());
    }
    Receipt previous(String run,String retry,byte[] hash){
        if(retry==null||!retry.matches("[A-Za-z0-9._-]{1,96}"))throw bad("PvP 操作需要有效的 Idempotency-Key");
        var rows=db.queryForList("SELECT input_hash,receipt FROM observatory_pvp_receipt WHERE run_id=? AND retry_key=?",run,retry);
        if(rows.isEmpty())return null;
        if(!Arrays.equals(hash,(byte[])rows.getFirst().get("input_hash")))throw conflict("重试编号已用于其他指令");
        return json.readValue((String)rows.getFirst().get("receipt"),Receipt.class);
    }
    void remember(String actor,String retry,byte[] hash,Receipt receipt,String ip){
        db.update("INSERT INTO observatory_pvp_receipt VALUES(?,?,?,?,?)",actor,retry,hash,json.writeValueAsString(receipt),ip);
    }
}

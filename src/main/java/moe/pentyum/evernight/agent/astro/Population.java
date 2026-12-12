package moe.pentyum.evernight.agent.astro;

import java.nio.charset.StandardCharsets;
import static moe.pentyum.evernight.agent.astro.Landings.*;
import java.security.*;
import java.sql.PreparedStatement;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

@Service
@org.springframework.context.annotation.DependsOn("journalSchema")
final class Population {
    record Info(long version,GenerationRules rules,int systems){}
    private final JdbcTemplate db;private final TransactionTemplate transactions;private final JsonMapper json;private final WorldFactory factory;
    private final SecureRandom random=new SecureRandom();
    Population(JdbcTemplate db,TransactionTemplate transactions,JsonMapper json,WorldFactory factory){
        this.db=db;this.transactions=transactions;this.json=json;this.factory=factory;
        transactions.executeWithoutResult(status->{if(active(true)==null)publish(GenerationRules.defaults(),Set.of());});
    }

    private Long active(boolean lock){return db.queryForObject("SELECT generation FROM observatory_active WHERE id=1"+(lock?" FOR UPDATE":""),Long.class);}
    private long seed(String key,String host){
        try{return java.nio.ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest((key+"/"+host).getBytes(StandardCharsets.UTF_8))).getLong();}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private long publish(GenerationRules rules,Set<String> previous){
        db.update("INSERT INTO observatory_population(rules) VALUES (?)",json.writeValueAsString(rules));
        long id=Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
        var allHosts=factory.catalogueHosts();
        if(!previous.isEmpty()){
            long old=Objects.requireNonNull(active(false));
            var kept=allHosts.stream().filter(h->previous.contains(h.key)).toList();
            db.batchUpdate("INSERT INTO observatory_system SELECT ?,host_key,solar,real_planets,real_moons,planets,moons,model FROM observatory_system WHERE generation=? AND host_key=?",
                kept,128,(ps,h)->{ps.setLong(1,id);ps.setLong(2,old);ps.setString(3,h.key);});
        }
        var hosts=allHosts.stream().filter(h->!previous.contains(h.key)).toList();
        db.batchUpdate("INSERT INTO observatory_system VALUES (?,?,?,?,?,?,?,?)",new BatchPreparedStatementSetter(){
            public int getBatchSize(){return hosts.size();}
            public void setValues(PreparedStatement ps,int i)throws java.sql.SQLException{
                var h=hosts.get(i);World w=factory.build(h,rules,seed(rules.seed(),h.key));
                int p=0,m=0,rp=0,rm=0;
                for(Body b:w.bodies()){if(b.kind().equals("moon")){m++;if(b.real())rm++;}if(b.kind().equals("planet")){p++;if(b.real())rp++;}}
                ps.setLong(1,id);ps.setString(2,h.key);ps.setBoolean(3,h.sun);ps.setInt(4,rp);ps.setInt(5,rm);ps.setInt(6,p);ps.setInt(7,m);ps.setString(8,json.writeValueAsString(w));
            }});
        db.update("UPDATE observatory_active SET generation=? WHERE id=1",id);return id;
    }
    Info info(){long i=Objects.requireNonNull(active(false));return new Info(i,json.readValue(db.queryForObject("SELECT rules FROM observatory_population WHERE id=?",String.class,i),GenerationRules.class),db.queryForObject("SELECT COUNT(*) FROM observatory_system WHERE generation=?",Integer.class,i));}
    Info regenerate(GenerationRules r){
        r.validate();transactions.executeWithoutResult(s->{
            long current=Objects.requireNonNull(active(true));Set<String> measured=new HashSet<>();
            db.query("SELECT host_key FROM observatory_system WHERE generation=? AND (solar OR real_planets>0)",rs->{
                while(rs.next())measured.add(rs.getString(1));return null;},current);
            publish(r,measured);
        });return info();
    }
    private long indexedVersion=-1;
    private List<Landing> landings=List.of();
    private synchronized List<Landing> catalogue(long generation){
        if(indexedVersion==generation)return landings;
        var entries=new ArrayList<Landing>();
        db.query("SELECT host_key,model FROM observatory_system WHERE generation=? ORDER BY host_key",rs->{
            while(rs.next()){
                if(!factory.canonicalHost(rs.getString(1)))continue;
                var w=json.readValue(rs.getString(2),World.class);
                for(var b:w.bodies()){
                    if(b.star()||w.isEarth(b.key()))continue;
                    var parent=b.kind().equals("moon")?w.body(b.parent()):null;
                    entries.add(new Landing(new LandingId(generation,w.hostKey(),b.key()),b.name(),w.title(),
                            parent==null?"":parent.name(),b.kind(),b.real(),w.solar()));
                }
            }
            return null;
        },generation);
        landings=List.copyOf(entries);indexedVersion=generation;
        return landings;
    }
    LandingPage search(String area,String target,boolean real,String query){
        var range=new LandingScope(area,target,real);
        String q=query.strip().toLowerCase(Locale.ROOT);
        if(q.length()>200)throw Validation.bad("搜索词过长");
        var allowed=catalogue(Objects.requireNonNull(active(false))).stream().filter(range::includes).toList();
        int min=allowed.size()>30?2:0;
        if(q.codePointCount(0,q.length())<min)return new LandingPage(allowed.size(),0,min,List.of());
        var hits=allowed.stream().filter(l->l.matches(q)).toList();
        return new LandingPage(allowed.size(),hits.size(),min,hits.stream().limit(50).toList());
    }
    World draw(GameOptions o){
        if(o==null)o=new GameOptions(null,null,false,null,null,null);
        var range=LandingScope.from(o);
        String host=o.host()==null||o.host().isBlank()?null:factory.canonical(o.host());
        long version=Objects.requireNonNull(active(false));
        var allowed=catalogue(version).stream().filter(range::includes).filter(l->host==null||host.equals(l.id().hostKey())).toList();
        Landing selected;
        var requested=o.landing();
        if(requested!=null){
            if("SUN".equals(requested.hostKey()) && "earth".equals(requested.bodyKey()))throw Validation.bad("地球不能作为开局落点");
            if(requested.generation()!=version)throw Validation.bad("行星目录已更新，请重新选择开局天体。");
            selected=allowed.stream().filter(l->l.id().equals(requested)).findFirst()
                    .orElseThrow(()->Validation.bad("指定的开局天体不在本次筛选范围内"));
        }else{
            if(allowed.isEmpty())throw Validation.bad("本次筛选没有可用的开局天体");
            // Preserve the original draw: uniform system, then uniform eligible body within that system.
            var systems=allowed.stream().collect(java.util.stream.Collectors.groupingBy(l->l.id().hostKey()));
            var hosts=List.copyOf(systems.keySet());
            var choices=systems.get(hosts.get(random.nextInt(hosts.size())));
            selected=choices.get(random.nextInt(choices.size()));
        }
        var id=selected.id();
        var w=json.readValue(db.queryForObject("SELECT model FROM observatory_system WHERE generation=? AND host_key=?",
                String.class,version,id.hostKey()),World.class);
        return factory.withStellarData(new World(random.nextLong(),w.hostKey(),w.title(),id.bodyKey(),w.solar(),w.backgroundExclusions(),w.bodies()));
    }
}

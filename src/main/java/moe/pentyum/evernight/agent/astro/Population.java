package moe.pentyum.evernight.agent.astro;

import java.nio.charset.StandardCharsets;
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
final class Population {
    record Rules(String seed,int minPlanets,int maxPlanets,int maxMoons,double spacing,double eMax,double giantFraction,
                 double binaryFraction,double albedoMin,double albedoMax,double tiltMax,double spinMinDays,double spinMaxDays){
        static Rules defaults(){return new Rules("nearby-sky-01",3,6,3,1.85,.09,.32,.18,.08,.72,48,.32,2.8);}
        void validate(){
            if(seed==null||seed.isBlank()||seed.length()>120)throw WorldFactory.bad("种子长度须为 1–120 个字符");
            WorldFactory.count(minPlanets,3,1,8);WorldFactory.count(maxPlanets,6,minPlanets,8);WorldFactory.count(maxMoons,3,0,4);
            GalaxyApi.range(spacing,1.45,3,"轨道间距倍数");GalaxyApi.range(eMax,0,.18,"最大偏心率");
            GalaxyApi.range(giantFraction,0,1,"巨行星比例");GalaxyApi.range(binaryFraction,0,1,"模拟双星比例");
            GalaxyApi.range(albedoMin,0,1,"最低反射率");GalaxyApi.range(albedoMax,albedoMin,1,"最高反射率");
            GalaxyApi.range(tiltMax,0,175,"最大轴倾角");GalaxyApi.range(spinMinDays,.05,30,"最短自转周期");
            GalaxyApi.range(spinMaxDays,spinMinDays,300,"最长自转周期");
        }
    }
    record Info(long version,Rules rules,int systems){}
    private final JdbcTemplate db;private final TransactionTemplate transactions;private final JsonMapper json;private final WorldFactory factory;
    private final SecureRandom random=new SecureRandom();
    Population(JdbcTemplate db,TransactionTemplate transactions,JsonMapper json,WorldFactory factory){
        this.db=db;this.transactions=transactions;this.json=json;this.factory=factory;
        db.execute("CREATE TABLE IF NOT EXISTS observatory_population (id BIGINT PRIMARY KEY AUTO_INCREMENT, rules JSON NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS observatory_system (generation BIGINT NOT NULL, host_key VARCHAR(40) NOT NULL, solar BOOLEAN, real_planets INT, real_moons INT, planets INT, moons INT, model JSON NOT NULL, PRIMARY KEY(generation,host_key)) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS observatory_active (id TINYINT PRIMARY KEY, generation BIGINT NULL) ENGINE=InnoDB");
        db.update("INSERT IGNORE INTO observatory_active VALUES (1,NULL)");
        db.execute("CREATE TABLE IF NOT EXISTS observatory_reference_revision (revision VARCHAR(80) PRIMARY KEY, applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
        transactions.executeWithoutResult(s->{
            Long id=active(true);
            String rev="DR3-NASA-20261202-companions-J2000";
            boolean installed=db.queryForObject("SELECT COUNT(*) FROM observatory_reference_revision WHERE revision=?",Integer.class,rev)>0;
            if(id==null)publish(Rules.defaults(),Map.of());
            else if(!installed){
                // Apply revised real catalogue entries once. Carry over existing generated systems with their stored elements unchanged.
                Map<String,String> stored=new HashMap<>();
                db.query("SELECT host_key,model FROM observatory_system WHERE generation=?",rs->{while(rs.next())stored.put(rs.getString(1),rs.getString(2));return null;},id);
                stored.keySet().removeIf(k->k.equals("SUN")||factory.realHosts().contains(k));
                publish(json.readValue(db.queryForObject("SELECT rules FROM observatory_population WHERE id=?",String.class,id),Rules.class),stored);
            }
            if(!installed)db.update("INSERT INTO observatory_reference_revision(revision) VALUES (?)",rev);
        });
    }
    private Long active(boolean lock){return db.queryForObject("SELECT generation FROM observatory_active WHERE id=1"+(lock?" FOR UPDATE":""),Long.class);}
    private long seed(String key,String host){
        try{return java.nio.ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest((key+"/"+host).getBytes(StandardCharsets.UTF_8))).getLong();}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private long publish(Rules rules,Map<String,String> previous){
        db.update("INSERT INTO observatory_population(rules) VALUES (?)",json.writeValueAsString(rules));
        long id=Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
        var allHosts=factory.catalogueHosts();
        if(!previous.isEmpty()){
            long old=Objects.requireNonNull(active(false));
            var kept=allHosts.stream().filter(h->previous.containsKey(h.key)).toList();
            db.batchUpdate("INSERT INTO observatory_system SELECT ?,host_key,solar,real_planets,real_moons,planets,moons,model FROM observatory_system WHERE generation=? AND host_key=?",
                kept,128,(ps,h)->{ps.setLong(1,id);ps.setLong(2,old);ps.setString(3,h.key);});
        }
        var hosts=allHosts.stream().filter(h->!previous.containsKey(h.key)).toList();
        db.batchUpdate("INSERT INTO observatory_system VALUES (?,?,?,?,?,?,?,?)",new BatchPreparedStatementSetter(){
            public int getBatchSize(){return hosts.size();}
            public void setValues(PreparedStatement ps,int i)throws java.sql.SQLException{
                var h=hosts.get(i);World w=factory.build(h,rules,seed(rules.seed,h.key));
                int p=0,m=0,rp=0,rm=0;
                for(Body b:w.bodies()){if(b.kind().equals("moon")){m++;if(b.real())rm++;}if(b.kind().equals("planet")){p++;if(b.real())rp++;}}
                ps.setLong(1,id);ps.setString(2,h.key);ps.setBoolean(3,h.sun);ps.setInt(4,rp);ps.setInt(5,rm);ps.setInt(6,p);ps.setInt(7,m);ps.setString(8,json.writeValueAsString(w));
            }});
        db.update("UPDATE observatory_active SET generation=? WHERE id=1",id);return id;
    }
    Info info(){long i=Objects.requireNonNull(active(false));return new Info(i,json.readValue(db.queryForObject("SELECT rules FROM observatory_population WHERE id=?",String.class,i),Rules.class),db.queryForObject("SELECT COUNT(*) FROM observatory_system WHERE generation=?",Integer.class,i));}
    Info regenerate(Rules r){
        r.validate();transactions.executeWithoutResult(s->{
            long current=Objects.requireNonNull(active(true));Map<String,String> measured=new HashMap<>();
            db.query("SELECT host_key,model FROM observatory_system WHERE generation=? AND (solar OR real_planets>0)",rs->{
                while(rs.next())measured.put(rs.getString(1),rs.getString(2));return null;},current);
            publish(r,measured);
        });return info();
    }
    World draw(WorldFactory.Options o){
        if(o==null)o=new WorldFactory.Options(null,null,false,null,null,null,null,null,null);
        String area=WorldFactory.valid(o.area(),"any","any","solar","extra"),target=WorldFactory.valid(o.target(),"any","any","moon","planet");
        boolean real=Boolean.TRUE.equals(o.realOnly());
        String count=switch(target){case "moon"->real?"real_moons":"moons";case "planet"->real?"real_planets":"planets";default->real?"real_planets+real_moons":"planets+moons";};
        long version=Objects.requireNonNull(active(false));List<Object> args=new ArrayList<>();args.add(version);
        String sql="SELECT host_key FROM observatory_system WHERE generation=? AND ("+count+")>0";
        if(!area.equals("any")){sql+=" AND solar=?";args.add(area.equals("solar"));}
        if(o.host()!=null&&!o.host().isBlank()){sql+=" AND host_key=?";args.add(factory.canonical(o.host()));}
        var hosts=db.queryForList(sql,String.class,args.toArray()).stream().filter(factory::canonicalHost).toList();
        if(hosts.isEmpty())throw WorldFactory.bad("本次筛选没有落点；10 pc 样本没有已确认的系外卫星。");
        String host=hosts.get(random.nextInt(hosts.size()));
        World w=json.readValue(db.queryForObject("SELECT model FROM observatory_system WHERE generation=? AND host_key=?",String.class,version,host),World.class);
        var possible=w.bodies().stream().filter(b->!b.star()&&(target.equals("any")||target.equals(b.kind()))&&(!real||b.real())).toList();
        return new World(random.nextLong(),w.hostKey(),w.title(),possible.get(random.nextInt(possible.size())).key(),w.solar(),w.backgroundExclusions(),w.bodies());
    }
}

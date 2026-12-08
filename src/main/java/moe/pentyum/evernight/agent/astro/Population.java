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
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("binaryFraction") // Obsolete field in stored and older client settings.
    record Rules(String seed,int minPlanets,int maxPlanets,int maxMoons,double spacing,double eMax,double giantFraction,
                 double albedoMin,double albedoMax,double tiltMax,double spinMinDays,double spinMaxDays){
        static Rules defaults(){return new Rules("nearby-sky-01",3,6,3,1.85,.09,.32,.08,.72,48,.32,2.8);}
        void validate(){
            if(seed==null||seed.isBlank()||seed.length()>120)throw WorldFactory.bad("种子长度须为 1–120 个字符");
            WorldFactory.count(minPlanets,3,1,8);WorldFactory.count(maxPlanets,6,minPlanets,8);WorldFactory.count(maxMoons,3,0,4);
            GalaxyApi.range(spacing,1.45,3,"轨道间距倍数");GalaxyApi.range(eMax,0,.18,"最大偏心率");
            GalaxyApi.range(giantFraction,0,1,"巨行星比例");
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
            String revision="catalogue-stars-only-v1",companionRevision="DR3-NASA-20261202-companions-J2000";
            String shapesRevision="surface-ellipsoids-v1";
            if(id!=null && installed(revision) && installed(shapesRevision))return;
            if(id==null)publish(Rules.defaults(),Map.of());
            else{
                Map<String,String> stored=new HashMap<>();
                db.query("SELECT host_key,model FROM observatory_system WHERE generation=?",rs->{while(rs.next())stored.put(rs.getString(1),rs.getString(2));return null;},id);
                if(!installed(companionRevision))
                    stored.keySet().removeIf(k->k.equals("SUN")||factory.realHosts().contains(k));
                var rules=json.readValue(db.queryForObject("SELECT rules FROM observatory_population WHERE id=?",String.class,id),Rules.class);
                publish(rules,stored);
            }
            db.update("INSERT IGNORE INTO observatory_reference_revision(revision) VALUES (?),(?),(?)",companionRevision,revision,shapesRevision);
        });
    }
    private boolean installed(String revision){
        return db.queryForObject("SELECT COUNT(*) FROM observatory_reference_revision WHERE revision=?",Integer.class,revision)>0;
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
            // Patch only the stellar fields of legacy pairs. MySQL's binary JSON copy preserves
            // the original planetary elements, including doubles that cannot round-trip via its text output.
            for(var h:kept){
                var saved=json.readValue(previous.get(h.key),World.class);
                var revised=factory.forNewGame(saved);
                if(revised!=saved){
                    int primary=saved.bodies().indexOf(saved.body("primary")),secondary=saved.bodies().indexOf(saved.body("secondary"));
                    db.update("""
                        UPDATE observatory_system SET model=JSON_REMOVE(JSON_SET(model,'$.title',?,
                            ?,CAST(? AS JSON)),?) WHERE generation=? AND host_key=?""",
                        revised.title(),"$.bodies["+primary+"]",json.writeValueAsString(revised.body("primary")),
                        "$.bodies["+secondary+"]",id,h.key);
                }
                var shaped=factory.withShapes(revised);
                if(shaped!=revised){
                    var patches=new StringJoiner(",");var args=new ArrayList<Object>();
                    for(int i=0;i<revised.bodies().size();i++){
                        var original=revised.bodies().get(i);
                        if(original.star()||original.shape()!=null)continue;
                        patches.add("?,CAST(? AS JSON)");
                        args.add("$.bodies["+i+"].shape");args.add(json.writeValueAsString(shaped.bodies().get(i).shape()));
                    }
                    args.add(id);args.add(h.key);
                    db.update("UPDATE observatory_system SET model=JSON_SET(model,"+patches+") WHERE generation=? AND host_key=?",args.toArray());
                }
            }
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
    record LandingId(long generation,String hostKey,String bodyKey){}
    record Landing(LandingId id,String name,String systemName,String parentName,String kind,boolean real,boolean solar){
        String label(){return systemName+" · "+(parentName.isEmpty()?"":parentName+" · ")+name;}
        boolean matches(String text){
            return (label()+" "+id.hostKey()+" "+id.bodyKey()).toLowerCase(Locale.ROOT).contains(text);
        }
    }
    record LandingPage(int total,int matches,int minimumCharacters,List<Landing> items){}
    record LandingScope(String area,String target,boolean realOnly,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean catalogueStarsOnly,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean earthExcluded){
        LandingScope(String area,String target,boolean realOnly){this(area,target,realOnly,true,true);}
        LandingScope {
            area=WorldFactory.valid(area,"any","any","solar","extra");
            target=WorldFactory.valid(target,"any","any","moon","planet");
        }
        static LandingScope from(WorldFactory.Options options){
            return options==null?new LandingScope(null,null,false):
                    new LandingScope(options.area(),options.target(),Boolean.TRUE.equals(options.realOnly()));
        }
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public List<String> allowedGeneratedLandingTypes(){
            if(realOnly)return List.of();
            return target.equals("any")?List.of("planet","moon"):List.of(target);
        }
        boolean includes(boolean solar,String kind,boolean real){
            return (!realOnly||real) && (target.equals("any")||target.equals(kind))
                    && (area.equals("any")||solar==area.equals("solar"));
        }
        boolean includes(Landing landing){return includes(landing.solar,landing.kind,landing.real);}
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
        if(q.length()>200)throw WorldFactory.bad("搜索词过长");
        var allowed=catalogue(Objects.requireNonNull(active(false))).stream().filter(range::includes).toList();
        int min=allowed.size()>30?2:0;
        if(q.codePointCount(0,q.length())<min)return new LandingPage(allowed.size(),0,min,List.of());
        var hits=allowed.stream().filter(l->l.matches(q)).toList();
        return new LandingPage(allowed.size(),hits.size(),min,hits.stream().limit(50).toList());
    }
    World draw(WorldFactory.Options o){
        if(o==null)o=new WorldFactory.Options(null,null,false,null,null,null,null,null,null);
        var range=LandingScope.from(o);
        String host=o.host()==null||o.host().isBlank()?null:factory.canonical(o.host());
        long version=Objects.requireNonNull(active(false));
        var allowed=catalogue(version).stream().filter(range::includes).filter(l->host==null||host.equals(l.id.hostKey)).toList();
        Landing selected;
        var requested=o.landing();
        if(requested!=null){
            if("SUN".equals(requested.hostKey()) && "earth".equals(requested.bodyKey()))throw WorldFactory.bad("地球不能作为开局落点");
            if(requested.generation()!=version)throw WorldFactory.bad("行星目录已更新，请重新选择开局天体。");
            selected=allowed.stream().filter(l->l.id.equals(requested)).findFirst()
                    .orElseThrow(()->WorldFactory.bad("指定的开局天体不在本次筛选范围内"));
        }else{
            if(allowed.isEmpty())throw WorldFactory.bad("本次筛选没有可用的开局天体");
            // Preserve the original draw: uniform system, then uniform eligible body within that system.
            var systems=allowed.stream().collect(java.util.stream.Collectors.groupingBy(l->l.id.hostKey));
            var hosts=List.copyOf(systems.keySet());
            var choices=systems.get(hosts.get(random.nextInt(hosts.size())));
            selected=choices.get(random.nextInt(choices.size()));
        }
        var id=selected.id;
        var w=json.readValue(db.queryForObject("SELECT model FROM observatory_system WHERE generation=? AND host_key=?",
                String.class,version,id.hostKey),World.class);
        return factory.withStellarData(new World(random.nextLong(),w.hostKey(),w.title(),id.bodyKey,w.solar(),w.backgroundExclusions(),w.bodies()));
    }
}

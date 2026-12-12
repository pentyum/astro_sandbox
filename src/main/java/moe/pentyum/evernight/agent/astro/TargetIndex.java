package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.astro.catalog.CatalogueRows;
import java.io.*;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

@Service
final class TargetIndex {
    record Target(String ref,String name,String designation,String kind){}
    private record Entry(Target target,String terms,double magnitude){}
    private record Hit(Target target,int rank,double magnitude){}
    private static final Pattern IGNORE=Pattern.compile("[\\p{M}\\s·._:-]+");
    private final Map<String,String> aliases;
    private final Map<String,Entry> byKey=new HashMap<>();
    private final Map<String,String> solarAliases=new HashMap<>();
    private final Map<Integer,Map<String,String>> proper=new HashMap<>();

    private final GaiaCatalogue gaia;
    TargetIndex(Stars stars,GaiaCatalogue gaia) throws IOException {
        this.gaia=gaia;
        aliases=stars.motion.aliases;
        for(var r:resource("named-stars.tsv"))proper.put(Integer.parseInt(r.get("hip")),r);
        for(var r:resource("solar-bodies.tsv"))solarAliases.put(r.get("key"),r.get("name"));
        for(var s:stars.all){
            Map<String,String> names=proper.getOrDefault(s.hip,Map.of());
            String hip=s.hip>0?"HIP "+s.hip:"";
            String catalogue=s.key.matches("[0-9]+")?"Gaia DR3 "+s.key:s.key;
            String en=names.getOrDefault("name",""),cn=names.getOrDefault("zh","");
            String label=s.sun?"太阳":!cn.isBlank()?cn:!en.isBlank()?en:!s.catalogName.isBlank()?s.catalogName:!hip.isBlank()?hip:catalogue;
            String designation=s.sun?"Sun":!en.isBlank()&&!en.equals(label)?en:!hip.isBlank()&&!hip.equals(label)?hip:catalogue;
            Target target=new Target("star:"+s.key,label,designation,"恒星");
            byKey.put(s.key,entry(target,s.g,hip,catalogue,s.key,en,s.catalogName,s.catalogueAliases,names.getOrDefault("aliases","")));
        }
    }
    private static List<Map<String,String>> resource(String name)throws IOException{
        return CatalogueRows.tsv(new InputStreamReader(Objects.requireNonNull(TargetIndex.class.getResourceAsStream("/"+name)),java.nio.charset.StandardCharsets.UTF_8));
    }
    private static String norm(String s){return IGNORE.matcher(Normalizer.normalize(s,Normalizer.Form.NFKD)).replaceAll("").toLowerCase(Locale.ROOT);}
    private static Entry entry(Target t,double mag,String...aliases){
        return new Entry(t,"|"+norm(t.name+"|"+t.designation+"|"+String.join("|",aliases))+"|",mag);
    }
    private Entry body(World w,Body b){
        String alias=w.solar()&&b.key().equals("primary")?"Sun":solarAliases.getOrDefault(b.key(),"");
        String kind=b.star()?"恒星":b.kind().equals("moon")?"卫星":"行星";
        Entry host=byKey.get(b.starKey());
        String label=host!=null?host.target.name:b.name();
        String designation=host!=null?host.target.designation:!alias.isEmpty()?alias:label.equals(b.name())?"":b.name();
        Target t=new Target("body:"+b.key(),label,designation,b.real()?kind:b.origin().equals("generated")?"模拟"+kind:"自定义"+kind);
        return entry(t,-40,alias,b.key(),b.name(),host==null?"":host.terms,b.key().equals("moon")&&w.solar()?"月亮|Moon|Luna":"");
    }
    static String brightStarLabel(String name,double apparentG){
        return apparentG<=2.5 ? name : null;
    }
    Target star(String key){return byKey.get(key).target;}
    String searchTerms(String catalogueKey){
        var entry=byKey.get(aliases.getOrDefault(catalogueKey,catalogueKey));
        return entry==null?"Gaia DR3 "+catalogueKey:entry.terms;
    }
    String archiveName(World w,String ref,String saved){
        if(ref.startsWith("star:")){
            String key=ref.substring(5);
            var source=byKey.get(aliases.getOrDefault(key,key));
            if(source!=null)return source.target.name;
        }else if(ref.startsWith("body:")){
            for(var body:w.bodies())if(body.star()&&ref.equals("body:"+body.key()))return body.name();
        }
        return saved;
    }
    String observationName(World w,String ref){
        // These references were resolved as a batch. Never query once per detection.
        if(ref.startsWith("star:")&&!byKey.containsKey(ref.substring(5)))return "Gaia DR3 "+ref.substring(5);
        return get(w,ref).name();
    }
    private static Target gaiaTarget(String key){
        String name="Gaia DR3 "+key;
        return new Target("star:"+key,name,name,"恒星");
    }
    Target get(World w,String ref){
        if(ref.startsWith("star:")){
            String key=ref.substring(5);
            if(!w.backgroundExclusions().contains(key)){
                Entry e=byKey.get(key);
                if(e!=null)return e.target;
                if(gaia.find(key)!=null)return gaiaTarget(key);
            }
        }else for(Body b:w.bodies())if(ref.equals("body:"+b.key()))return body(w,b).target;
        throw Validation.bad("本局没有这个目标");
    }
    private static final Comparator<Hit> ORDER=Comparator.comparingInt(Hit::rank).thenComparingDouble(Hit::magnitude).thenComparing(h->h.target.ref);
    private static void match(Entry e,String q,String prefix,String exact,PriorityQueue<Hit> out){
        if(!e.terms.contains(q))return;
        Hit hit=new Hit(e.target,e.terms.contains(exact)?0:e.terms.contains(prefix)?1:2,e.magnitude);
        if(out.size()<12)out.add(hit);
        else if(ORDER.compare(hit,out.element())<0){out.remove();out.add(hit);}
    }
    List<Target> search(World w,String query){
        if(query==null||query.length()>100)return List.of();
        String q=norm(query.trim());if(q.isEmpty())return List.of();
        String key=q.startsWith("gaiadr3")?q.substring(7):q;
        if(!byKey.containsKey(key) && !w.backgroundExclusions().contains(key) && GaiaCatalogue.sourceId(key)!=null
                && gaia.find(key)!=null)return List.of(gaiaTarget(key));
        String prefix="|"+q,exact=prefix+"|";PriorityQueue<Hit> best=new PriorityQueue<>(ORDER.reversed());
        Set<String> excluded=new HashSet<>(w.backgroundExclusions());
        for(Body b:w.bodies())match(body(w,b),q,prefix,exact,best);
        for(var item:byKey.entrySet())if(!excluded.contains(item.getKey()))match(item.getValue(),q,prefix,exact,best);
        return best.stream().sorted(ORDER).map(Hit::target).toList();
    }
}

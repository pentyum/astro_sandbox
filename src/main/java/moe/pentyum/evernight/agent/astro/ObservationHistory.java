package moe.pentyum.evernight.agent.astro;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.RunProtocol.*;
import static moe.pentyum.evernight.agent.astro.Measurement.Truth;

final class ObservationHistory {
    private final JdbcTemplate db;
    private final JsonMapper json;

    ObservationHistory(JdbcTemplate db,JsonMapper json){
        this.db=db;
        this.json=json;
    }

    Event last(String run){
        var rows=db.queryForList("""
                SELECT s.event FROM observatory_totals m
                JOIN observatory_step s ON s.run_id=m.run_id AND s.step_no=m.last_observation
                WHERE m.run_id=?""",String.class,run);
        return rows.isEmpty()?null:json.readValue(rows.getFirst(),Event.class);
    }

    Exposure.Pointing pointing(String run,Action action,Event last,ObservationWorld.StationRule rule,
                                         List<Reference> references,String telescope){
        double az=last==null?0:last.az(),alt=last==null?0:last.alt();
        if(!references.isEmpty() && (action.az()==null||action.alt()==null)){
            var ref=references.getFirst();
            var measured=rule.astrometricNoise()?savedReply(run,ref.step()).observation().sources()
                    .get(ref.number().ordinal()-1):null;
            az=measured==null?ref.az():measured.az_deg();
            alt=measured==null?ref.alt():measured.alt_deg();
        }
        if(action.az()!=null)az=action.az();
        if(action.alt()!=null)alt=action.alt();
        var scope=telescope==null?null:rule.management().instrument(telescope);
        Double width=scope!=null?scope.fieldWidthDeg():rule.management()!=null
                ?rule.management().surveyFieldWidthDeg():rule.classicFieldWidthDeg();
        if(StepKind.parse(action.type())!=StepKind.OBSERVATION)width=last==null?null:last.fieldWidthDeg();
        double radius;
        if(width!=null){
            radius=width/2;
            if(action.radius()!=null && action.radius()!=radius)
                throw Validation.bad("本设备为固定方形视场，请省略 radius");
        }else{
            double fieldLimit=scope==null?180:scope.fieldRadiusDeg();
            if(scope!=null)scope.validateRadius(action.radius());
            radius=action.radius()==null?Math.min(fieldLimit,last==null?180:last.radius()):action.radius();
        }
        // A user filter on one new exposure must not constrain later, deeper exposures.
        boolean legacy=ObservationWorld.legacyCatalogue(rule.management(),rule.classicFieldWidthDeg());
        Double mag=action.mag();
        if(rule.imaging()&&mag!=null)throw Validation.bad("图像局不支持 mag 筛选，请在下载后自行测光");
        if(legacy && mag==null)mag=last!=null && last.mag()!=null?last.mag():ObservationWorld.LEGACY_MAX_MAG;
        Validation.angles(az,alt,radius,mag,legacy?ObservationWorld.LEGACY_MAX_MAG:Double.POSITIVE_INFINITY);
        // Do not round a measured direction by adding/subtracting a full turn.
        if(az<0 || az>=360)az=((az%360)+360)%360;
        return new Exposure.Pointing(az,alt,radius,mag,width);
    }

    byte[] zip(Object obj){
        try{var bytes=new ByteArrayOutputStream();try(var out=new GZIPOutputStream(bytes)){out.write(json.writeValueAsBytes(obj));}return bytes.toByteArray();}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    <T>T unpack(byte[] bytes,Class<T> type){
        try(var stream=new GZIPInputStream(new ByteArrayInputStream(bytes))){return json.readValue(stream,type);}
        catch(IOException e){throw new UncheckedIOException(e);}
    }

    // Shared with the replay renderer, which locates the spoken number in the original text.
    private static final Pattern MENTION=loadMentionPattern();
    private static Pattern loadMentionPattern(){
        try(var in=ObservationHistory.class.getResourceAsStream("/citation-pattern.txt")){
            return Pattern.compile(new String(Objects.requireNonNull(in).readAllBytes(),StandardCharsets.UTF_8).strip());
        }catch(IOException ex){throw new UncheckedIOException(ex);}
    }
    List<Reference> resolve(String run,List<Citation> supplied,String words){
        LinkedHashSet<Citation> keys=new LinkedHashSet<>();
        if(supplied!=null)for(Citation c:supplied){if(c==null||c.number()==null)throw Validation.bad("无效的目标引用");keys.add(c);}
        var spellings=new HashMap<Citation,LinkedHashSet<String>>();
        Matcher match=MENTION.matcher(words);
        try{while(match.find()){
            String num=match.group(2)!=null?match.group(2):match.group(3)!=null?match.group(3):match.group(4);
            var citation=new Citation(match.group(1)==null?null:Integer.valueOf(match.group(1)),CatalogNumber.parse(num));
            keys.add(citation);
            spellings.computeIfAbsent(citation,k->new LinkedHashSet<>()).add(match.group());
        }}catch(IllegalArgumentException ex){throw Validation.bad("目标引用格式无效，请使用星表中的完整编号，例如 #2.10");}
        if(keys.size()>32)throw Validation.bad("单步最多引用 32 个目标");
        Map<Integer,Truth[]> skies=new HashMap<>();Map<Integer,Double> times=new HashMap<>();
        Map<Citation,Reference> out=new LinkedHashMap<>();
        Map<Integer,Integer> roundSteps=new HashMap<>();
        for(Citation input:keys){
            int step=roundSteps.computeIfAbsent(input.number().round(),round->{
                var steps=db.queryForList("SELECT step_no FROM observatory_round WHERE run_id=? AND round_no=?",Integer.class,run,round);
                if(steps.isEmpty())throw Validation.bad("当前运行没有第 "+round+" 轮观测");
                return steps.getFirst();
            });
            if(input.step()!=null && input.step()!=step)throw Validation.bad("引用的操作步号与观测轮次不一致");
            if(!skies.containsKey(step)){
                var rows=db.queryForList("SELECT sky,event FROM observatory_step WHERE run_id=? AND step_no=? AND kind='observation'",run,step);
                if(rows.isEmpty())throw Validation.bad("引用的观测步骤不存在");
                skies.put(step,unpack((byte[])rows.get(0).get("sky"),Truth[].class));
                times.put(step,json.readValue((String)rows.get(0).get("event"),Event.class).t());
            }
            Truth star=Arrays.stream(skies.get(step)).filter(o->Objects.equals(o.number(),input.number())).findFirst()
                    .orElseThrow(()->Validation.bad("第 "+step+" 步星表没有编号 "+input.number().wireValue()+"，请照抄星表中的完整编号"));
            var id=new Citation(step,input.number());
            var mentions=new LinkedHashSet<String>();
            if(out.containsKey(id))mentions.addAll(out.get(id).mentions());
            if(spellings.containsKey(input))mentions.addAll(spellings.get(input));
            out.put(id,new Reference(step,input.number(),star.ref(),star.name(),star.az(),star.alt(),times.get(step),List.copyOf(mentions)));
        }
        return List.copyOf(out.values());
    }
    Reply savedReply(String id,int step){
        var result=db.queryForList("SELECT response FROM observatory_step WHERE run_id=? AND step_no=?",byte[].class,id,step);
        if(result.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"步骤不存在");
        return unpack(result.get(0),Reply.class);
    }
}

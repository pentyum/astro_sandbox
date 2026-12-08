package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@Transactional
class PvpMatchTest {
    @Autowired WorldStore worlds;
    @Autowired PvpStore pvp;
    @Autowired PvpMatch match;
    @Autowired RunJournal journal;
    @Autowired RunArchives archives;
    @Autowired Sky sky;
    @Autowired Population population;
    @Autowired Accounts accounts;
    @Autowired JsonMapper json;
    private String game;
    private final Accounts.User creator=new Accounts.User(1,"创建者",false);

    private void room(){
        var input=json.createObjectNode().put("gameMode","management").put("area","solar").put("target","planet").put("realOnly",true);
        var config=json.valueToTree(ObservatoryBusiness.DEFAULT).deepCopy();
        ((tools.jackson.databind.node.ObjectNode)config).put("pvp",true).put("matchDurationSeconds",3000);
        input.set("management",config);
        var options=json.treeToValue(input,WorldFactory.Options.class);
        var solar=population.draw(options);
        var mars=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"mars",true,solar.backgroundExclusions(),solar.bodies());
        double night=0;
        for(int lon=0;lon<360;lon+=30)if(sky.locate(sky.context(mars,0,0,lon),"body:primary").alt_deg() < -45){night=lon;break;}
        game=worlds.open(mars,ObservationRules.startingAt(options,0,night),creator.id()).gameId();
    }
    private String join(String name){
        var key=accounts.createKey(1,name);
        var agent=accounts.agent("Bearer "+accounts.secret(1,key.id()));
        var r=journal.register(worlds.room(game,false).owner(),agent,"192.0.2.1",new RunJournal.Registration(name,"test","test"));
        return (String)r.get("runId");
    }
    private PvpStore.Command command(String run,Map<String,Object> fields){
        var data=new LinkedHashMap<>(fields);data.put("turn",match.read(run,0).get("turn"));
        return json.convertValue(data,PvpStore.Command.class);
    }
    private String send(String run,Map<String,Object> fields){
        return match.submit(run,"192.0.2.1",UUID.randomUUID().toString(),command(run,fields)).orderId();
    }
    private void pass(String actor){send(actor,Map.of("type","yield"));}
    private void ready(String actor){
        for(int i=0;i<10 && !"active".equals(match.read(actor,0).get("stage"));i++)match.tick(game);
        assertEquals("active",match.read(actor,0).get("stage"),()->match.read(actor,0).toString());
    }
    private List<PvpStore.Log> events(String actor){return pvp.events(game,actor,0,100);}
    private void amount(String expected,Object value){assertEquals(0,new BigDecimal(expected).compareTo((BigDecimal)value));}

    @Test void reservationsAreSealedAndTimeoutReleasesTheClock(){
        room();String a=join("A"),b=join("B");
        var rule=journal.gameForRun(a).rule().forAgent();
        assertTrue(AgentRulebook.read(rule,"overview").topics().containsKey("pvp"));
        var note=json.readValue("{\"type\":\"note\",\"text\":\"旁路\"}",RunJournal.Action.class);
        assertThrows(ResponseStatusException.class,()->journal.submit(a,"192.0.2.1","bypass",note));
        assertThrows(ResponseStatusException.class,()->send(a,Map.of("type","action","action",note)));
        match.start(game,creator);
        var firstTurn=command(a,Map.of("type","broadcast","text","先前的行动权"));
        var request=Map.of("type","action","action",Map.of("type","observation","thought","短曝光","reason","测试预约","t",50,"exposureSeconds",2));
        String booking=send(a,request);send(a,request);
        send(a,Map.of("type","broadcast","text","公开预告"));pass(a);
        match.tick(game);
        assertFalse(events(b).stream().anyMatch(e->e.type().equals("broadcast")));
        var room=pvp.require(game,true);room.deadline=0;pvp.save(room);
        match.tick(game);
        assertTrue(events(b).stream().anyMatch(e->e.type().equals("broadcast")));
        assertEquals("waiting",match.read(b,0).get("stage"));
        assertTrue(events(a).stream().anyMatch(e->e.type().equals("rejected")));
        assertThrows(ResponseStatusException.class,()->match.submit(a,"192.0.2.1","stale",firstTurn));
        amount("0.40",((Map<?,?>)match.read(a,0).get("funds")).get("reserved"));
        send(a,Map.of("type","cancel","booking",booking));
        send(a,Map.of("type","action","action",Map.of("type","final","text","结束")));
        pass(a);
        ready(b);
        assertEquals(3000d,match.read(b,0).get("time"));
        send(b,Map.of("type","action","action",Map.of("type","final","text","完成报告")));
        pass(b);match.tick(game);
        assertEquals("finished",match.read(b,0).get("stage"));
        amount("0",journal.cost(a).seconds());
        amount("0",((Map<?,?>)match.read(a,0).get("funds")).get("reserved"));
        assertTrue(match.watch(game,creator,0).isEmpty());
        assertFalse(((List<?>)match.history(b,0,false).get("events")).isEmpty());
    }

    @Test void competingRentersRespectQuotePriorityAndAdjacentBookings(){
        room();String owner=join("台主"),low=join("先提交"),high=join("高优先级");
        var rule=journal.gameForRun(owner).rule();
        var initial=ObservatoryBusiness.State.initial(rule);
        var site=new ObservatoryBusiness.Site(1,initial.surveyLocation(),true,"wide",0);
        journal.saveBusinessState(owner,new ObservatoryBusiness.State(0,initial.surveyLocation(),true,0,1,List.of(site)));
        match.start(game,creator);
        var terms=Map.of("start",100,"seconds",10,"alt",50,"az",0,"radius",.01,"band","G");
        var request=Map.of("type","request","site",owner+"/1","terms",terms);
        String first=send(low,request),second=send(high,request);
        send(owner,Map.of("type","action","action",Map.of("type","observation","thought","相邻时段","reason","独立预约",
                "siteId",1,"t",110,"exposureSeconds",5,"radius",.01)));
        pass(low);pass(high);pass(owner);ready(owner);
        String firstQuote=send(owner,Map.of("type","quote","lease",first,"price",5,"priority",1));
        String secondQuote=send(owner,Map.of("type","quote","lease",second,"price",5,"priority",2));
        pass(owner);ready(low);
        send(low,Map.of("type","accept","lease",firstQuote,"text","租入"));
        send(high,Map.of("type","accept","lease",secondQuote,"text","租入"));
        pass(low);pass(high);match.tick(game);
        var room=pvp.require(game,false);
        assertEquals(2,room.bookings.size());
        assertTrue(room.bookings.stream().anyMatch(b->b.start()==100 && b.end()==110 && high.equals(b.actor())));
        assertTrue(room.bookings.stream().anyMatch(b->b.start()==110 && owner.equals(b.actor())));
        assertTrue(events(low).stream().anyMatch(e->e.type().equals("rejected")));
        amount("0",((Map<?,?>)match.read(low,0).get("funds")).get("reserved"));
        amount("10",((Map<?,?>)match.read(high,0).get("funds")).get("reserved"));
    }

    @Test void simultaneousPlayRentalAndCatalogDelivery(){
        room();String a=join("台主"),b=join("承租者"),c=join("只读者");
        assertEquals("lobby",match.read(b,0).get("stage"));
        assertThrows(ResponseStatusException.class,()->match.start(game,new Accounts.User(2,"其他人",false)));
        match.start(game,creator);
        assertThrows(ResponseStatusException.class,()->join("迟到者"));
        var exposure=Map.of("type","action","action",Map.of("type","observation","thought","勘测","reason","选址","exposureSeconds",1,"radius",.01));
        var cmd=command(a,exposure);var receipt=match.submit(a,"192.0.2.1","one",cmd);
        assertEquals(receipt,match.submit(a,"192.0.2.1","one",cmd));
        send(a,Map.of("type","private","to",b,"text","已开始勘测"));
        assertFalse(events(b).stream().anyMatch(e->e.type().equals("private")));
        pass(a);send(b,Map.of("type","yield","wakeAt",2));pass(c);
        match.tick(game);
        assertTrue(events(b).stream().anyMatch(e->e.type().equals("private")));
        assertFalse(events(c).stream().anyMatch(e->e.type().equals("private")));
        assertThrows(ResponseStatusException.class,()->journal.latest(a));
        assertThrows(ResponseStatusException.class,()->send(c,Map.of("type","broadcast","text","越权")));
        ready(a);assertEquals(1d,match.read(a,0).get("time"));assertEquals(0d,match.read(c,0).get("time"));
        assertEquals(1,journal.latest(a).round());
        send(a,Map.of("type","action","action",Map.of("type","build_site","thought","建站","reason","视宁度","telescope","wide","surveyStep",1)));
        pass(a);ready(b);
        var site=a+"/1";assertTrue(match.read(b,0).get("sites").toString().contains(site));
        var request=send(b,Map.of("type","request","site",site));pass(b);ready(a);
        var terms=Map.of("start",1000,"seconds",30,"alt",50,"az",0,"radius",.01,"band","V");
        var quote=send(a,Map.of("type","quote","lease",request,"price",12,"priority",5,"terms",terms));
        pass(a);ready(b);
        send(b,Map.of("type","accept","lease",quote,"text","观测南天亮星"));
        send(b,Map.of("type","yield","wakeAt",1010));
        ready(a);pass(a);ready(b);
        assertEquals(1010d,match.read(b,0).get("time"));
        assertThrows(ResponseStatusException.class,()->journal.latest(b));
        assertFalse(events(c).stream().anyMatch(e->e.type().equals("accept")||e.type().equals("quote")));
        amount("27",((Map<?,?>)match.read(b,0).get("funds")).get("reserved"));
        pass(b);ready(b);
        assertEquals(1030d,match.read(b,0).get("time"));
        assertEquals(1,journal.latest(b).round());
        assertEquals(1000d,journal.latest(b).t_seconds());
        amount("30",journal.cost(b).seconds());amount("27",journal.cost(b).spent());
        amount("12",((Map<?,?>)archives.archive(a).get("pvpFunds")).get("rentIncome"));
        assertEquals("rented_exposure",journal.savedReply(b,1).charge().activity());
        assertTrue(archives.archive(b).containsKey("siteFilm"));
        assertFalse(events(a).stream().anyMatch(e->e.type().equals("catalog") && b.equals(e.sender())));
        assertEquals(receipt,match.submit(a,"192.0.2.1","one",cmd));
    }
}

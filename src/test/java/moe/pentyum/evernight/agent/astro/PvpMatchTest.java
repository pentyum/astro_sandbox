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
    @Autowired ReplayVideo videos;
    @Autowired Sky sky;
    @Autowired Population population;
    @Autowired Accounts accounts;
    @Autowired JsonMapper json;
    private String game;
    private final Accounts.User creator=new Accounts.User(1,"创建者",false);

    private void room(){room("catalog");}
    private void room(String mode){
        var input=json.createObjectNode().put("gameMode","management").put("area","solar").put("target","planet").put("realOnly",true);
        var config=json.valueToTree(ObservatoryBusiness.DEFAULT).deepCopy();
        ((tools.jackson.databind.node.ObjectNode)config).put("pvp",true).put("matchDurationSeconds",3000);
        input.set("management",config);
        input.put("observationMode",mode);
        var options=json.treeToValue(input,GameOptions.class);
        var solar=population.draw(options);
        var mars=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"mars",true,solar.backgroundExclusions(),solar.bodies());
        double night=0;
        for(int lon=0;lon<360;lon+=30)if(sky.locate(sky.context(mars,0,0,lon),"body:primary").alt_deg() < -45){night=lon;break;}
        var opening=worlds.open(mars,ObservationRules.startingAt(options,0,night),creator.id());
        game=opening.gameId();
    }
    private String join(String name){return join(name,1);}
    private String join(String name,long uid){
        var key=accounts.createKey(uid,name);
        var agent=accounts.agent("Bearer "+accounts.secret(uid,key.id()));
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

    @Test void imageBookingsReleaseOnlyTheParticipantsFitsAfterTheShutterCloses(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        room("image");
        var guest=accounts.signup("image_guest","test-image-password",accounts.issueInvite(new Accounts.User(1,"admin",true)));
        String a=join("A"),b=join("B",guest.id());
        match.start(game,creator);
        send(a,Map.of("type","action","action",Map.of("type","observation","thought","勘测","reason","选址","exposureSeconds",1)));
        pass(a);send(b,Map.of("type","yield","wakeAt",5));
        match.tick(game);
        assertThrows(ResponseStatusException.class,()->journal.latest(a));
        ready(a);
        var image=journal.latest(a);
        assertEquals(60d,image.fieldWidthDeg());
        assertEquals(2048,image.image().width());
        assertNull(image.sources());
        assertTrue(events(a).stream().anyMatch(e->e.type().equals("image")));
        assertFalse(events(a).stream().anyMatch(e->e.type().equals("catalog")));
        assertFalse(events(b).stream().anyMatch(e->e.type().equals("image")));
        var replay=json.valueToTree(archives.match(game,creator,null)).path("steps");
        int delivered=0;
        for(var step:replay){
            assertNotEquals("image",step.path("type").asString());
            if(step.path("type").asString().equals("observation")){
                delivered++;
                assertEquals(a,step.path("runId").asString());
                assertEquals(1,step.path("runStep").asInt());
            }
        }
        assertEquals(1,delivered);
        assertFalse(RunAccess.canReadLive(journal,guest,a));
        assertThrows(ResponseStatusException.class,()->archives.frameRun(game,a,guest));
        amount("0.2",journal.cost(a).spent());
        journal.closeGame(game,creator,"test");
        var manifest=dir.resolve("match.json");
        videos.writeManifest(game,manifest);
        int photos=0;
        for(var row:json.readTree(manifest.toFile()).path("steps")){
            if(!row.has("image"))continue;
            assertEquals("observation",row.path("type").asString());
            assertEquals(a,row.path("runId").asString());
            assertEquals(1,row.path("runStep").asInt());
            assertEquals(2048,row.path("image").path("size").asInt());
            photos++;
        }
        assertEquals(1,photos);
    }

    @Test void reservationsAreSealedAndTimeoutReleasesTheClock(){
        room();String a=join("A"),b=join("B");
        var rule=journal.gameForRun(a).rule().forAgent();
        assertTrue(AgentRulebook.read(rule,"overview").topics().containsKey("pvp"));
        var note=json.readValue("{\"type\":\"note\",\"text\":\"旁路\"}",RunProtocol.Action.class);
        assertThrows(ResponseStatusException.class,()->journal.submit(a,"192.0.2.1","bypass",note));
        assertThrows(ResponseStatusException.class,()->send(a,Map.of("type","action","action",note)));
        match.start(game,creator);
        var firstTurn=command(a,Map.of("type","broadcast","text","先前的行动权"));
        var request=Map.of("type","action","action",Map.of("type","observation","thought","短曝光","reason","测试预约","t",50,"exposureSeconds",2));
        send(a,Map.of("type","action","action",Map.of("type","observation","thought","勘测","reason","超时","t",10,"exposureSeconds",60.001)));
        String booking=send(a,request);send(a,request);
        send(a,Map.of("type","broadcast","text","公开预告"));pass(a);
        match.tick(game);
        assertFalse(events(b).stream().anyMatch(e->e.type().equals("broadcast")));
        var room=pvp.require(game,true);room.deadline=0;pvp.save(room);
        match.tick(game);
        assertTrue(events(b).stream().anyMatch(e->e.type().equals("broadcast")));
        assertEquals("waiting",match.read(b,0).get("stage"));
        assertTrue(events(a).stream().anyMatch(e->e.type().equals("rejected")));
        assertTrue(events(a).stream().anyMatch(e->e.type().equals("rejected") && json.valueToTree(e.data()).path("reason").asString().contains("便携勘测曝光上限")));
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
        var terms=Map.of("start",100,"seconds",10,"alt",50,"az",0,"band","G");
        var request=Map.of("type","request","site",owner+"/1","terms",terms);
        String first=send(low,request),second=send(high,request);
        send(owner,Map.of("type","action","action",Map.of("type","observation","thought","相邻时段","reason","独立预约",
                "siteId",1,"t",110,"exposureSeconds",5)));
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

    @Test void oneArchiveAndMovieAcrossAccounts(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        room();
        var second=accounts.signup("filmuser","test-replay-password",accounts.issueInvite(new Accounts.User(1,"admin",true)));
        String a=join("甲"),b=join("乙",second.id());
        match.start(game,creator);
        for(String run:List.of(a,b)){
            send(run,Map.of("type","action","action",Map.of("type","observation","thought","记录星空","reason","测量","exposureSeconds",1)));
            pass(run);
        }
        ready(a);ready(b);
        var privateRoster=json.valueToTree(archives.match(game,second)).path("participants");
        assertFalse(privateRoster.has(a));
        assertEquals(2,privateRoster.path(b).path("playerNumber").asInt());
        assertFalse(json.valueToTree(archives.match(game,creator)).path("participants").has(b));
        assertThrows(ResponseStatusException.class,()->archives.frameRun(game,b,creator));
        assertThrows(ResponseStatusException.class,()->videos.queue(game,false,null,creator.id()));
        send(a,Map.of("type","private","to",b,"text","交换星图"));
        pass(a);pass(b);match.tick(game);
        journal.closeGame(game,creator,"test");
        assertThrows(ResponseStatusException.class,()->archives.match(game,new Accounts.User(999999,"未参赛",false)));
        assertEquals(b,archives.frameRun(game,b,creator));
        var group=json.valueToTree(archives.match(game,second));
        assertEquals(2,group.path("participants").size());
        var list=json.valueToTree(archives.list("all",game,0,second.id())).path("items");
        assertEquals(1,list.size());assertEquals(game,list.get(0).path("id").asString());
        assertEquals(2.0,group.path("totalExposureSeconds").asDouble());
        var manifest=dir.resolve("match.json");videos.writeManifest(game,manifest);
        var movie=json.readTree(manifest.toFile());
        assertEquals(2,movie.path("participants").size());
        assertEquals(1,movie.path("participants").path(a).path("playerNumber").asInt());
        assertEquals(2,movie.path("participants").path(b).path("playerNumber").asInt());
        int captures=0,messages=0;double clock=-1;
        for(var scene:movie.path("steps")){
            assertTrue(scene.path("clock").asDouble()>=clock);clock=scene.path("clock").asDouble();
            if("observation".equals(scene.path("type").asString())){
                assertEquals(1,scene.path("runStep").asInt());assertTrue(scene.has("stars"));captures++;
            }
            if("private".equals(scene.path("type").asString())&&scene.path("text").asString().contains("交换星图"))messages++;
        }
        assertEquals(2,captures);assertEquals(1,messages);
        assertThrows(ResponseStatusException.class,()->videos.queue(a,false,null,creator.id()));
        var queued=videos.queue(game,false,null,creator.id());
        assertEquals(queued.taskId(),videos.queue(game,false,null,second.id()).taskId());
        videos.cancel(UUID.fromString(queued.taskId()),creator);
        assertEquals("cancelled",videos.status(game).status());
    }

    @Test void pagingByIdRespectsVisibilityAndReplayRevision(){
        room();
        var a=join("A");var b=join("B");var c=join("C");
        var prior=match.read(b,0);
        long cursor=((Number)prior.get("nextId")).longValue();
        var revision=(String)archives.match(game,creator).get("revision");
        assertEquals(Map.of("unchanged",true),archives.match(game,creator,revision));
        send(a,Map.of("type","private","to",c,"text","hidden"));
        send(a,Map.of("type","broadcast","text","visible"));
        var next=match.read(b,0,cursor);
        assertEquals(1,((List<?>)next.get("events")).size());
        assertEquals("broadcast",((PvpStore.Log)((List<?>)next.get("events")).getFirst()).type());
        long updated=((Number)next.get("nextId")).longValue();
        assertTrue(updated>cursor);
        assertTrue(((List<?>)match.read(b,0,updated).get("events")).isEmpty());
        assertNotEquals(revision,archives.match(game,creator,revision).get("revision"));
    }

    @Test void stationLettersAreLocalToTheOwner(){
        var first=new PvpStore.Seat("A",42,1);var second=new PvpStore.Seat("B",42,2);
        assertEquals("1:观测站a",first.siteLabel(1));assertEquals("2:观测站a",second.siteLabel(1));
        assertEquals("1:观测站z",first.siteLabel(26));assertEquals("1:观测站aa",first.siteLabel(27));
    }

    @Test void identicalLocalCatalogueNumbersResolveToTheirOwnParticipants(){
        room();
        var g=worlds.runWorld(worlds.room(game,false).owner());
        var host=sky.stars.keys.get(g.world().hostKey());
        var capture=new RunProtocol.Event(1,"observation","","","",3,0,0,0,45,1,8d,1,List.of(),"","",true,null,
                CatalogDetector.Band.G,BigDecimal.ONE,null,null,null);
        var ref=new RunProtocol.Reference(1,new CatalogNumber(1,1),"star:key","目标",0,45,3,List.of("#1.1"));
        var report=new RunProtocol.Event(2,"note","","","引用 #1.1",4,0,0,0,45,1,8d,0,List.of(ref),"","",true,null,null,null,null,null,null);
        var events=List.of(capture,report);var globe=SiteFilm.build(g,host,events);
        var a=new MatchReplay.Member(new PvpStore.Seat("A",1,1),"同名","工具","模型甲",null,events,globe);
        var b=new MatchReplay.Member(new PvpStore.Seat("B",2,2),"同名","工具","模型乙",null,events,globe);
        var logs=List.of(new PvpStore.Log(4,1,"catalog","A","A","1",Map.of("step",1)),
                new PvpStore.Log(4,1,"catalog","B","B","2",Map.of("step",1)),
                new PvpStore.Log(4,2,"note","B","B","3",Map.of("step",2)),
                new PvpStore.Log(4,2,"note","A","A","4",Map.of("step",2)));
        var scenes=MatchReplay.assemble(json,List.of(a,b),List.of(a.seat(),b.seat()),logs,g,host).steps();
        assertEquals(2,scenes.get(2).at("/references/0/step").asInt());
        assertEquals(1,scenes.get(3).at("/references/0/step").asInt());
        assertEquals(1,scenes.get(2).at("/references/0/runStep").asInt());
        assertEquals("B",scenes.get(2).get("runId").asString());
        assertEquals(3d,scenes.getFirst().get("t").asDouble());
        assertEquals(4d,scenes.getFirst().get("clock").asDouble());
    }

    @Test void simultaneousPlayRentalAndCatalogDelivery(){
        room();
        var tenant=accounts.signup("tenantaccount","test-tenant-password",accounts.issueInvite(new Accounts.User(1,"admin",true)));
        String a=join("台主"),b=join("承租者",tenant.id()),c=join("只读者");
        assertEquals("lobby",match.read(b,0).get("stage"));
        assertThrows(ResponseStatusException.class,()->match.start(game,new Accounts.User(2,"其他人",false)));
        match.start(game,creator);
        assertThrows(ResponseStatusException.class,()->join("迟到者"));
        var exposure=Map.of("type","action","action",Map.of("type","observation","thought","勘测","reason","选址","exposureSeconds",1,"move",Map.of("bearingDeg",0,"distanceKm",10)));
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
        assertEquals(60d,journal.latest(a).fieldWidthDeg());
        send(a,Map.of("type","action","action",Map.of("type","build_site","thought","建站","reason","视宁度","telescope","wide","surveyStep",1)));
        pass(a);ready(b);
        var site=a+"/1";
        var market=json.valueToTree(match.read(b,0)).path("sites").get(0);
        assertEquals(site,market.path("site").asString());
        assertEquals("1:观测站a",market.path("label").asString());
        assertEquals(2,json.valueToTree(match.watch(game,creator,0)).at("/players/1/playerNumber").asInt());
        var request=send(b,Map.of("type","request","site",site));pass(b);ready(a);
        var terms=Map.of("start",1000,"seconds",30,"alt",50,"az",0,"band","V");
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
        assertEquals(3d,journal.latest(b).fieldWidthDeg());
        amount("30",journal.cost(b).seconds());amount("27",journal.cost(b).spent());
        amount("12",((Map<?,?>)archives.archive(a).get("pvpFunds")).get("rentIncome"));
        assertEquals("rented_exposure",journal.savedReply(b,1).charge().activity());
        assertTrue(archives.archive(b).containsKey("siteFilm"));
        assertFalse(events(a).stream().anyMatch(e->e.type().equals("catalog") && b.equals(e.sender())));
        var partial=json.valueToTree(archives.match(game,tenant));
        assertFalse(partial.path("participants").has(a));
        assertEquals(0,partial.at("/siteFilm/sites").size());
        assertEquals(1,partial.at("/siteFilm/players").size());
        assertEquals(2,partial.at("/siteFilm/players/0/playerNumber").asInt());
        assertEquals(1,partial.at("/siteFilm/players/0/positions").size());
        assertTrue(java.util.stream.StreamSupport.stream(partial.at("/siteFilm/moments").spliterator(),false)
                .anyMatch(m->"1:观测站a".equals(m.path("pointLabel").asString())));
        journal.closeGame(game,creator,"test");
        var replay=json.valueToTree(archives.match(game,creator));
        var loan=java.util.stream.StreamSupport.stream(replay.path("steps").spliterator(),false)
                .filter(row->"rented_exposure".equals(row.at("/charge/activity").asString())).findFirst().orElseThrow();
        var players=replay.at("/siteFilm/players");
        assertEquals(3,players.size());
        assertEquals(2,players.get(0).path("positions").size());
        int movedAt=players.get(0).at("/positions/1/step").asInt();
        assertEquals(1,replay.at("/siteFilm/journeys").size());
        assertTrue(replay.at("/siteFilm/journeys/"+movedAt+"/travelAngle").asDouble()>0);
        assertEquals(a,replay.path("steps").get(movedAt-1).path("runId").asString());
        assertEquals("observation",replay.path("steps").get(movedAt-1).path("type").asString());
        assertEquals(loan.path("lat").asDouble(),players.get(0).at("/positions/1/lat").asDouble());
        assertEquals(1,players.get(1).path("positions").size());
        assertNotEquals(loan.path("lat").asDouble(),players.get(1).at("/positions/0/lat").asDouble());
        assertEquals("1:观测站a",loan.path("siteLabel").asString());assertEquals(b,loan.path("runId").asString());
        assertEquals("1:观测站a",replay.at("/siteFilm/sites/0/label").asString());
        assertEquals(receipt,match.submit(a,"192.0.2.1","one",cmd));
    }
}

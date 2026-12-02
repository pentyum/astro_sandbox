package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@Transactional
class RunJournalTest {
    private static final String REG_IP="192.0.2.41", STEP_IP="2001:db8::5";
    @Autowired RunJournal journal;
    @Autowired WorldStore worlds;
    @Autowired Population population;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired tools.jackson.databind.json.JsonMapper json;

    private String invitation() {return invitation(false);}
    private String invitation(boolean timeForwardOnly) {
        var settings=new WorldFactory.Options("solar","planet",true,null,null,null,null,false,timeForwardOnly);
        return "Bearer "+worlds.save(population.draw(settings),new WorldStore.StationRule(false,30,10,timeForwardOnly)).agentKey();
    }
    private static RunJournal.Action observation(String reason,Double t,Double lon) {
        return new RunJournal.Action("observation","检验运动",reason,null,t,null,lon,null,null,180d,3d,null);
    }
    private static RunJournal.Action statement(String kind,String text) {
        return new RunJournal.Action(kind,null,null,text,null,null,null,null,null,null,null,null);
    }
    @Test void agentRowsExposeObserverRadialVelocityAndKeepOldRepliesReadable() {
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var earth=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        var invite=worlds.save(earth,new WorldStore.StationRule(true,0,0,false));
        var registered=journal.register("Bearer "+invite.agentKey(),REG_IP,new RunJournal.Registration("测量","测试","测试"));
        String id=(String)registered.get("runId"),token="Bearer "+registered.get("runKey");
        var action=new RunJournal.Action("observation","测量天体运动","全天基准",null,0d,null,null,null,null,180d,6d,null);
        var reply=journal.submit(token,STEP_IP,"rv",action);
        var sources=reply.observation().sources();
        var frame=Arrays.asList(journal.frame(id,1));
        var star=frame.stream().filter(s->s.ref().startsWith("star:")&&sources.get(s.number()-1).radial_velocity_kms()!=null)
                .findFirst().orElseThrow();
        var local=frame.stream().filter(s->s.ref().startsWith("body:")).findFirst().orElseThrow();
        for(var s:List.of(star,local)){
            var row=sources.get(s.number()-1);
            assertEquals(journal.frameTarget(id,1,s.ref()).radial_velocity_kms(),row.radial_velocity_kms(),1e-8);
            assertEquals(Set.of("number","az_deg","alt_deg","mag_g","mag_bp","mag_rp","angular_diameter_arcsec",
                    "illuminated_fraction","spectral_type","radial_velocity_kms"),Set.copyOf(json.valueToTree(row).propertyNames()));
        }
        assertTrue(sources.stream().anyMatch(s->s.radial_velocity_kms()==null));
        assertEquals(reply.observation(),journal.latest(token));assertEquals(reply,journal.savedReply(id,1));
        assertEquals(reply,journal.submit(token,STEP_IP,"rv",action));

        var old=json.valueToTree(reply);
        for(var row:old.path("observation").path("sources"))
            ((tools.jackson.databind.node.ObjectNode)row).remove("radial_velocity_kms");
        db.update("UPDATE observatory_step SET response=? WHERE run_id=? AND step_no=1",journal.zip(old),id);
        assertEquals(sources.size(),journal.latest(token).sources().size());
        assertNull(journal.savedReply(id,1).observation().sources().get(star.number()-1).radial_velocity_kms());
    }
    @Test void registrationRequiresBothFieldsAndIsSearchable() {
        String invite=invitation();
        assertThrows(ResponseStatusException.class,()->journal.register(invite,REG_IP,new RunJournal.Registration("试验",null,"模型")));
        assertThrows(ResponseStatusException.class,()->journal.register(invite,REG_IP,new RunJournal.Registration("试验","框架"," ")));
        var registered=journal.register(invite,REG_IP,new RunJournal.Registration("同名","框架甲","模型甲"));
        var other=journal.register(invite,REG_IP,new RunJournal.Registration("同名","框架乙","模型乙"));
        assertNotEquals(registered.get("runId"),other.get("runId"));
        String runKey=(String)registered.get("runKey");
        assertNotEquals(runKey,other.get("runKey"));
        assertEquals(registered.get("runId"),journal.redeem(runKey));
        assertEquals(runKey,journal.status("Bearer "+runKey).get("runKey"));
        assertFalse(registered.containsKey("sessionKey"));
        assertThrows(ResponseStatusException.class,()->journal.redeem("replay_"+"A".repeat(43)));
        assertThrows(ResponseStatusException.class,()->journal.redeem(invite));
        String id=(String)registered.get("runId");
        var result=(List<?>)journal.list("all","模型甲",0).get("items");
        assertTrue(result.stream().anyMatch(obj->id.equals(((Map<?,?>)obj).get("id"))));
        assertEquals("框架甲",journal.archive(id).get("harness"));
        assertEquals(REG_IP,journal.archive(id).get("registrationIp"));
        assertFalse(registered.containsKey("registrationIp"));
        assertEquals("模型乙",journal.status("Bearer "+other.get("runKey")).get("model"));
        assertThrows(ResponseStatusException.class,()->journal.status(invite));
    }
    @Test void forwardOnlyObservationsUseEachRunsLastAcceptedTime() {
        var reg=new RunJournal.Registration("巡天","test harness","test model");
        String invite=invitation(true);
        String a="Bearer "+journal.register(invite,REG_IP,reg).get("runKey");
        String b="Bearer "+journal.register(invite,REG_IP,reg).get("runKey");
        assertEquals(422,assertThrows(ResponseStatusException.class,
                ()->journal.submit(a,STEP_IP,null,observation("开局前",-1d,null))).getStatusCode().value());
        var first=observation("首测",0d,null);
        var original=journal.submit(a,STEP_IP,"first",first);
        journal.submit(a,STEP_IP,null,observation("前进",12.5,null));
        journal.submit(a,STEP_IP,null,statement("note","保存测量目的"));
        assertEquals(12.5,journal.submit(a,STEP_IP,null,observation("同一时刻",12.5,null)).observation().t_seconds());
        assertEquals(12.5,journal.submit(a,STEP_IP,null,observation("沿用时刻",null,null)).observation().t_seconds());
        assertEquals(422,assertThrows(ResponseStatusException.class,
                ()->journal.submit(a,STEP_IP,null,observation("回到更早的时刻",12.49,null))).getStatusCode().value());
        assertEquals(original,journal.submit(a,STEP_IP,"first",first));
        assertEquals(5,journal.status(a).get("steps"));
        assertEquals(12.5,journal.latest(a).t_seconds());
        assertEquals(2d,journal.submit(b,STEP_IP,null,observation("另一条时间线",2d,null)).observation().t_seconds());
        String free="Bearer "+journal.register(invitation(false),REG_IP,reg).get("runKey");
        journal.submit(free,STEP_IP,null,observation("基准",4d,null));
        assertEquals(-2d,journal.submit(free,STEP_IP,null,observation("历史时刻",-2d,null)).observation().t_seconds());
    }
    @Test void movementAndDisclosurePersistPerAgentAndPerStep(){
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var moon=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"moon",true,solar.backgroundExclusions(),solar.bodies());
        var reg=new RunJournal.Registration("巡天","test","test");
        var move=new WorldStore.SurfaceMove(90d,Math.PI*moon.station().radiusKm()/2);
        var travel=new RunJournal.Action("observation","测视差","沿赤道向东",null,null,null,null,null,null,1d,2d,null,move);
        var teleport=new RunJournal.Action("observation","测地平","另选站点",null,null,-30d,61d,null,null,1d,2d,null);
        for(var mode:WorldStore.Movement.values()){
            for(boolean reveal:List.of(true,false)){
                var rule=new WorldStore.StationRule(mode,0,145,false,reveal);
                var keys=worlds.save(moon,rule);
                String invite="Bearer "+keys.agentKey();
                var registered=journal.register(invite,REG_IP,reg);
                String token="Bearer "+registered.get("runKey"),id=(String)registered.get("runId");
                assertEquals(rule.forAgent(),registered.get("stationRule"));
                assertEquals(reveal?145d:null,rule.forAgent().lon());
                assertEquals(rule.forAgent(),journal.status(token).get("stationRule"));
                var original=journal.submit(token,STEP_IP,null,observation("原地",null,null)).observation();
                assertEquals(reveal?145d:null,original.station_lon_deg());
                if(mode==WorldStore.Movement.surface){
                    assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,teleport));
                    var reply=journal.submit(token,STEP_IP,"move-east",travel);
                    assertEquals(reply,journal.submit(token,STEP_IP,"move-east",travel));
                    journal.submit(token,STEP_IP,null,statement("note","记下基线"));
                    var next=journal.submit(token,STEP_IP,null,travel).observation();
                    var steps=(List<?>)journal.archive(id).get("steps");
                    assertEquals(-125d,((RunJournal.Event)steps.get(1)).lon(),1e-9);
                    assertEquals(-35d,((RunJournal.Event)steps.get(3)).lon(),1e-9);
                    assertEquals(next,journal.savedReply(id,4).observation());
                    if(reveal)assertEquals(-35d,next.station_lon_deg(),1e-9);
                    else assertNull(next.station_lon_deg());
                    assertEquals(move,journal.agentTimeline(id,0).steps().get(1).move());
                }else{
                    assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,travel));
                    if(mode==WorldStore.Movement.coordinates){
                        if(!reveal)assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,observation("只改东经",null,7d)));
                        assertEquals(61d,journal.submit(token,STEP_IP,null,teleport).observation().station_lon_deg());
                        assertEquals(61d,journal.submit(token,STEP_IP,null,observation("留在原地",null,null)).observation().station_lon_deg());
                    }else assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,teleport));
                }
                if(!reveal){
                    assertNull(journal.agentTimeline(id,0).steps().get(0).lon());
                    if(mode!=WorldStore.Movement.coordinates){
                        journal.submit(token,STEP_IP,null,statement("final","结束"));
                        assertTrue(journal.agentTimeline(id,0).steps().stream().allMatch(e->e.lat()==null&&e.lon()==null));
                        assertNull(journal.latest(token).station_lat_deg());
                    }
                }
                String second="Bearer "+journal.register(invite,REG_IP,reg).get("runKey");
                var baseline=journal.submit(second,STEP_IP,null,observation("独立起点",null,null)).observation();
                assertEquals(original.station_lon_deg(),baseline.station_lon_deg());
            }
        }
    }

    @Test void surfaceNavigationCrossesPolesAndValidatesBothInputs(){
        var from=new WorldStore.Coordinates(80,13);
        var dest=new WorldStore.SurfaceMove(0d,Math.toRadians(20)*1000).destination(from,1000);
        assertEquals(80,dest.lat(),1e-9);assertEquals(-167,dest.lon(),1e-9);
        assertEquals(from,new WorldStore.SurfaceMove(123d,0d).destination(from,1000));
        for(var bad:List.of(new WorldStore.SurfaceMove(null,1d),new WorldStore.SurfaceMove(0d,null),
                new WorldStore.SurfaceMove(0d,-1d),new WorldStore.SurfaceMove(Double.NaN,1d)))
            assertThrows(ResponseStatusException.class,()->bad.destination(from,1000));
    }

    @Test void capturesAreNumberedAndImmutableAndReferencesArePrivate() {
        String invite=invitation();
        var reg=new RunJournal.Registration("巡天","test harness","test model");
        var a=journal.register(invite,REG_IP,reg);String id=(String)a.get("runId"),key="Bearer "+a.get("runKey");
        String other="Bearer "+journal.register(invite,REG_IP,reg).get("runKey");
        assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,null,observation(" ",0d,null)));
        assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,null,observation("改变站点",0d,12d)));
        var first=observation("全天基准",0d,null);
        var result=journal.submit(key,STEP_IP,"obs-1",first);
        var rows=result.observation().sources();assertTrue(rows.size()>2);
        for(int i=0;i<rows.size();i++)assertEquals(i+1,rows.get(i).number());
        assertEquals(result,journal.submit(key,"198.51.100.27","obs-1",first));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,"obs-1",observation("改变时刻",1d,null))).getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->journal.submit(other,STEP_IP,null,statement("note","引用第1步#1")));
        assertEquals(0,journal.status(other).get("steps"));
        var next=journal.submit(key,STEP_IP,null,observation("用第1步#1的原始方向复测",60d,null)).observation();
        assertEquals(rows.get(0).az_deg(),next.az());assertEquals(rows.get(0).alt_deg(),next.alt());
        assertEquals(next,journal.latest(key));assertEquals(result,journal.savedReply(id,1));
        var sky=journal.frame(id,1);
        var named=Arrays.stream(sky).filter(s->s.number()!=null&&s.details().spectral_type()!=null).findFirst().orElseThrow();
        assertNotNull(journal.frameTarget(id,1,named.ref()).absolute_kind());
        var measured=rows.get(named.number()-1);
        assertEquals(measured.mag_g(),named.mag());
        assertEquals(measured.spectral_type(),named.details().spectral_type());
        var oldFrame=List.of(Map.of("az",named.az(),"alt",named.alt(),"mag",named.mag(),"name",named.name(),"ref",named.ref(),"number",named.number()));
        db.update("UPDATE observatory_step SET sky=? WHERE run_id=? AND step_no=1",journal.zip(oldFrame),id);
        assertEquals(named,journal.frame(id,1)[0]);
        var selected=Arrays.stream(sky).filter(t->Integer.valueOf(1).equals(t.number())).findFirst().orElseThrow();
        var events=(List<?>)journal.archive(id).get("steps");
        assertEquals(selected.ref(),((RunJournal.Event)events.get(1)).references().get(0).ref());
        assertEquals(STEP_IP,((RunJournal.Event)events.get(0)).sourceIp());
        var blind=journal.agentTimeline(id,0);
        assertEquals(2,blind.totalSteps());assertFalse(blind.finished());
        assertEquals(List.of(new RunJournal.Citation(1,1)),blind.steps().get(1).references());
        assertEquals(blind.steps().subList(1,2),journal.agentTimeline(id,1).steps());
        assertTrue(journal.agentTimeline(id,2).steps().isEmpty());
        assertEquals("finished",journal.submit(key,STEP_IP,null,statement("final","复测结束")).status());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,null,first)).getStatusCode().value());
        assertEquals(result,journal.submit(key,"198.51.100.27","obs-1",first));
    }
}

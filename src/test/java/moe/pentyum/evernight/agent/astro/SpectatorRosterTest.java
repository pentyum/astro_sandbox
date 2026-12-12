package moe.pentyum.evernight.agent.astro;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@Transactional
class SpectatorRosterTest {
    @Autowired GameLobbyApi lobby;
    @Autowired Population population;
    @Autowired RunJournal journal;
    @Autowired WorldStore store;@Autowired Accounts accounts;
    @Autowired SpectatorApi spectator;
    @Autowired tools.jackson.databind.json.JsonMapper json;

    @Autowired GalaxyApi galaxy;
    @Test void galacticSurveyMeasuresSourcesFromTheChosenPosition(){
        var result=(java.util.Map<?,?>)galaxy.survey(1,0,0,0);
        var sources=(java.util.List<?>)result.get("sources");
        var sun=sources.stream().map(GalaxyApi.GalacticRow.class::cast).filter(row->row.id().equals("SUN")).findFirst().orElseThrow();
        assertEquals("太阳",sun.display_name());
        assertEquals("太阳",sun.starLabel());
        assertEquals("测试星",TargetIndex.brightStarLabel("测试星",2.5));
        assertNull(TargetIndex.brightStarLabel("测试星",2.51));
        assertEquals(180,sun.l_deg(),0.001);
        assertEquals(1,galaxy.target("SUN",1,0,0,0).distance_pc(),0.001);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->galaxy.survey(8,8,0,0));
    }
    @Test void guestPreviewUsesAgentMeasurementsAndSnapshotLocalNumbers(){
        var initial=spectator.preview(0d,null,null,CatalogDetector.Band.G);
        assertEquals(SpectatorApi.HANGZHOU_LAT,initial.lat());
        assertEquals(SpectatorApi.HANGZHOU_LON,initial.lon());
        var world=spectator.browse(null,"earth",0d,initial.lat(),initial.lon());
        assertFalse(world.containsKey("gameRule"));
        var realStars=(Measurement.Truth[])world.get("stars");
        var points=initial.stars().stream().sorted(java.util.Comparator.comparingDouble(Measurement.Numbered::mag_g)
                .thenComparingDouble(Measurement.Numbered::az_deg)).toList();
        Arrays.sort(realStars,java.util.Comparator.comparingDouble(Measurement.Truth::mag).thenComparingDouble(Measurement.Truth::az));
        assertTrue(realStars.length>100);
        assertTrue(Arrays.stream(realStars).anyMatch(s->s.ref().startsWith("star:") && s.starLabel()!=null));
        for(var s:realStars){
            boolean stellar=s.ref().startsWith("star:") || s.ref().equals("body:primary");
            assertEquals(stellar && s.mag()<=2.5 ? s.name() : null,s.starLabel());
        }
        assertEquals(realStars.length,points.size());
        for(int i=0;i<realStars.length;i++){
            assertEquals(new CatalogNumber(1,i+1),initial.stars().get(i).number());
            var truth=realStars[i];var row=points.get(i);
            assertEquals(truth.az(),row.az_deg());assertEquals(truth.alt(),row.alt_deg());
            assertEquals(row.radial_velocity_kms(),truth.details().radial_velocity_kms());
            assertEquals(row.angular_diameter_arcsec(),truth.details().angular_diameter_arcsec());
            assertEquals(row.illuminated_fraction(),truth.details().illuminated_fraction());
            assertEquals(truth.mag(),row.mag_g());assertNull(row.mag_bp());
            assertNull(row.mag_rp());assertEquals(truth.details().spectral_type(),row.spectral_type());
        }
        var motion=spectator.target(null,"earth",realStars[0].ref(),0,initial.lat(),initial.lon());
        assertEquals(motion.radial_velocity_kms(),points.get(0).radial_velocity_kms());
        var tree=json.valueToTree(initial);
        assertEquals(java.util.Set.of("t","lat","lon","stars","band"),tree.propertyNames());
        assertEquals(java.util.Set.of("number","az_deg","alt_deg","mag_g","mag_bp","mag_rp","mag_v","radial_velocity_kms",
                "angular_diameter_arcsec","spectral_type","illuminated_fraction"),tree.path("stars").get(0).propertyNames());
        for(var other:java.util.List.of(spectator.preview(3600d,initial.lat(),initial.lon(),CatalogDetector.Band.G),spectator.preview(0d,-42d,10d,CatalogDetector.Band.G)))
            assertFalse(other.stars().stream().anyMatch(s->s.az_deg()==points.get(0).az_deg()&&s.alt_deg()==points.get(0).alt_deg()));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->spectator.preview(0d,91d,0d,CatalogDetector.Band.G));
    }

    @Test void emptyGameStartsOnItsSavedLandingAndAnonymousPreviewUsesTheSameSky(){
        var landing=population.search("solar","moon",true,"ganymede").items().getFirst().id();
        var input=json.createObjectNode().put("area","solar").put("target","moon").put("realOnly",true);
        input.set("landing",json.valueToTree(landing));
        var world=population.draw(json.treeToValue(input,GameOptions.class));
        var locked=new ObservationWorld.StationRule(ObservationWorld.Movement.fixed,12.5,-8.75,false,false,false);
        var room=store.open(world,locked,Accounts.INITIAL_ADMIN);
        var id=UUID.fromString(room.gameId());
        assertTrue(lobby.active(store.room(room.gameId(),false).owner(),new Accounts.User(1,"admin",true)).isEmpty());
        var initial=spectator.browse(id,null,null,null,null);
        assertEquals(locked,initial.get("gameRule"));
        assertEquals(0d,initial.get("t"));
        assertEquals("ganymede",((Map<?,?>)initial.get("world")).get("stationKey"));
        assertEquals(locked.lat(),initial.get("lat"));assertEquals(locked.lon(),initial.get("lon"));
        var sources=(Measurement.Truth[])initial.get("stars");
        assertTrue(sources.length>0);
        assertFalse(Arrays.stream(sources).anyMatch(s->s.ref().equals("body:ganymede")));
        var blind=spectator.spectatorPreview(id,null,null,null,null,CatalogDetector.Band.G);
        assertEquals(0d,blind.t());
        assertNull(blind.lat());assertNull(blind.lon());
        assertEquals(Arrays.stream(sources).map(Measurement.Truth::az).sorted().toList(),
                blind.stars().stream().map(Measurement.Numbered::az_deg).sorted().toList());
        assertNotEquals(spectator.browse(null,null,0d,locked.lat(),locked.lon()).get("axes"),initial.get("axes"));
        assertEquals(-42d,spectator.browse(id,"ganymede",3600d,-42d,17d).get("lat"));
        assertEquals(locked,store.ownerGame(room.keys().ownerKey()).rule());
        journal.closeGame(room.gameId(),new Accounts.User(1,"admin",true),"127.0.0.1");
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->spectator.spectatorPreview(id,null,0d,null,null,CatalogDetector.Band.G));
    }

    @Test void freeBrowseChangesSurfaceWithoutMovingTheGameStation(){
        var w=population.draw(new GameOptions("solar","planet",true,null,ObservationWorld.Movement.fixed,true));
        var rule=new ObservationWorld.StationRule(false,30,120,true);
        var room=store.open(w,rule,Accounts.INITIAL_ADMIN);
        UUID id=UUID.fromString(room.gameId());
        var earth=spectator.browse(id,"earth",0d,-12.5,105d);
        var moon=spectator.browse(id,"moon",0d,-12.5,105d);
        assertEquals("moon",((Map<?,?>)moon.get("world")).get("stationKey"));
        assertEquals(-12.5,moon.get("lat"));assertEquals(105d,moon.get("lon"));
        assertNotEquals(earth.get("axes"),moon.get("axes"));
        var stars=(Measurement.Truth[])moon.get("stars");
        assertTrue(Arrays.stream(stars).noneMatch(s->s.ref().equals("body:moon")));
        assertTrue(Arrays.stream(stars).anyMatch(s->s.ref().startsWith("star:")&&s.details().spectral_type()!=null));
        var earlier=spectator.browse(id,"primary",-3600d,-12.5,105d);
        assertEquals(rule,earlier.get("gameRule"));
        assertEquals(-3600d,earlier.get("t"));
        assertFalse(Arrays.stream((Measurement.Truth[])earlier.get("stars")).anyMatch(s->s.ref().equals("body:primary")));
        assertEquals(w.stationKey(),store.owner(room.keys().ownerKey()).stationKey());
        assertEquals(rule,store.ownerGame(room.keys().ownerKey()).rule());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->spectator.browse(id,"bary",0d,0d,0d));
    }

    private byte[] owner;
    private Map<String,Object> row(String id){
        return lobby.active(owner,new Accounts.User(1,"admin",true)).stream().filter(r->id.equals(r.get("id"))).findFirst().orElseThrow();
    }
    @Test void eachLiveRunShowsItsOwnLatestSiteAndTheMoonsParent(){
        var solar=population.draw(new GameOptions("solar","planet",true,null,ObservationWorld.Movement.coordinates,false));
        var moon=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"moon",true,solar.backgroundExclusions(),solar.bodies());
        var game=store.save(moon,new ObservationWorld.StationRule(ObservationWorld.Movement.coordinates,30,120,false,true,true));
        owner=store.room(game.gameId(),false).owner();
        var agent=new Accounts.Agent(1,accounts.createKey(1,"测试").id());
        var a=journal.register(owner,agent,"127.0.0.1",new RunJournal.Registration("同名","runner A","openai/gpt-4o"));
        assertEquals(store.ownerGame(game.ownerKey()).rule(),
                ((Map<?,?>)spectator.live(UUID.fromString((String)a.get("runId")))).get("gameRule"));
        var b=journal.register(owner,agent,"127.0.0.1",new RunJournal.Registration("同名","runner B","自定义模型"));
        String id=(String)a.get("runId"),other=(String)b.get("runId"),token=id;
        var initial=row(id);
        assertEquals("127.0.0.1",initial.get("sourceIp"));
        assertTrue(lobby.active(owner,new Accounts.User(2,"other",false)).stream()
                .noneMatch(row->row.containsKey("sourceIp")));
        assertEquals("127.0.0.1",lobby.active(owner,new Accounts.User(1,"owner",false)).getFirst().get("sourceIp"));
        assertEquals("太阳系",initial.get("systemName"));
        assertEquals("月球",initial.get("stationName"));assertEquals("地球",initial.get("parentName"));
        assertEquals("openai",initial.get("modelFamily"));assertNull(row(other).get("modelFamily"));
        assertEquals("runner A",initial.get("harness"));assertEquals("openai/gpt-4o",initial.get("model"));
        assertEquals(30,((Number)initial.get("lat")).doubleValue());assertNull(initial.get("lastType"));
        var observation=Actions.create("observation","记录天区","更换经纬度",null,42d,-12.5,8.125,10d,45d,null,2d,null,null,null,null);
        var run=UUID.fromString(id);
        assertEquals(new SpectatorApi.LiveObservation(0,null),spectator.liveObservation(run,0));
        var reply=journal.submit(token,"2001:db8::5",null,observation);
        assertEquals(new SpectatorApi.LiveObservation(1,reply.observation()),spectator.liveObservation(run,0));
        assertEquals(new SpectatorApi.LiveObservation(1,null),spectator.liveObservation(run,1));
        var changed=row(id);
        assertEquals("2001:db8::5",changed.get("sourceIp"));assertNull(changed.get("elapsedObservationSeconds"));
        assertEquals("observation",changed.get("lastType"));assertEquals(1,((Number)changed.get("steps")).intValue());
        assertEquals(42,((Number)changed.get("t")).doubleValue());
        assertEquals(-12.5,((Number)changed.get("lat")).doubleValue());assertEquals(8.125,((Number)changed.get("lon")).doubleValue());
        var unchanged=row(other);
        assertEquals(initial.get("gameTag"),unchanged.get("gameTag"));assertNull(unchanged.get("lastType"));
        assertEquals(120,((Number)unchanged.get("lon")).doubleValue());
        journal.submit(token,"127.0.0.1",null,Actions.create("final",null,null,"已完成",null,null,null,null,null,null,null,null,null,null,null));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->spectator.liveObservation(run,0));
        assertTrue(lobby.active(owner,new Accounts.User(1,"admin",true)).stream().noneMatch(r->id.equals(r.get("id"))));assertEquals(other,row(other).get("id"));
    }
}

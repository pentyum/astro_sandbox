package moe.pentyum.evernight.agent.astro;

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
class GameLifecycleTest {
    @Autowired WorldStore store;@Autowired Population population;@Autowired RunJournal journal;@Autowired GameLobbyApi lobby;
    @Autowired tools.jackson.databind.json.JsonMapper json;
    @Autowired Accounts accounts;
    private static final Accounts.User ADMIN=new Accounts.User(Accounts.INITIAL_ADMIN,"admin",true);
    private static org.springframework.mock.web.MockHttpServletRequest signedIn(Accounts.User user){
        var req=new org.springframework.mock.web.MockHttpServletRequest();
        Accounts.signIn(req,user);
        return req;
    }
    private String testBearer;
    private java.util.Map<String,Object> register(String invitation,String ip,RunJournal.Registration registration){
        if(testBearer==null){
            var key=accounts.createKey(1,"测试");
            testBearer="Bearer "+accounts.secret(1,key.id());
        }
        return journal.register(store.room(Accounts.bearer(invitation),false).owner(),accounts.agent(testBearer),ip,registration);
    }
    @Test void specifiedLandingUsesTheSameRangeAndGenerationAsThePicker(){
        var small=population.search("solar","planet",true,"");
        assertEquals(0,small.minimumCharacters());assertEquals(7,small.total());assertEquals(7,small.items().size());
        var mars=small.items().stream().filter(l->l.id().bodyKey().equals("mars")).findFirst().orElseThrow();
        assertTrue(population.search("extra","moon",true,"").items().isEmpty());
        assertTrue(population.search("any","any",false,"地").items().isEmpty());
        assertTrue(population.search("any","any",false,"地球").items().stream().noneMatch(l->l.id().bodyKey().equals("earth")));
        var payload=json.createObjectNode().put("area","solar").put("target","planet").put("realOnly",true);
        payload.set("landing",json.valueToTree(new Landings.LandingId(mars.id().generation(),"SUN","earth")));
        assertThrows(ResponseStatusException.class,()->population.draw(json.treeToValue(payload,GameOptions.class)));
        payload.set("landing",json.valueToTree(mars.id()));
        var opts=json.treeToValue(payload,GameOptions.class);
        var result=(java.util.Map<?,?>)lobby.open(opts,signedIn(ADMIN));
        assertEquals("mars",store.runWorld(store.room((String)result.get("gameId"),false).owner()).world().stationKey());
        payload.put("target","moon");
        assertThrows(ResponseStatusException.class,()->population.draw(json.treeToValue(payload,GameOptions.class)));
        payload.put("target","planet").put("area","extra");
        assertThrows(ResponseStatusException.class,()->population.draw(json.treeToValue(payload,GameOptions.class)));
        payload.put("area","solar");
        payload.set("landing",json.valueToTree(new Landings.LandingId(-1,"SUN","mars")));
        assertThrows(ResponseStatusException.class,()->population.draw(json.treeToValue(payload,GameOptions.class)));
    }
    @Test void gameCreationInviteAndEarlyCloseRespectHiddenSurfaceStart(){
        var options=json.readValue("""
            {"area":"solar","target":"moon","movementMode":"surface","revealStartCoordinates":false,"allowWebSearch":false}
            """,GameOptions.class);
        var opened=(java.util.Map<?,?>)lobby.open(options,signedIn(ADMIN));
        String id=(String)opened.get("gameId");
        var rule=(ObservationWorld.AgentRule)opened.get("stationRule");
        assertEquals(ObservationWorld.Movement.surface,rule.movementMode());
        assertNull(rule.lat());assertNull(rule.lon());
        assertFalse(rule.allowWebSearch());
        assertEquals(new Landings.LandingScope("solar","moon",false),rule.landingScope());
        assertEquals(java.util.List.of("moon"),rule.landingScope().allowedGeneratedLandingTypes());
        assertTrue(new Landings.LandingScope("any","planet",true).allowedGeneratedLandingTypes().isEmpty());
        assertNull(json.readValue("{\"area\":\"any\",\"target\":\"any\",\"realOnly\":false}",Landings.LandingScope.class).catalogueStarsOnly());
        assertEquals(rule,store.runWorld(store.room(id,false).owner()).rule().forAgent());
        var agent=register("Bearer "+opened.get("gameId"),"127.0.0.1",new RunJournal.Registration("测试","HTTP","test"));
        assertEquals(rule,agent.get("stationRule"));
        assertEquals(rule,journal.status((String)agent.get("runId")).get("stationRule"));
        journal.closeGame(id,ADMIN,"127.0.0.1");
        var end=journal.savedReply((String)agent.get("runId"),1);
        assertEquals("game_end",end.type());assertNull(end.observation());
        assertFalse(json.valueToTree(end).has("lat"));assertFalse(json.valueToTree(end).has("lon"));
    }
    @Test void onlyTheConfiguredScopeSurvivesOpeningAndJoiningANamedLanding(){
        var selected=population.search("solar","moon",true,"ganymede").items().getFirst().id();
        var input=json.createObjectNode();
        input.set("landing",json.valueToTree(selected));
        var identity=new RunJournal.Registration("观测者","test","test");
        for(boolean disclose:new boolean[]{true,false}){
            if(!disclose)input.put("revealLandingScope",false).put("revealStartCoordinates",true)
                    .put("timeForwardOnly",false).put("photometricNoise",false);
            var opts=json.treeToValue(input,GameOptions.class);
            var room=store.open(population.draw(opts),store.newRule(opts),Accounts.INITIAL_ADMIN);
            var registered=register("Bearer "+room.keys().gameId(),"127.0.0.1",identity);
            var rule=(ObservationWorld.AgentRule)registered.get("stationRule");
            assertEquals(rule,journal.status((String)registered.get("runId")).get("stationRule"));
            assertEquals(disclose,rule.revealLandingScope());
            var fields=json.valueToTree(rule);
            if(disclose){
                assertEquals(json.readTree("{\"area\":\"any\",\"target\":\"any\",\"realOnly\":false,\"allowedGeneratedLandingTypes\":[\"planet\",\"moon\"],\"catalogueStarsOnly\":true,\"earthExcluded\":true}"),fields.get("landingScope"));
            }else assertFalse(fields.has("landingScope"));
            assertFalse(fields.toString().contains("ganymede"));
            if(disclose){assertNull(rule.lat());assertNull(rule.lon());}
            else{assertNotNull(rule.lat());assertNotNull(rule.lon());}
            assertEquals(disclose,rule.timeForwardOnly());assertEquals(disclose,rule.photometricNoise());
        }
    }
    @Test void managementEditsOpenAnIndependentGameFromTheSelectedWorld(){
        var source=store.open(population.draw(new GameOptions("solar","planet",true,null,ObservationWorld.Movement.coordinates,false)),
                new ObservationWorld.StationRule(true,30,120,false),Accounts.INITIAL_ADMIN);
        var keys=store.manageGame(java.util.UUID.fromString(source.gameId()));
        var before=store.owner(keys.ownerKey());
        assertThrows(ResponseStatusException.class,()->WorldApi.revised(store.ownerGame(keys.ownerKey()),new WorldApi.Revision("earth",null,null)));
        var req=signedIn(ADMIN);
        var result=(java.util.Map<?,?>)lobby.openRevision(keys.ownerKey(),new WorldApi.Revision("moon","moon",java.util.Map.of("albedo",0.45)),req);
        String id=(String)result.get("gameId");
        assertNotEquals(source.gameId(),id);
        assertEquals("moon",store.owner((String)result.get("ownerKey")).stationKey());
        assertTrue(store.adminMatch((String)result.get("ownerKey")).listedOrPlayed());
        assertEquals(ADMIN.id(),store.room(id,false).creatorId());
        assertFalse(result.containsKey("gamePassword"));
        assertEquals(before,store.owner(keys.ownerKey()));
    }

    @Test void endingOneGameSealsItsInvitesAndActiveRunsOnly(){
        var options=new GameOptions("solar","moon",true,null,ObservationWorld.Movement.fixed,true);
        var rule=store.newRule(options);
        var host=accounts.signup("room_host","room-test-password",accounts.issueInvite(ADMIN));
        var first=store.open(population.draw(options),rule,host.id());var second=store.open(population.draw(options),rule,Accounts.INITIAL_ADMIN);
        var preview=store.save(population.draw(options),rule);
        assertFalse(store.adminMatch(preview.ownerKey()).listedOrPlayed());
        var context=store.adminMatch(first.keys().ownerKey());
        assertEquals(new WorldStore.AdminMatch(first.gameId(),true,true),context);
        var reg=new RunJournal.Registration("同名","HTTP","test");String invite="Bearer "+first.keys().gameId();
        var a=register(invite,"127.0.0.1",reg);
        var b=register(invite,"127.0.0.1",reg);
        var c=register("Bearer "+second.keys().gameId(),"127.0.0.1",reg);
        var room=store.room(first.gameId(),false);
        assertEquals(2,lobby.active(room.owner(),new Accounts.User(1,"admin",true)).size());assertTrue(room.canManage(host));
        var visitor=accounts.signup("room_visitor","visitor-test-password",accounts.issueInvite(ADMIN));
        assertFalse(room.canManage(visitor));
        assertEquals(403,assertThrows(ResponseStatusException.class,()->journal.closeGame(first.gameId(),visitor,"127.0.0.1")).getStatusCode().value());
        var finalStep=Actions.create("final",null,null,"我的结论",null,null,null,null,null,null,null,null,null,null,null);
        journal.submit((String)a.get("runId"),"127.0.0.1",null,finalStep);
        assertFalse(store.room(first.gameId(),false).closed());
        journal.closeGame(first.gameId(),host,"127.0.0.1");
        journal.closeGame(first.gameId(),host,"127.0.0.1");
        assertFalse(store.adminMatch(store.manageRun((String)a.get("runId")).ownerKey()).open());
        assertEquals(second.gameId(),store.adminMatch(store.manageGame(java.util.UUID.fromString(second.gameId())).ownerKey()).id());
        assertEquals("final",journal.savedReply((String)a.get("runId"),1).type());
        assertEquals("game_end",journal.savedReply((String)b.get("runId"),1).type());
        assertEquals(1,journal.status((String)b.get("runId")).get("steps"));
        assertThrows(ResponseStatusException.class,()->journal.submit((String)b.get("runId"),"127.0.0.1",null,finalStep));
        assertThrows(ResponseStatusException.class,()->register(invite,"127.0.0.1",reg));
        assertTrue(store.room(first.gameId(),false).closed());
        assertEquals("active",journal.status((String)c.get("runId")).get("status"));
    }
    @Test void registrationKeyReplaysTheOriginalRunEvenAfterTheGameCloses(){
        var world=population.draw(new GameOptions("solar","planet",true,null,ObservationWorld.Movement.coordinates,false));
        var room=store.open(world,new ObservationWorld.StationRule(true,0,0,false),Accounts.INITIAL_ADMIN);
        var owner=store.room(room.keys().gameId(),false).owner();
        var key=accounts.createKey(1,"登记重试");
        var principal=accounts.agent("Bearer "+accounts.secret(1,key.id()));
        var who=new RunJournal.Registration("巡天","HTTP","test");
        var original=journal.register(owner,principal,"127.0.0.1",who,"register-1");
        journal.closeGame(room.gameId(),ADMIN,"127.0.0.1");
        assertEquals(original,journal.register(owner,principal,"127.0.0.1",who,"register-1"));
        var conflict=assertThrows(ResponseStatusException.class,()->journal.register(owner,principal,"127.0.0.1",
                new RunJournal.Registration("另一人","HTTP","test"),"register-1"));
        assertEquals(409,conflict.getStatusCode().value());
    }

}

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
    @Test void gameCreationInviteAndEarlyCloseRespectHiddenSurfaceStart(){
        var options=json.readValue("""
            {"area":"solar","target":"moon","movementMode":"surface","revealStartCoordinates":false}
            """,WorldFactory.Options.class);
        var opened=(java.util.Map<?,?>)lobby.open(options,new org.springframework.mock.web.MockHttpServletRequest(),
                new org.springframework.mock.web.MockHttpServletResponse());
        String id=(String)opened.get("gameId");
        var rule=(WorldStore.AgentRule)opened.get("stationRule");
        assertEquals(WorldStore.Movement.surface,rule.movementMode());
        assertNull(rule.lat());assertNull(rule.lon());
        assertEquals(rule,store.invite(id).get("stationRule"));
        var agent=journal.register("Bearer "+opened.get("agentKey"),"127.0.0.1",new RunJournal.Registration("测试","HTTP","test"));
        journal.closeGame(id,(String)opened.get("gamePassword"),"127.0.0.1");
        var end=journal.agentTimeline((String)agent.get("runId"),0).steps().getFirst();
        assertEquals("game_end",end.type());assertNull(end.lat());assertNull(end.lon());
    }
    @Test void endingOneGameSealsItsInvitesAndActiveRunsOnly(){
        var options=new WorldFactory.Options("solar","moon",true,null,null,null,null,false,true);
        var rule=store.newRule(options);
        var first=store.open(population.draw(options),rule);var second=store.open(population.draw(options),rule);
        var reg=new RunJournal.Registration("同名","HTTP","test");String invite="Bearer "+first.keys().agentKey();
        var a=journal.register(invite,"127.0.0.1",reg);
        String alias="Bearer "+store.invite(first.gameId()).get("agentKey");
        var b=journal.register(alias,"127.0.0.1",reg);
        var c=journal.register("Bearer "+second.keys().agentKey(),"127.0.0.1",reg);
        var room=store.room(first.gameId(),false);
        assertEquals(2,lobby.active(room.owner()).size());assertFalse(room.accepts(first.keys().agentKey()));
        assertFalse(room.accepts((String)a.get("runKey")));assertFalse(room.accepts(second.gamePassword()));
        assertThrows(ResponseStatusException.class,()->journal.closeGame(first.gameId(),second.gamePassword(),"127.0.0.1"));
        var finalStep=new RunJournal.Action("final",null,null,"我的结论",null,null,null,null,null,null,null,null);
        journal.submit("Bearer "+a.get("runKey"),"127.0.0.1",null,finalStep);
        assertFalse(store.room(first.gameId(),false).closed());
        journal.closeGame(first.gameId(),first.gamePassword(),"127.0.0.1");
        journal.closeGame(first.gameId(),first.gamePassword(),"127.0.0.1");
        assertEquals("final",journal.savedReply((String)a.get("runId"),1).type());
        assertEquals("game_end",journal.savedReply((String)b.get("runId"),1).type());
        assertEquals(1,journal.status("Bearer "+b.get("runKey")).get("steps"));
        assertThrows(ResponseStatusException.class,()->journal.submit("Bearer "+b.get("runKey"),"127.0.0.1",null,finalStep));
        assertThrows(ResponseStatusException.class,()->journal.register(invite,"127.0.0.1",reg));
        assertThrows(ResponseStatusException.class,()->journal.register(alias,"127.0.0.1",reg));
        assertThrows(ResponseStatusException.class,()->store.invite(first.gameId()));
        assertEquals("active",journal.status("Bearer "+c.get("runKey")).get("status"));
    }
}

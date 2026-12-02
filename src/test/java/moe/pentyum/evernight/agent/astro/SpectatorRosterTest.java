package moe.pentyum.evernight.agent.astro;

import java.util.Map;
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
    @Autowired WorldStore store;

    private byte[] owner;
    private Map<String,Object> row(String id){
        return lobby.active(owner).stream().filter(r->id.equals(r.get("id"))).findFirst().orElseThrow();
    }
    @Test void eachLiveRunShowsItsOwnLatestSiteAndTheMoonsParent(){
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var moon=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"moon",true,solar.backgroundExclusions(),solar.bodies());
        var game=store.save(moon,new WorldStore.StationRule(true,30,120,false));
        owner=store.inviteOwner(game.agentKey());
        String invite="Bearer "+game.agentKey();
        var a=journal.register(invite,"127.0.0.1",new RunJournal.Registration("同名","runner A","openai/gpt-4o"));
        var b=journal.register(invite,"127.0.0.1",new RunJournal.Registration("同名","runner B","自定义模型"));
        String id=(String)a.get("runId"),other=(String)b.get("runId"),token="Bearer "+a.get("runKey");
        var initial=row(id);
        assertEquals("太阳系",initial.get("systemName"));
        assertEquals("月球",initial.get("stationName"));assertEquals("地球",initial.get("parentName"));
        assertEquals("runner A",initial.get("harness"));assertEquals("openai/gpt-4o",initial.get("model"));
        assertEquals(30,((Number)initial.get("lat")).doubleValue());assertNull(initial.get("lastType"));
        var observation=new RunJournal.Action("observation","记录天区","更换经纬度",null,42d,-12.5,8.125,10d,45d,5d,2d,null);
        journal.submit(token,"127.0.0.1",null,observation);
        var changed=row(id);
        assertEquals("observation",changed.get("lastType"));assertEquals(1,((Number)changed.get("steps")).intValue());
        assertEquals(42,((Number)changed.get("t")).doubleValue());
        assertEquals(-12.5,((Number)changed.get("lat")).doubleValue());assertEquals(8.125,((Number)changed.get("lon")).doubleValue());
        var unchanged=row(other);
        assertEquals(initial.get("gameTag"),unchanged.get("gameTag"));assertNull(unchanged.get("lastType"));
        assertEquals(120,((Number)unchanged.get("lon")).doubleValue());
        journal.submit(token,"127.0.0.1",null,new RunJournal.Action("final",null,null,"已完成",null,null,null,null,null,null,null,null));
        assertTrue(lobby.active(owner).stream().noneMatch(r->id.equals(r.get("id"))));assertEquals(other,row(other).get("id"));
    }
}

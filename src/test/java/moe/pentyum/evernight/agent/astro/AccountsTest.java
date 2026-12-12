package moe.pentyum.evernight.agent.astro;

import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@Transactional
class AccountsTest {
    @Autowired RunArchives archives;
    @Autowired Accounts accounts;
    @Autowired RunJournal journal;
    @Autowired WorldStore store;
    @Autowired Population population;
    private final Accounts.User admin=new Accounts.User(1,"admin",true);
    @Test void signupKeyRevocationRunOwnershipAndFiltering(){
        String invite=accounts.issueInvite(admin);
        var user=accounts.signup("member-"+UUID.randomUUID(),"long test password",invite);
        assertFalse(user.admin());
        assertEquals(user,accounts.authenticate(user.username(),"long test password"));
        assertNull(accounts.authenticate(user.username(),"incorrect"));
        assertThrows(ResponseStatusException.class,()->accounts.signup("other-member","long test password",invite));
        assertThrows(ResponseStatusException.class,()->accounts.issueInvite(user));
        var other=accounts.signup("other-"+UUID.randomUUID(),"another password",accounts.issueInvite(admin));
        var first=accounts.createKey(user.id(),"默认");var second=accounts.createKey(user.id(),"第二枚");
        assertTrue(first.isDefault());assertFalse(second.isDefault());
        assertThrows(ResponseStatusException.class,()->accounts.secret(other.id(),first.id()));
        assertThrows(ResponseStatusException.class,()->accounts.setDefault(other.id(),first.id()));
        assertThrows(ResponseStatusException.class,()->accounts.deleteKey(other.id(),first.id()));
        accounts.setDefault(user.id(),second.id());
        String bearer="Bearer "+accounts.secret(user.id(),second.id());
        var principal=accounts.agent(bearer);
        var game=store.open(population.draw(new GameOptions("solar","planet",true,null,ObservationWorld.Movement.coordinates,false)),
                new ObservationWorld.StationRule(true,30,120,true),Accounts.INITIAL_ADMIN);
        var reg=journal.register(journal.gameOwner(UUID.fromString(game.gameId())),principal,"127.0.0.1",new RunJournal.Registration("测试","HTTP","模型"));
        String run=(String)reg.get("runId");assertFalse(reg.containsKey("runKey"));
        assertEquals(run,journal.agentRun(principal,run));assertEquals(user.id(),journal.ownerOf(run));
        assertThrows(ResponseStatusException.class,()->journal.agentRun(accounts.agent("Bearer "+accounts.secret(user.id(),first.id())),run));
        assertTrue(archives.list("all",run,0,user.id()).toString().contains(run));
        assertFalse(archives.list("all",run,0,other.id()).toString().contains(run));
        accounts.deleteKey(user.id(),second.id());
        assertThrows(ResponseStatusException.class,()->accounts.agent(bearer));
        assertThrows(ResponseStatusException.class,()->journal.agentRun(principal,run));
        assertTrue(accounts.keys(user.id()).get(0).isDefault());
        assertEquals(user.id(),journal.ownerOf(run));
    }
    @Test void speechProfilesShareVoicesAndIsolateConfigurationAndWorkers(@TempDir Path dir)throws Exception{
        var speech=new ReplaySpeech(new MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString()).withProperty("VOLCENGINE_TTS_API_KEY","initial-admin-only"),JsonMapper.builder().build());
        var a=speech.forUser(2);var b=speech.forUser(3);
        speech.setEndpoint("http://127.0.0.1:7860");
        assertEquals("",a.endpoint());assertEquals("none",a.configuration().cloudKeySource());
        a.setEndpoint("http://127.0.0.1:7860");assertEquals("",b.endpoint());
        assertThrows(ResponseStatusException.class,()->a.setEndpoint("http://127.0.0.1:8766"));
        assertEquals("http://127.0.0.1:7860",a.endpoint());
        speech.backends.voices.upload("名称",new byte[]{'P','K',3,4},"a.pt","");
        assertEquals("名称",a.backends.voices.list().get(0).name());
        Path credentials=dir.resolve("accounts/2/.credentials");
        Files.createDirectories(credentials);Files.writeString(credentials.resolve("volcengine.key"),"fixture-user-two");
        assertEquals("saved",a.configuration().cloudKeySource());
        assertEquals("none",b.configuration().cloudKeySource());
        assertTrue(a.options("volcengine").available());
        assertFalse(b.options("volcengine").available());
        var env=new java.util.HashMap<String,String>();speech.workerEnvironment(env);a.workerEnvironment(env);
        assertFalse(env.containsKey("VOLCENGINE_TTS_API_KEY"));assertTrue(env.get("EVERNIGHT_TTS_DIRECTORY").endsWith("accounts/2"));
    }
}

package moe.pentyum.evernight.agent.astro;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@Transactional
class AccountHttpTest {
    @Autowired Accounts accounts;
    @Autowired PlayerAccess login;
    @Autowired AgentListener permissions;
    @Autowired Environment env;
    @Autowired RunJournal journal;
    @Autowired JournalApi archives;
    @Autowired GameLobbyApi lobby;
    @Autowired WorldStore worlds;
    @Autowired Population population;
    @Autowired JsonMapper json;

    @Test void invitationToAgentToPersonalArchive(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        var isolated=new org.springframework.mock.env.MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString());
        var speech=new ReplaySpeechApi(new ReplaySpeech(isolated,json));
        MockMvc api=MockMvcBuilders.standaloneSetup(login,archives,lobby,speech).setControllerAdvice(new ApiErrors())
                .addFilters(permissions.isolateAgent(env,journal)).build();
        var adminReq=new MockHttpServletRequest();Accounts.signIn(adminReq,new Accounts.User(1,"admin",true));
        var admin=(MockHttpSession)adminReq.getSession();
        String voucher=json.readTree(api.perform(post("/api/admin/signup-invites").session(admin)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("invite").asString();
        var registration=api.perform(post("/api/signup").contentType("application/json").content(json.writeValueAsBytes(java.util.Map.of(
                "username","member-"+UUID.randomUUID(),"password","a valid password","invite",voucher)))).andExpect(status().isOk()).andReturn();
        var owner=(MockHttpSession)registration.getRequest().getSession(false);long uid=Accounts.current(owner).id();
        var key=accounts.createKey(uid,"Agent");
        var game=worlds.open(population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false)),
                new WorldStore.StationRule(true,30,120,true));
        String secret=json.readTree(api.perform(post("/api/watch/games/"+game.gameId()+"/invite").session(owner).contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("keyId",key.id())))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("apiKey").asString();
        var joined=api.perform(post("/api/agent/runs").header("Authorization","Bearer "+secret).header("X-Astro-Game",game.gameId())
                        .contentType("application/json").content("{\"name\":\"test\",\"model\":\"model\",\"harness\":\"HTTP\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.runKey").doesNotExist()).andReturn();
        String id=json.readTree(joined.getResponse().getContentAsByteArray()).get("runId").asString();
        api.perform(post("/api/agent/steps").header("Authorization","Bearer "+secret).header("X-Astro-Run",id).contentType("application/json")
                .content("{\"type\":\"final\",\"text\":\"done\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.type").value("final"));
        api.perform(get("/api/archives").session(owner)).andExpect(jsonPath("$.items[0].id").value(id));
        api.perform(get("/api/archives").session(admin).param("userId",String.valueOf(uid))).andExpect(jsonPath("$.items[0].id").value(id));
        api.perform(get("/api/archives/"+id).session(owner)).andExpect(status().isOk());
        api.perform(get("/api/archives/"+id).header("Authorization","Bearer "+secret)).andExpect(status().isForbidden());
        api.perform(get("/admin/voices").session(owner)).andExpect(status().isForbidden());
        api.perform(get("/api/account/tts").session(owner)).andExpect(jsonPath("$.endpoint").value("")).andExpect(jsonPath("$.cloudKeySource").value("none"));
        var other=accounts.signup("other-"+UUID.randomUUID(),"a different password",accounts.issueInvite(Accounts.current(admin)));
        var otherReq=new MockHttpServletRequest();Accounts.signIn(otherReq,other);var otherSession=(MockHttpSession)otherReq.getSession();
        api.perform(get("/api/archives").session(otherSession).param("userId",String.valueOf(uid))).andExpect(jsonPath("$.items.length()").value(0));
        api.perform(get("/api/archives/"+id+"/movie").session(otherSession)).andExpect(status().isForbidden());
        api.perform(delete("/api/account/keys/"+key.id()).session(owner)).andExpect(status().isOk());
        api.perform(get("/api/agent/run").header("Authorization","Bearer "+secret).header("X-Astro-Run",id)).andExpect(status().isUnauthorized());
        api.perform(get("/api/archives/"+id).session(owner)).andExpect(status().isOk());
    }
}

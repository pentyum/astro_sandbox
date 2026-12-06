package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentReplayLinkTest {
    @Test void handoffUsesTheExternalEntryForJoinStatusFinalAndRetry() throws Exception {
        var journal=mock(RunJournal.class);
        String game=java.util.UUID.randomUUID().toString(),id=java.util.UUID.randomUUID().toString();
        var accounts=mock(Accounts.class);var principal=new Accounts.Agent(1,"test");
        when(accounts.agent(anyString())).thenReturn(principal);
        when(journal.agentRun(eq(principal),eq(id))).thenReturn(id);
        when(journal.gameOwner(any())).thenReturn(new byte[32]);
        when(journal.register(any(),eq(principal),anyString(),any())).thenAnswer(x->new java.util.HashMap<>(Map.of("runId",id)));
        when(journal.status(id)).thenAnswer(x->new java.util.HashMap<>(Map.of("runId",id)));
        when(journal.submit(anyString(),anyString(),anyString(),any())).thenReturn(
                new RunJournal.Reply(4,"final","finished",null,BigDecimal.TEN,0,null));
        var api=MockMvcBuilders.standaloneSetup(new JournalApi(journal,null,new ProxySource(new org.springframework.mock.env.MockEnvironment()),accounts,null)).build();
        String guide="https://sky.example:9443/astro/api/agent/AGENT.md";
        api.perform(post("/api/agent/runs").header("X-Astro-Game",game).header("Authorization","Bearer key").header("X-Astro-Guide-URL",guide)
                .contentType("application/json").content("{\"name\":\"A\",\"harness\":\"test\",\"model\":\"test\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayUrl").value("https://sky.example:9443/astro/archives?run="+id))
                .andExpect(jsonPath("$.runKey").doesNotExist());
        api.perform(get("/api/agent/run").header("X-Astro-Run",id).header("Authorization","Bearer key").header("X-Forwarded-Proto","https")
                .header("X-Forwarded-Host","observatory.example").header("X-Forwarded-Prefix","/demo"))
                .andExpect(jsonPath("$.replayUrl").value("https://observatory.example/demo/archives?run="+id));
        api.perform(get("http://[::1]:9444/api/agent/run").header("X-Astro-Run",id).header("Authorization","Bearer key")
                .with(r->{r.setLocalPort(8766);return r;}))
                .andExpect(jsonPath("$.replayUrl").value("http://[::1]:9444/archives?run="+id));
        for(String host:new String[]{"first.example","another.example"}){
            api.perform(post("http://"+host+":8000/api/agent/steps").header("X-Astro-Run",id).header("Authorization","Bearer key")
                    .header("Idempotency-Key","one-final").contentType("application/json").content("{\"type\":\"final\",\"text\":\"报告\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.type").value("final"))
                    .andExpect(jsonPath("$.step").value(4)).andExpect(jsonPath("$.totalExposureSeconds").value(10))
                    .andExpect(jsonPath("$.replayUrl").value("http://"+host+":8000/archives?run="+id));
        }
    }
}

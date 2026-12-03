package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentReplayLinkTest {
    @Test void handoffUsesTheExternalEntryForJoinStatusFinalAndRetry() throws Exception {
        var journal=mock(RunJournal.class);
        Map<String,Object> run=Map.of("runKey","demo");
        when(journal.register(anyString(),anyString(),any())).thenReturn(run);
        when(journal.status(anyString())).thenReturn(run);
        when(journal.submit(anyString(),anyString(),anyString(),any())).thenReturn(
                new RunJournal.Reply(4,"final","finished",null,BigDecimal.TEN,0));
        var env=new MockEnvironment().withProperty("ASTRO_WEB_PUBLIC_URL","http://old.example:8766");
        var api=MockMvcBuilders.standaloneSetup(new JournalApi(journal,null,env)).build();
        String guide="https://sky.example:9443/astro/api/agent/AGENT.md";
        api.perform(post("/api/agent/runs").header("Authorization","Bearer invite").header("X-Astro-Guide-URL",guide)
                .contentType("application/json").content("{\"name\":\"A\",\"harness\":\"test\",\"model\":\"test\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayUrl").value("https://sky.example:9443/astro/replay"))
                .andExpect(jsonPath("$.userMessage").value(org.hamcrest.Matchers.containsString("https://sky.example:9443/astro/replay")));
        api.perform(get("/api/agent/run").header("Authorization","Bearer demo").header("X-Forwarded-Proto","https")
                .header("X-Forwarded-Host","observatory.example").header("X-Forwarded-Prefix","/demo"))
                .andExpect(jsonPath("$.replayUrl").value("https://observatory.example/demo/replay"));
        api.perform(get("http://[::1]:8768/api/agent/run").header("Authorization","Bearer demo")
                .with(r->{r.setLocalPort(8768);return r;}))
                .andExpect(jsonPath("$.replayUrl").value("http://[::1]:8766/replay"));
        for(String host:new String[]{"first.example","another.example"}){
            api.perform(post("http://"+host+":8000/api/agent/steps").header("Authorization","Bearer demo")
                    .header("Idempotency-Key","one-final").contentType("application/json").content("{\"type\":\"final\",\"text\":\"报告\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.type").value("final"))
                    .andExpect(jsonPath("$.step").value(4)).andExpect(jsonPath("$.totalExposureSeconds").value(10))
                    .andExpect(jsonPath("$.replayUrl").value("http://"+host+":8000/replay"));
        }
    }
}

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
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired RunArchives archives;
    @Autowired Accounts accounts;
    @Autowired PlayerAccess login;
    @Autowired AgentListener permissions;
    @Autowired Environment env;
    @Autowired RunJournal journal;
    @Autowired ReplayVideo videos;
    @Autowired GameLobbyApi lobby;
    @Autowired WorldStore worlds;
    @Autowired Population population;
    @Autowired JsonMapper json;

    private static MockHttpSession sessionFor(Accounts.User user){
        var req=new MockHttpServletRequest();
        Accounts.signIn(req,user);return (MockHttpSession)req.getSession();
    }

    @Test void roomClosureFollowsTheAccountAcrossBrowsersAndRejectsOtherMembers()throws Exception{
        var api=MockMvcBuilders.standaloneSetup(lobby).setControllerAdvice(new ApiErrors())
                .addFilters(permissions.isolateAgent(env,journal)).build();
        var admin=new Accounts.User(Accounts.INITIAL_ADMIN,"admin",true);
        var creator=accounts.signup("lobby_host","host-room-password",accounts.issueInvite(admin));
        var visitor=accounts.signup("lobby_guest","guest-room-password",accounts.issueInvite(admin));
        for(var closer : java.util.List.of(creator,admin)){
            var created=api.perform(post("/api/watch/games").session(sessionFor(creator))
                    .contentType("application/json").content("{\"area\":\"solar\",\"target\":\"planet\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.gamePassword").doesNotExist())
                    .andExpect(header().doesNotExist("Set-Cookie")).andReturn();
            var room="/api/watch/games/"+json.readTree(created.getResponse().getContentAsByteArray()).get("gameId").asString();
            api.perform(get(room+"/runs").session(sessionFor(creator))).andExpect(jsonPath("$.canClose").value(true));
            api.perform(get(room+"/runs").session(sessionFor(admin))).andExpect(jsonPath("$.canClose").value(true));
            api.perform(get(room+"/runs").session(sessionFor(visitor))).andExpect(jsonPath("$.canClose").value(false));
            api.perform(post(room+"/close")).andExpect(status().isUnauthorized());
            api.perform(post(room+"/close").session(sessionFor(visitor)).contentType("application/json")
                    .content("{\"admin\":true,\"gamePassword\":\"ignored\"}")).andExpect(status().isForbidden());
            api.perform(post(room+"/close").session(sessionFor(closer))).andExpect(status().isOk()).andExpect(jsonPath("$.closed").value(true));
            api.perform(post(room+"/close").session(sessionFor(closer))).andExpect(status().isOk());
        }
    }

    @Test void portraitManagementIsAdminOnlyAndVideoUsersOnlySeeGroupChoices(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        var lib=new moe.pentyum.evernight.agent.media.VisualIdentityLibrary(dir,java.util.List.of("gemma","meta"));
        var api=MockMvcBuilders.standaloneSetup(new PortraitApi(lib)).setControllerAdvice(new ApiErrors())
                .addFilters(permissions.isolateAgent(env,journal)).build();
        var req=new MockHttpServletRequest();Accounts.signIn(req,new Accounts.User(1,"admin",true));
        var admin=(MockHttpSession)req.getSession();
        req=new MockHttpServletRequest();Accounts.signIn(req,new Accounts.User(2,"member",false));
        var member=(MockHttpSession)req.getSession();
        String base="/api/admin/visual-identities",image=base+"/night/gpt";
        api.perform(get("/admin/visual-identities")).andExpect(redirectedUrl("/login"));
        api.perform(get("/admin/visual-identities").session(member)).andExpect(status().isForbidden());
        api.perform(get(base)).andExpect(status().isUnauthorized());
        api.perform(get(base).session(member)).andExpect(status().isForbidden());
        api.perform(get(image).session(member)).andExpect(status().isForbidden());
        api.perform(put(image).session(member).contentType("image/png")).andExpect(status().isForbidden());
        api.perform(delete(image).session(member)).andExpect(status().isForbidden());
        api.perform(get(base).session(admin)).andExpect(jsonPath("$.models").value(org.hamcrest.Matchers.hasItems("deepseek-flash","deepseek-pro","gemma","meta","muse")));
        api.perform(post(base+"/groups").session(admin).contentType("application/json").content("{\"id\":\"night\",\"label\":\"星夜\"}")).andExpect(status().isOk());
        api.perform(get("/api/account/visual-groups").session(member)).andExpect(jsonPath("$[1].id").value("night")).andExpect(jsonPath("$[1].models").doesNotExist());
        api.perform(put(image).session(admin).contentType("image/png").content(new byte[]{1})).andExpect(status().isBadRequest());
        var bytes=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(5,7,java.awt.image.BufferedImage.TYPE_INT_ARGB),"png",bytes);
        api.perform(put(image).session(admin).contentType("image/png").content(bytes.toByteArray())).andExpect(status().isOk());
        api.perform(get(image).session(admin)).andExpect(content().contentType("image/png")).andExpect(content().bytes(bytes.toByteArray()));
        api.perform(delete(image).session(admin)).andExpect(status().isOk());
        api.perform(get(image).session(admin)).andExpect(content().contentType("image/webp"));
    }

    @Test void homeUsesTheSameWatchPageForBothAccountRoles()throws Exception{
        var api=MockMvcBuilders.standaloneSetup(login).addFilters(permissions.isolateAgent(env,journal)).build();
        for(String path:new String[]{"/","/index.html"}){
            api.perform(get(path)).andExpect(status().isSeeOther()).andExpect(redirectedUrl("/observe"));
            for(boolean admin:new boolean[]{false,true}){
                var request=new MockHttpServletRequest();
                Accounts.signIn(request,new Accounts.User(admin?1:2,"tester",admin));
                var session=(MockHttpSession)request.getSession();
                api.perform(get(path).session(session)).andExpect(status().isSeeOther()).andExpect(redirectedUrl("/watch"));
                api.perform(get("/watch").session(session)).andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("x-data=\"skyPage\"")));
            }
        }
        api.perform(get("/watch")).andExpect(redirectedUrl("/login"));
    }

    @Test void invitationToAgentToPersonalArchive(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        var isolated=new org.springframework.mock.env.MockEnvironment().withProperty("ASTRO_TTS_LIBRARY",dir.toString());
        var speech=new ReplaySpeechApi(new ReplaySpeech(isolated,json));
        var auditRoot=dir.resolve("code_audit");
        var auditFiles=new CodeAuditFiles(isolated.withProperty("ASTRO_CODE_AUDIT_ROOT",auditRoot.toString()),db);
        var audit=new CodeAuditApi(accounts,journal,auditFiles);
        var archiveApi=new JournalApi(journal,archives,videos,auditFiles);
        MockMvc api=MockMvcBuilders.standaloneSetup(login,new AgentRunApi(journal,new ProxySource(env),accounts,json),archiveApi,lobby,speech,audit).setControllerAdvice(new ApiErrors())
                .addFilters(permissions.isolateAgent(env,journal)).build();
        var adminReq=new MockHttpServletRequest();Accounts.signIn(adminReq,new Accounts.User(1,"admin",true));
        var admin=(MockHttpSession)adminReq.getSession();
        String voucher=json.readTree(api.perform(post("/api/admin/signup-invites").session(admin)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("invite").asString();
        var registration=api.perform(post("/api/signup").contentType("application/json").content(json.writeValueAsBytes(java.util.Map.of(
                "username","member-"+UUID.randomUUID(),"password","a valid password","invite",voucher)))).andExpect(status().isOk()).andReturn();
        var owner=(MockHttpSession)registration.getRequest().getSession(false);long uid=Accounts.current(owner).id();
        var key=accounts.createKey(uid,"Agent");
        var game=worlds.open(population.draw(new GameOptions("solar","planet",true,null,ObservationWorld.Movement.coordinates,false)),
                new ObservationWorld.StationRule(true,30,120,true),Accounts.INITIAL_ADMIN);
        String secret=json.readTree(api.perform(post("/api/watch/games/"+game.gameId()+"/invite").session(owner).contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("keyId",key.id())))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("apiKey").asString();
        var joined=api.perform(post("/api/agent/runs").header("Authorization","Bearer "+secret).header("X-Astro-Game",game.gameId())
                        .contentType("application/json").content("{\"name\":\"test\",\"model\":\"model\",\"harness\":\"HTTP\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.runKey").doesNotExist()).andReturn();
        String id=json.readTree(joined.getResponse().getContentAsByteArray()).get("runId").asString();
        String auditUrl="/api/agent/code-audit";
        var headers=new org.springframework.http.HttpHeaders();
        headers.setBearerAuth(secret); headers.set("X-Astro-Run",id);
        api.perform(get("/api/agent/rules").headers(headers)).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("经典模式 · 本局规则")).andExpect(jsonPath("$.topics.observe").exists())
                .andExpect(jsonPath("$.topics.operations").doesNotExist());
        api.perform(get("/api/agent/rules").param("topic","operations").headers(headers)).andExpect(status().isNotFound());
        api.perform(get("/api/agent/rules").param("topic","physics").headers(headers)).andExpect(status().isOk());
        api.perform(get("/api/agent/rules").header("Authorization","Bearer "+secret).header("X-Astro-Run",java.util.UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());
        var bytes=new java.io.ByteArrayOutputStream();
        try(var zip=new java.util.zip.ZipOutputStream(bytes)){
            zip.putNextEntry(new java.util.zip.ZipEntry("analysis/data.json"));
            zip.write("[]".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        var upload=put(auditUrl).headers(headers).contentType("application/zip").content(bytes.toByteArray());
        String workspace="/api/archives/"+id+"/code-audit";
        api.perform(get(workspace).session(owner)).andExpect(status().isNotFound());
        api.perform(get("/api/archives/"+id).session(owner)).andExpect(jsonPath("$.hasCodeAudit").value(false));
        api.perform(upload).andExpect(status().isConflict());
        api.perform(post("/api/agent/steps").header("Authorization","Bearer "+secret).header("X-Astro-Run",id).contentType("application/json")
                .content("{\"type\":\"final\",\"text\":\"done\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.type").value("final"))
                .andExpect(jsonPath("$.codeAudit.required").value(true));
        api.perform(get(auditUrl).headers(headers)).andExpect(jsonPath("$.uploaded").value(false));
        var limited=new CodeAuditFiles(isolated.withProperty("ASTRO_AUDIT_ACCOUNT_BYTES","1"),db);
        var limitRequest=new MockHttpServletRequest();
        limitRequest.setContent(bytes.toByteArray());
        var limit=assertThrows(org.springframework.web.server.ResponseStatusException.class,()->limited.save(id,uid,limitRequest));
        assertEquals(507,limit.getStatusCode().value());
        assertFalse(limited.available(id));
        api.perform(upload).andExpect(status().isOk()).andExpect(jsonPath("$.bytes").value(bytes.size()));
        api.perform(upload).andExpect(status().isOk());
        api.perform(put(auditUrl).headers(headers).contentType("application/zip").content("invalid")).andExpect(status().isUnprocessableEntity());
        var original=json.readTree(api.perform(get(auditUrl).headers(headers)).andExpect(jsonPath("$.uploaded").value(true))
                .andReturn().getResponse().getContentAsByteArray()).get("sha256").asString();
        var newZip=new java.io.ByteArrayOutputStream();
        try(var zip=new java.util.zip.ZipOutputStream(newZip)){
            zip.putNextEntry(new java.util.zip.ZipEntry("new.txt"));zip.write(1);
        }
        var replace=put(auditUrl).headers(headers).contentType("application/zip").content(newZip.toByteArray());
        api.perform(replace).andExpect(status().isPreconditionFailed());
        api.perform(replace.header("If-Match","\""+original+"\"")).andExpect(status().isOk());
        var current=(String)auditFiles.status(id).get("sha256");
        api.perform(replace).andExpect(status().isOk());
        api.perform(put(auditUrl).headers(headers).header("If-Match","\""+current+"\"")
                .contentType("application/zip").content(bytes.toByteArray())).andExpect(status().isOk());
        assertArrayEquals(bytes.toByteArray(),java.nio.file.Files.readAllBytes(auditRoot.resolve(id+".zip")));
        api.perform(get("/api/archives/"+id).session(owner)).andExpect(jsonPath("$.hasCodeAudit").value(true));
        for(var session:new MockHttpSession[]{owner,admin}){
            api.perform(get(workspace).session(session)).andExpect(status().isOk()).andExpect(content().contentType("application/zip"))
                    .andExpect(header().string("Content-Disposition","attachment; filename=\"workspace-"+id+".zip\""))
                    .andExpect(content().bytes(bytes.toByteArray()));
        }
        api.perform(head(workspace).session(owner)).andExpect(header().longValue("Content-Length",bytes.size())).andExpect(content().bytes(new byte[0]));
        api.perform(get(workspace)).andExpect(status().isUnauthorized());
        api.perform(get(workspace).headers(headers)).andExpect(status().isForbidden());
        var otherKey=accounts.createKey(uid,"other agent");
        api.perform(put(auditUrl).header("Authorization","Bearer "+accounts.secret(uid,otherKey.id()))
                .header("X-Astro-Run",id).contentType("application/zip").content(bytes.toByteArray())).andExpect(status().isNotFound());
        api.perform(get("/api/archives").session(owner)).andExpect(jsonPath("$.items[0].id").value(id));
        api.perform(get("/api/archives").session(admin).param("userId",String.valueOf(uid))).andExpect(jsonPath("$.items[0].id").value(id));
        api.perform(get("/api/archives/"+id).session(owner)).andExpect(status().isOk());
        api.perform(get("/api/archives/"+id).header("Authorization","Bearer "+secret)).andExpect(status().isForbidden());
        String editUrl="/api/archives/"+id+"/identity";
        String rename="{\"agentName\":\"夜航巡天员\"}";
        api.perform(patch(editUrl).session(owner).contentType("application/json").content(rename)).andExpect(status().isForbidden());
        api.perform(patch(editUrl).session(admin).contentType("application/json").content(rename)).andExpect(status().isOk())
                .andExpect(jsonPath("$.agentName").value("夜航巡天员")).andExpect(jsonPath("$.model").value("model"))
                .andExpect(jsonPath("$.harness").value("HTTP"));
        api.perform(get("/api/archives/"+id).session(owner)).andExpect(jsonPath("$.agentName").value("夜航巡天员"));
        api.perform(get("/admin/voices").session(owner)).andExpect(status().isForbidden());
        api.perform(get("/api/account/tts").session(owner)).andExpect(jsonPath("$.endpoint").value("")).andExpect(jsonPath("$.cloudKeySource").value("none"));
        var other=accounts.signup("other-"+UUID.randomUUID(),"a different password",accounts.issueInvite(Accounts.current(admin)));
        var otherReq=new MockHttpServletRequest();Accounts.signIn(otherReq,other);var otherSession=(MockHttpSession)otherReq.getSession();
        api.perform(get("/api/archives").session(otherSession).param("userId",String.valueOf(uid))).andExpect(jsonPath("$.items.length()").value(0));
        api.perform(get(workspace).session(otherSession)).andExpect(status().isForbidden());
        api.perform(get("/api/archives/"+id+"/movie").session(otherSession)).andExpect(status().isForbidden());
        String jobReply=api.perform(post("/api/archives/"+id+"/video").session(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("queued")).andReturn().getResponse().getContentAsString();
        String task=json.readTree(jobReply).get("taskId").asString();
        api.perform(get("/api/video-queue")).andExpect(status().isUnauthorized());
        api.perform(get("/api/video-queue").session(owner)).andExpect(jsonPath("$[?(@.taskId == '"+task+"')].runId").value(org.hamcrest.Matchers.hasItem(id)));
        api.perform(get("/api/video-queue").session(admin)).andExpect(jsonPath("$[?(@.taskId == '"+task+"')].username").value(org.hamcrest.Matchers.hasItem(Accounts.current(owner).username())));
        var hidden=json.readTree(api.perform(get("/api/video-queue").session(otherSession)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertTrue(hidden.size()>0);
        for(var item:hidden){assertEquals(json.readTree("{\"other\":true}"),item);}
        api.perform(delete("/api/video-queue/"+task).session(otherSession)).andExpect(status().isNotFound());
        api.perform(delete("/api/video-queue/"+task).session(owner)).andExpect(status().isOk());
        api.perform(get("/api/archives/"+id+"/video").session(owner)).andExpect(jsonPath("$.status").value("cancelled"));
        var again=api.perform(post("/api/archives/"+id+"/video").session(owner)).andExpect(status().isOk()).andReturn();
        String retry=json.readTree(again.getResponse().getContentAsByteArray()).get("taskId").asString();
        assertNotEquals(task,retry);
        api.perform(delete("/api/video-queue/"+task).session(admin)).andExpect(status().isNotFound());
        api.perform(delete("/api/video-queue/"+retry).session(admin)).andExpect(status().isOk());
        var adminJob=api.perform(post("/api/archives/"+id+"/video").session(admin)).andExpect(status().isOk()).andReturn();
        String adminTask=json.readTree(adminJob.getResponse().getContentAsByteArray()).get("taskId").asString();
        api.perform(get("/api/archives/"+id+"/video").session(owner)).andExpect(jsonPath("$.status").value("other"))
                .andExpect(jsonPath("$.taskId").doesNotExist()).andExpect(jsonPath("$.progress").doesNotExist());
        api.perform(delete("/api/video-queue/"+adminTask).session(owner)).andExpect(status().isNotFound());
        api.perform(delete("/api/video-queue/"+adminTask).session(admin)).andExpect(status().isOk());
        api.perform(delete("/api/account/keys/"+key.id()).session(owner)).andExpect(status().isOk());
        api.perform(get("/api/agent/run").header("Authorization","Bearer "+secret).header("X-Astro-Run",id)).andExpect(status().isUnauthorized());
        api.perform(get("/api/agent/rules").headers(headers)).andExpect(status().isUnauthorized());
        api.perform(get("/api/archives/"+id).session(owner)).andExpect(status().isOk());
    }
}

package moe.pentyum.evernight.agent.astro;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.*;
import org.springframework.web.filter.OncePerRequestFilter;
import static org.junit.jupiter.api.Assertions.*;

class WebRolesTest {
    private static final String FIRST="ac5c0d41-2633-4114-9e2c-a73159150233";
    private static final String OTHER="5cd8dd91-3790-4abb-934c-706501308064";
    private enum Role { GUEST, SPECTATOR, USER, GUEST_WITH_KEY, ADMIN }
    private final OncePerRequestFilter gate=new AgentListener().isolateAgent(new MockEnvironment());
    private int status(String method,String path,Role role)throws Exception{
        return status(method,path,role,null);
    }
    private int status(String method,String path,Role role,String token)throws Exception{
        var request=new MockHttpServletRequest(method,path);request.setLocalPort(8766);
        if(token!=null)request.addHeader("Authorization","Bearer "+token);
        if(role==Role.USER||role==Role.GUEST_WITH_KEY)request.getSession().setAttribute("observatory.runKeyGrant",FIRST);
        if(role==Role.USER||role==Role.SPECTATOR)request.getSession().setAttribute("observatory.spectator",true);
        if(role==Role.ADMIN)request.getSession().setAttribute("observatory.player",true);
        var response=new MockHttpServletResponse();
        gate.doFilter(request,response,(rq,rs)->((jakarta.servlet.http.HttpServletResponse)rs).setStatus(204));
        return response.getStatus();
    }
    @Test void logoutAcceptsNativeSameOriginFormsAndExpiredSessions()throws Exception{
        for(String path:new String[]{"/spectator/logout","/replay/leave","/logout"}){
            assertEquals(204,status("POST",path,Role.GUEST));
            assertEquals(204,form(path,"null","same-origin"));
            assertEquals(204,form(path,"https://portal.example.org","same-origin"));
            assertEquals(403,form(path,"https://other.example.org","cross-site"));
            assertEquals(403,form(path,"null","same-site"));
        }
    }
    private int form(String path,String origin,String fetchSite)throws Exception{
        var request=new MockHttpServletRequest("POST",path);request.setLocalPort(8766);
        request.addHeader("Host","127.0.0.1:8766");request.addHeader("Origin",origin);request.addHeader("Sec-Fetch-Site",fetchSite);
        if(!path.equals("/login"))request.getSession().setAttribute("observatory.player",true);
        var response=new MockHttpServletResponse();
        gate.doFilter(request,response,(rq,rs)->((jakarta.servlet.http.HttpServletResponse)rs).setStatus(204));
        assertEquals("same-origin",response.getHeader("Referrer-Policy"));
        return response.getStatus();
    }
    @Test void spectatorPasswordPrecedesWatchingLiveTruth()throws Exception{
        assertEquals(204,status("GET","/api/observe/earth",Role.GUEST));
        assertEquals(401,status("POST","/api/observe/earth",Role.GUEST));
        for(var role:new Role[]{Role.GUEST,Role.GUEST_WITH_KEY}){
            for(String path:new String[]{"/api/watch/games","/api/watch/games/"+FIRST+"/runs","/api/watch/runs/"+FIRST,"/api/watch/runs/"+FIRST+"/stream","/api/watch/runs/"+FIRST+"/observation","/api/watch/earth","/api/watch/preview","/api/watch/sky","/api/watch/target"}){
                assertEquals(401,status("GET",path,role));
            }
            assertEquals(204,status("POST","/api/replay/session",role));
            assertEquals(204,status("GET","/replay",role));
            assertEquals(401,status("POST","/api/archives/"+FIRST+"/video",role));
        }
        assertEquals(401,status("GET","/api/watch/landings",Role.GUEST));
        assertEquals(204,status("GET","/api/watch/landings",Role.SPECTATOR));
        assertEquals(204,status("POST","/api/spectator/session",Role.GUEST));
        assertEquals(204,status("POST","/api/replay/session",Role.SPECTATOR));
    }
    @Test void anonymousPlaybackIsScopedAndUsesOnlyAgentEndpoints()throws Exception{
        for(String suffix:new String[]{"","/steps/1/response"}){
            assertEquals(204,status("GET","/api/replay/runs/"+FIRST+suffix,Role.GUEST_WITH_KEY));
            assertEquals(401,status("GET","/api/replay/runs/"+FIRST+suffix,Role.GUEST));
            assertEquals(403,status("GET","/api/replay/runs/"+OTHER+suffix,Role.GUEST_WITH_KEY));
        }
        for(String suffix:new String[]{"/frames/1","/movie","/video"})
            assertNotEquals(204,status("GET","/api/replay/runs/"+FIRST+suffix,Role.GUEST_WITH_KEY));
        assertEquals(401,status("GET","/api/watch/runs",Role.GUEST_WITH_KEY));
        assertEquals(401,status("GET","/api/archives",Role.GUEST_WITH_KEY));
    }
    @Test void sessionOnlyAuthorizesOneRun()throws Exception{
        for(String ending:new String[]{"","/frames/1","/steps/1/response","/movie","/video","/voices"}){
            assertEquals(204,status("GET","/api/archives/"+FIRST+ending,Role.USER));
            assertEquals(403,status("GET","/api/archives/"+OTHER+ending,Role.USER));
            assertEquals(403,status("GET","/api/archives/"+FIRST+ending,Role.SPECTATOR));
            assertEquals(401,status("GET","/api/archives/"+FIRST+ending,Role.GUEST_WITH_KEY));
        }
        assertEquals(204,status("POST","/api/archives/"+FIRST+"/video",Role.USER));
        assertEquals(403,status("POST","/api/archives/"+OTHER+"/video",Role.USER));
        assertEquals(403,status("PATCH","/api/archives/"+FIRST,Role.USER));
        assertEquals(403,status("GET","/api/archives",Role.USER));
        assertEquals(403,status("POST","/api/population/regenerate",Role.USER));
    }
    @Test void onlySpectatorWebCanCreateAndManageGames()throws Exception{
        for(String path:new String[]{"/api/watch/games","/api/observe/games","/api/watch/games/"+FIRST+"/invite","/api/watch/games/"+FIRST+"/close"}){
            assertEquals(401,status("POST",path,Role.GUEST));
            assertEquals(401,status("POST",path,Role.GUEST_WITH_KEY));
            assertEquals(204,status("POST",path,Role.SPECTATOR));
        }
    }
    @Test void spectatorAgentAndAdminUseDistinctPermissions()throws Exception{
        assertEquals(204,status("GET","/api/watch/runs/"+FIRST,Role.SPECTATOR));
        assertEquals(204,status("GET","/api/watch/runs/"+FIRST+"/observation",Role.SPECTATOR));
        assertEquals(204,status("GET","/api/watch/earth",Role.SPECTATOR));
        assertEquals(204,status("GET","/api/watch/sky",Role.SPECTATOR));
    }
    @Test void agentBearerCredentialsStayScopedToAgentRoutes()throws Exception{
        for(var role:Role.values()){
            assertEquals(204,status("GET","/api/agent/run",role,"demo"));
            assertEquals(204,status("POST","/api/agent/steps",role,"demo"));
            assertEquals(403,status("GET","/api/archives",role,"demo"));
            assertEquals(403,status("GET","/watch",role,"demo"));
            assertEquals(403,status("POST","/api/population/regenerate",role,"demo"));
        }
    }
    @Test void voiceManagementRequiresAdministratorEvenWithRunGrant()throws Exception{
        for(String path:new String[]{"/admin/tts","/admin/voices","/api/admin/tts/voices","/api/admin/tts/voices/file","/api/admin/tts/voices/cloud"}){
            assertEquals(204,status("GET",path,Role.ADMIN));
            assertEquals(401,status("GET",path,Role.GUEST_WITH_KEY));
            assertEquals(403,status("GET",path,Role.USER));
            assertEquals(403,status("GET",path,Role.ADMIN,"agent"));
        }
        assertEquals(403,status("POST","/api/admin/tts/voices/sample",Role.SPECTATOR));
        assertEquals(403,status("DELETE","/api/admin/tts/voices",Role.USER));
    }

    @Test void adminCanSignInAndManageOnTheSharedPort()throws Exception{
        assertEquals(204,status("GET","/login",Role.GUEST));
        assertEquals(204,status("POST","/login",Role.GUEST));
        assertEquals(204,status("GET","/",Role.ADMIN));
        assertEquals(204,status("GET","/watch",Role.ADMIN));
        assertEquals(204,status("GET","/api/archives/"+OTHER,Role.ADMIN));
        assertEquals(204,status("PATCH","/api/archives/"+FIRST+"/identity",Role.ADMIN));
        assertEquals(204,status("POST","/api/admin/tts/cloud-key",Role.ADMIN));
        assertEquals(403,status("POST","/api/admin/tts/server",Role.USER));
        assertEquals(403,status("POST","/api/admin/tts/voices",Role.SPECTATOR));
        assertEquals(401,status("GET","/api/admin/tts",Role.GUEST_WITH_KEY));
        assertEquals(204,status("POST","/api/population/regenerate",Role.ADMIN));
        for(var role:new Role[]{Role.GUEST,Role.GUEST_WITH_KEY,Role.SPECTATOR,Role.USER}){
            assertEquals(role==Role.SPECTATOR||role==Role.USER?403:401,status("PATCH","/api/archives/"+FIRST+"/identity",role));
            assertEquals(role==Role.SPECTATOR||role==Role.USER?403:401,status("POST","/api/population/regenerate",role));
        }
        for(String path:new String[]{"/login","/api/population/regenerate"}){
            assertEquals(204,form(path,"https://portal.example.org","same-origin"));
            assertEquals(403,form(path,"https://other.example.org","cross-site"));
        }
    }
}

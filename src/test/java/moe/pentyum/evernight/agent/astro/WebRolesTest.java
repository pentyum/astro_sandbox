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
    private int status(int port,String method,String path,Role role)throws Exception{
        var request=new MockHttpServletRequest(method,path);request.setLocalPort(port);
        if(role==Role.USER||role==Role.GUEST_WITH_KEY)request.getSession().setAttribute("observatory.runKeyGrant",FIRST);
        if(role==Role.USER||role==Role.SPECTATOR)request.getSession().setAttribute("observatory.spectator",true);
        if(role==Role.ADMIN)request.getSession().setAttribute("observatory.player",true);
        var response=new MockHttpServletResponse();
        gate.doFilter(request,response,(rq,rs)->((jakarta.servlet.http.HttpServletResponse)rs).setStatus(204));
        return response.getStatus();
    }
    @Test void logoutAcceptsNativeSameOriginFormsAndExpiredSessions()throws Exception{
        for(String path:new String[]{"/spectator/logout","/replay/leave","/logout"}){
            int port=path.equals("/logout")?8765:8766;
            assertEquals(204,status(port,"POST",path,Role.GUEST));
            assertEquals(204,form(port,path,"null","same-origin"));
            assertEquals(204,form(port,path,"https://portal.example.org","same-origin"));
            assertEquals(403,form(port,path,"https://other.example.org","cross-site"));
            assertEquals(403,form(port,path,"null","same-site"));
            assertEquals(404,form(8768,path,"null","same-origin"));
        }
        assertEquals(403,form(8765,"/api/population/regenerate","null","same-origin"));
        assertEquals(403,form(8766,"/logout","null","same-origin"));
    }
    private int form(int port,String path,String origin,String fetchSite)throws Exception{
        var request=new MockHttpServletRequest("POST",path);request.setLocalPort(port);
        request.addHeader("Host","127.0.0.1:"+port);request.addHeader("Origin",origin);request.addHeader("Sec-Fetch-Site",fetchSite);
        request.getSession().setAttribute("observatory.spectator",true);
        request.getSession().setAttribute("observatory.player",true);
        var response=new MockHttpServletResponse();
        gate.doFilter(request,response,(rq,rs)->((jakarta.servlet.http.HttpServletResponse)rs).setStatus(204));
        assertEquals("same-origin",response.getHeader("Referrer-Policy"));
        return response.getStatus();
    }
    @Test void spectatorPasswordPrecedesWatchingLiveTruth()throws Exception{
        assertEquals(204,status(8766,"GET","/api/observe/earth",Role.GUEST));
        assertEquals(404,status(8768,"GET","/api/observe/earth",Role.GUEST));
        assertEquals(401,status(8766,"POST","/api/observe/earth",Role.GUEST));
        for(var role:new Role[]{Role.GUEST,Role.GUEST_WITH_KEY,Role.ADMIN}){
            for(String path:new String[]{"/api/watch/games","/api/watch/games/"+FIRST+"/runs","/api/watch/runs/"+FIRST,"/api/watch/runs/"+FIRST+"/stream","/api/watch/runs/"+FIRST+"/observation","/api/watch/earth","/api/watch/preview","/api/watch/sky","/api/watch/target"}){
                assertEquals(401,status(8766,"GET",path,role));
            }
            assertEquals(204,status(8766,"POST","/api/replay/session",role));
            assertEquals(204,status(8766,"GET","/replay",role));
            assertEquals(401,status(8766,"POST","/api/archives/"+FIRST+"/video",role));
        }
        assertEquals(401,status(8766,"GET","/api/watch/landings",Role.GUEST));
        assertEquals(204,status(8766,"GET","/api/watch/landings",Role.SPECTATOR));
        assertEquals(404,status(8768,"GET","/api/watch/landings",Role.GUEST));
        assertEquals(204,status(8766,"POST","/api/spectator/session",Role.GUEST));
        assertEquals(204,status(8766,"POST","/api/replay/session",Role.SPECTATOR));
    }
    @Test void anonymousPlaybackIsScopedAndUsesOnlyAgentEndpoints()throws Exception{
        for(String suffix:new String[]{"","/steps/1/response"}){
            assertEquals(204,status(8766,"GET","/api/replay/runs/"+FIRST+suffix,Role.GUEST_WITH_KEY));
            assertEquals(401,status(8766,"GET","/api/replay/runs/"+FIRST+suffix,Role.GUEST));
            assertEquals(403,status(8766,"GET","/api/replay/runs/"+OTHER+suffix,Role.GUEST_WITH_KEY));
            assertEquals(404,status(8768,"GET","/api/replay/runs/"+FIRST+suffix,Role.GUEST_WITH_KEY));
        }
        for(String suffix:new String[]{"/frames/1","/movie","/video"})
            assertNotEquals(204,status(8766,"GET","/api/replay/runs/"+FIRST+suffix,Role.GUEST_WITH_KEY));
        assertEquals(401,status(8766,"GET","/api/watch/runs",Role.GUEST_WITH_KEY));
        assertEquals(401,status(8766,"GET","/api/archives",Role.GUEST_WITH_KEY));
    }
    @Test void sessionOnlyAuthorizesOneRun()throws Exception{
        for(String ending:new String[]{"","/frames/1","/steps/1/response","/movie","/video"}){
            assertEquals(204,status(8766,"GET","/api/archives/"+FIRST+ending,Role.USER));
            assertEquals(403,status(8766,"GET","/api/archives/"+OTHER+ending,Role.USER));
            assertEquals(403,status(8766,"GET","/api/archives/"+FIRST+ending,Role.SPECTATOR));
            assertEquals(401,status(8766,"GET","/api/archives/"+FIRST+ending,Role.GUEST_WITH_KEY));
        }
        assertEquals(204,status(8766,"POST","/api/archives/"+FIRST+"/video",Role.USER));
        assertEquals(403,status(8766,"POST","/api/archives/"+OTHER+"/video",Role.USER));
        assertEquals(403,status(8766,"PATCH","/api/archives/"+FIRST,Role.USER));
        assertEquals(403,status(8766,"GET","/api/archives",Role.USER));
        assertEquals(403,status(8766,"POST","/api/population/regenerate",Role.USER));
    }
    @Test void onlySpectatorWebCanCreateAndManageGames()throws Exception{
        for(String path:new String[]{"/api/watch/games","/api/observe/games","/api/watch/games/"+FIRST+"/invite","/api/watch/games/"+FIRST+"/close"}){
            assertEquals(401,status(8766,"POST",path,Role.GUEST));
            assertEquals(401,status(8766,"POST",path,Role.GUEST_WITH_KEY));
            assertEquals(404,status(8768,"POST",path,Role.SPECTATOR));
            assertEquals(204,status(8766,"POST",path,Role.SPECTATOR));
        }
    }
    @Test void spectatorAgentAndAdminUseDistinctPermissions()throws Exception{
        assertEquals(204,status(8766,"GET","/api/watch/runs/"+FIRST,Role.SPECTATOR));
        assertEquals(204,status(8766,"GET","/api/watch/runs/"+FIRST+"/observation",Role.SPECTATOR));
        assertEquals(404,status(8768,"GET","/api/watch/runs/"+FIRST+"/observation",Role.SPECTATOR));
        assertEquals(204,status(8766,"GET","/api/watch/earth",Role.SPECTATOR));
        assertEquals(204,status(8766,"GET","/api/watch/sky",Role.SPECTATOR));
        assertEquals(404,status(8768,"GET","/api/watch/sky",Role.SPECTATOR));
        assertEquals(404,status(8768,"GET","/api/watch/target",Role.SPECTATOR));
        assertEquals(404,status(8768,"POST","/api/spectator/session",Role.GUEST));
        assertEquals(404,status(8768,"GET","/api/watch/runs/"+FIRST,Role.SPECTATOR));
        assertEquals(404,status(8768,"GET","/api/archives/"+FIRST,Role.USER));
        assertEquals(204,status(8768,"POST","/api/agent/steps",Role.GUEST));
        assertEquals(204,status(8765,"POST","/api/population/regenerate",Role.ADMIN));
        assertEquals(204,status(8765,"GET","/api/archives/"+OTHER,Role.ADMIN));
        assertEquals(204,status(8765,"GET","/api/watch/earth",Role.ADMIN));
    }
}

package moe.pentyum.evernight.agent.astro;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.*;
import org.springframework.web.filter.OncePerRequestFilter;
import static org.junit.jupiter.api.Assertions.*;

class WebRolesTest {
    private static final String FIRST="ac5c0d41-2633-4114-9e2c-a73159150233";
    private static final String OTHER="5cd8dd91-3790-4abb-934c-706501308064";
    private enum Role { GUEST, SPECTATOR, USER, LEGACY_REPLAY, ADMIN }
    private final OncePerRequestFilter gate=new AgentListener().isolateAgent(new MockEnvironment());
    private int status(int port,String method,String path,Role role)throws Exception{
        var request=new MockHttpServletRequest(method,path);request.setLocalPort(port);
        if(role==Role.USER||role==Role.LEGACY_REPLAY)request.getSession().setAttribute("observatory.runKeyGrant",FIRST);
        if(role==Role.USER||role==Role.SPECTATOR)request.getSession().setAttribute("observatory.spectator",true);
        if(role==Role.ADMIN)request.getSession().setAttribute("observatory.player",true);
        var response=new MockHttpServletResponse();
        gate.doFilter(request,response,(rq,rs)->((jakarta.servlet.http.HttpServletResponse)rs).setStatus(204));
        return response.getStatus();
    }
    @Test void spectatorPasswordPrecedesWatchingOrRedeeming()throws Exception{
        for(var role:new Role[]{Role.GUEST,Role.LEGACY_REPLAY,Role.ADMIN}){
            for(String path:new String[]{"/api/watch/runs","/api/watch/runs/"+FIRST,"/api/watch/runs/"+FIRST+"/stream","/api/watch/earth","/api/replay/self"}){
                assertEquals(401,status(8766,"GET",path,role));
            }
            assertEquals(401,status(8766,"POST","/api/replay/session",role));
            assertEquals(303,status(8766,"GET","/replay",role));
            assertEquals(401,status(8766,"POST","/api/archives/"+FIRST+"/video",role));
        }
        assertEquals(204,status(8766,"POST","/api/spectator/session",Role.GUEST));
        assertEquals(204,status(8766,"POST","/api/replay/session",Role.SPECTATOR));
    }
    @Test void sessionOnlyAuthorizesOneRun()throws Exception{
        for(String ending:new String[]{"","/frames/1","/steps/1/response","/movie","/video"}){
            assertEquals(204,status(8766,"GET","/api/archives/"+FIRST+ending,Role.USER));
            assertEquals(403,status(8766,"GET","/api/archives/"+OTHER+ending,Role.USER));
            assertEquals(403,status(8766,"GET","/api/archives/"+FIRST+ending,Role.SPECTATOR));
            assertEquals(401,status(8766,"GET","/api/archives/"+FIRST+ending,Role.LEGACY_REPLAY));
        }
        assertEquals(204,status(8766,"POST","/api/archives/"+FIRST+"/video",Role.USER));
        assertEquals(403,status(8766,"POST","/api/archives/"+OTHER+"/video",Role.USER));
        assertEquals(403,status(8766,"PATCH","/api/archives/"+FIRST,Role.USER));
        assertEquals(403,status(8766,"GET","/api/archives",Role.USER));
        assertEquals(403,status(8766,"POST","/api/population/regenerate",Role.USER));
    }
    @Test void spectatorAgentAndAdminUseDistinctPermissions()throws Exception{
        assertEquals(204,status(8766,"GET","/api/watch/runs/"+FIRST,Role.SPECTATOR));
        assertEquals(204,status(8766,"GET","/api/watch/earth",Role.SPECTATOR));
        assertEquals(404,status(8768,"POST","/api/spectator/session",Role.GUEST));
        assertEquals(404,status(8768,"GET","/api/watch/runs/"+FIRST,Role.SPECTATOR));
        assertEquals(404,status(8768,"GET","/api/archives/"+FIRST,Role.USER));
        assertEquals(204,status(8768,"POST","/api/agent/steps",Role.GUEST));
        assertEquals(204,status(8765,"POST","/api/population/regenerate",Role.ADMIN));
        assertEquals(204,status(8765,"GET","/api/archives/"+OTHER,Role.ADMIN));
        assertEquals(204,status(8765,"GET","/api/watch/earth",Role.ADMIN));
    }
}

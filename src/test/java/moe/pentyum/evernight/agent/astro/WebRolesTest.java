package moe.pentyum.evernight.agent.astro;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.*;
import org.springframework.web.filter.OncePerRequestFilter;
import static org.junit.jupiter.api.Assertions.*;

class WebRolesTest {
    private static final String FIRST="ac5c0d41-2633-4114-9e2c-a73159150233";
    private static final String OTHER="5cd8dd91-3790-4abb-934c-706501308064";
    private final OncePerRequestFilter gate=new AgentListener().isolateAgent(new MockEnvironment());
    private int status(int port,String method,String path,String run,boolean admin)throws Exception{
        var request=new MockHttpServletRequest(method,path);request.setLocalPort(port);
        if(run!=null)request.getSession().setAttribute("observatory.replayRun",run);
        if(admin)request.getSession().setAttribute("observatory.player",true);
        var response=new MockHttpServletResponse();
        gate.doFilter(request,response,(rq,rs)->((jakarta.servlet.http.HttpServletResponse)rs).setStatus(204));
        return response.getStatus();
    }
    @Test void sessionOnlyAuthorizesOneRun()throws Exception{
        for(String ending:new String[]{"","/frames/1","/steps/1/response","/movie","/video"}){
            assertEquals(204,status(8766,"GET","/api/archives/"+FIRST+ending,FIRST,false));
            assertEquals(403,status(8766,"GET","/api/archives/"+OTHER+ending,FIRST,false));
            assertEquals(401,status(8766,"GET","/api/archives/"+FIRST+ending,null,false));
        }
        assertEquals(204,status(8766,"POST","/api/archives/"+FIRST+"/video",FIRST,false));
        assertEquals(403,status(8766,"POST","/api/archives/"+OTHER+"/video",FIRST,false));
        assertEquals(403,status(8766,"PATCH","/api/archives/"+FIRST,FIRST,false));
        assertEquals(403,status(8766,"GET","/api/archives",FIRST,false));
        assertEquals(403,status(8766,"POST","/api/population/regenerate",FIRST,false));
    }
    @Test void spectatorAgentAndAdminUseDistinctPermissions()throws Exception{
        assertEquals(204,status(8766,"GET","/api/watch/runs/"+FIRST,null,false));
        assertEquals(204,status(8766,"GET","/api/watch/earth",null,false));
        assertEquals(404,status(8768,"GET","/api/watch/runs/"+FIRST,FIRST,true));
        assertEquals(404,status(8768,"GET","/api/archives/"+FIRST,FIRST,true));
        assertEquals(204,status(8768,"POST","/api/agent/steps",null,false));
        assertEquals(204,status(8765,"POST","/api/population/regenerate",null,true));
        assertEquals(204,status(8765,"GET","/api/archives/"+OTHER,FIRST,true));
        assertEquals(403,status(8766,"POST","/api/population/regenerate",FIRST,true));
    }
}

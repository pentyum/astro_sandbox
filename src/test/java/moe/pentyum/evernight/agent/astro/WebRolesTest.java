package moe.pentyum.evernight.agent.astro;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebRolesTest {
    private static final String RUN="ac5c0d41-2633-4114-9e2c-a73159150233";
    private final RunJournal journal=mock(RunJournal.class);
    int status(String path,String method,Accounts.User user,String bearer)throws Exception{
        var req=new MockHttpServletRequest(method,path);var res=new MockHttpServletResponse();
        if(user!=null)Accounts.signIn(req,user);
        if(bearer!=null)req.addHeader("Authorization","Bearer "+bearer);
        new AgentListener().isolateAgent(new MockEnvironment(),journal).doFilter(req,res,(r,s)->((jakarta.servlet.http.HttpServletResponse)s).setStatus(204));
        return res.getStatus();
    }
    @Test void accountArchiveOwnershipCoversEveryTruthAndMediaChild()throws Exception{
        when(journal.ownerOf(RUN)).thenReturn(2L);
        var owner=new Accounts.User(2,"owner",false);var other=new Accounts.User(3,"other",false);
        for(String suffix:new String[]{"","/video","/movie","/voices","/frames/1","/steps/1/response"}){
            String url="/api/archives/"+RUN+suffix;
            assertEquals(204,status(url,"GET",owner,null));assertEquals(403,status(url,"GET",other,null));
            assertEquals(401,status(url,"GET",null,null));assertEquals(403,status(url,"GET",owner,"agent"));
            assertEquals(204,status(url,"GET",new Accounts.User(1,"admin",true),null));
        }
        assertEquals(403,status("/api/archives/"+RUN+"/video","POST",other,null));
        assertEquals(401,status("/api/admin/tts/cache","GET",null,null));
        assertEquals(403,status("/api/admin/tts/cache","DELETE",owner,null));
        for(String url:new String[]{"/api/admin/users","/admin/voices","/api/admin/tts/cache","/api/admin/tts/voices","/api/admin/tts/voices/file","/api/population/regenerate"}){
            assertEquals(403,status(url,"GET",owner,null));
        }
        for(String path:new String[]{"/api/admin/earth/world","/api/admin/games/"+RUN+"/world","/api/admin/games/revise"}){
            assertEquals(403,status(path,"POST",owner,null));
            assertEquals(401,status(path,"POST",null,null));
            assertEquals(204,status(path,"POST",new Accounts.User(1,"admin",true),null));
        }
        for(String path:new String[]{"/api/watch/games","/api/watch/galactic","/api/watch/galactic/target"}){
            assertEquals(401,status(path,"GET",null,null));
            assertEquals(204,status(path,"GET",owner,null));
            assertEquals(403,status(path,"GET",owner,"agent"));
        }
        assertEquals(403,status("/management-tools.js","GET",owner,null));
        assertEquals(204,status("/api/account/tts","GET",owner,null));
        assertEquals(403,status("/api/account/keys","GET",owner,"agent"));
    }
    @Test void activeMatchesKeepPlayerViewsPrivateEvenForModerators()throws Exception{
        when(journal.ownerOf(RUN)).thenReturn(2L);
        when(journal.privateLiveRun(RUN)).thenReturn(true);
        for(String url:new String[]{"/api/watch/runs/"+RUN,"/api/watch/runs/"+RUN+"/stream",
                "/api/archives/"+RUN+"/frames/1","/api/archives/"+RUN+"/code-audit"}){
            assertEquals(403,status(url,"GET",new Accounts.User(1,"admin",true),null));
            assertEquals(204,status(url,"GET",new Accounts.User(2,"owner",false),null));
        }
    }
    @Test void legacySessionFlagsCannotGrantAccess()throws Exception{
        var req=new MockHttpServletRequest("GET","/api/archives");var res=new MockHttpServletResponse();
        req.getSession().setAttribute("observatory.player",true);req.getSession().setAttribute("observatory.spectator",true);
        new AgentListener().isolateAgent(new MockEnvironment(),journal).doFilter(req,res,(r,s)->fail());
        assertEquals(401,res.getStatus());
    }
}

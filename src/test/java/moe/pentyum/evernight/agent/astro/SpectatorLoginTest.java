package moe.pentyum.evernight.agent.astro;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SpectatorLoginTest {
    @Test void unifiedLoginRotatesSessionAndLogoutRevokesWebPrivileges()throws Exception{
        var accounts=mock(Accounts.class);var user=new Accounts.User(2,"member",false);
        when(accounts.authenticate("member","pass")).thenReturn(user);
        var access=new PlayerAccess(accounts,new LoginAttempts(),new ProxySource(new org.springframework.mock.env.MockEnvironment()));var req=new MockHttpServletRequest();
        var old=req.getSession();old.setAttribute("afterLogin","/archives");
        assertEquals(401,access.login("other","pass",req).getStatusCode().value());
        assertEquals("/archives",access.login("member","pass",req).getHeaders().getLocation().toString());
        assertNotEquals(old,req.getSession());assertEquals(user,Accounts.require(req));
        assertFalse(PlayerAccess.canWatch(old));access.logout(req);assertFalse(PlayerAccess.canWatch(req.getSession(false)));
    }
    @Test void limitsLoginAttemptsBeforeRunningAnotherVerifier(){
        var attempts=new LoginAttempts();
        for(int i=0;i<12;i++)attempts.verify("source-"+i,"Member",()->false);
        var limited=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->attempts.verify("another-source","member",()->fail("unexpected verifier")));
        assertEquals(429,limited.getStatusCode().value());
    }

}

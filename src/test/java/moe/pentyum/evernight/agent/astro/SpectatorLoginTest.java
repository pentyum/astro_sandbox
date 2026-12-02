package moe.pentyum.evernight.agent.astro;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class SpectatorLoginTest {
    @Test void existingAdminPasswordMovesOnlyWhenTheNewNameIsMissing(@TempDir Path dir)throws Exception{
        var old=dir.resolve("player-password");var admin=dir.resolve("admin-password");
        Files.writeString(old,"existing password");
        PlayerAccess.migrateAdminPassword(dir);
        assertEquals("existing password",Files.readString(admin));assertFalse(Files.exists(old));
        PlayerAccess.migrateAdminPassword(dir);
        Files.writeString(old,"another password");
        PlayerAccess.migrateAdminPassword(dir);
        assertEquals("existing password",Files.readString(admin));assertEquals("another password",Files.readString(old));
    }
    @Test void spectatorLoginRotatesSessionAndKeepsRedeemedRun(@TempDir Path dir)throws Exception{
        var env=new MockEnvironment()
                .withProperty("ASTRO_ADMIN_PASSWORD_FILE",Files.writeString(dir.resolve("admin"),"test admin password").toString())
                .withProperty("ASTRO_SPECTATOR_PASSWORD_FILE",Files.writeString(dir.resolve("viewer"),"test spectator password").toString());
        var access=new PlayerAccess(env);var req=new MockHttpServletRequest();
        var session=req.getSession();String oldId=session.getId();
        session.setAttribute("observatory.runKeyGrant","old grant");
        var wrong=new PlayerAccess.SpectatorLogin("test admin password","replay");
        assertThrows(ResponseStatusException.class,()->access.spectatorLogin(wrong,req));
        assertFalse(PlayerAccess.canWatch(session,false));
        var success=new PlayerAccess.SpectatorLogin("test spectator password","replay");
        assertEquals("/replay",access.spectatorLogin(success,req).get("next"));
        assertNotEquals(oldId,session.getId());assertEquals("old grant",ReplayAccess.run(req));
        assertTrue(PlayerAccess.canWatch(session,false));assertFalse(PlayerAccess.loggedIn(req));
        session.setAttribute("observatory.runKeyGrant","new grant");
        assertEquals("/watch",access.spectatorLogin(new PlayerAccess.SpectatorLogin("test spectator password","https://example.org"),req).get("next"));
        assertEquals("new grant",ReplayAccess.run(req));
        access.spectatorLogout(req);assertFalse(PlayerAccess.canWatch(session,false));assertNull(ReplayAccess.run(req));
    }
}

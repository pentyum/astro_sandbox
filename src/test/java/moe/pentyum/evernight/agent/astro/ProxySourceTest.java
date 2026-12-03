package moe.pentyum.evernight.agent.astro;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

class ProxySourceTest {
    @Test void onlyTheAuthenticatedLoopbackProxySuppliesTheAddressAndScheme(@TempDir Path dir)throws Exception{
        var env=new MockEnvironment().withProperty("ASTRO_WEB_PUBLIC_URL","https://example.org");
        String token="a-test-proxy-credential";
        var req=new MockHttpServletRequest();req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-Proto","https");
        req.addHeader("X-Real-IP","198.51.100.7");
        req.addHeader("X-Forwarded-For","192.0.2.5");
        assertEquals("127.0.0.1",new ProxySource(env).address(req));
        env.setProperty("ASTRO_PROXY_TOKEN_FILE",Files.writeString(dir.resolve("token"),token+"\n").toString());
        var proxy=new ProxySource(env);
        assertEquals("127.0.0.1",proxy.address(req));assertFalse(proxy.secureCookie(req));
        req.addHeader("X-Astro-Proxy-Token","other");
        assertEquals("127.0.0.1",proxy.address(req));
        req.removeHeader("X-Astro-Proxy-Token");req.addHeader("X-Astro-Proxy-Token",token);
        assertEquals("198.51.100.7",proxy.address(req));assertTrue(proxy.secureCookie(req));
        req.setRemoteAddr("192.0.2.15");
        assertEquals("192.0.2.15",proxy.address(req));assertFalse(proxy.secureCookie(req));
        req.setRemoteAddr("::1");
        req.removeHeader("X-Real-IP");req.addHeader("X-Real-IP","2001:db8::1");
        assertEquals("2001:db8::1",proxy.address(req));
        for(String invalid:new String[]{"192.0.2.1, 198.51.100.5","hostname.example","999.0.1.8","1::2::3"}){
            req.removeHeader("X-Real-IP");req.addHeader("X-Real-IP",invalid);
            assertEquals("::1",proxy.address(req));
        }
    }
}

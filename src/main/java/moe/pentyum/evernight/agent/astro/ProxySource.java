package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Set;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class ProxySource {
    private static final Set<String> LOOPBACK=Set.of("127.0.0.1","::1","0:0:0:0:0:0:0:1","::ffff:127.0.0.1");
    private static final Pattern IPV4=Pattern.compile("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
    private static final Pattern IPV6=Pattern.compile("[0-9a-fA-F:.]{2,45}");
    private final byte[] token;
    private final boolean publicHttps;

    ProxySource(Environment env)throws IOException{
        String file=env.getProperty("ASTRO_PROXY_TOKEN_FILE");
        String secret=file==null?null:Files.readString(Path.of(file)).strip();
        if(secret!=null && secret.isEmpty())throw new IOException("Empty ASTRO_PROXY_TOKEN_FILE");
        token=secret==null?null:secret.getBytes(StandardCharsets.UTF_8);
        publicHttps=env.getProperty("ASTRO_WEB_PUBLIC_URL","").startsWith("https://");
    }
    private boolean fromProxy(HttpServletRequest request){
        if(token==null || !LOOPBACK.contains(request.getRemoteAddr()))return false;
        String supplied=request.getHeader("X-Astro-Proxy-Token");
        return supplied!=null && MessageDigest.isEqual(token,supplied.getBytes(StandardCharsets.UTF_8));
    }
    String address(HttpServletRequest request){
        if(fromProxy(request)){
            String ip=request.getHeader("X-Real-IP");
            if(ip!=null){
                boolean v6=ip.indexOf(':')>=0;
                if((v6?IPV6:IPV4).matcher(ip).matches()){
                    try{
                        // URI validates the numeric host locally, including IPv6 compression.
                        if(URI.create("http://"+(v6?"["+ip+"]":ip)).getHost()!=null)return ip;
                    }catch(IllegalArgumentException invalid){ /* fall back to the socket peer */ }
                }
            }
        }
        return request.getRemoteAddr();
    }
    boolean secureCookie(HttpServletRequest request){
        return request.isSecure() || (token==null?publicHttps:fromProxy(request) && "https".equals(request.getHeader("X-Forwarded-Proto")));
    }
}

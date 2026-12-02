package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.Set;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.apache.catalina.connector.Connector;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class AgentListener {
    private static final Set<String> PUBLIC_FILES=Set.of("/observe","/api/observe/endpoint","/login","/protocol.js","/observer.js","/style.css","/viewer.js",
        "/vendor/alpine/cdn.min.js","/vendor/three/OrbitControls.js","/vendor/three/three.module.js","/vendor/three/three.core.js");
    @Bean WebServerFactoryCustomizer<TomcatServletWebServerFactory> agentConnector(Environment env){
        return factory->{int port=env.getProperty("ASTRO_AGENT_PORT",Integer.class,8768);
            if(port>0){Connector c=new Connector("org.apache.coyote.http11.Http11NioProtocol");c.setPort(port);
                c.setProperty("address",env.getProperty("ASTRO_AGENT_BIND","0.0.0.0"));factory.addAdditionalConnectors(c);}
        };
    }
    @Bean @Order(Ordered.HIGHEST_PRECEDENCE) OncePerRequestFilter isolateAgent(Environment env){
        final int port=env.getProperty("ASTRO_AGENT_PORT",Integer.class,8768);
        return new OncePerRequestFilter(){
            protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException{
                String uri=req.getRequestURI();
                boolean agentRead="GET".equals(req.getMethod())&&Set.of("/api/agent/catalog","/api/agent/run").contains(uri);
                boolean agentWrite="POST".equals(req.getMethod())&&Set.of("/api/agent/runs","/api/agent/steps").contains(uri);
                boolean observerRoute=agentRead||agentWrite;
                if(req.getLocalPort()==port&&!observerRoute){res.setStatus(404);return;}
                res.setHeader("Cache-Control","no-store");
                res.setHeader("Referrer-Policy","no-referrer");
                res.setHeader("X-Content-Type-Options","nosniff");
                boolean get=req.getMethod().equals("GET")||req.getMethod().equals("HEAD");
                if(!observerRoute&&req.getHeader("Authorization")!=null){res.setStatus(403);return;}
                if(!(observerRoute || (get&&PUBLIC_FILES.contains(uri))
                        || ("POST".equals(req.getMethod())&&(uri.equals("/login")||uri.equals("/api/observe/games"))))
                        && !PlayerAccess.loggedIn(req)){
                    if(get&&uri.equals("/")){res.setStatus(303);res.setHeader("Location","/observe");}
                    else if(get&&uri.equals("/archives")){PlayerAccess.rememberArchive(req);res.setStatus(303);res.setHeader("Location","/login");}
                    else if(get&&uri.equals("/index.html")){res.setStatus(303);res.setHeader("Location","/login");}
                    else {res.setStatus(401);res.setContentType("application/json;charset=UTF-8");res.getWriter().write("{\"error\":\"需要登录上帝视图\",\"loginRequired\":true}");}
                    return;
                }
                chain.doFilter(req,res);
            }
        };
    }
}

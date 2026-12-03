package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.*;
import java.util.regex.*;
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
    private static final String UUID_PATH="[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final Pattern ARCHIVE=Pattern.compile("/api/archives/("+UUID_PATH+")(/frames/[0-9]+|/steps/[0-9]+/response|/video|/movie)?");
    private static final Pattern AGENT_REPLAY=Pattern.compile("/api/replay/runs/("+UUID_PATH+")(?:/steps/[0-9]+/response)?");
    private static final Pattern MODEL_ICON=Pattern.compile("/vendor/model-icons/[a-z]+\\.png");
    private static final Pattern GAME_RUNS=Pattern.compile("/api/watch/games/"+UUID_PATH+"/runs");
    private static final Pattern GAME_ACTION=Pattern.compile("/api/watch/games/"+UUID_PATH+"/(?:invite|close)");
    private static final Pattern LIVE=Pattern.compile("/api/watch/runs/"+UUID_PATH+"(?:/stream|/observation)?");
    private static final Set<String> PUBLIC_READ=Set.of("/spectator/login","/spectator-login.js","/observe","/replay","/replay-key","/replay-key.js","/archives.js","/api/replay/self",
        "/api/observe/earth","/api/observe/endpoint","/protocol.js","/observer.js","/watch.js","/station-facts.js","/sky-page.js","/sky-clock.js","/sky-layout.js","/style.css","/viewer.js",
        "/vendor/alpine/cdn.min.js","/vendor/three/OrbitControls.js","/vendor/three/three.module.js","/vendor/three/three.core.js");
    private static final Set<String> SPECTATOR_READ=Set.of("/watch","/api/watch/rule-definitions","/api/watch/landings","/api/watch/games","/api/watch/earth","/api/watch/preview","/api/watch/sky","/api/watch/target");
    @Bean WebServerFactoryCustomizer<TomcatServletWebServerFactory> agentConnector(Environment env){
        return factory->{
            addConnector(factory,env,"ASTRO_AGENT",8768);
            addConnector(factory,env,"ASTRO_WEB",8766);
        };
    }
    private static void addConnector(TomcatServletWebServerFactory factory,Environment env,String config,int defaultPort){
        int port=env.getProperty(config+"_PORT",Integer.class,defaultPort);
        if(port<=0)return;
        var c=new Connector("org.apache.coyote.http11.Http11NioProtocol");c.setPort(port);
        c.setProperty("address",env.getProperty(config+"_BIND","0.0.0.0"));factory.addAdditionalConnectors(c);
    }
    private static boolean ownArchive(String path,boolean read,boolean post,HttpServletRequest req){
        Matcher m=ARCHIVE.matcher(path);
        if(!m.matches()||!m.group(1).equals(ReplayAccess.run(req)))return false;
        return read||(post&&"/video".equals(m.group(2)));
    }
    private static void redirect(HttpServletResponse res,String to){
        res.setStatus(303);res.setHeader("Location",to);
    }
    @Bean @Order(Ordered.HIGHEST_PRECEDENCE) OncePerRequestFilter isolateAgent(Environment env){
        int agentPort=env.getProperty("ASTRO_AGENT_PORT",Integer.class,8768);
        int publicPort=env.getProperty("ASTRO_WEB_PORT",Integer.class,8766);
        String publicOrigin=env.getProperty("ASTRO_WEB_PUBLIC_URL","").replaceFirst("/+$","");
        return new OncePerRequestFilter(){
            protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException{
                String path=req.getRequestURI(),method=req.getMethod();
                boolean get="GET".equals(method),read=get||"HEAD".equals(method),post="POST".equals(method);
                boolean agentRoute=(read&&Set.of("/api/agent/AGENT.md","/api/agent/astro.py","/api/agent/manifest").contains(path))
                    ||(get&&Set.of("/api/agent/catalog","/api/agent/run").contains(path))
                    ||(post&&Set.of("/api/agent/runs","/api/agent/steps").contains(path));
                boolean agentPortOnly=req.getLocalPort()==agentPort,publicPortOnly=req.getLocalPort()==publicPort;
                res.setHeader("Cache-Control","no-store");res.setHeader("Referrer-Policy","same-origin");res.setHeader("X-Content-Type-Options","nosniff");
                if(agentPortOnly&&!agentRoute){res.setStatus(404);return;}
                if(!agentRoute&&req.getHeader("Authorization")!=null){res.setStatus(403);return;}
                boolean admin=!publicPortOnly&&!agentPortOnly&&PlayerAccess.loggedIn(req);
                boolean sessionExit=post&&(path.equals("/spectator/logout")||path.equals("/replay/leave")
                    ||(!publicPortOnly&&path.equals("/logout")));
                String origin=req.getHeader("Origin");
                if(!read&&!agentRoute&&origin!=null){
                    String same=req.getScheme()+"://"+req.getHeader("Host");
                    // Native forms can redact Origin; a reverse proxy can also change the backend origin.
                    boolean sameOriginExit=sessionExit&&"same-origin".equals(req.getHeader("Sec-Fetch-Site"));
                    if(!same.equals(origin)&&!(publicPortOnly&&origin.equals(publicOrigin))&&!sameOriginExit){res.setStatus(403);return;}
                }
                boolean spectator=PlayerAccess.canWatch(req.getSession(false),!publicPortOnly&&!agentPortOnly);
                req.setAttribute(ReplayAccess.TRUTH_VIEW,spectator);
                if(read&&path.equals("/")&&!admin){redirect(res,spectator?"/watch":"/observe");return;}
                if(read&&path.equals("/watch")&&!spectator){redirect(res,"/observe");return;}
                boolean spectatorRoute=(read&&(SPECTATOR_READ.contains(path)||GAME_RUNS.matcher(path).matches()||LIVE.matcher(path).matches()||MODEL_ICON.matcher(path).matches()))
                    ||(post&&(path.equals("/api/watch/games")||path.equals("/api/observe/games")||GAME_ACTION.matcher(path).matches()));
                Matcher blind=AGENT_REPLAY.matcher(path);
                boolean agentReplayPath=blind.matches();
                boolean ownAgentReplay=read&&agentReplayPath&&blind.group(1).equals(ReplayAccess.run(req));
                boolean allowed=agentRoute||admin||sessionExit||ownAgentReplay||(read&&PUBLIC_READ.contains(path))
                    ||(post&&(path.equals("/api/spectator/session")||path.equals("/api/replay/session")))
                    ||(spectator&&(spectatorRoute||ownArchive(path,read,post,req)))
                    ||(!publicPortOnly&&path.equals("/login")&&(read||post));
                if(allowed){chain.doFilter(req,res);return;}
                if(!publicPortOnly&&read&&path.equals("/archives")&&ReplayAccess.run(req)==null){
                    PlayerAccess.rememberArchive(req);redirect(res,"/login");return;
                }
                if(!publicPortOnly&&read&&path.equals("/index.html")){redirect(res,"/login");return;}
                res.setStatus(spectator||(agentReplayPath&&ReplayAccess.run(req)!=null)?403:401);res.setContentType("application/json;charset=UTF-8");
                if(agentReplayPath)res.getWriter().write("{\"error\":\"需要本次运行的 runKey\"}");
                else if(!spectator&&(spectatorRoute||ARCHIVE.matcher(path).matches()))
                    res.getWriter().write("{\"error\":\"请先输入观众密码\",\"spectatorLoginRequired\":true}");
                else res.getWriter().write("{\"error\":\"当前身份无权访问此资源\"}");
            }
        };
    }
}

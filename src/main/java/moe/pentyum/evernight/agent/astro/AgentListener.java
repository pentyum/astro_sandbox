package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.*;
import java.util.regex.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class AgentListener {
    private static final String UUID_PATH="[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final Pattern ARCHIVE=Pattern.compile("/api/archives/("+UUID_PATH+")(/daylight|/frames/[0-9]+|/steps/[0-9]+/response|/video|/movie|/voices|/code-audit|/pvp)?");
    private static final Pattern CANCEL_VIDEO=Pattern.compile("/api/video-queue/"+UUID_PATH);
    private static final Pattern KEY_ACTION=Pattern.compile("/api/account/keys/"+UUID_PATH+"(?:/secret|/default)?");
    private static final Pattern MODEL_ICON=Pattern.compile("/vendor/model-icons/[a-z]+\\.png");
    private static final Pattern GAME_RUNS=Pattern.compile("/api/watch/games/"+UUID_PATH+"/runs");
    private static final Pattern PVP_VIEW=Pattern.compile("/api/watch/games/"+UUID_PATH+"/pvp");
    private static final Pattern GAME_ACTION=Pattern.compile("/api/watch/games/"+UUID_PATH+"/(?:invite|close|start)");
    private static final Pattern LIVE=Pattern.compile("/api/watch/runs/"+UUID_PATH+"(?:/stream|/observation)?");
    private static final Set<String> PUBLIC_READ=Set.of("/login","/signup.js","/observe","/api/account/session",
        "/api/observe/earth","/api/observe/endpoint","/protocol.js","/observer.js","/watch.js","/station-facts.js","/sky-page.js","/sky-clock.js","/sky-layout.js","/style.css","/viewer.js","/sky-canvas.js",
        "/vendor/alpine/cdn.min.js","/vendor/three/OrbitControls.js","/vendor/three/three.module.js","/vendor/three/three.core.js");
    private static final Set<String> SPECTATOR_READ=Set.of("/watch","/api/watch/rule-definitions","/api/watch/management-defaults","/api/watch/landings","/api/watch/games","/api/watch/earth","/api/watch/galactic","/api/watch/galactic/target","/api/watch/preview","/api/watch/sky","/api/watch/target");
    @Bean org.springframework.boot.tomcat.TomcatContextCustomizer sessionTransport(ProxySource source){
        return context->context.getPipeline().addValve(new org.apache.catalina.valves.ValveBase(true){
            @Override public void invoke(org.apache.catalina.connector.Request req,org.apache.catalina.connector.Response res)
                    throws ServletException,IOException{
                // Tomcat generates session cookies from the connector request, before servlet wrappers apply.
                boolean original=req.isSecure();
                if(source.secureCookie(req))req.setSecure(true);
                try{getNext().invoke(req,res);}finally{req.setSecure(original);}
            }
        });
    }
    private static void redirect(HttpServletResponse res,String to){
        res.setStatus(303);res.setHeader("Location",to);
    }
    @Bean @Order(Ordered.HIGHEST_PRECEDENCE) OncePerRequestFilter isolateAgent(Environment env,RunJournal journal){
        String publicOrigin=env.getProperty("ASTRO_WEB_PUBLIC_URL","").replaceFirst("/+$","");
        return new OncePerRequestFilter(){
            protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException{
                String path=req.getRequestURI(),method=req.getMethod();
                boolean get="GET".equals(method),read=get||"HEAD".equals(method),post="POST".equals(method);
                boolean agentRoute=(read&&Set.of("/api/agent/AGENT.md","/api/agent/astro.py","/api/agent/manifest").contains(path))
                    ||(get&&Set.of("/api/agent/pvp","/api/agent/catalog","/api/agent/run","/api/agent/rules","/api/agent/code-audit").contains(path))
                    ||("PUT".equals(method)&&path.equals("/api/agent/code-audit"))
                    ||(post&&Set.of("/api/agent/pvp","/api/agent/runs","/api/agent/steps").contains(path));
                res.setHeader("Cache-Control","no-store");res.setHeader("Referrer-Policy","same-origin");res.setHeader("X-Content-Type-Options","nosniff");
                if(path.startsWith("/api/agent/")&&!agentRoute){res.setStatus(404);return;}
                if(!agentRoute&&req.getHeader("Authorization")!=null){res.setStatus(403);return;}
                var user=agentRoute?null:Accounts.current(req.getSession(false));
                boolean admin=user!=null&&user.admin();
                boolean login=post&&(path.equals("/login")||path.equals("/api/signup"));
                boolean sessionExit=post&&path.equals("/logout");
                String origin=req.getHeader("Origin");
                if(!read&&!agentRoute&&origin!=null){
                    String same=req.getScheme()+"://"+req.getHeader("Host");
                    // Native forms can redact Origin; a reverse proxy can also change the backend origin.
                    boolean sameOriginBrowser="same-origin".equals(req.getHeader("Sec-Fetch-Site"))
                        &&(sessionExit||login||user!=null);
                    if(!same.equals(origin)&&!origin.equals(publicOrigin)&&!sameOriginBrowser){res.setStatus(403);return;}
                }
                if(read&&(path.equals("/")||path.equals("/index.html"))){redirect(res,user==null?"/observe":"/watch");return;}
                if(user!=null && read && LIVE.matcher(path).matches()){
                    String target=path.substring("/api/watch/runs/".length()).split("/",2)[0];
                    if(journal.privateLiveRun(target)&&journal.ownerOf(target)!=user.id()){res.sendError(403);return;}
                }
                boolean memberRoute=(read&&(SPECTATOR_READ.contains(path)||PVP_VIEW.matcher(path).matches()||GAME_RUNS.matcher(path).matches()||LIVE.matcher(path).matches()||MODEL_ICON.matcher(path).matches()
                    ||Set.of("/account","/account.js","/api/account/keys","/archives","/archives.js","/site-globe.js","/search-picker.js","/api/archives","/api/video-queue","/api/account/tts","/api/account/visual-groups").contains(path)))
                    ||(post&&(GAME_ACTION.matcher(path).matches()||Set.of("/api/watch/games","/api/account/keys","/api/account/tts/server","/api/account/tts/cloud-key").contains(path)))
                    ||("DELETE".equals(method)&&CANCEL_VIDEO.matcher(path).matches())||KEY_ACTION.matcher(path).matches();
                Matcher archive=ARCHIVE.matcher(path);
                if(user!=null && read && archive.matches() && journal.privateLiveRun(archive.group(1))
                        && journal.ownerOf(archive.group(1))!=user.id()){res.sendError(403);return;}
                boolean archiveAccess=false;
                if(user!=null&&!admin&&archive.matches()&&(read||post&&"/video".equals(archive.group(2)))){
                    archiveAccess=journal.matchParticipant(archive.group(1),user.id());
                    if(!archiveAccess)try{archiveAccess=journal.ownerOf(archive.group(1))==user.id();}
                    catch(org.springframework.web.server.ResponseStatusException missing){archiveAccess=false;}
                }
                if(agentRoute||admin||login||sessionExit||read&&PUBLIC_READ.contains(path)||user!=null&&(memberRoute||archiveAccess)){
                    chain.doFilter(req,res);return;
                }
                if(read&&user==null&&Set.of("/archives","/account","/watch","/admin/voices","/admin/visual-identities").contains(path)){
                    String run=req.getParameter("run");
                    String target=path;
                    if(path.equals("/archives")&&run!=null&&run.matches(UUID_PATH))target+="?run="+run;
                    req.getSession(true).setAttribute("afterLogin",target);redirect(res,"/login");return;
                }
                res.setStatus(user==null?401:403);res.setContentType("application/json;charset=UTF-8");
                res.getWriter().write("{\"error\":\"请登录具有访问权限的账号\"}");
            }
        };
    }
}

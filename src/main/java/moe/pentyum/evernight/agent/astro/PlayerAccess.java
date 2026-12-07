package moe.pentyum.evernight.agent.astro;

import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class PlayerAccess {
    private final Accounts accounts;
    private final LoginAttempts attempts;
    private final ProxySource source;
    PlayerAccess(Accounts accounts,LoginAttempts attempts,ProxySource source){
        this.accounts=accounts;this.attempts=attempts;this.source=source;
    }
    static boolean canWatch(HttpSession session){return Accounts.current(session)!=null;}
    @GetMapping(value="/login",produces="text/html")
    ResponseEntity<?> loginForm(HttpServletRequest req){
        if(canWatch(req.getSession(false)))return redirect("/");
        return ResponseEntity.ok().body(new ClassPathResource("pages/login.html"));
    }
    @PostMapping(value="/login",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> login(@RequestParam(defaultValue="") String username,@RequestParam(defaultValue="") String password,HttpServletRequest req){
        var user=attempts.verify(source.address(req),username,()->accounts.authenticate(username,password));
        if(user==null)return ResponseEntity.status(401).contentType(MediaType.TEXT_HTML).body(new ClassPathResource("pages/login-error.html"));
        var old=req.getSession(false);String next=old==null?null:(String)old.getAttribute("afterLogin");
        Accounts.signIn(req,user);return redirect(next==null?"/":next);
    }
    record Signup(String username,String password,String invite){@Override public String toString(){return "Signup[redacted]";}}
    @PostMapping("/api/signup") Object signup(@RequestBody Signup input,HttpServletRequest req){
        var user=accounts.signup(input.username(),input.password(),input.invite());Accounts.signIn(req,user);return user;
    }
    @PostMapping("/logout") ResponseEntity<Void> logout(HttpServletRequest req){
        var s=req.getSession(false);if(s!=null)s.invalidate();return redirect("/observe");
    }
    @GetMapping("/api/account/session") Object self(HttpServletRequest req){
        var user=Accounts.current(req.getSession(false));
        return user==null?Map.of("loggedIn",false,"admin",false):Map.of("loggedIn",true,"admin",user.admin(),"username",user.username(),"id",user.id());
    }
    @GetMapping("/api/account/keys") Object keys(HttpServletRequest req){return accounts.keys(Accounts.require(req).id());}
    record Name(String name){}
    @PostMapping("/api/account/keys") Object create(@RequestBody Name input,HttpServletRequest req){return accounts.createKey(Accounts.require(req).id(),input.name());}
    @PostMapping("/api/account/keys/{id}/secret") Object secret(@PathVariable UUID id,HttpServletRequest req){
        return Map.of("apiKey",accounts.secret(Accounts.require(req).id(),id.toString()));
    }
    @PutMapping("/api/account/keys/{id}/default") void preferred(@PathVariable UUID id,HttpServletRequest req){accounts.setDefault(Accounts.require(req).id(),id.toString());}
    @DeleteMapping("/api/account/keys/{id}") void revoke(@PathVariable UUID id,HttpServletRequest req){accounts.deleteKey(Accounts.require(req).id(),id.toString());}
    @GetMapping("/api/admin/users") Object users(HttpServletRequest req){if(!Accounts.require(req).admin())throw Accounts.forbidden();return accounts.users();}
    @PostMapping("/api/admin/signup-invites") Object invite(HttpServletRequest req){return Map.of("invite",accounts.issueInvite(Accounts.require(req)));}
    @GetMapping(value="/account",produces="text/html") ClassPathResource account(){return new ClassPathResource("pages/account.html");}
    @GetMapping(value={"/watch","/observe"},produces="text/html") ClassPathResource sky(){return new ClassPathResource("pages/sky.html");}
    @GetMapping({"/spectator/login","/replay","/replay-key"}) ResponseEntity<Void> oldPages(HttpServletRequest req){
        return redirect(req.getRequestURI().contains("login")?"/login":"/archives");
    }
    private static ResponseEntity<Void> redirect(String path){return ResponseEntity.status(303).header("Location",path).build();}
}

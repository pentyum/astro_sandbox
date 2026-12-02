package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.Base64;
import java.util.Map;
import jakarta.servlet.http.*;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
final class PlayerAccess {
    private static final String SESSION_FLAG="observatory.player";
    private static final String SPECTATOR_FLAG="observatory.spectator";
    private final byte[] passwordDigest,spectatorDigest;

    PlayerAccess(Environment env) throws IOException {
        Path directory=Path.of(System.getProperty("user.home"),".config","astro-observatory");
        String adminOverride=env.getProperty("ASTRO_ADMIN_PASSWORD_FILE",env.getProperty("ASTRO_PLAYER_PASSWORD_FILE"));
        if(adminOverride==null)migrateAdminPassword(directory);
        passwordDigest=loadPassword(adminOverride,directory,"admin-password");
        spectatorDigest=loadPassword(env.getProperty("ASTRO_SPECTATOR_PASSWORD_FILE"),directory,"spectator-password");
    }
    static void migrateAdminPassword(Path directory) throws IOException {
        Path old=directory.resolve("player-password"),admin=directory.resolve("admin-password");
        if(Files.exists(admin,LinkOption.NOFOLLOW_LINKS)||Files.notExists(old,LinkOption.NOFOLLOW_LINKS))return;
        try {
            Files.move(old,admin);
        } catch(FileAlreadyExistsException|NoSuchFileException concurrent){
            if(!Files.exists(admin,LinkOption.NOFOLLOW_LINKS))throw concurrent;
        }
    }
    private static byte[] loadPassword(String override,Path directory,String filename) throws IOException {
        Path path=override==null?directory.resolve(filename):Path.of(override);
        if(override==null&&!Files.exists(path)){
            Files.createDirectories(path.getParent(),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);
            Path temp=Files.createTempFile(path.getParent(),filename+"-",".tmp",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try {
                Files.writeString(temp,Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)+"\n");
                try { Files.createLink(path,temp); } catch(FileAlreadyExistsException concurrentStartup) { /* use the established password */ }
            } finally { Files.deleteIfExists(temp); }
        }
        String password=Files.readString(path).stripTrailing();
        if(password.isBlank())throw new IOException("Empty password file: "+path);
        return digest(password);
    }
    private static byte[] digest(String value){
        try{return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    static void rememberArchive(HttpServletRequest req){
        String run=req.getParameter("run");
        String next=run!=null&&run.matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")?"/archives?run="+run:"/archives";
        req.getSession(true).setAttribute("afterLogin",next);
    }
    private static boolean hasFlag(HttpSession session,String name){
        try{return session!=null&&Boolean.TRUE.equals(session.getAttribute(name));}
        catch(IllegalStateException expired){return false;}
    }
    static boolean loggedIn(HttpServletRequest req){return hasFlag(req.getSession(false),SESSION_FLAG);}
    static boolean canWatch(HttpSession session,boolean allowAdmin){
        return hasFlag(session,SPECTATOR_FLAG)||(allowAdmin&&hasFlag(session,SESSION_FLAG));
    }
    @GetMapping(value="/spectator/login",produces="text/html")
    ClassPathResource spectatorForm(){return new ClassPathResource("pages/spectator-login.html");}
    record SpectatorLogin(String password,String next){}
    @PostMapping("/api/spectator/session")
    Map<String,String> spectatorLogin(@RequestBody SpectatorLogin login,HttpServletRequest request){
        if(login.password()==null||!MessageDigest.isEqual(spectatorDigest,digest(login.password())))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"观众密码不正确");
        HttpSession session=request.getSession(true);
        request.changeSessionId();
        // A replay capability from an older unauthenticated session must be redeemed again.
        if(!hasFlag(session,SPECTATOR_FLAG))ReplayAccess.clear(session);
        session.setAttribute(SPECTATOR_FLAG,true);
        String target=switch(login.next()==null?"":login.next()){
            case "replay"->"/replay";case "replay-key"->"/replay-key";default->"/watch";
        };
        return Map.of("next",target);
    }
    @PostMapping("/spectator/logout")
    ResponseEntity<Void> spectatorLogout(HttpServletRequest req){
        var session=req.getSession(false);if(session!=null)session.invalidate();
        return redirect("/spectator/login");
    }
    @GetMapping(value="/login", produces="text/html")
    ResponseEntity<ClassPathResource> form(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ClassPathResource("pages/login.html"));
    }
    @PostMapping(value="/login",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> login(@RequestParam(defaultValue="") String password,HttpServletRequest req){
        if(!MessageDigest.isEqual(passwordDigest,digest(password))){
            return ResponseEntity.status(401).contentType(MediaType.TEXT_HTML).cacheControl(CacheControl.noStore())
                .body(new ClassPathResource("pages/login-error.html"));
        }
        HttpSession old=req.getSession(false);
        String next=old==null?null:(String)old.getAttribute("afterLogin");
        if(old!=null)old.invalidate();
        req.getSession(true).setAttribute(SESSION_FLAG,true);
        return redirect(next==null?"/":next);
    }
    @PostMapping("/logout") ResponseEntity<Void> logout(HttpServletRequest req){
        var session=req.getSession(false);if(session!=null)session.invalidate();return redirect("/observe");
    }
    @GetMapping(value="/observe",produces="text/html")
    ResponseEntity<ClassPathResource> observe(){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ClassPathResource("pages/observe.html"));}
    private static ResponseEntity<Void> redirect(String location){
        return ResponseEntity.status(303).header("Location",location).cacheControl(CacheControl.noStore()).build();
    }
}

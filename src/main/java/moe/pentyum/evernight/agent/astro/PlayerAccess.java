package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.Base64;
import jakarta.servlet.http.*;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class PlayerAccess {
    private static final String SESSION_FLAG="observatory.player";
    private final byte[] passwordDigest;

    PlayerAccess(Environment env) throws IOException {
        String override=env.getProperty("ASTRO_PLAYER_PASSWORD_FILE");
        Path path=override==null?Path.of(System.getProperty("user.home"),".config","astro-observatory","player-password"):Path.of(override);
        if(override==null&&!Files.exists(path)){
            Files.createDirectories(path.getParent(),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);
            Path temp=Files.createTempFile(path.getParent(),"player-",".tmp",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try {
                Files.writeString(temp,Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)+"\n");
                try { Files.createLink(path,temp); } catch(FileAlreadyExistsException concurrentStartup) { /* use the established password */ }
            } finally { Files.deleteIfExists(temp); }
        }
        String password=Files.readString(path).stripTrailing();
        if(password.isBlank())throw new IOException("Player password file is empty");
        passwordDigest=digest(password);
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
    static boolean loggedIn(HttpServletRequest req){
        HttpSession session=req.getSession(false);
        return session!=null&&Boolean.TRUE.equals(session.getAttribute(SESSION_FLAG));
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

package moe.pentyum.evernight.agent.astro;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.util.concurrent.Semaphore;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class CodeAuditFiles {
    static final long MAX_BYTES = 100L * 1024 * 1024;
    private final Path root;
    private final String python;

    private final JdbcTemplate db;
    private final long quota,freeReserve;
    private final Semaphore validators;

    CodeAuditFiles(Environment env,JdbcTemplate db) {
        this.db=db;
        int workers=env.getProperty("ASTRO_AUDIT_WORKERS",Integer.class,2);
        quota=env.getProperty("ASTRO_AUDIT_ACCOUNT_BYTES",Long.class,2L<<30);
        freeReserve=env.getProperty("ASTRO_AUDIT_RESERVE_BYTES",Long.class,512L<<20);
        if(workers<1 || quota<=0 || freeReserve<0)throw new IllegalArgumentException("审计存储配置无效");
        validators=new Semaphore(workers);
        root = Path.of(env.getProperty("ASTRO_CODE_AUDIT_ROOT", "code_audit")).toAbsolutePath();
        python = env.getProperty("ASTRO_REPLAY_PYTHON", "/usr/bin/python3");
    }

    Path path(String runId) {
        return root.resolve(java.util.UUID.fromString(runId) + ".zip");
    }

    boolean available(String runId) {
        return Files.isRegularFile(path(runId), LinkOption.NOFOLLOW_LINKS);
    }

    Map<String,Object> status(String id)throws IOException,NoSuchAlgorithmException{
        try(var input=Files.newInputStream(path(id),LinkOption.NOFOLLOW_LINKS)){
            var sha=MessageDigest.getInstance("SHA-256");
            long bytes=input.transferTo(new DigestOutputStream(java.io.OutputStream.nullOutputStream(),sha));
            return Map.of("runId",id,"uploaded",true,"bytes",bytes,"sha256",HexFormat.of().formatHex(sha.digest()));
        }catch(NoSuchFileException absent){
            return Map.of("runId",id,"uploaded",false,"bytes",0);
        }
    }

    Map<String,Object> save(String id,long account,HttpServletRequest request)throws IOException,NoSuchAlgorithmException{
        if(!validators.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"审计上传繁忙，请稍后重试");
        try{return receive(id,account,request);}
        finally{validators.release();}
    }

    private Map<String, Object> receive(String id,long account,HttpServletRequest request) throws IOException, NoSuchAlgorithmException {
        if (request.getContentLengthLong() > MAX_BYTES) throw tooLarge();
        Files.createDirectories(root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        if(Files.getFileStore(root).getUsableSpace()-MAX_BYTES<freeReserve)throw full();
        Path temp = Files.createTempFile(root, ".incoming-", ".tmp");
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            long bytes = 0;
            try (InputStream in = request.getInputStream();
                 var out = new DigestOutputStream(Files.newOutputStream(temp), sha)) {
                byte[] buffer = new byte[64 * 1024];
                for (int len; (len = in.read(buffer)) != -1;) {
                    bytes += len;
                    if (bytes > MAX_BYTES) throw tooLarge();
                    out.write(buffer, 0, len);
                }
            }
            validate(temp);
            String digest=HexFormat.of().formatHex(sha.digest());
            return publish(id,account,temp,bytes,digest,request.getHeader("If-Match"));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    // Serialize the quota check and compare-and-swap across workers sharing this filesystem.
    private Map<String,Object> publish(String id,long account,Path temp,long bytes,String digest,String expected)
            throws IOException,NoSuchAlgorithmException{
        try(var channel=FileChannel.open(root.resolve(".account-"+account+".lock"),StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var lock=channel.tryLock()){
            if(lock==null)throw busy();
            var previous=status(id);
            if(digest.equals(previous.get("sha256")))return previous;
            if(previous.get("sha256")!=null || expected!=null){
                if(previous.get("sha256")==null || !("\""+previous.get("sha256")+"\"").equals(expected))
                    throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"审计包已存在或已变更，请核对现有 SHA-256");
            }
            long used=bytes;
            for(String run:db.queryForList("SELECT run_id FROM observatory_run_account WHERE user_id=? AND run_id<>?",
                    String.class,account,id)){
                if(available(run))used+=Files.size(path(run));
            }
            if(used>quota || Files.getFileStore(root).getUsableSpace()<freeReserve)throw full();
            Files.move(temp,path(id),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return Map.of("runId",id,"uploaded",true,"bytes",bytes,"sha256",digest);
        }catch(OverlappingFileLockException conflict){throw busy();}
    }
    private static ResponseStatusException full(){
        return new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE,"账号审计包配额或存储空间不足");
    }
    private static ResponseStatusException busy(){
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"账号正在保存其他审计包，请重试");
    }
    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "审计 ZIP 上限为 100 MiB");
    }

    private void validate(Path file) throws IOException {
        var process = WorkerProcess.create(python, "-I", "tools/audit_zip.py", "check", file.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            if (!process.waitFor(120, TimeUnit.SECONDS))
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "审计包校验超时，请重试");
            if (process.exitValue() == 2)
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "审计 ZIP 无效，请核对格式、文件路径、凭据和展开上限");
            if (process.exitValue() != 0) throw new IOException("审计包校验器运行失败");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("审计包校验被中断", ex);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}

package moe.pentyum.evernight.agent.astro;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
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

    CodeAuditFiles(Environment env) {
        root = Path.of(env.getProperty("ASTRO_CODE_AUDIT_ROOT", "code_audit")).toAbsolutePath();
        python = env.getProperty("ASTRO_REPLAY_PYTHON", "/usr/bin/python3");
    }

    Path path(String runId) {
        return root.resolve(java.util.UUID.fromString(runId) + ".zip");
    }

    boolean available(String runId) {
        return Files.isRegularFile(path(runId), LinkOption.NOFOLLOW_LINKS);
    }

    Map<String, Object> save(String id, HttpServletRequest request) throws IOException, NoSuchAlgorithmException {
        if (request.getContentLengthLong() > MAX_BYTES) throw tooLarge();
        Files.createDirectories(root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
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
            Files.move(temp, path(id), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return Map.of("runId", id, "uploaded", true, "bytes", bytes, "sha256", HexFormat.of().formatHex(sha.digest()));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "审计 ZIP 上限为 100 MiB");
    }

    private void validate(Path file) throws IOException {
        var process = new ProcessBuilder(python, "-I", "tools/audit_zip.py", "check", file.toString())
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

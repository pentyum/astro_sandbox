package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardOpenOption;
import jakarta.servlet.http.HttpServletResponse;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class JournalApi {
    private final RunArchives archives;
    private final RunJournal journal;
    private final ReplayVideo video;
    private final CodeAuditFiles auditFiles;
    JournalApi(RunJournal journal,RunArchives archives,ReplayVideo video,CodeAuditFiles auditFiles){
        this.archives=archives;
        this.auditFiles=auditFiles;this.journal=journal;this.video=video;
    }
    @GetMapping(value="/archives",produces="text/html") ClassPathResource page(){return new ClassPathResource("pages/archives.html");}
    @GetMapping("/api/archives") Object archives(@RequestParam(defaultValue="all") String filter,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page,@RequestParam(required=false) Long userId,HttpServletRequest req){
        var user=Accounts.require(req);return archives.list(filter,q,page,user.admin()?userId:Long.valueOf(user.id()));
    }
    @GetMapping("/api/archives/{id}") Object archive(@PathVariable UUID id){
        var archive=archives.archive(id.toString());
        archive.put("hasCodeAudit", auditFiles.available(id.toString()));
        return archive;
    }
    @GetMapping("/api/archives/{id}/code-audit")
    void downloadWorkspace(@PathVariable UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        // Keep the size and bytes tied to the same ZIP even if the Agent replaces it mid-download.
        try (var channel = FileChannel.open(auditFiles.path(id.toString()), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("workspace-"+id+".zip").build().toString());
            response.setContentLengthLong(channel.size());
            if (!"HEAD".equals(request.getMethod())) Channels.newInputStream(channel).transferTo(response.getOutputStream());
        } catch (NoSuchFileException missing) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND,"本次运行尚未上传工作区代码");
        }
    }
    @GetMapping("/api/archives/{id}/frames/{step}") Object frame(@PathVariable UUID id,@PathVariable int step,
            @RequestParam(required=false) String ref){
        return ref==null?archives.frame(id.toString(),step):archives.frameTarget(id.toString(),step,ref);
    }
    @GetMapping("/api/archives/{id}/steps/{step}/response") Object reply(@PathVariable UUID id,@PathVariable int step){return journal.savedReply(id.toString(),step);}
    record Filing(boolean archived){}
    @PatchMapping("/api/archives/{id}") Filing file(@PathVariable UUID id,@RequestBody Filing value){journal.file(id.toString(),value.archived);return value;}
    @PatchMapping("/api/archives/{id}/identity")
    RunJournal.RunIdentity editIdentity(@PathVariable UUID id,@RequestBody RunJournal.RunIdentity changes){
        return journal.editIdentity(id.toString(),changes);
    }
    @GetMapping("/api/video-queue") Object videoQueue(HttpServletRequest req){return video.queueFor(Accounts.require(req));}
    @DeleteMapping("/api/video-queue/{task}") Object cancelVideo(@PathVariable UUID task,HttpServletRequest req){
        video.cancel(task,Accounts.require(req));return Map.of("accepted",true);
    }
    @GetMapping("/api/archives/{id}/video") Object videoStatus(@PathVariable UUID id,HttpServletRequest req){
        return video.status(id.toString()).forWeb(Accounts.require(req));
    }
    @PostMapping("/api/archives/{id}/video") Object generate(@PathVariable UUID id,@RequestParam(defaultValue="false") boolean regenerate,
            @RequestBody(required=false) ReplayVideo.Settings settings,HttpServletRequest req){var user=Accounts.require(req);return video.queue(id.toString(),regenerate,settings,user.id()).forWeb(user);}
    @GetMapping(value="/api/archives/{id}/movie",produces="video/mp4")
    ResponseEntity<Resource> movie(@PathVariable UUID id){
        return ResponseEntity.ok().header("Content-Disposition","inline; filename=\"observation-"+id+".mp4\"").body(new FileSystemResource(video.movie(id.toString())));
    }
}

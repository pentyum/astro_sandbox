package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import moe.pentyum.evernight.agent.media.VisualIdentityLibrary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
final class PortraitApi {
    static final String ROOT="/api/admin/visual-identities";
    private final VisualIdentityLibrary library;
    PortraitApi(VisualIdentityLibrary library){this.library=library;}
    record GroupChoice(String id,String label){}
    @GetMapping(value="/admin/visual-identities",produces="text/html")
    ClassPathResource page(){return new ClassPathResource("pages/visual-identities.html");}
    @GetMapping("/api/account/visual-groups")
    List<GroupChoice> choices() throws IOException {
        return library.catalog().groups().stream().map(g->new GroupChoice(g.id(),g.label())).toList();
    }
    @GetMapping(ROOT) VisualIdentityLibrary.Catalog catalog() throws IOException{return library.catalog();}
    @PostMapping(ROOT+"/groups") void create(@RequestBody GroupChoice group) throws IOException{library.create(group.id(),group.label());}
    @PutMapping(value=ROOT+"/{group}/{model}",consumes="image/png")
    void upload(@PathVariable String group,@PathVariable String model,HttpServletRequest req) throws IOException{
        library.upload(group,model,req.getInputStream().readNBytes(8_000_001));
    }
    @DeleteMapping(ROOT+"/{group}/{model}")
    void remove(@PathVariable String group,@PathVariable String model) throws IOException{library.remove(group,model);}
    @GetMapping(ROOT+"/{group}/{model}")
    ResponseEntity<Resource> image(@PathVariable String group,@PathVariable String model){
        var asset=library.image(VisualIdentityLibrary.qualified(group,model));
        if(!asset.exists())return ResponseEntity.notFound().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaTypeFactory.getMediaType(asset).orElse(MediaType.IMAGE_PNG)).body(asset);
    }
}

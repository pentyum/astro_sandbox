package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.interaction.SpectatorStream;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
final class LiveFeed {
    record Update(String run,RunProtocol.Event event){}
    private final SpectatorStream<String> spectators=new SpectatorStream<>(()->new SseEmitter(300_000L),32,256,15_000);
    private final JsonMapper json;
    LiveFeed(JsonMapper json){this.json=json;}
    ObjectNode visible(RunProtocol.Event event){
        ObjectNode view=json.valueToTree(event);view.remove("sourceIp");return view;
    }
    @TransactionalEventListener
    void committed(Update update){
        var event=update.event();
        spectators.send(update.run(),"step",visible(event),event.type().equals("final")||event.type().equals("game_end"));
    }
    SseEmitter subscribe(String id,java.util.function.BooleanSupplier authorized){
        try{return spectators.connect(id,authorized,"connected","live");}
        catch(RejectedExecutionException e){
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"直播连接已满，请稍后重试");
        }
    }
    @jakarta.annotation.PreDestroy void close(){spectators.close();}
}

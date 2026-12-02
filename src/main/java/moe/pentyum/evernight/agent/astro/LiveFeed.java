package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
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
    record Update(String run,RunJournal.Event event){}
    private record Subscription(String run,ArrayBlockingQueue<Update> queue,SseEmitter emitter){}
    private final CopyOnWriteArrayList<Subscription> clients=new CopyOnWriteArrayList<>();
    private final Semaphore capacity=new Semaphore(256);
    private final JsonMapper json;
    LiveFeed(JsonMapper json){this.json=json;}
    ObjectNode visible(RunJournal.Event event){
        ObjectNode view=json.valueToTree(event);view.remove("sourceIp");return view;
    }
    @TransactionalEventListener
    void committed(Update update){
        for(var c:clients)if(c.run.equals(update.run)&&!c.queue.offer(update))c.emitter.complete();
    }
    SseEmitter subscribe(String id,java.util.function.BooleanSupplier authorized){
        if(!capacity.tryAcquire())throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"直播连接已满，请稍后重试");
        var emitter=new SseEmitter(300_000L);
        var c=new Subscription(id,new ArrayBlockingQueue<>(32),emitter);clients.add(c);
        Runnable close=()->{if(clients.remove(c))capacity.release();};
        emitter.onTimeout(close);emitter.onCompletion(close);emitter.onError(error->close.run());
        Thread.startVirtualThread(()->{
            try{
                if(authorized.getAsBoolean())emitter.send(SseEmitter.event().name("connected").data("live"));
                while(clients.contains(c)&&authorized.getAsBoolean()){
                    Update u=c.queue.poll(15,TimeUnit.SECONDS);
                    if(!authorized.getAsBoolean())break;
                    if(u==null)emitter.send(SseEmitter.event().comment("live"));
                    else{
                        emitter.send(SseEmitter.event().name("step").data(visible(u.event)));
                        if(u.event.type().equals("final")||u.event.type().equals("game_end"))break;
                    }
                }
                emitter.complete();
            }catch(IOException|IllegalStateException disconnected){emitter.completeWithError(disconnected);}
            catch(InterruptedException stopped){Thread.currentThread().interrupt();emitter.complete();}
            finally{close.run();}
        });
        return emitter;
    }
}

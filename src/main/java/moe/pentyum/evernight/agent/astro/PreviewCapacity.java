package moe.pentyum.evernight.agent.astro;

import java.util.concurrent.*;
import java.util.function.Supplier;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class PreviewCapacity {
    private final Semaphore slots;
    private final ConcurrentMap<Field,CompletableFuture<Sky.Snapshot>> pending=new ConcurrentHashMap<>();
    record Field(long world,String station,double t,double lat,double lon,double limit){}

    PreviewCapacity(Environment env){
        int workers=env.getProperty("ASTRO_PREVIEW_WORKERS",Integer.class,2);
        if(workers<1)throw new IllegalArgumentException("ASTRO_PREVIEW_WORKERS 须为正数");
        slots=new Semaphore(workers);
    }
    <T> T compute(Supplier<T> work){
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"星空预览繁忙，请稍后重试");
        try{return work.get();}finally{slots.release();}
    }
    // Share only deterministic sky geometry, never a visitor's shuffle or measurement noise.
    Sky.Snapshot field(Field key,Supplier<Sky.Snapshot> work){
        var promise=new CompletableFuture<Sky.Snapshot>();
        var flight=pending.putIfAbsent(key,promise);
        if(flight!=null){
            try{return flight.join();}
            catch(CompletionException e){
                if(e.getCause() instanceof RuntimeException failure)throw failure;
                throw e;
            }
        }
        try{
            var result=compute(work);
            promise.complete(result);
            return result;
        }catch(Throwable failure){
            promise.completeExceptionally(failure);
            throw failure;
        }finally{pending.remove(key,promise);}
    }
}

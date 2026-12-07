package moe.pentyum.evernight.agent.astro;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Coalesce contention before taking a database connection. Only active run IDs are retained. */
final class RunSubmissionLocks {
    private static final class Slot { int users; }
    private final Map<String,Slot> active=new HashMap<>();

    private final Semaphore exposures;
    RunSubmissionLocks(int parallelExposures){
        if(parallelExposures<1)throw new IllegalArgumentException("ASTRO_EXPOSURE_WORKERS 须为正数");
        exposures=new Semaphore(parallelExposures,true);
    }

    <T> T withRun(String id,boolean observation,Supplier<T> work){
        Slot slot;
        synchronized(active){
            slot=active.computeIfAbsent(id,unused->new Slot());
            slot.users++;
        }
        try{
            synchronized(slot){
                if(!observation)return work.get();
                try{exposures.acquire();}
                catch(InterruptedException interrupted){
                    Thread.currentThread().interrupt();
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"等待曝光计算已被中断",interrupted);
                }
                try{return work.get();}finally{exposures.release();}
            }
        }finally{
            synchronized(active){
                if(--slot.users==0)active.remove(id);
            }
        }
    }
}

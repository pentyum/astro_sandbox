package moe.pentyum.evernight.agent.astro;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Coalesce contention before taking a database connection. Only active run IDs are retained. */
final class RunSubmissionLocks {
    private static final class Slot {
        final ReentrantLock lock=new ReentrantLock(true);
        int users;
    }
    private final long waitSeconds;
    static final class Busy extends ResponseStatusException {
        Busy(){super(HttpStatus.SERVICE_UNAVAILABLE,"提交排队超时，请沿用原幂等键重试");}
    }
    private final Map<String,Slot> active=new HashMap<>();

    private final Semaphore exposures;
    RunSubmissionLocks(int parallelExposures,long waitSeconds){
        if(waitSeconds<1)throw new IllegalArgumentException("ASTRO_SUBMISSION_WAIT_SECONDS 须为正数");
        this.waitSeconds=waitSeconds;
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
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(waitSeconds);
            if(!slot.lock.tryLock(waitSeconds,TimeUnit.SECONDS))throw new Busy();
            try{
                if(!observation)return work.get();
                if(!exposures.tryAcquire(deadline-System.nanoTime(),TimeUnit.NANOSECONDS))throw new Busy();
                try{return work.get();}finally{exposures.release();}
            }finally{slot.lock.unlock();}
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"等待曝光计算已被中断",interrupted);
        }finally{
            synchronized(active){
                if(--slot.users==0)active.remove(id);
            }
        }
    }
}

package moe.pentyum.evernight.agent.astro;

import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class LoginAttempts {
    private static final long WINDOW=TimeUnit.MINUTES.toNanos(1);
    private final Map<String,Integer> sources=new HashMap<>(),names=new HashMap<>();
    private final Semaphore verifiers=new Semaphore(4);
    private long windowStart=System.nanoTime();

    private static ResponseStatusException limited(){
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"登录尝试过于频繁，请稍后重试");
    }

    private synchronized void reserve(String address,String username){
        long now=System.nanoTime();
        if(now-windowStart>=WINDOW){
            sources.clear();names.clear();windowStart=now;
        }
        String name=username.length()<=64?username.toLowerCase(Locale.ROOT):"";
        int fromSource=sources.getOrDefault(address,0),forName=names.getOrDefault(name,0);
        if(fromSource>=60 || forName>=12 || (fromSource==0 && sources.size()>=8192) || (forName==0 && names.size()>=8192))
            throw limited();
        sources.put(address,fromSource+1);names.put(name,forName+1);
    }

    <T> T verify(String address,String username,Supplier<T> check){
        if(!verifiers.tryAcquire())throw limited();
        try{
            reserve(address,username);
            return check.get();
        }finally{verifiers.release();}
    }
}

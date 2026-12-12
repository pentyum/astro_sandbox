package moe.pentyum.evernight.agent.astro;

import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Subscribe before reading the snapshot. Only committed changes wake a room. */
final class RoomChanges {
    private final Map<String,Set<Subscription>> listeners=new HashMap<>();

    final class Subscription implements AutoCloseable {
        private final String room;
        private final CountDownLatch signal=new CountDownLatch(1);

        private Subscription(String room){this.room=room;}

        boolean await(long nanos)throws InterruptedException{
            return signal.await(nanos,TimeUnit.NANOSECONDS);
        }
        @Override public void close(){
            synchronized(listeners){
                var waiting=listeners.get(room);
                if(waiting!=null && waiting.remove(this) && waiting.isEmpty())listeners.remove(room);
            }
        }
    }
    Subscription subscribe(String room){
        var waiter=new Subscription(room);
        synchronized(listeners){listeners.computeIfAbsent(room,k->new HashSet<>()).add(waiter);}
        return waiter;
    }
    void onCommit(String room){
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){
                Set<Subscription> waiting;
                synchronized(listeners){waiting=listeners.remove(room);}
                if(waiting!=null)waiting.forEach(w->w.signal.countDown());
            }
        });
    }
}

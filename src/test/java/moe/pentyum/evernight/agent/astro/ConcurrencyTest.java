package moe.pentyum.evernight.agent.astro;

import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.junit.jupiter.api.Assertions.*;

class ConcurrencyTest {
    @Test void waitingForAnExposureDoesNotBlockNotesOrLeakSlots()throws Exception{
        var locks=new RunSubmissionLocks(1,1);
        var running=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var first=pool.submit(()->locks.withRun("a",true,()->{
                running.countDown();
                try{release.await(15,TimeUnit.SECONDS);}catch(InterruptedException e){throw new AssertionError(e);}
                return 1;
            }));
            try{
                assertTrue(running.await(5,TimeUnit.SECONDS));
                var waiting=pool.submit(()->locks.withRun("b",true,()->2));
                assertEquals("ok",locks.withRun("c",false,()->"ok"));
                var failed=assertThrows(ExecutionException.class,()->waiting.get(5,TimeUnit.SECONDS));
                assertInstanceOf(RunSubmissionLocks.Busy.class,failed.getCause());
            }finally{release.countDown();}
            assertEquals(1,first.get());
            assertThrows(IllegalStateException.class,()->locks.withRun("a",true,()->{throw new IllegalStateException();}));
            assertEquals(3,locks.withRun("b",true,()->3).intValue());
        }
    }
    @Test void roomSignalsAreScopedAndFireOnlyAfterCommit()throws Exception{
        var changes=new RoomChanges();
        try(var a=changes.subscribe("A");var b=changes.subscribe("B")){
            TransactionSynchronizationManager.initSynchronization();
            try{
                changes.onCommit("A");
                assertFalse(a.await(1));
                TransactionSynchronizationManager.getSynchronizations().getFirst().afterCommit();
                assertTrue(a.await(1));
                assertFalse(b.await(1));
            }finally{TransactionSynchronizationManager.clearSynchronization();}
        }
    }
    @Test void workerEnvironmentDoesNotInheritServiceSecrets(){
        var env=WorkerProcess.create("python3").environment();
        assertFalse(env.containsKey("ASTRO_DB_PASSWORD"));
        assertFalse(env.containsKey("VOLCENGINE_TTS_API_KEY"));
        assertFalse(env.containsKey("ASTRO_API_KEY"));
    }
}

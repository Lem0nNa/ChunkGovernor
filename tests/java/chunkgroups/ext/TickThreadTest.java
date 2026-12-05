package chunkgroups.ext;

import org.junit.jupiter.api.Test;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickThreadTest {
    @Test
    void foreignThreadCannotEnterSharedHookAndDoesNotBlockOwner() throws Exception {
        TickThread.reset();
        Thread owner = Thread.currentThread();
        FutureTask<Boolean> worker = new FutureTask<>(() -> TickThread.SCHEDULED_CALLBACK.allows(owner));
        try {
            assertTrue(TickThread.SCHEDULED_CALLBACK.allows(owner));
            new Thread(worker, "cost-test-worker").start();
            assertFalse(worker.get(5, TimeUnit.SECONDS));
            assertTrue(TickThread.SCHEDULED_CALLBACK.allows(owner));
            assertTrue(TickThread.summary().contains(
                    "tickThread=[SCHEDULED_CALLBACK] workerSkipped=[SCHEDULED_CALLBACK]"));
        } finally {
            TickThread.reset();
        }
    }
}

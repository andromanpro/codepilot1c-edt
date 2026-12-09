package com.codepilot1c.core.edt.ql;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.CancellationToken;

public class QlWorkbenchDispatchTest {
    @Test
    public void cancellingWhileQueuedUnblocksTheWaiterAndSkipsLateAnalysis() throws Exception {
        var queue = new ArrayBlockingQueue<Runnable>(1);
        var cancellation = new CancellationSource();
        var analyses = new AtomicInteger();
        var waiter = CompletableFuture.supplyAsync(
                () -> QlValidationService.awaitDispatch(queue::add, analyses::incrementAndGet, cancellation));
        try {
            Runnable queued = queue.poll(3, TimeUnit.SECONDS);
            assertNotNull(queued);
            cancellation.cancel();
            assertThrows(CancellationException.class,
                    () -> {
                        try {
                            waiter.orTimeout(3, TimeUnit.SECONDS).join();
                        } catch (CompletionException error) {
                            if (error.getCause() instanceof CancellationException cause) throw cause;
                            throw error;
                        }
                    });
            queued.run();
            assertEquals(0, analyses.get());
            assertEquals(Integer.valueOf(1),
                    QlValidationService.awaitDispatch(Runnable::run, analyses::incrementAndGet, CancellationToken.none()));
        } finally {
            cancellation.cancel();
        }
    }
}

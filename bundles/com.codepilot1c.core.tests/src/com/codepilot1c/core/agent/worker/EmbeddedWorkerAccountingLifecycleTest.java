/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.CompletionAccounting;
import com.codepilot1c.runtime.provider.ProviderStreamEvent;
import com.google.gson.JsonObject;

public class EmbeddedWorkerAccountingLifecycleTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void cancellationRetainsLateModelAccountingBeforeClosingItsSession() throws Exception {
        assertLateSettlement(false);
    }

    @Test public void timeoutRetainsLateModelAccountingBeforeClosingItsSession() throws Exception {
        assertLateSettlement(true);
    }

    private void assertLateSettlement(boolean timeout) throws Exception {
        var fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        LateModel model = new LateModel();
        AtomicInteger closed = new AtomicInteger();
        JsonObject specification = fixture.spec("late-model");
        if (timeout) specification.addProperty("timeout_ms", 100);
        WorkerBackend.Run run = fixture.backend(model, closed).start("late-model", specification, null);
        assertTrue(model.started.await(3, TimeUnit.SECONDS));
        if (!timeout) run.cancel();
        assertTrue(model.cancelled.await(3, TimeUnit.SECONDS));
        assertFalse("The actual model request still owns the session", run.result().isDone());
        assertThrows(java.util.concurrent.TimeoutException.class, () -> run.result().get(150, TimeUnit.MILLISECONDS));
        assertEquals(0, closed.get());
        model.accounting.accept(new CompletionAccounting("gen-late", "resolved-model", "stop",
                Optional.of(new ProviderStreamEvent.Usage(10, 2, 12)), Optional.of(new BigDecimal("0.001")), false, false));
        model.completion.complete(AgentMessage.Assistant.text("Late provider response"));
        JsonObject result = run.result().get(3, TimeUnit.SECONDS);
        assertEquals(timeout ? "TIMED_OUT" : "CANCELLED", result.get("status").getAsString());
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertTrue(metrics.get("durations_complete").getAsBoolean());
        assertEquals(1, metrics.get("model_settled_calls").getAsInt());
        assertEquals("reported", metrics.get("usage_status").getAsString());
        assertEquals("reported", metrics.get("cost_status").getAsString());
        assertEquals(12, metrics.getAsJsonObject("usage").get("total_tokens").getAsInt());
        assertEquals(1, closed.get());
    }

    private static final class LateModel implements AgentModel {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch cancelled = new CountDownLatch(1);
        final CompletableFuture<AgentMessage.Assistant> completion = new CompletableFuture<>();
        Consumer<CompletionAccounting> accounting;

        @Override public CompletionStage<AgentMessage.Assistant> complete(Request request, CancellationToken token) {
            throw new AssertionError("Observed completion is required");
        }

        @Override public CompletionStage<AgentMessage.Assistant> completeObserved(Request request, CancellationToken token,
                Consumer<CompletionAccounting> observer) {
            accounting = observer;
            token.onCancel(cancelled::countDown);
            started.countDown();
            return completion;
        }
    }
}

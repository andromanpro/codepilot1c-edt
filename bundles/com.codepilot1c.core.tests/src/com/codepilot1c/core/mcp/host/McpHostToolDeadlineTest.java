package com.codepilot1c.core.mcp.host;

import static org.junit.Assert.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolRegistry;
import com.codepilot1c.core.model.ToolCall;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.CancellationSource;

public class McpHostToolDeadlineTest {
    @Test public void exactDispatchPassesTheCallerCancellationTokenToTheTool() throws Exception {
        ToolRegistry registry = ToolRegistry.createDetached();
        AtomicReference<CancellationToken> observed = new AtomicReference<>();
        ITool tool = new ITool() {
            @Override public String getName() { return "deadline_probe"; }
            @Override public String getDescription() { return "Synthetic cancellation probe"; }
            @Override public String getParameterSchema() { return "{\"type\":\"object\"}"; }
            @Override public CompletableFuture<ToolResult> execute(Map<String, Object> parameters) {
                throw new AssertionError("Caller cancellation was lost");
            }
            @Override public CompletableFuture<ToolResult> execute(Map<String, Object> parameters,
                    ToolExecutionContext context, CancellationToken cancellation) {
                observed.set(cancellation);
                return CompletableFuture.completedFuture(ToolResult.success("done"));
            }
        };
        registry.register(tool);
        CancellationSource cancellation = new CancellationSource();
        var dispatched = registry.getExecutionService().executeIfCurrent(new ToolCall("test", tool.getName(), null),
                Map.of(), null, null, ToolExecutionContext.unscoped(), registry.resolveTool(tool.getName()), cancellation);
        assertTrue(dispatched.orElseThrow().get().isSuccess());
        assertSame(cancellation, observed.get());
    }

    @Test public void nativeTimeoutIsLongerThanTheRequestedExecutionAndCleanup() {
        assertEquals(390L, McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", Map.of("timeout_s", 180)));
        assertEquals(630L, McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", Map.of()));
        assertEquals(120L, McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", Map.of("timeout_s", 1)));
    }

    @Test public void snippetUsesTheSamePinnedDeadlineAsTheNativeRunner() {
        var arguments = Map.<String, Object>of("timeout_s", 380, "expected_delivery", Map.of());
        assertEquals(McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", arguments),
                McpHostRequestRouter.toolTimeoutSeconds("run_bsl_snippet", arguments));
        assertTrue(McpHostRequestRouter.toolTimeoutSeconds("run_bsl_snippet", arguments) > 380);
    }

    @Test public void pinnedNativeTimeoutIncludesBothConfiguredSourceCaptures() {
        long captureMillis = com.codepilot1c.core.edt.development.SourceReceipt.budget().captureTimeoutMs();
        long captureSeconds = (captureMillis + 999L) / 1000L;
        assertEquals(Math.max(120L, 1L + 2L * captureSeconds + 30L),
                McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", Map.of("timeout_s", 1,
                        "expected_delivery", Map.of("target_binding", "b".repeat(64),
                                "generation_id", "generation-one", "source_sha256", "a".repeat(64)))));
    }

    @Test public void largeNativeTimeoutDoesNotOverflowAndInvalidArgumentsReachTheTool() {
        assertEquals(2L * Integer.MAX_VALUE + 30L,
                McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", Map.of("timeout_s", Integer.MAX_VALUE)));
        assertEquals(120L, McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", Map.of("timeout_s", new BigDecimal("1.5"))));
        assertEquals(120L, McpHostRequestRouter.toolTimeoutSeconds("run_yaxunit_tests", Map.of("timeout_s", "180")));
    }

    @Test public void existingToolBudgetsRemainAvailable() {
        assertEquals(3600L, McpHostRequestRouter.toolTimeoutSeconds("qa_run", Map.of()));
        assertEquals(120L, McpHostRequestRouter.toolTimeoutSeconds("read_file", Map.of()));
    }

    @Test public void sourceCheckpointUsesItsConfiguredOwnerDeadline() {
        long captureMillis = com.codepilot1c.core.edt.development.SourceReceipt.budget().captureTimeoutMs();
        assertEquals(Math.max(120L, (captureMillis + 999L) / 1000L + 30L),
                McpHostRequestRouter.toolTimeoutSeconds("edt_infobase_state",
                        Map.of("delivery_identity", true, "source_receipt", true)));
        assertEquals(120L, McpHostRequestRouter.toolTimeoutSeconds("edt_infobase_state",
                Map.of("delivery_identity", true)));
        assertEquals(120L, McpHostRequestRouter.toolTimeoutSeconds("edt_infobase_state",
                Map.of("delivery_identity", false, "source_receipt", true)));
    }

    @Test public void completedOperationReturnsTheOriginalResultWithoutCancellation() throws Exception {
        ToolResult result = ToolResult.success("original");
        CancellationSource cancellation = new CancellationSource();
        assertSame(result, McpHostRequestRouter.awaitTool(CompletableFuture.completedFuture(result), cancellation, 120));
        assertFalse(cancellation.isCancelled());
    }

    @Test public void deadlineCancelsCooperativelyAndWaitsForTheRealCleanupResult() throws Exception {
        CancellationSource cancellation = new CancellationSource();
        TimeoutFirstFuture operation = new TimeoutFirstFuture();
        ToolResult stopped = ToolResult.failure("PROCESS_CANCELLED after owned cleanup");
        cancellation.onCancel(() -> operation.complete(stopped));
        assertSame(stopped, McpHostRequestRouter.awaitTool(operation, cancellation, 390));
        assertTrue(cancellation.isCancelled());
        assertFalse(operation.isCompletedExceptionally());
        assertEquals(2, operation.waits);
        assertEquals(15L, operation.lastSeconds);
    }

    @Test public void unconfirmedCleanupKeepsTheOriginalOperationObservable() {
        CancellationSource cancellation = new CancellationSource();
        CompletableFuture<ToolResult> operation = new CompletableFuture<>() {
            @Override public ToolResult get(long timeout, TimeUnit unit) throws TimeoutException {
                throw new TimeoutException("still running");
            }
        };
        assertThrows(TimeoutException.class, () -> McpHostRequestRouter.awaitTool(operation, cancellation, 120));
        assertTrue(cancellation.isCancelled());
        assertFalse(operation.isDone());
        assertTrue(operation.complete(ToolResult.failure("late owned cleanup")));
    }

    @Test public void interruptedRequestCancelsTheToolAndRestoresTheInterrupt() {
        CancellationSource cancellation = new CancellationSource();
        CompletableFuture<ToolResult> operation = new CompletableFuture<>() {
            @Override public ToolResult get(long timeout, TimeUnit unit) throws InterruptedException {
                throw new InterruptedException("request interrupted");
            }
        };
        try {
            assertThrows(InterruptedException.class, () -> McpHostRequestRouter.awaitTool(operation, cancellation, 120));
            assertTrue(cancellation.isCancelled());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static final class TimeoutFirstFuture extends CompletableFuture<ToolResult> {
        private int waits;
        private long lastSeconds;

        @Override public ToolResult get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            waits++;
            lastSeconds = unit.toSeconds(timeout);
            if (waits == 1) throw new TimeoutException("request deadline");
            return super.get(timeout, unit);
        }
    }
}

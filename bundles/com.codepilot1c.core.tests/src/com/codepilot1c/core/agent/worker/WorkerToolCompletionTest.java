// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.JsonObject;

public class WorkerToolCompletionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void modelCancellationCannotAuthorizeStateVerificationBeforeTheActualToolCompletes() throws Exception {
        var fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        CompletableFuture<ToolResult> actual = new CompletableFuture<>();
        fixture.action = arguments -> actual;
        var tools = fixture.tools(fixture.spec("scoped-operation"), ignored -> { });
        AtomicReference<CompletableFuture<?>> model = new AtomicReference<>();
        AtomicBoolean started = new AtomicBoolean();
        CompletableFuture<JsonObject> terminal = new CompletableFuture<>();
        WorkerBackend backend = (id, spec, checkpoint) -> {
            started.set(true);
            return new WorkerBackend.Run() {
                @Override public CompletableFuture<JsonObject> result() { return terminal; }
                @Override public void cancel() {
                    model.get().cancel(true);
                    JsonObject result = new JsonObject(); result.addProperty("status", "CANCELLED");
                    terminal.complete(result);
                }
            };
        };
        try (WorkerService service = new WorkerService(temporary.newFolder("completion-store").toPath(), fixture.root, backend)) {
            String id = service.submit(fixture.spec("completion-job")).get("job_id").getAsString();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!started.get() && System.nanoTime() < deadline) Thread.sleep(5);
            assertTrue(started.get());
            JsonObject edit = new JsonObject(); edit.addProperty("path", "src/Module.bsl");
            edit.addProperty("old_text", "original"); edit.addProperty("new_text", "edited");
            model.set(tools.execute("edit_file", edit, CancellationToken.none()).toCompletableFuture());
            service.cancel(id);
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!"CANCELLED".equals(service.status(id, false).get("status").getAsString()) && System.nanoTime() < deadline) Thread.sleep(5);
            assertEquals("CANCELLED", service.status(id, false).get("status").getAsString());
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "changes_required");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 0);
            audit.addProperty("state_verified", true);
            try {
                assertThrows(IllegalStateException.class, () -> service.recordAudit(id, audit));
                assertEquals(1, service.status(id, false).get("host_tool_operations_pending").getAsInt());
                assertTrue(tools.verification().get("requires_state_verification").getAsBoolean());
            } finally {
                actual.complete(ToolResult.success("Native operation really finished"));
            }
            service.recordAudit(id, audit);
            assertEquals(0, service.status(id, false).get("host_tool_operations_pending").getAsInt());
            assertFalse(service.status(id, false).get("requires_state_verification").getAsBoolean());
            assertTrue(service.checkpoint(() -> { }).get("saved").getAsBoolean());
        } finally {
            actual.complete(ToolResult.success("Release the synthetic operation"));
        }
    }

    @Test public void successfulCompletionReleasesTheLeaseBeforeItsCallerIsWoken() throws Exception {
        var fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        CompletableFuture<ToolResult> actual = new CompletableFuture<>();
        fixture.action = arguments -> actual;
        var tools = fixture.tools(fixture.spec("completion-order"), ignored -> { });
        JsonObject edit = new JsonObject();
        edit.addProperty("path", "src/Module.bsl");
        edit.addProperty("old_text", "original"); edit.addProperty("new_text", "edited");
        var response = tools.execute("edit_file", edit, CancellationToken.none()).toCompletableFuture();
        AtomicBoolean pendingWhenAwoken = new AtomicBoolean();
        var observed = response.thenRun(() -> pendingWhenAwoken.set(tools.verification().has("tool_operations_pending")));
        actual.complete(ToolResult.success("Completed"));
        observed.get(3, TimeUnit.SECONDS);
        assertFalse("A completed normal call must not enter quarantine", pendingWhenAwoken.get());
    }
}

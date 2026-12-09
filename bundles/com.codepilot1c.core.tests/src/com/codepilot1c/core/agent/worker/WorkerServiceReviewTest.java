/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Independent regression cases for durable quarantine and shutdown cleanup. */
public class WorkerServiceReviewTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void explicitCancellationQuarantinesUnresponsiveBackendWithinItsOwnGrace() throws Exception {
        Fixture fixture = fixture();
        fixture.backend.confirmCancellation = false;
        String id;
        try (WorkerService service = new WorkerService(fixture.store, fixture.projects, fixture.backend, 50)) {
            JsonObject specification = fixture.spec("unresponsive-explicit-cancel");
            specification.addProperty("timeout_ms", 3_600_000);
            id = service.submit(specification).get("job_id").getAsString();
            await(() -> fixture.backend.run != null);
            service.cancel(id);
            await(() -> "CANCELLED".equals(service.status(id, true).get("status").getAsString()));
            JsonObject evidence = service.status(id, true);
            assertEquals("backend_stop_unconfirmed", evidence.getAsJsonObject("result").get("error_code").getAsString());
            assertTrue(evidence.get("worker_requires_verification").getAsBoolean());
            assertFalse(evidence.has("timeout_exceeded"));
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("blocked-by-explicit-cancel")));
            fixture.backend.run.result.complete(terminal("COMPLETED"));
            Thread.sleep(100);
            assertEquals("CANCELLED", service.status(id, false).get("status").getAsString());
        }
        try (WorkerService reopened = fixture.open()) {
            assertTrue(reopened.status(id, false).get("worker_requires_verification").getAsBoolean());
            assertThrows(IllegalStateException.class, () -> reopened.submit(fixture.spec("blocked-after-cancel-restart")));
        }
    }

    @Test public void backendExecutionFailureKeepsVerificationGuardAfterRestart() throws Exception {
        Fixture fixture = fixture();
        String id;
        try (WorkerService service = fixture.open()) {
            id = service.submit(fixture.spec("failed-run")).get("job_id").getAsString();
            await(() -> fixture.backend.run != null);
            fixture.backend.run.result.completeExceptionally(new IllegalStateException("execution result unavailable"));
            await(() -> "FAILED".equals(service.status(id, false).get("status").getAsString()));
            assertTrue(service.status(id, false).get("worker_requires_verification").getAsBoolean());
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("blocked-before-restart")));
        }
        try (WorkerService reopened = fixture.open()) {
            assertTrue("A restart must retain the uncertainty from a backend execution failure",
                    reopened.status(id, false).get("worker_requires_verification").getAsBoolean());
            assertThrows(IllegalStateException.class, () -> reopened.submit(fixture.spec("blocked-after-restart")));
        }
    }

    @Test public void closeCancelsAndReleasesStoreWhenInputBecomesDirectory() throws Exception {
        Fixture fixture = fixture();
        WorkerService service = fixture.open();
        String id = service.submit(fixture.spec("invalid-input-on-close")).get("job_id").getAsString();
        await(() -> fixture.backend.run != null);
        Path input = fixture.project.resolve("Module.bsl");
        Files.delete(input);
        Files.createDirectory(input);
        try {
            service.close();
            assertTrue("Snapshot failure must not skip cancellation", fixture.backend.run.cancelled);
        } finally {
            Files.delete(input);
            Files.writeString(input, "initial");
            fixture.backend.run.result.complete(terminal("CANCELLED"));
        }
        try (WorkerService reopened = fixture.open()) {
            JsonObject evidence = reopened.status(id, true);
            assertEquals("INTERRUPTED", evidence.get("status").getAsString());
            assertEquals("unavailable", evidence.get("input_snapshot_status").getAsString());
            assertTrue(evidence.get("worker_requires_verification").getAsBoolean());
            assertThrows(IllegalStateException.class, () -> reopened.submit(fixture.spec("blocked")));
        }
    }

    @Test public void backendCancellationKeepsVerificationGuardAfterRestart() throws Exception {
        Fixture fixture = fixture();
        String id;
        try (WorkerService service = fixture.open()) {
            id = service.submit(fixture.spec("backend-cancelled")).get("job_id").getAsString();
            await(() -> fixture.backend.run != null);
            fixture.backend.run.result.complete(terminal("CANCELLED"));
            await(() -> "CANCELLED".equals(service.status(id, false).get("status").getAsString()));
            assertFalse("This case covers cancellation initiated by the backend",
                    service.status(id, false).has("cancel_requested"));
            assertTrue(service.status(id, false).get("requires_state_verification").getAsBoolean());
        }
        try (WorkerService reopened = fixture.open()) {
            assertTrue(reopened.status(id, false).get("worker_requires_verification").getAsBoolean());
            assertThrows(IllegalStateException.class, () -> reopened.submit(fixture.spec("blocked-after-cancel")));
        }
    }

    private Fixture fixture() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path projects = Files.createDirectories(root.resolve("projects"));
        Path project = Files.createDirectories(projects.resolve("WorkerPilot"));
        Files.writeString(project.resolve("Module.bsl"), "initial");
        return new Fixture(root.resolve("store"), projects, project, new Backend());
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue("Worker condition was not reached", condition.getAsBoolean());
    }

    private static JsonObject terminal(String state) {
        JsonObject result = new JsonObject();
        result.addProperty("status", state);
        return result;
    }

    private record Fixture(Path store, Path projects, Path project, Backend backend) {
        WorkerService open() throws Exception { return new WorkerService(store, projects, backend); }

        JsonObject spec(String request) {
            JsonObject result = new JsonObject();
            result.addProperty("request_id", request);
            result.addProperty("task", "Modify the isolated fixture");
            result.addProperty("project_path", project.toString());
            result.addProperty("profile", "code");
            result.addProperty("provider_id", "fake-provider");
            result.addProperty("model", "fake-model");
            result.addProperty("max_steps", 3);
            result.addProperty("timeout_ms", 5000);
            result.addProperty("experiment_arm", "review-fixture");
            JsonArray tools = new JsonArray();
            tools.add("write_file");
            result.add("allowed_tools", tools);
            JsonArray inputs = new JsonArray();
            inputs.add("Module.bsl");
            result.add("input_files", inputs);
            return result;
        }
    }

    private static final class Backend implements WorkerBackend {
        volatile PendingRun run;
        boolean confirmCancellation = true;
        @Override public Run start(String jobId, JsonObject spec, Consumer<JsonObject> checkpoint) {
            run = new PendingRun(confirmCancellation);
            return run;
        }
    }

    private static final class PendingRun implements WorkerBackend.Run {
        final CompletableFuture<JsonObject> result = new CompletableFuture<>();
        final boolean confirmCancellation;
        volatile boolean cancelled;
        PendingRun(boolean confirmCancellation) { this.confirmCancellation = confirmCancellation; }
        @Override public CompletableFuture<JsonObject> result() { return result; }
        @Override public void cancel() {
            cancelled = true;
            if (confirmCancellation) result.complete(terminal("CANCELLED"));
        }
    }
}

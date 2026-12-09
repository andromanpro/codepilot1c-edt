/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.mcp.host.McpHostConfig;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.JobScopedMcpToolRuntime;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ExternalWorkerBackendTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void dshProfileKeepsFacadeAuthorityAndReportsTheValidatedControllerSource() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        fixture.profile.dshProfile();
        fixture.specification.addProperty("model", "glm-5.3-flash");
        FakeController controller = new FakeController(true);
        JsonObject result = fixture.backend((command, directory, stdout, stderr) -> {
            JsonObject bootstrap = bootstrap(command);
            JsonObject profile = bootstrap.getAsJsonObject("controller");
            assertEquals("dsh", profile.get("kind").getAsString());
            assertEquals("direct", profile.get("network_route").getAsString());
            assertEquals("subscription", profile.get("billing").getAsString());
            assertFalse(profile.has("api_key"));
            fixture.registry.finalizeAttempt(access(fixture.registry, bootstrap), finalization(bootstrap));
            controller.exited = true;
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
        assertEquals("COMPLETED", result.get("status").getAsString());
        assertEquals("dsh", result.getAsJsonObject("execution_info").get("provider_source").getAsString());
        assertEquals(0, fixture.project.dispatches.get());
    }

    @Test public void runtimeProfilePreservesFacadeBootstrapAndReportsRuntimeSource() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        fixture.profile.runtimeProfile();
        fixture.specification.addProperty("model", "deepseek/deepseek-v4.1-flash");
        FakeController controller = new FakeController(true);
        JsonObject result = fixture.backend((command, directory, stdout, stderr) -> {
            assertTrue(command.contains("worker"));
            assertTrue(command.contains("-jar"));
            JsonObject bootstrap = bootstrap(command);
            assertEquals(1, bootstrap.get("schema_version").getAsInt());
            assertEquals("runtime-agent", bootstrap.getAsJsonObject("controller").get("kind").getAsString());
            assertFalse(bootstrap.getAsJsonObject("controller").has("api_key"));
            fixture.registry.finalizeAttempt(access(fixture.registry, bootstrap), finalization(bootstrap));
            controller.exited = true;
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
        assertEquals("COMPLETED", result.get("status").getAsString());
        assertEquals("runtime", result.getAsJsonObject("execution_info").get("provider_source").getAsString());
    }

    @Test public void javaBindingVerifiesTheActualHostCatalogCallAndFinalizationReceipts() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        fixture.profile.runtimeProfile();
        fixture.specification.addProperty("model", "deepseek/deepseek-v4.1-flash");
        FakeController controller = new FakeController(true);
        JsonObject result = fixture.backend((command, directory, stdout, stderr) -> {
            JsonObject bootstrap = bootstrap(command);
            WorkerExternalSessions.Access access = access(fixture.registry, bootstrap);
            var identity = new JobScopedMcpToolRuntime.Identity(bootstrap.get("job_id").getAsString(),
                    bootstrap.get("lease_id").getAsString(), bootstrap.get("attempt").getAsInt(),
                    bootstrap.get("specification_sha256").getAsString(), bootstrap.get("catalog_sha256").getAsString(),
                    bootstrap.get("max_steps").getAsInt(), bootstrap.get("timeout_ms").getAsLong(), bootstrap.get("deadline_epoch_ms").getAsLong());
            JobScopedMcpToolRuntime.Transport transport = (service, arguments) -> {
                JsonObject value = switch (service) {
                    case "worker_catalog" -> fixture.registry.catalog(access, arguments);
                    case "worker_call" -> "dispatch".equals(arguments.get("action").getAsString())
                            ? fixture.registry.claimCall(access, arguments) : fixture.registry.readCall(access, arguments);
                    case "worker_finalize" -> fixture.registry.finalizeAttempt(access, arguments);
                    default -> throw new AssertionError("Unassigned facade service");
                };
                String wire = new com.google.gson.GsonBuilder().serializeNulls().create().toJson(value);
                return CompletableFuture.completedFuture(JsonParser.parseString(wire).getAsJsonObject());
            };
            try (var tools = JobScopedMcpToolRuntime.connect(transport, identity,
                    text -> !text.contains(bootstrap.get("capability").getAsString()), () -> { }, ignored -> { }).toCompletableFuture().join()) {
                JsonObject arguments = JsonParser.parseString("{\"path\":\"src/Module.bsl\"}").getAsJsonObject();
                var nativeResult = tools.execute("edit_file", arguments, CancellationToken.none()).toCompletableFuture().join();
                JsonObject read = JsonParser.parseString("{\"protocol_version\":1,\"action\":\"result\",\"call_id\":\"call-1\"}").getAsJsonObject();
                JsonObject receipt = fixture.registry.readCall(access, read);
                assertEquals(nativeResult.toJson().toString(), receipt.get("model_result_text").getAsString());
                assertEquals("CONTINUE", tools.disposition());
                tools.finalizeCandidate(finalization(bootstrap)).toCompletableFuture().join();
                assertTrue(tools.finalizeAcknowledged());
            }
            controller.exited = true;
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
        assertEquals("COMPLETED", result.get("status").getAsString());
        assertEquals(1, fixture.project.dispatches.get());
    }

    @Test public void anonymousHostFailsBeforeToolsAndController() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.NONE);
        WorkerBackend.Run run = fixture.backend((command, directory, stdout, stderr) -> {
            throw new AssertionError("Anonymous host must not start a controller");
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { });
        JsonObject result = run.result().get(5, TimeUnit.SECONDS);
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals("EXTERNAL_WORKER_AUTH_REQUIRED", result.get("error_code").getAsString());
        assertEquals(0, fixture.projectLookups.get());
        assertEquals(0, fixture.project.dispatches.get());
    }

    @Test public void missingProfileFailsBeforeToolsAndController() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        Files.delete(fixture.profile.providers.resolve("external-workers.json"));
        JsonObject result = fixture.backend((command, directory, stdout, stderr) -> {
            throw new AssertionError("Missing profile must not start a controller");
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
        assertEquals("EXTERNAL_WORKER_PROFILE_UNAVAILABLE", result.get("error_code").getAsString());
        assertEquals(0, fixture.projectLookups.get());
    }

    @Test public void nativeVerificationComesFromHostAndControllerOutputStartsEmpty() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        FakeController controller = new FakeController(true);
        AtomicReference<String> launchThread = new AtomicReference<>();
        JsonObject result = fixture.backend((command, directory, stdout, stderr) -> {
            launchThread.set(Thread.currentThread().getName());
            JsonObject bootstrap = bootstrap(command);
            assertEquals(directory, stdout.getParent());
            assertEquals(directory, stderr.getParent());
            Path output = Path.of(bootstrap.getAsJsonObject("controller").get("output_directory").getAsString());
            try (var children = Files.list(output)) { assertEquals(0L, children.count()); }
            JsonObject finalization = finalization(bootstrap);
            finalization.getAsJsonObject("execution_receipt").addProperty("accepted", true);
            finalization.getAsJsonObject("execution_receipt").add("verification", JsonParser.parseString("{\"tests_verified\":true}"));
            fixture.registry.finalizeAttempt(access(fixture.registry, bootstrap), finalization);
            controller.exited = true;
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
        assertEquals("COMPLETED", result.get("status").getAsString());
        assertEquals("codepilot-external-worker", launchThread.get());
        assertFalse(result.has("accepted"));
        assertFalse(result.has("verification"));
        assertEquals(0, fixture.project.dispatches.get());
        assertEquals(1, fixture.projectLookups.get());
    }

    @Test public void controllerStepsDoNotClaimUnobservedModelRequests() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        FakeController controller = new FakeController(true);
        JsonObject result = fixture.backend((command, directory, stdout, stderr) -> {
            JsonObject bootstrap = bootstrap(command);
            JsonObject finalization = finalization(bootstrap);
            finalization.getAsJsonObject("execution_receipt").addProperty("model_steps", 3);
            fixture.registry.finalizeAttempt(access(fixture.registry, bootstrap), finalization);
            controller.exited = true;
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertEquals("COMPLETED", result.get("status").getAsString());
        assertEquals(0, metrics.get("model_requests").getAsInt());
        assertEquals(0, metrics.get("model_settled_calls").getAsInt());
        assertEquals("unavailable", metrics.get("model_metrics_status").getAsString());
        assertEquals(3, metrics.get("controller_steps").getAsInt());
        assertEquals("reported", metrics.get("controller_steps_status").getAsString());
        assertEquals("offered_dynamic_calls_plus_final_answer", metrics.get("controller_steps_scope").getAsString());
        assertEquals(0, metrics.get("tool_calls").getAsInt());
    }

    @Test public void cancelWaitsForTheActualNativeFuture() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        CompletableFuture<ToolResult> nativeFuture = new CompletableFuture<>();
        CountDownLatch nativeStarted = new CountDownLatch(1);
        fixture.project.action = parameters -> { nativeStarted.countDown(); return nativeFuture; };
        FakeController controller = new FakeController(true);
        WorkerBackend.Run run = fixture.backend((command, directory, stdout, stderr) -> {
            JsonObject bootstrap = bootstrap(command);
            fixture.registry.claimCall(access(fixture.registry, bootstrap), call(bootstrap));
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { });
        try {
            assertTrue(nativeStarted.await(5, TimeUnit.SECONDS));
            run.cancel();
            assertTrue(controller.stopped.await(5, TimeUnit.SECONDS));
            assertFalse(run.result().isDone());
            nativeFuture.complete(ToolResult.success("Native fixture settled"));
            JsonObject result = run.result().get(5, TimeUnit.SECONDS);
            assertEquals("CANCELLED", result.get("status").getAsString());
            assertTrue(result.get("requires_state_verification").getAsBoolean());
            assertEquals(1, result.getAsJsonObject("metrics").get("tool_settled_calls").getAsInt());
        } finally {
            nativeFuture.complete(ToolResult.success("cleanup"));
            run.cancel();
            controller.exited = true;
            run.result().get(5, TimeUnit.SECONDS);
        }
    }

    @Test public void finalizeAckCannotSettleAnOwnedControllerThatRemainsAlive() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        FakeController controller = new FakeController(false);
        CountDownLatch finalized = new CountDownLatch(1);
        WorkerBackend.Run run = fixture.backend((command, directory, stdout, stderr) -> {
            JsonObject bootstrap = bootstrap(command);
            fixture.registry.finalizeAttempt(access(fixture.registry, bootstrap), finalization(bootstrap));
            finalized.countDown();
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { });
        try {
            assertTrue(finalized.await(5, TimeUnit.SECONDS));
            assertFalse(run.result().isDone());
            run.cancel();
            assertTrue(controller.stopped.await(5, TimeUnit.SECONDS));
            assertFalse(run.result().isDone());
            controller.exited = true;
            assertEquals("CANCELLED", run.result().get(5, TimeUnit.SECONDS).get("status").getAsString());
        } finally {
            controller.exited = true;
            run.cancel();
            run.result().get(5, TimeUnit.SECONDS);
        }
    }

    @Test public void continuationUsesPersistedSpecHashAndEnrichedPreparedMessages() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        JsonObject persisted = fixture.specification.deepCopy();
        fixture.specification.add("architect_question", JsonParser.parseString("{\"question\":\"Need a decision\"}"));
        fixture.specification.add("architect_clarification", JsonParser.parseString("{\"message\":\"Approved answer\"}"));
        FakeController controller = new FakeController(true);
        fixture.backend((command, directory, stdout, stderr) -> {
            JsonObject bootstrap = bootstrap(command);
            assertEquals(WorkerService.specificationSha256(persisted), bootstrap.get("specification_sha256").getAsString());
            JsonObject request = JsonParser.parseString("{\"protocol_version\":1,\"attempt\":1}").getAsJsonObject();
            request.add("job_id", bootstrap.get("job_id"));
            request.add("specification_sha256", bootstrap.get("specification_sha256"));
            JsonObject catalog = fixture.registry.catalog(access(fixture.registry, bootstrap), request);
            JsonObject payload = JsonParser.parseString(catalog.get("catalog_json").getAsString()).getAsJsonObject();
            assertTrue(payload.getAsJsonArray("prepared_messages").get(1).getAsJsonObject().get("content").getAsString().contains("Approved answer"));
            fixture.registry.finalizeAttempt(access(fixture.registry, bootstrap), finalization(bootstrap));
            controller.exited = true;
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
    }

    @Test public void trustedQuestionEndsTheAttemptBeforeDependentWrite() throws Exception {
        verifyQuestionEndsBeforeDependentWrite(false);
    }

    @Test public void dshControlRetainsTheHostOwnedQuestionAndWaitingStatus() throws Exception {
        verifyQuestionEndsBeforeDependentWrite(true);
    }

    private void verifyQuestionEndsBeforeDependentWrite(boolean dsh) throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        if (dsh) {
            fixture.profile.dshProfile();
            fixture.specification.addProperty("model", "glm-5.3-flash");
        }
        FakeController controller = new FakeController(true);
        JsonObject result = fixture.backend((command, directory, stdout, stderr) -> {
            JsonObject bootstrap = bootstrap(command);
            WorkerExternalSessions.Access access = access(fixture.registry, bootstrap);
            JsonObject question = call(bootstrap);
            question.addProperty("tool", "ask_architect");
            question.add("arguments", JsonParser.parseString("{\"reason\":\"architecture_conflict\",\"question\":\"Keep the public entry?\",\"evidence\":\"The caller uses it\",\"impact\":\"Changing it breaks the caller\",\"options\":\"Keep the entry\",\"partial_work\":\"No edits\"}"));
            fixture.registry.claimCall(access, question);
            JsonObject deferred = call(bootstrap);
            deferred.addProperty("call_id", "dependent");
            deferred.addProperty("call_sequence", 2);
            assertEquals("WORKER_ADMISSION_CLOSED", assertThrows(WorkerExternalSessions.ProtocolException.class,
                    () -> fixture.registry.claimCall(access, deferred)).code());
            JsonObject read = JsonParser.parseString("{\"protocol_version\":1,\"action\":\"result\",\"call_id\":\"native-1\"}").getAsJsonObject();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            JsonObject value;
            do {
                value = fixture.registry.readCall(access, read);
                if ("SETTLED".equals(value.get("state").getAsString())) break;
                try { Thread.sleep(5); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException("Fixture interrupted", interrupted);
                }
            } while (System.nanoTime() < deadline);
            assertEquals("RETURN_CONTROL", value.get("disposition").getAsString());
            JsonObject finalization = finalization(bootstrap);
            finalization.getAsJsonObject("execution_receipt").addProperty("termination_reason", "returned_control");
            fixture.registry.finalizeAttempt(access, finalization);
            controller.exited = true;
            return controller;
        }).start(UUID.randomUUID().toString(), fixture.specification, ignored -> { }).result().get(5, TimeUnit.SECONDS);
        assertEquals("WAITING_ARCHITECT", result.get("status").getAsString());
        assertEquals("Keep the public entry?", result.getAsJsonObject("question").get("question").getAsString());
        assertEquals("original", Files.readString(fixture.project.module));
        assertEquals(0, fixture.project.dispatches.get());
    }

    @Test public void routingKeepsAbsentModeEmbeddedAndDelegatesAcceptance() throws Exception {
        AtomicInteger embedded = new AtomicInteger();
        AtomicInteger external = new AtomicInteger();
        WorkerBackend left = counting(embedded);
        WorkerBackend right = counting(external);
        RoutingWorkerBackend routing = new RoutingWorkerBackend(left, right);
        JsonObject specification = new JsonObject();
        routing.start("legacy", specification, ignored -> { });
        routing.verifyAcceptance(specification, new JsonObject());
        assertFalse(specification.has("execution_mode"));
        specification.addProperty("execution_mode", "external");
        routing.start("external", specification, ignored -> { });
        routing.verifyAcceptance(specification, new JsonObject());
        assertEquals(2, embedded.get());
        assertEquals(2, external.get());
    }

    @Test public void forcedStopWaitsForGraceAndThenForActualControllerSettlement() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        FakeController controller = new FakeController(false);
        AtomicLong clock = new AtomicLong(100);
        CountDownLatch launched = new CountDownLatch(1);
        long grace = TimeUnit.SECONDS.toNanos(45);
        ExternalWorkerBackend backend = new ExternalWorkerBackend(fixture.host, () -> fixture.registry,
                fixture.profile.providers, (command, directory, stdout, stderr) -> {
                    launched.countDown();
                    return controller;
                }, grace, clock::get);
        WorkerBackend.Run run = backend.start(UUID.randomUUID().toString(), fixture.specification, ignored -> { });
        try {
            assertTrue(launched.await(5, TimeUnit.SECONDS));
            run.cancel();
            assertTrue(controller.stopped.await(5, TimeUnit.SECONDS));
            int observed = controller.polls.get();
            clock.set(100 + grace - 1);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (controller.polls.get() < observed + 2 && System.nanoTime() < deadline) Thread.sleep(5);
            assertTrue(controller.polls.get() >= observed + 2);
            assertEquals(1L, controller.forced.getCount());
            assertFalse(run.result().isDone());
            clock.incrementAndGet();
            assertTrue(controller.forced.await(5, TimeUnit.SECONDS));
            assertFalse(run.result().isDone());
            controller.exited = true;
            assertEquals("CANCELLED", run.result().get(5, TimeUnit.SECONDS).get("status").getAsString());
        } finally {
            controller.exited = true;
            run.cancel();
            run.result().get(5, TimeUnit.SECONDS);
        }
    }

    @Test public void forcedStopIsRepeatedUntilLaterObservedProcessesSettle() throws Exception {
        Fixture fixture = new Fixture(McpHostConfig.AuthMode.BEARER_ONLY);
        AtomicInteger forced = new AtomicInteger();
        CountDownLatch launched = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean allowExit = new java.util.concurrent.atomic.AtomicBoolean();
        ExternalWorkerBackend.Controller controller = new ExternalWorkerBackend.Controller() {
            @Override public boolean settled() { return allowExit.get() || forced.get() >= 2; }
            @Override public int exitValue() { return 0; }
            @Override public void stop(boolean force) { if (force) forced.incrementAndGet(); }
        };
        ExternalWorkerBackend backend = new ExternalWorkerBackend(fixture.host, () -> fixture.registry,
                fixture.profile.providers, (command, directory, stdout, stderr) -> {
                    launched.countDown();
                    return controller;
                }, TimeUnit.MILLISECONDS.toNanos(10), System::nanoTime);
        WorkerBackend.Run run = backend.start(UUID.randomUUID().toString(), fixture.specification, ignored -> { });
        try {
            assertTrue(launched.await(5, TimeUnit.SECONDS));
            run.cancel();
            assertEquals("CANCELLED", run.result().get(5, TimeUnit.SECONDS).get("status").getAsString());
            assertTrue(forced.get() >= 2);
        } finally {
            allowExit.set(true);
            run.cancel();
            run.result().get(5, TimeUnit.SECONDS);
        }
    }

    private static WorkerBackend counting(AtomicInteger count) {
        return new WorkerBackend() {
            @Override public Run start(String id, JsonObject specification, java.util.function.Consumer<JsonObject> checkpoint) {
                count.incrementAndGet();
                return new Run() {
                    @Override public CompletableFuture<JsonObject> result() { return CompletableFuture.completedFuture(new JsonObject()); }
                    @Override public void cancel() { }
                };
            }
            @Override public void verifyAcceptance(JsonObject specification, JsonObject result) { count.incrementAndGet(); }
        };
    }
    private static JsonObject bootstrap(java.util.List<String> command) throws java.io.IOException {
        return JsonParser.parseString(Files.readString(Path.of(command.get(command.size() - 1)))).getAsJsonObject();
    }
    private static WorkerExternalSessions.Access access(WorkerExternalSessions registry, JsonObject bootstrap) {
        return registry.authenticate(bootstrap.get("job_id").getAsString(), bootstrap.get("lease_id").getAsString(), bootstrap.get("capability").getAsString());
    }
    private static JsonObject finalization(JsonObject bootstrap) {
        JsonObject value = JsonParser.parseString("{\"protocol_version\":1,\"finalization_id\":\"final-1\",\"candidate_status\":\"COMPLETED\",\"candidate_text\":\"fixture\",\"execution_receipt\":{\"termination_reason\":\"model_final\",\"model_steps\":1},\"accounting_receipt\":{}}").getAsJsonObject();
        value.add("catalog_sha256", bootstrap.get("catalog_sha256"));
        return value;
    }
    private static JsonObject call(JsonObject bootstrap) {
        JsonObject value = JsonParser.parseString("{\"protocol_version\":1,\"action\":\"dispatch\",\"call_id\":\"native-1\",\"call_sequence\":1,\"tool\":\"edit_file\",\"arguments\":{\"path\":\"src/Module.bsl\"}}").getAsJsonObject();
        value.add("catalog_sha256", bootstrap.get("catalog_sha256"));
        return value;
    }
    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture project = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final ExternalWorkerProfilesTest.Fixture profile = new ExternalWorkerProfilesTest.Fixture(temporary.newFolder().toPath());
        final JsonObject specification = project.spec("external");
        final WorkerExternalSessions registry = new WorkerExternalSessions();
        final AtomicInteger projectLookups = new AtomicInteger();
        final EdtWorkerSessionHost host;
        Fixture(McpHostConfig.AuthMode mode) throws Exception {
            specification.addProperty("provider_id", "codex");
            specification.addProperty("model", "approved-model");
            specification.addProperty("execution_mode", "external");
            specification.addProperty("timeout_ms", 60_000);
            registry.bindEndpoint(URI.create("http://127.0.0.1:8766"), mode);
            host = new EdtWorkerSessionHost(profile.providers, path -> {
                projectLookups.incrementAndGet();
                return project.project;
            }, project.available::get, java.net.ProxySelector.getDefault());
        }
        ExternalWorkerBackend backend(ExternalWorkerBackend.ControllerLauncher launcher) {
            return new ExternalWorkerBackend(host, () -> registry, profile.providers, launcher);
        }
    }
    private static final class FakeController implements ExternalWorkerBackend.Controller {
        final boolean exitOnStop;
        final CountDownLatch stopped = new CountDownLatch(1);
        final CountDownLatch forced = new CountDownLatch(1);
        final AtomicInteger polls = new AtomicInteger();
        volatile boolean exited;
        FakeController(boolean exitOnStop) { this.exitOnStop = exitOnStop; }
        @Override public boolean settled() { polls.incrementAndGet(); return exited; }
        @Override public int exitValue() { if (!exited) throw new IllegalStateException(); return 0; }
        @Override public void stop(boolean force) {
            stopped.countDown();
            if (force) forced.countDown();
            if (exitOnStop) exited = true;
        }
    }
}

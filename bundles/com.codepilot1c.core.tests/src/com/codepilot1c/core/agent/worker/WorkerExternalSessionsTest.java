/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.mcp.host.McpHostConfig;
import com.codepilot1c.runtime.agent.*;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class WorkerExternalSessionsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void anonymousAndUnboundHostsRejectExternalBeforeAttemptCreation() {
        WorkerExternalSessions sessions = new WorkerExternalSessions();
        assertCode("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", sessions::requireEndpoint);
        sessions.bindEndpoint(URI.create("http://127.0.0.1:8766"), McpHostConfig.AuthMode.NONE);
        assertCode("EXTERNAL_WORKER_AUTH_REQUIRED", sessions::requireEndpoint);
        WorkerExternalSessions remote = new WorkerExternalSessions();
        remote.bindEndpoint(URI.create("http://192.0.2.1:8766"), McpHostConfig.AuthMode.BEARER_ONLY);
        assertCode("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", remote::requireEndpoint);
    }

    @Test public void capabilityIsBoundToItsJobLeaseAndServer() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            assertCode("WORKER_CAPABILITY_INVALID", () -> fixture.sessions.authenticate(Fixture.JOB, fixture.attempt.leaseId(), "wrong"));
            assertCode("WORKER_LEASE_NOT_FOUND", () -> fixture.sessions.authenticate("other", fixture.attempt.leaseId(), fixture.attempt.capability()));
            assertEquals(Fixture.JOB, fixture.access.jobId());
            fixture.sessions.revoke("test");
            assertCode("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", () -> fixture.sessions.catalog(fixture.access, fixture.catalogRequest()));
        }
    }

    @Test public void oneActiveCallAndLostReplyReplayDoNotRepeatNativeExecution() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            assertEquals(WorkerBackend.Phase.WAITING_FOR_CONTROLLER, fixture.attempt.activity().phase());
            JsonObject call = fixture.call("one", 1);
            fixture.sessions.claimCall(fixture.access, call);
            fixture.awaitCalls(1);
            assertEquals(WorkerBackend.Phase.RUNNING_TOOL, fixture.attempt.activity().phase());
            assertEquals(List.of(call.get("tool").getAsString()), fixture.attempt.activity().tools());
            assertCode("BUSY", () -> fixture.sessions.claimCall(fixture.access, fixture.call("two", 2)));
            fixture.sessions.claimCall(fixture.access, call);
            assertEquals(1, fixture.executions.get());
            fixture.nativeResult.complete(ToolExecutionResult.success(JsonParser.parseString("{\"content\":\"actual\"}")));
            JsonObject settled = fixture.awaitResult("one");
            assertEquals(settled, fixture.sessions.claimCall(fixture.access, call));
            assertEquals(1, fixture.executions.get());
            assertEquals(WorkerExternalSessions.sha256(settled.get("model_result_text").getAsString()), settled.get("result_sha256").getAsString());
            assertTrue(Files.readString(fixture.attempt.directory.resolve("one.json")).contains("SETTLED"));
        }
    }

    @Test public void changedArgumentsAndSequenceCannotClaimAnotherOperation() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            assertCode("WORKER_CALL_SEQUENCE", () -> fixture.sessions.claimCall(fixture.access, fixture.call("gap", 2)));
            JsonObject original = fixture.call("one", 1);
            fixture.sessions.claimCall(fixture.access, original);
            JsonObject changed = original.deepCopy();
            changed.getAsJsonObject("arguments").addProperty("path", "elsewhere");
            assertCode("WORKER_CALL_CONFLICT", () -> fixture.sessions.claimCall(fixture.access, changed));
            fixture.nativeResult.complete(ToolExecutionResult.failure("EXPECTED", "Ordinary failure"));
            assertEquals("CONTINUE", fixture.awaitResult("one").get("disposition").getAsString());
        }
    }

    @Test public void failedTrustedControlStopsAdmissionAndAllowsFinalizeAck() throws Exception {
        try (Fixture fixture = new Fixture(true)) {
            fixture.sessions.claimCall(fixture.access, fixture.call("question", 1));
            assertCode("WORKER_ADMISSION_CLOSED", () -> fixture.sessions.claimCall(fixture.access, fixture.call("dependent", 2)));
            fixture.nativeResult.complete(ToolExecutionResult.failure("INVALID_ARGUMENTS", "Control failed"));
            assertEquals("STOP_ERROR", fixture.awaitResult("question").get("disposition").getAsString());
            JsonObject finalization = fixture.finalization();
            JsonObject ack = fixture.sessions.finalizeAttempt(fixture.access, finalization);
            assertEquals("ACKNOWLEDGED", ack.get("state").getAsString());
            assertEquals(ack, fixture.sessions.finalizeAttempt(fixture.access, finalization));
            finalization.addProperty("candidate_text", "changed");
            assertCode("WORKER_FINALIZATION_CONFLICT", () -> fixture.sessions.finalizeAttempt(fixture.access, finalization));
        }
    }

    @Test public void replayComparesExactNullBearingArgumentsAlongsideTheLegacyHash() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            JsonObject original = fixture.call("nullable", 1);
            original.getAsJsonObject("arguments").add("optional", com.google.gson.JsonNull.INSTANCE);
            fixture.sessions.claimCall(fixture.access, original);
            JsonObject changed = original.deepCopy();
            changed.getAsJsonObject("arguments").remove("optional");
            assertCode("WORKER_CALL_CONFLICT", () -> fixture.sessions.claimCall(fixture.access, changed));
        }
    }

    @Test public void exposedDrainCancellationCannotSettleTheNativeOperation() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            fixture.sessions.claimCall(fixture.access, fixture.call("pending", 1));
            fixture.awaitCalls(1);
            fixture.sessions.finalizeAttempt(fixture.access, fixture.finalization());
            CompletableFuture<Void> exposed = fixture.attempt.settled();
            exposed.cancel(true);
            assertFalse(fixture.attempt.settled().isDone());
            fixture.nativeResult.complete(ToolExecutionResult.success(new JsonObject()));
            fixture.attempt.settled().get(5, TimeUnit.SECONDS);
            assertEquals("SETTLED", fixture.sessions.readCall(fixture.access, fixture.read("pending")).get("state").getAsString());
        }
    }

    @Test public void unicodeAndEscapingUseTheExactHostTextBytes() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            JsonObject envelope = fixture.sessions.catalog(fixture.access, fixture.catalogRequest());
            assertEquals(WorkerExternalSessions.sha256(envelope.get("catalog_json").getAsString()), envelope.get("catalog_sha256").getAsString());
            JsonObject payload = JsonParser.parseString(envelope.get("catalog_json").getAsString()).getAsJsonObject();
            assertTrue(payload.getAsJsonArray("tools").get(0).getAsJsonObject().get("annotations").isJsonNull());
            fixture.sessions.claimCall(fixture.access, fixture.call("text", 1));
            JsonObject data = new JsonObject();
            data.addProperty("content", "Кириллица <>& \"\\\n");
            data.add("nullable", com.google.gson.JsonNull.INSTANCE);
            fixture.nativeResult.complete(ToolExecutionResult.success(data));
            JsonObject result = fixture.awaitResult("text");
            assertEquals(result.get("tool_result"), JsonParser.parseString(result.get("model_result_text").getAsString()));
            assertEquals(ToolExecutionResult.success(data).toJson().toString(), result.get("model_result_text").getAsString());
        }
    }

    @Test public void oversizedResultIsSavedCompletelyAndClosesAdmission() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            fixture.sessions.claimCall(fixture.access, fixture.call("large", 1));
            JsonObject data = new JsonObject();
            data.addProperty("content", "<".repeat(1_500_000));
            fixture.nativeResult.complete(ToolExecutionResult.success(data));
            fixture.attempt.drain().get(10, TimeUnit.SECONDS);
            assertCode("RESULT_TOO_LARGE", () -> fixture.sessions.readCall(fixture.access, fixture.read("large")));
            assertEquals("RESULT_TOO_LARGE", fixture.attempt.failureCode);
            JsonObject stored = JsonParser.parseString(Files.readString(fixture.attempt.directory.resolve("large.json"))).getAsJsonObject();
            assertEquals(1_500_000, stored.getAsJsonObject("tool_result").getAsJsonObject("data").get("content").getAsString().length());
        }
    }

    @Test public void replacementRegistryNeverRestoresAnOldLease() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            WorkerExternalSessions replacement = new WorkerExternalSessions();
            replacement.bindEndpoint(URI.create("http://127.0.0.1:8767"), McpHostConfig.AuthMode.BEARER_ONLY);
            assertCode("WORKER_LEASE_NOT_FOUND", () -> replacement.authenticate(Fixture.JOB, fixture.attempt.leaseId(), fixture.attempt.capability()));
            fixture.sessions.revoke("old-stop");
            assertEquals(8767, replacement.requireEndpoint().getPort());
        }
    }

    @Test public void synchronousAssertionErrorBeforeStageSettlesAndClosesAdmission() throws Exception {
        Fixture fixture = new Fixture(false);
        fixture.synchronousAssertionFailure = true;
        try {
            fixture.sessions.claimCall(fixture.access, fixture.call("synchronous-error", 1));
            fixture.awaitCalls(1);
            fixture.attempt.drain().get(1, TimeUnit.SECONDS);
            assertNull(fixture.attempt.active);
            assertEquals(1, fixture.attempt.settledCalls);
            assertEquals("TOOL_EXECUTION_FAILED", fixture.attempt.failureCode);
            JsonObject result = fixture.sessions.readCall(fixture.access, fixture.read("synchronous-error"));
            assertEquals("SETTLED", result.get("state").getAsString());
            assertEquals("TOOL_EXECUTION_FAILED", result.getAsJsonObject("tool_result").get("code").getAsString());
            assertCode("WORKER_ADMISSION_CLOSED", () -> fixture.sessions.claimCall(
                    fixture.access, fixture.call("after-synchronous-error", 2)));
        } finally {
            // This injected branch starts no operation or native stage. Revoke its lease even on the red baseline.
            fixture.sessions.seal(fixture.attempt);
        }
    }

    @Test public void assertionErrorInReturnedFutureUsesTheExistingCompletionCallback() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            fixture.sessions.claimCall(fixture.access, fixture.call("future-error", 1));
            fixture.awaitCalls(1);
            fixture.nativeResult.completeExceptionally(new AssertionError("Synthetic asynchronous failure"));
            fixture.attempt.drain().get(5, TimeUnit.SECONDS);
            JsonObject result = fixture.sessions.readCall(fixture.access, fixture.read("future-error"));
            assertEquals("SETTLED", result.get("state").getAsString());
            assertEquals("TOOL_EXECUTION_FAILED", result.getAsJsonObject("tool_result").get("code").getAsString());
            assertNull(fixture.attempt.active);
            assertEquals(1, fixture.attempt.settledCalls);
        }
    }

    @Test public void cancellationRetainsOwnershipOfANeverSettledReturnedStage() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            fixture.sessions.claimCall(fixture.access, fixture.call("still-active", 1));
            fixture.awaitCalls(1);
            fixture.attempt.cancel();
            assertFalse(fixture.attempt.drain().isDone());
            assertNotNull(fixture.attempt.active);
            assertFalse(fixture.nativeResult.isCancelled());
            fixture.nativeResult.complete(ToolExecutionResult.success(new JsonObject()));
            fixture.attempt.settled().get(5, TimeUnit.SECONDS);
            assertNull(fixture.attempt.active);
            assertEquals(1, fixture.attempt.settledCalls);
        }
    }

    private static void assertCode(String code, Runnable action) {
        assertEquals(code, assertThrows(WorkerExternalSessions.ProtocolException.class, action::run).code());
    }

    private final class Fixture implements AutoCloseable {
        static final String JOB = "11111111-1111-4111-8111-111111111111";
        final WorkerExternalSessions sessions = new WorkerExternalSessions();
        final CompletableFuture<ToolExecutionResult> nativeResult = new CompletableFuture<>();
        final AtomicInteger executions = new AtomicInteger();
        volatile boolean synchronousAssertionFailure;
        final WorkerExternalSessions.Attempt attempt;
        final WorkerExternalSessions.Access access;
        final String tool;
        Fixture(boolean control) throws Exception {
            tool = control ? "ask_architect" : "read_file";
            sessions.bindEndpoint(URI.create("http://127.0.0.1:8766"), McpHostConfig.AuthMode.BEARER_ONLY);
            ToolRuntime runtime = new ToolRuntime() {
                @Override public List<ToolDefinition> tools() {
                    return List.of(new ToolDefinition(tool, "Тест <>&", JsonParser.parseString("{\"type\":\"object\"}").getAsJsonObject(), java.util.Optional.empty(), control));
                }
                @Override public CompletableFuture<ToolExecutionResult> execute(String name, JsonObject args, CancellationToken token) {
                    executions.incrementAndGet();
                    if (synchronousAssertionFailure) throw new AssertionError("Synthetic synchronous failure before stage");
                    return nativeResult;
                }
            };
            attempt = sessions.openAttempt(JOB, 1, "1".repeat(64), new AgentRequest(JOB, List.of(
                    new AgentMessage.Text(AgentMessage.Role.SYSTEM, "Тест <>&"),
                    new AgentMessage.Text(AgentMessage.Role.USER, "Read assigned fixture"))), runtime,
                    temporary.newFolder().toPath(), System.currentTimeMillis() + 60_000,
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(60), 4, 60_000, new CancellationSource(), () -> { });
            access = sessions.authenticate(JOB, attempt.leaseId(), attempt.capability());
        }
        JsonObject catalogRequest() {
            JsonObject value = JsonParser.parseString("{\"protocol_version\":1,\"attempt\":1}").getAsJsonObject();
            value.addProperty("job_id", JOB);
            value.addProperty("specification_sha256", "1".repeat(64));
            return value;
        }
        JsonObject call(String id, int sequence) {
            JsonObject value = JsonParser.parseString("{\"protocol_version\":1,\"action\":\"dispatch\",\"arguments\":{\"path\":\"Fixture.bsl\"}}").getAsJsonObject();
            value.addProperty("catalog_sha256", attempt.catalogSha256());
            value.addProperty("call_id", id);
            value.addProperty("call_sequence", sequence);
            value.addProperty("tool", tool);
            return value;
        }
        JsonObject read(String id) {
            JsonObject value = JsonParser.parseString("{\"protocol_version\":1,\"action\":\"result\"}").getAsJsonObject();
            value.addProperty("call_id", id);
            return value;
        }
        JsonObject finalization() {
            JsonObject value = JsonParser.parseString("{\"protocol_version\":1,\"finalization_id\":\"final-1\",\"candidate_status\":\"COMPLETED\",\"candidate_text\":\"fixture\",\"execution_receipt\":{},\"accounting_receipt\":{}}").getAsJsonObject();
            value.addProperty("catalog_sha256", attempt.catalogSha256());
            return value;
        }
        void awaitCalls(int count) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (executions.get() < count && System.nanoTime() < deadline) Thread.sleep(5);
            assertEquals(count, executions.get());
        }
        JsonObject awaitResult(String id) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            JsonObject value;
            do {
                value = sessions.readCall(access, read(id));
                if ("SETTLED".equals(value.get("state").getAsString())) return value;
                Thread.sleep(5);
            } while (System.nanoTime() < deadline);
            throw new AssertionError("Native fixture did not settle");
        }
        @Override public void close() throws Exception {
            sessions.revoke("test-close");
            nativeResult.complete(ToolExecutionResult.success(new JsonObject()));
            attempt.settled().get(10, TimeUnit.SECONDS);
        }
    }
}

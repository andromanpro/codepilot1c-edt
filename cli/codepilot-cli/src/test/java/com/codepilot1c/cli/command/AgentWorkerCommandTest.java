/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.cli.command;

import static org.junit.Assert.*;
import java.io.Reader;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.JobScopedMcpToolRuntime;
import com.codepilot1c.runtime.agent.ToolCall;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

public class AgentWorkerCommandTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void exactPreparedContextAndHostAckPrecedeNormalResult() throws Exception {
        WorkerJobBootstrapTest.Fixture fixture = new WorkerJobBootstrapTest.Fixture(temporary.newFolder().toPath());
        FakeHost host = new FakeHost(fixture);
        try (var bootstrap = fixture.open(); var input = new HeldInput()) {
            JsonObject result = AgentWorkerCommand.run(bootstrap, host, (request, token) -> {
                assertEquals(List.of(new AgentMessage.Text(AgentMessage.Role.SYSTEM, "Host system"),
                        new AgentMessage.Text(AgentMessage.Role.USER, "Host task")), request.messages());
                assertEquals("native", request.tools().get(0).name());
                assertFalse(request.toString().contains(fixture.capability));
                return CompletableFuture.completedFuture(answer("Done"));
            }, input);
            assertTrue(result.get("finalize_acknowledged").getAsBoolean());
            assertEquals("COMPLETED", result.get("candidate_status").getAsString());
            assertEquals(1, host.finalizations.get());
            assertEquals("offered_dynamic_calls_plus_final_answer", host.candidate.getAsJsonObject("execution_receipt").get("model_steps_scope").getAsString());
            assertFalse(host.candidate.toString().contains(fixture.capability));
            assertFalse(java.nio.file.Files.readString(fixture.output.resolve("controller-result.json")).contains(fixture.capability));
        }
    }

    @Test public void missingFinalizationAckCannotReportNormalExit() throws Exception {
        WorkerJobBootstrapTest.Fixture fixture = new WorkerJobBootstrapTest.Fixture(temporary.newFolder().toPath());
        FakeHost host = new FakeHost(fixture); host.badAck = true;
        try (var bootstrap = fixture.open(); var input = new HeldInput()) {
            JsonObject result = AgentWorkerCommand.run(bootstrap, host, (request, token) -> CompletableFuture.completedFuture(answer("Done")), input);
            assertFalse(result.get("finalize_acknowledged").getAsBoolean());
            assertTrue(result.has("failure_code"));
        }
    }

    @Test public void eofCancelsPendingModelAndWaitsForActualStageBeforeFinalizing() throws Exception {
        WorkerJobBootstrapTest.Fixture fixture = new WorkerJobBootstrapTest.Fixture(temporary.newFolder().toPath());
        FakeHost host = new FakeHost(fixture);
        CountDownLatch modelStarted = new CountDownLatch(1), cancelled = new CountDownLatch(1);
        CompletableFuture<AgentMessage.Assistant> pending = new CompletableFuture<>() {
            @Override public boolean cancel(boolean interrupt) { cancelled.countDown(); return false; }
        };
        try (var bootstrap = fixture.open(); var input = new HeldInput()) {
            AgentModel model = (request, token) -> { modelStarted.countDown(); return pending; };
            var running = CompletableFuture.supplyAsync(() -> {
                try { return AgentWorkerCommand.run(bootstrap, host, model, input); }
                catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            assertTrue(modelStarted.await(2, TimeUnit.SECONDS));
            input.close();
            assertTrue(cancelled.await(2, TimeUnit.SECONDS));
            assertEquals(0, host.finalizations.get());
            assertFalse(running.isDone());
            pending.complete(answer("Late settled response"));
            JsonObject result = running.get(2, TimeUnit.SECONDS);
            assertEquals("cancelled", result.get("termination_reason").getAsString());
            assertEquals("FAILED", host.candidate.get("candidate_status").getAsString());
            assertTrue(result.get("finalize_acknowledged").getAsBoolean());
        }
    }

    @Test public void capabilityInModelOutputIsRejectedBeforeCandidateOrNativeCall() throws Exception {
        WorkerJobBootstrapTest.Fixture fixture = new WorkerJobBootstrapTest.Fixture(temporary.newFolder().toPath());
        FakeHost host = new FakeHost(fixture);
        try (var bootstrap = fixture.open(); var input = new HeldInput()) {
            JsonObject result = AgentWorkerCommand.run(bootstrap, host,
                    (request, token) -> CompletableFuture.completedFuture(answer(fixture.capability)), input);
            assertEquals("FAILED", result.get("candidate_status").getAsString());
            assertFalse(host.candidate.toString().contains(fixture.capability));
        }
    }

    @Test public void offeredCallBudgetIsSeparateFromModelRequestCount() throws Exception {
        WorkerJobBootstrapTest.Fixture fixture = new WorkerJobBootstrapTest.Fixture(temporary.newFolder().toPath());
        FakeHost host = new FakeHost(fixture);
        try (var bootstrap = fixture.open(); var input = new HeldInput()) {
            var calls = java.util.stream.IntStream.range(0, 11).mapToObj(index -> new ToolCall("call" + index, "native", "{}")).toList();
            JsonObject result = AgentWorkerCommand.run(bootstrap, host, (request, token) -> CompletableFuture.completedFuture(
                    new AgentMessage.Assistant(Optional.empty(), Optional.empty(), calls)), input);
            assertEquals("step_limit", result.get("termination_reason").getAsString());
            assertEquals(1, result.get("model_requests").getAsInt());
            assertEquals(0, result.get("native_calls").getAsInt());
        }
    }

    @Test public void ordinaryNativeErrorIsReturnedVerbatimAndTheModelContinues() throws Exception {
        WorkerJobBootstrapTest.Fixture fixture = new WorkerJobBootstrapTest.Fixture(temporary.newFolder().toPath());
        FakeHost host = new FakeHost(fixture);
        host.nativeOutcome = ToolExecutionResult.failure("ORDINARY", "Expected native error");
        AtomicInteger models = new AtomicInteger();
        try (var bootstrap = fixture.open(); var input = new HeldInput()) {
            JsonObject result = AgentWorkerCommand.run(bootstrap, host, (request, token) -> {
                if (models.incrementAndGet() == 1) return CompletableFuture.completedFuture(new AgentMessage.Assistant(
                        Optional.empty(), Optional.empty(), List.of(new ToolCall("model-call", "native", "{}"))));
                AgentMessage.Tool nativeResult = (AgentMessage.Tool) request.messages().get(request.messages().size() - 1);
                assertEquals(host.nativeOutcome.toJson().toString(), nativeResult.result().toJson().toString());
                return CompletableFuture.completedFuture(answer("Handled ordinary error"));
            }, input);
            assertEquals("COMPLETED", result.get("candidate_status").getAsString());
            assertEquals(2, result.get("model_requests").getAsInt());
            assertEquals(2, result.get("model_steps").getAsInt());
            assertEquals(1, result.get("native_calls").getAsInt());
        }
    }

    @Test public void eofDuringNativeCallWaitsForItsSettlementBeforeFinalizing() throws Exception {
        WorkerJobBootstrapTest.Fixture fixture = new WorkerJobBootstrapTest.Fixture(temporary.newFolder().toPath());
        FakeHost host = new FakeHost(fixture);
        host.pendingNative = new CompletableFuture<>();
        try (var bootstrap = fixture.open(); var input = new HeldInput()) {
            var running = CompletableFuture.supplyAsync(() -> {
                try {
                    return AgentWorkerCommand.run(bootstrap, host, (request, token) -> CompletableFuture.completedFuture(
                            new AgentMessage.Assistant(Optional.empty(), Optional.empty(), List.of(new ToolCall("native-call", "native", "{}")))), input);
                } catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            assertTrue(host.nativeStarted.await(2, TimeUnit.SECONDS));
            input.close();
            Thread.sleep(50);
            assertEquals(0, host.finalizations.get());
            assertFalse(running.isDone());
            assertFalse(host.pendingNative.isCancelled());
            host.pendingNative.complete(host.nativeResponse);
            JsonObject result = running.get(2, TimeUnit.SECONDS);
            assertEquals("cancelled", result.get("termination_reason").getAsString());
            assertTrue(result.get("finalize_acknowledged").getAsBoolean());
            assertTrue(host.candidate.getAsJsonObject("execution_receipt").get("state_verification_required").getAsBoolean());
        }
    }

    private static AgentMessage.Assistant answer(String text) { return new AgentMessage.Assistant(Optional.of(text), Optional.empty(), List.of()); }
    private static final class FakeHost implements JobScopedMcpToolRuntime.Transport {
        final WorkerJobBootstrapTest.Fixture fixture;
        final AtomicInteger finalizations = new AtomicInteger();
        JsonObject candidate;
        JsonObject nativeResponse;
        CompletableFuture<JsonObject> pendingNative;
        final CountDownLatch nativeStarted = new CountDownLatch(1);
        ToolExecutionResult nativeOutcome = ToolExecutionResult.success(new JsonObject());
        boolean badAck;
        FakeHost(WorkerJobBootstrapTest.Fixture fixture) { this.fixture = fixture; }
        @Override public CompletionStage<JsonObject> call(String service, JsonObject arguments) {
            JsonObject response = new JsonObject();
            if (service.equals("worker_catalog")) {
                response.addProperty("catalog_json", fixture.rawCatalog); response.addProperty("catalog_sha256", fixture.catalogHash);
            } else if (service.equals("worker_finalize")) {
                finalizations.incrementAndGet(); candidate = arguments.deepCopy();
                response.addProperty("protocol_version", 1); response.addProperty("state", "ACKNOWLEDGED"); response.addProperty("finalization_id", badAck ? "wrong" : "final-1");
            } else if (service.equals("worker_call")) {
                JsonObject claim = arguments.deepCopy(); claim.remove("protocol_version"); claim.remove("action");
                JsonObject sorted = new JsonObject();
                new java.util.TreeMap<>(claim.asMap()).forEach(sorted::add);
                response.addProperty("protocol_version", 1); response.addProperty("state", "SETTLED");
                response.add("call_id", arguments.get("call_id"));
                response.addProperty("request_sha256", JobScopedMcpToolRuntime.hash(new Gson().toJson(sorted)));
                response.add("tool_result", nativeOutcome.toJson());
                response.addProperty("model_result_text", nativeOutcome.toJson().toString());
                response.addProperty("result_sha256", JobScopedMcpToolRuntime.hash(nativeOutcome.toJson().toString()));
                response.addProperty("disposition", "CONTINUE");
                nativeResponse = response;
                nativeStarted.countDown();
                if (pendingNative != null) return pendingNative;
            } else throw new AssertionError("Unexpected native dispatch");
            return CompletableFuture.completedFuture(response);
        }
    }
    static final class HeldInput extends Reader {
        final CountDownLatch eof = new CountDownLatch(1);
        @Override public int read(char[] buffer, int offset, int length) {
            try { eof.await(); return -1; }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); return -1; }
        }
        @Override public void close() { eof.countDown(); }
    }
}

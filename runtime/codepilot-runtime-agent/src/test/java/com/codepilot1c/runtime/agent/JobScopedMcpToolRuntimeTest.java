/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.runtime.agent;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class JobScopedMcpToolRuntimeTest {
    @Test public void projectsExactMessagesSchemaHintsAndControl() throws Exception {
        Fixture fixture = new Fixture(true, 3000);
        try (var runtime = fixture.open()) {
            assertEquals(List.of(new AgentMessage.Text(AgentMessage.Role.SYSTEM, "Host system"),
                    new AgentMessage.Text(AgentMessage.Role.USER, "Host task")), runtime.preparedMessages());
            ToolDefinition tool = runtime.tools().get(0);
            assertEquals("native", tool.name());
            assertEquals(fixture.catalog.getAsJsonArray("tools").get(0).getAsJsonObject().get("input_schema"), tool.inputSchema());
            assertTrue(tool.returnsControl());
            assertTrue(tool.annotations().isPresent());
            assertEquals(new ToolAnnotations("Native annotation", true, false, true), tool.annotations().get());
        }
    }

    @Test public void rejectsTamperedCatalogAndNonNumericIdentity() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        fixture.envelope.addProperty("catalog_json", fixture.raw + " ");
        assertThrows(Exception.class, fixture::open);
        fixture = new Fixture(false, 3000);
        fixture.catalog.addProperty("max_steps", "10");
        fixture.refresh();
        Fixture numeric = fixture;
        assertThrows(Exception.class, numeric::open);
        assertThrows(IllegalStateException.class, () -> new JobScopedMcpToolRuntime.Identity(numeric.job, numeric.lease, 1,
                "a".repeat(64), numeric.digest, 10, 3000, 0));
    }

    @Test public void preservesArbitraryDataAndOrdinaryErrorContinuation() throws Exception {
        for (String data : List.of("null", "7", "\"value\"", "[1,null,{}]", "{\"nested\":{\"n\":null}}")) {
            Fixture fixture = new Fixture(false, 3000);
            fixture.outcome = ToolExecutionResult.failure("EXPECTED", "Ordinary error", JsonParser.parseString(data));
            try (var runtime = fixture.open()) {
                ToolExecutionResult result = runtime.execute("native", new JsonObject(), CancellationToken.none()).toCompletableFuture().get();
                assertEquals(fixture.outcome.toJson(), result.toJson());
                assertEquals("CONTINUE", runtime.disposition());
                runtime.execute("native", new JsonObject(), CancellationToken.none()).toCompletableFuture().get();
                assertEquals(2, runtime.toolCalls());
            }
        }
    }

    @Test public void pollsPendingAndUncertainDispatchExactlyOnce() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        fixture.uncertain = true;
        fixture.missing = true;
        fixture.pending = true;
        try (var runtime = fixture.open()) {
            runtime.execute("native", JsonParser.parseString("{\"z\":null,\"a\":[null,2]}").getAsJsonObject(), CancellationToken.none())
                    .toCompletableFuture().get();
            assertEquals(1, fixture.dispatches.get());
            assertEquals(3, fixture.lookups.get());
            assertTrue(fixture.requests.stream().filter(value -> value.has("call_id")).allMatch(value -> "call-1".equals(value.get("call_id").getAsString())));
        }
    }

    @Test public void cancelledObservationStillDrainsAndRejectsConcurrentAdmission() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        CompletableFuture<JsonObject> pending = new CompletableFuture<>();
        fixture.blocked = pending;
        try (var runtime = fixture.open()) {
            CancellationSource cancellation = new CancellationSource();
            var result = runtime.execute("native", new JsonObject(), cancellation).toCompletableFuture();
            while (fixture.dispatches.get() == 0) Thread.onSpinWait();
            assertThrows(IllegalStateException.class, () -> runtime.execute("native", new JsonObject(), CancellationToken.none()));
            cancellation.cancel();
            assertFalse(result.cancel(true));
            assertFalse(runtime.settled().toCompletableFuture().isDone());
            pending.complete(fixture.response("SETTLED"));
            runtime.settled().toCompletableFuture().get();
            assertNotNull(result.get());
            assertThrows(IllegalStateException.class, () -> runtime.execute("native", new JsonObject(), CancellationToken.none()));
        }
    }

    @Test public void controlStopsDependentCallsForSuccessAndFailure() throws Exception {
        for (boolean error : List.of(false, true)) {
            Fixture fixture = new Fixture(true, 3000);
            fixture.outcome = new ToolExecutionResult(error, "CONTROL", "Control completed", JsonNull.INSTANCE);
            AtomicInteger models = new AtomicInteger();
            try (var tools = fixture.open(); var runtime = new AgentRuntime((request, token) -> {
                models.incrementAndGet();
                return CompletableFuture.completedFuture(new AgentMessage.Assistant(Optional.empty(), Optional.empty(),
                        List.of(new ToolCall("a", "native", "{}"), new ToolCall("b", "native", "{}"))));
            }, tools, new AgentRunConfig(5, java.time.Duration.ofSeconds(2)))) {
                AgentResult result = runtime.run(new AgentRequest("test", tools.preparedMessages()), CancellationToken.none()).get();
                assertEquals(error ? AgentResult.Status.FAILED : AgentResult.Status.COMPLETED, result.status());
                assertEquals(error ? "STOP_ERROR" : "RETURN_CONTROL", tools.disposition());
                assertEquals(1, fixture.dispatches.get());
                assertEquals(1, models.get());
            }
        }
    }

    @Test public void synchronousDependentNativeCallsStartAfterThePreviousSettlement() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        AtomicInteger models = new AtomicInteger();
        try (var tools = fixture.open(); var runtime = new AgentRuntime((request, token) -> {
            if (models.incrementAndGet() == 1) return CompletableFuture.completedFuture(new AgentMessage.Assistant(Optional.empty(), Optional.empty(),
                    List.of(new ToolCall("a", "native", "{}"), new ToolCall("b", "native", "{}"))));
            return CompletableFuture.completedFuture(AgentMessage.Assistant.text("Done"));
        }, tools, new AgentRunConfig(5, java.time.Duration.ofSeconds(2)))) {
            assertEquals(AgentResult.Status.COMPLETED, runtime.run(new AgentRequest("test", tools.preparedMessages()), CancellationToken.none()).get().status());
            assertEquals(2, fixture.dispatches.get());
            assertEquals(2, models.get());
        }
    }

    @Test public void unsafeServiceFailureCodeIsSanitizedBeforeExposure() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        JobScopedMcpToolRuntime.Transport failing = (service, arguments) -> service.equals("worker_catalog")
                ? fixture.call(service, arguments)
                : CompletableFuture.failedFuture(new JobScopedMcpToolRuntime.ServiceFailure("PRIVATE_CAPABILITY"));
        try (var runtime = JobScopedMcpToolRuntime.connect(failing,
                new JobScopedMcpToolRuntime.Identity(fixture.job, fixture.lease, 1, "a".repeat(64), fixture.digest, 10, fixture.timeout, fixture.deadline),
                value -> !value.contains("PRIVATE_CAPABILITY"), fixture.abort::cancel, ignored -> { }).toCompletableFuture().get()) {
            assertThrows(Exception.class, () -> runtime.execute("native", new JsonObject(), CancellationToken.none()).toCompletableFuture().get());
            assertEquals("WORKER_PROTOCOL_FAILED", runtime.failureCode());
        }
    }

    @Test public void invalidReceiptAbortsBeforeFailureCanStartAnotherModelRequest() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        fixture.badHash = true;
        CancellationSource abort = fixture.abort;
        try (var runtime = fixture.open()) {
            var result = runtime.execute("native", new JsonObject(), CancellationToken.none()).toCompletableFuture();
            AtomicBoolean observedAbort = new AtomicBoolean();
            result.whenComplete((value, error) -> observedAbort.set(abort.isCancelled())).handle((value, error) -> null).get();
            assertTrue(observedAbort.get());
            assertThrows(Exception.class, result::get);
        }
    }

    @Test public void uncertainNotFoundExpiresWithoutRedispatch() throws Exception {
        Fixture fixture = new Fixture(false, 150);
        fixture.alwaysMissing = true;
        fixture.uncertain = true;
        try (var runtime = fixture.open()) {
            assertThrows(Exception.class, () -> runtime.execute("native", new JsonObject(), CancellationToken.none()).toCompletableFuture().get());
            assertEquals(1, fixture.dispatches.get());
            assertTrue(fixture.abort.isCancelled());
        }
    }

    @Test public void finalizationRetriesExactCandidateAndRequiresMatchingAck() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        fixture.finalUncertain = true;
        try (var runtime = fixture.open()) {
            JsonObject candidate = fixture.candidate();
            runtime.finalizeCandidate(candidate).toCompletableFuture().get();
            assertTrue(runtime.finalizeAcknowledged());
            assertEquals(2, fixture.finals.size());
            assertEquals(candidate, fixture.finals.get(0));
            assertEquals(fixture.finals.get(0), fixture.finals.get(1));
            candidate.addProperty("candidate_text", "changed");
            assertThrows(IllegalStateException.class, () -> runtime.finalizeCandidate(candidate));
        }
        fixture = new Fixture(false, 3000);
        fixture.badAck = true;
        try (var runtime = fixture.open()) {
            Fixture bad = fixture;
            assertThrows(Exception.class, () -> runtime.finalizeCandidate(bad.candidate()).toCompletableFuture().get());
            assertFalse(runtime.finalizeAcknowledged());
        }
    }

    @Test public void rejectsCapabilityInCatalogArgumentsAndFinalCandidate() throws Exception {
        Fixture fixture = new Fixture(false, 3000);
        try (var runtime = fixture.open()) {
            JsonObject arguments = new JsonObject(); arguments.addProperty("input", "PRIVATE_CAPABILITY");
            assertThrows(IllegalStateException.class, () -> runtime.execute("native", arguments, CancellationToken.none()));
            JsonObject candidate = fixture.candidate(); candidate.addProperty("candidate_text", "PRIVATE_CAPABILITY");
            assertThrows(IllegalStateException.class, () -> runtime.finalizeCandidate(candidate));
            assertEquals(0, fixture.dispatches.get());
        }
    }

    @Test public void finalizationWithoutAnyAckRemainsUnacknowledgedAtTheLeaseDeadline() throws Exception {
        Fixture fixture = new Fixture(false, 200);
        fixture.finalNever = true;
        try (var runtime = fixture.open()) {
            assertThrows(Exception.class, () -> runtime.finalizeCandidate(fixture.candidate()).toCompletableFuture().get());
            assertFalse(runtime.finalizeAcknowledged());
        }
    }

    private static final class Fixture implements JobScopedMcpToolRuntime.Transport {
        final String job = UUID.randomUUID().toString(), lease = UUID.randomUUID().toString();
        final JsonObject catalog = new JsonObject(), envelope = new JsonObject();
        final long timeout, deadline;
        final AtomicInteger dispatches = new AtomicInteger(), lookups = new AtomicInteger();
        final List<JsonObject> requests = new ArrayList<>(), finals = new ArrayList<>();
        final CancellationSource abort = new CancellationSource();
        final boolean control;
        String raw, digest, requestHash, callId;
        boolean uncertain, missing, pending, alwaysMissing, finalUncertain, finalNever, badAck, badHash;
        CompletableFuture<JsonObject> blocked;
        ToolExecutionResult outcome = ToolExecutionResult.success(new JsonObject());
        Fixture(boolean control, long timeout) {
            this.control = control; this.timeout = timeout; this.deadline = System.currentTimeMillis() + timeout;
            catalog.addProperty("protocol_version", 1); catalog.addProperty("job_id", job); catalog.addProperty("lease_id", lease);
            catalog.addProperty("attempt", 1); catalog.addProperty("specification_sha256", "a".repeat(64));
            catalog.addProperty("max_steps", 10); catalog.addProperty("timeout_ms", timeout); catalog.addProperty("deadline_epoch_ms", deadline);
            catalog.add("prepared_messages", JsonParser.parseString("[{\"role\":\"SYSTEM\",\"content\":\"Host system\"},{\"role\":\"USER\",\"content\":\"Host task\"}]"));
            catalog.add("tools", JsonParser.parseString("[{\"name\":\"native\",\"description\":\"Native tool\",\"input_schema\":{\"type\":\"object\"},\"annotations\":{\"title\":\"Native annotation\",\"destructive\":true,\"readOnly\":false,\"requiresConfirmation\":true},\"returns_control\":" + control + "}]"));
            refresh();
        }
        void refresh() { raw = new Gson().toJson(catalog); digest = JobScopedMcpToolRuntime.hash(raw); envelope.addProperty("catalog_json", raw); envelope.addProperty("catalog_sha256", digest); }
        JobScopedMcpToolRuntime open() throws Exception {
            return JobScopedMcpToolRuntime.connect(this, new JobScopedMcpToolRuntime.Identity(job, lease, 1, "a".repeat(64), digest, 10, timeout, deadline),
                    value -> !value.contains("PRIVATE_CAPABILITY"), abort::cancel, ignored -> { }).toCompletableFuture().get();
        }
        @Override public synchronized CompletionStage<JsonObject> call(String service, JsonObject value) {
            requests.add(value.deepCopy());
            if (service.equals("worker_catalog")) return CompletableFuture.completedFuture(envelope.deepCopy());
            if (service.equals("worker_finalize")) {
                finals.add(value.deepCopy());
                if (finalNever) return new CompletableFuture<>();
                if (finalUncertain) { finalUncertain = false; return CompletableFuture.failedFuture(new JobScopedMcpToolRuntime.TransportUncertain()); }
                JsonObject ack = new JsonObject(); ack.addProperty("protocol_version", 1); ack.addProperty("state", "ACKNOWLEDGED");
                ack.addProperty("finalization_id", badAck ? "wrong" : value.get("finalization_id").getAsString());
                return CompletableFuture.completedFuture(ack);
            }
            if ("dispatch".equals(value.get("action").getAsString())) {
                dispatches.incrementAndGet(); callId = value.get("call_id").getAsString();
                JsonObject claim = value.deepCopy(); claim.remove("protocol_version"); claim.remove("action");
                requestHash = JobScopedMcpToolRuntime.hash(new Gson().toJson(sorted(claim)));
                if (blocked != null) return blocked;
                if (uncertain) { uncertain = false; return CompletableFuture.failedFuture(new JobScopedMcpToolRuntime.TransportUncertain()); }
            } else {
                lookups.incrementAndGet();
                if (missing || alwaysMissing) { missing = false; return CompletableFuture.failedFuture(new JobScopedMcpToolRuntime.ServiceFailure("WORKER_CALL_NOT_FOUND")); }
            }
            if (pending) { pending = false; return CompletableFuture.completedFuture(response("RUNNING")); }
            return CompletableFuture.completedFuture(response("SETTLED"));
        }
        synchronized JsonObject response(String state) {
            JsonObject result = new JsonObject(); result.addProperty("protocol_version", 1); result.addProperty("call_id", callId);
            result.addProperty("request_sha256", requestHash); result.addProperty("state", state);
            result.add("tool_result", outcome.toJson()); String modelText = outcome.toJson().toString();
            result.addProperty("model_result_text", modelText); result.addProperty("result_sha256", badHash ? "bad" : JobScopedMcpToolRuntime.hash(modelText));
            result.addProperty("disposition", control || outcome.returnsControl() ? outcome.error() ? "STOP_ERROR" : "RETURN_CONTROL" : "CONTINUE");
            return result;
        }
        JsonObject candidate() {
            JsonObject result = new JsonObject(); result.addProperty("protocol_version", 1); result.addProperty("catalog_sha256", digest);
            result.addProperty("finalization_id", "final-1"); result.addProperty("candidate_status", "COMPLETED"); result.addProperty("candidate_text", "Done");
            result.add("execution_receipt", new JsonObject()); result.add("accounting_receipt", new JsonObject()); return result;
        }
    }
    private static JsonElement sorted(JsonElement value) {
        if (value.isJsonObject()) { JsonObject result = new JsonObject(); new TreeMap<>(value.getAsJsonObject().asMap()).forEach((key, item) -> result.add(key, sorted(item))); return result; }
        if (value.isJsonArray()) { JsonArray result = new JsonArray(); value.getAsJsonArray().forEach(item -> result.add(sorted(item))); return result; }
        return value.deepCopy();
    }
}

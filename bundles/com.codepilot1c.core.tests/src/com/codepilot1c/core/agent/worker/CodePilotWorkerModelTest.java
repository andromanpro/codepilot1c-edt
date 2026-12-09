/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.codepilot1c.core.model.LlmRequest;
import com.codepilot1c.core.model.LlmResponse;
import com.codepilot1c.core.model.LlmStreamChunk;
import com.codepilot1c.core.provider.ILlmProvider;
import com.codepilot1c.core.provider.LlmRequestCancellation;
import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.AgentModelException;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.CompletionAccounting;
import com.codepilot1c.runtime.agent.ToolCall;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CodePilotWorkerModelTest {
    @Test public void preservesConfinedMessagesReasoningToolResultsAndExactSchemas() throws Exception {
        FakeProvider provider = new FakeProvider();
        var model = new CodePilotWorkerModel(provider, "chosen-model", "owned-session");
        JsonObject schema = JsonParser.parseString("{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}").getAsJsonObject();
        List<AgentMessage> messages = List.of(new AgentMessage.Text(AgentMessage.Role.SYSTEM, "rules"),
                new AgentMessage.Text(AgentMessage.Role.USER, "task"),
                new AgentMessage.Assistant(Optional.empty(), Optional.of("retained reasoning"),
                        List.of(new ToolCall("call1", "read_file", "{\"path\":\"src/Module.bsl\"}"))),
                new AgentMessage.Tool("call1", "read_file", ToolExecutionResult.success(new JsonObject())));
        var result = model.complete(new AgentModel.Request(messages,
                List.of(new ToolDefinition("read_file", "Read assigned file", schema))), new CancellationSource());
        LlmRequest sent = provider.requests.get(0);
        assertEquals("chosen-model", sent.getModel());
        assertEquals("owned-session", sent.getProviderSessionId());
        assertFalse(sent.isStream());
        assertEquals(4, sent.getMessages().size());
        assertEquals("rules", sent.getMessages().get(0).getContent());
        assertEquals("retained reasoning", sent.getMessages().get(2).getReasoningContent());
        assertEquals("call1", sent.getMessages().get(3).getToolCallId());
        assertTrue(JsonParser.parseString(sent.getMessages().get(3).getContent()).getAsJsonObject().get("ok").getAsBoolean());
        assertEquals(1, sent.getTools().size());
        assertEquals("read_file", sent.getTools().get(0).getName());
        assertEquals(schema, JsonParser.parseString(sent.getTools().get(0).getParametersSchema()));
        provider.responses.get(0).complete(new LlmResponse("reply", "chosen-model", "actual-model", null, "tool_use",
                List.of(new com.codepilot1c.core.model.ToolCall("call2", "read_file", "{}")), "reason"));
        var reply = result.toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertEquals("reply", reply.text().orElseThrow());
        assertEquals("reason", reply.reasoning().orElseThrow());
        assertEquals(new ToolCall("call2", "read_file", "{}"), reply.toolCalls().get(0));
    }

    @Test public void reportsKnownUsageAndLeavesAbsentCostAndGenerationUnavailable() throws Exception {
        FakeProvider provider = new FakeProvider();
        AtomicReference<CompletionAccounting> accounting = new AtomicReference<>();
        var result = new CodePilotWorkerModel(provider, "model", "job").completeObserved(request(),
                new CancellationSource(), accounting::set);
        provider.responses.get(0).complete(new LlmResponse("done", "model", "actual", new LlmResponse.Usage(7, 2, 9), "stop", null));
        result.toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertEquals(9, accounting.get().usage().orElseThrow().totalTokens());
        assertEquals("actual", accounting.get().model());
        assertNull(accounting.get().generationId());
        assertTrue(accounting.get().reportedCost().isEmpty());
    }

    @Test public void inconsistentOptionalUsageDoesNotDropTheValidReply() throws Exception {
        FakeProvider provider = new FakeProvider();
        AtomicReference<CompletionAccounting> accounting = new AtomicReference<>();
        var result = new CodePilotWorkerModel(provider, "model", "job").completeObserved(request(),
                new CancellationSource(), accounting::set);
        provider.responses.get(0).complete(new LlmResponse("done", "model", new LlmResponse.Usage(7, 2, 1), "stop"));
        assertEquals("done", result.toCompletableFuture().get(2, TimeUnit.SECONDS).text().orElseThrow());
        assertTrue(accounting.get().invalidUsage());
        assertTrue(accounting.get().usage().isEmpty());
    }

    @Test public void cancellationIsRequestScopedAndLateAccountingRemainsObservable() throws Exception {
        FakeProvider provider = new FakeProvider();
        var model = new CodePilotWorkerModel(provider, "model", "job");
        CancellationSource cancelled = new CancellationSource();
        AtomicReference<CompletionAccounting> accounting = new AtomicReference<>();
        var first = model.completeObserved(request(), cancelled, accounting::set).toCompletableFuture();
        var second = model.complete(request(), new CancellationSource()).toCompletableFuture();
        cancelled.cancel();
        assertTrue(provider.cancellations.get(0).isCancelled());
        assertFalse(provider.cancellations.get(1).isCancelled());
        assertEquals(0, provider.globalCancellations.get());
        assertFalse(first.isDone());
        provider.responses.get(0).complete(new LlmResponse("late", "model", new LlmResponse.Usage(4, 1, 5), "stop"));
        first.get(2, TimeUnit.SECONDS);
        assertEquals(5, accounting.get().usage().orElseThrow().totalTokens());
        assertFalse(second.isDone());
        provider.responses.get(1).complete(LlmResponse.of("other"));
        assertEquals("other", second.get(2, TimeUnit.SECONDS).text().orElseThrow());
    }

    @Test public void preCancelledRequestNeverEntersTheProvider() {
        FakeProvider provider = new FakeProvider();
        CancellationSource token = new CancellationSource();
        token.cancel();
        assertTrue(new CodePilotWorkerModel(provider, "model", "job").complete(request(), token).toCompletableFuture().isCompletedExceptionally());
        assertTrue(provider.requests.isEmpty());
    }

    @Test public void providerErrorsHaveBodyFreeMessages() {
        FakeProvider provider = new FakeProvider();
        var result = new CodePilotWorkerModel(provider, "model", "job").complete(request(), new CancellationSource()).toCompletableFuture();
        provider.responses.get(0).completeExceptionally(new IllegalStateException("secret response body"));
        var failure = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof AgentModelException);
        assertFalse(failure.toString().contains("secret"));
        assertNull(failure.getCause().getCause());
    }

    @Test public void truncatedAndRepairedToolCallsAreRejectedBeforeExecution() {
        for (LlmResponse response : List.of(new LlmResponse("partial", "model", null, "length"),
                new LlmResponse("", "model", null, "tool_use",
                        List.of(new com.codepilot1c.core.model.ToolCall("id", "write_file", "{}", true))))) {
            FakeProvider provider = new FakeProvider();
            var result = new CodePilotWorkerModel(provider, "model", "job").complete(request(), new CancellationSource()).toCompletableFuture();
            provider.responses.get(0).complete(response);
            var failure = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            assertEquals(AgentModelException.Kind.MALFORMED_RESPONSE, ((AgentModelException) failure.getCause()).kind());
        }
    }

    private AgentModel.Request request() {
        return new AgentModel.Request(List.of(new AgentMessage.Text(AgentMessage.Role.USER, "task")), List.of());
    }

    private static final class FakeProvider implements ILlmProvider {
        final List<LlmRequest> requests = new ArrayList<>();
        final List<LlmRequestCancellation> cancellations = new ArrayList<>();
        final List<CompletableFuture<LlmResponse>> responses = new ArrayList<>();
        final AtomicInteger globalCancellations = new AtomicInteger();
        @Override public String getId() { return "fixture"; }
        @Override public String getDisplayName() { return "Fixture"; }
        @Override public boolean isConfigured() { return true; }
        @Override public boolean supportsStreaming() { return false; }
        @Override public CompletableFuture<LlmResponse> complete(LlmRequest request) { throw new AssertionError("Scoped overload required"); }
        @Override public CompletableFuture<LlmResponse> complete(LlmRequest request, LlmRequestCancellation cancellation) {
            requests.add(request);
            cancellations.add(cancellation);
            CompletableFuture<LlmResponse> future = new CompletableFuture<>();
            responses.add(future);
            return future;
        }
        @Override public void streamComplete(LlmRequest request, java.util.function.Consumer<LlmStreamChunk> consumer) { throw new AssertionError(); }
        @Override public void cancel() { globalCancellations.incrementAndGet(); }
        @Override public void dispose() { }
    }
}

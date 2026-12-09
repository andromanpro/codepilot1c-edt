/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import com.codepilot1c.core.model.LlmMessage;
import com.codepilot1c.core.model.LlmRequest;
import com.codepilot1c.core.model.LlmResponse;
import com.codepilot1c.core.provider.ILlmProvider;
import com.codepilot1c.core.provider.LlmRequestCancellation;
import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.AgentModelException;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.CompletionAccounting;
import com.codepilot1c.runtime.agent.ToolCall;
import com.codepilot1c.runtime.provider.ProviderStreamEvent;

/** Maps the confined worker conversation to a dedicated CodePilot provider session. */
public final class CodePilotWorkerModel implements AgentModel {
    private final ILlmProvider provider;
    private final String model;
    private final String sessionId;

    public CodePilotWorkerModel(ILlmProvider provider, String model, String sessionId) {
        this.provider = Objects.requireNonNull(provider);
        this.model = Objects.requireNonNull(model);
        this.sessionId = Objects.requireNonNull(sessionId);
    }

    @Override public CompletionStage<AgentMessage.Assistant> complete(Request request, CancellationToken token) {
        return completeObserved(request, token, ignored -> { });
    }

    @Override public CompletionStage<AgentMessage.Assistant> completeObserved(Request request, CancellationToken token,
            Consumer<CompletionAccounting> observer) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(token);
        Objects.requireNonNull(observer);
        if (token.isCancelled()) return CompletableFuture.failedFuture(new CancellationException());
        LlmRequestCancellation cancellation = new LlmRequestCancellation();
        token.onCancel(cancellation::cancel);
        LlmRequest.Builder builder = LlmRequest.builder().model(model).providerSessionId(sessionId).stream(false);
        for (AgentMessage message : request.messages()) builder.addMessage(message(message));
        for (var tool : request.tools()) {
            builder.addTool(new com.codepilot1c.core.model.ToolDefinition(
                    tool.name(), tool.description(), tool.inputSchema().toString()));
        }
        final CompletableFuture<LlmResponse> response;
        try {
            response = Objects.requireNonNull(provider.complete(builder.build(), cancellation));
        } catch (RuntimeException | LinkageError failure) {
            return CompletableFuture.failedFuture(providerFailure(token));
        }
        return response.handle((value, failure) -> {
            if (failure != null) throw providerFailure(token);
            if (value == null) throw malformed();
            observer.accept(accounting(value));
            if (value.isLengthLimited()) throw malformed();
            List<ToolCall> calls = value.getToolCalls().stream().map(call -> {
                if (call.isArgumentsRepaired()) throw malformed();
                return new ToolCall(call.getId(), call.getName(), call.getArguments());
            }).toList();
            try {
                return new AgentMessage.Assistant(Optional.of(value.getContent()),
                        Optional.ofNullable(value.getReasoningContent()), calls);
            } catch (IllegalArgumentException failureToNormalize) {
                throw malformed();
            }
        });
    }

    private LlmMessage message(AgentMessage message) {
        if (message instanceof AgentMessage.Text text) {
            return text.role() == AgentMessage.Role.SYSTEM
                    ? LlmMessage.system(text.content()) : LlmMessage.user(text.content());
        }
        if (message instanceof AgentMessage.Assistant assistant) {
            return LlmMessage.assistantWithToolCalls(assistant.text().orElse(""), assistant.reasoning().orElse(null),
                    assistant.toolCalls().stream().map(call -> new com.codepilot1c.core.model.ToolCall(
                            call.id(), call.name(), call.argumentsJson())).toList());
        }
        AgentMessage.Tool tool = (AgentMessage.Tool) message;
        return LlmMessage.toolResult(tool.callId(), tool.result().toJson().toString());
    }

    private CompletionAccounting accounting(LlmResponse response) {
        Optional<ProviderStreamEvent.Usage> usage = Optional.empty();
        boolean invalid = false;
        if (response.getUsage() != null) {
            var reported = response.getUsage();
            try {
                var tokens = new ProviderStreamEvent.Usage(reported.getPromptTokens(), reported.getCompletionTokens(),
                        reported.getTotalTokens());
                if (tokens.inputTokens() + tokens.outputTokens() != tokens.totalTokens()) throw new IllegalArgumentException();
                usage = Optional.of(tokens);
            } catch (IllegalArgumentException failure) {
                invalid = true;
            }
        }
        return new CompletionAccounting(null, label(response.getResolvedModel()), label(response.getFinishReason()),
                usage, Optional.empty(), invalid, false);
    }

    private String label(String value) {
        return value != null && value.matches("[A-Za-z0-9._:/-]{1,200}") ? value : null;
    }

    private RuntimeException providerFailure(CancellationToken token) {
        if (token.isCancelled()) return new CancellationException();
        return new AgentModelException(AgentModelException.Kind.TRANSPORT, "CodePilot provider request failed");
    }

    private AgentModelException malformed() {
        return new AgentModelException(AgentModelException.Kind.MALFORMED_RESPONSE, "CodePilot provider response is incomplete");
    }
}

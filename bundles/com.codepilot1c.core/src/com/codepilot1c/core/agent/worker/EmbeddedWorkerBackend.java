/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.AgentRequest;
import com.codepilot1c.runtime.agent.AgentResult;
import com.codepilot1c.runtime.agent.AgentRunConfig;
import com.codepilot1c.runtime.agent.AgentRuntime;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.CompletionAccounting;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.codepilot1c.runtime.agent.ToolRuntime;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/** Connects the durable worker queue to the bounded host-neutral runtime. */
public final class EmbeddedWorkerBackend implements WorkerBackend {
    @FunctionalInterface
    public interface Host {
        Session open(String jobId, JsonObject specification, PreparedWorkerTask task,
                Consumer<JsonObject> questions) throws IOException;
        default Session open(String jobId, JsonObject specification, PreparedWorkerTask task,
                Consumer<JsonObject> questions, com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
            control.check();
            Session session = open(jobId, specification, task, questions);
            try { control.check(); return session; }
            catch (IOException aborted) {
                try { session.close(); } catch (Exception cleanup) {
                    if (cleanup instanceof InterruptedException) Thread.currentThread().interrupt();
                    aborted.addSuppressed(cleanup);
                }
                throw aborted;
            }
        }
        default void verifyAcceptance(JsonObject specification, JsonObject result) throws IOException {
            throw new IOException("The embedding host cannot verify current native delivery");
        }
        default void verifyAcceptance(JsonObject specification, JsonObject result,
                com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
            control.check();
            verifyAcceptance(specification, result);
            control.check();
        }
    }

    /** Per-attempt model, confined tools and resources owned by the embedding host. */
    public record Session(AgentModel model, ToolRuntime tools, AutoCloseable resources,
            JsonObject executionInfo, Supplier<JsonObject> verification) implements AutoCloseable {
        public Session(AgentModel model, ToolRuntime tools) { this(model, tools, () -> { }); }
        public Session(AgentModel model, ToolRuntime tools, AutoCloseable resources) {
            this(model, tools, resources, new JsonObject());
        }
        public Session(AgentModel model, ToolRuntime tools, AutoCloseable resources, JsonObject executionInfo) {
            this(model, tools, resources, executionInfo, JsonObject::new);
        }
        public Session {
            Objects.requireNonNull(model);
            Objects.requireNonNull(tools);
            Objects.requireNonNull(resources);
            executionInfo = Objects.requireNonNull(executionInfo).deepCopy();
            Objects.requireNonNull(verification);
        }
        @Override public JsonObject executionInfo() { return executionInfo.deepCopy(); }
        @Override public void close() throws Exception { resources.close(); }
    }

    private final Host host;

    public EmbeddedWorkerBackend(Host host) { this.host = Objects.requireNonNull(host); }

    @Override public void verifyAcceptance(JsonObject specification, JsonObject result) throws IOException {
        verifyAcceptance(specification, result, com.codepilot1c.core.edt.development.SourceReceipt.Control.none("worker-audit"));
    }

    @Override public void verifyAcceptance(JsonObject specification, JsonObject result,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        control.check();
        WorkerTestEvidence.verify(specification, result);
        host.verifyAcceptance(specification, result, control);
        control.check();
    }

    @Override public Run start(String jobId, JsonObject specification, Consumer<JsonObject> checkpoint) {
        Job job = new Job(jobId, specification.deepCopy(), checkpoint);
        CompletableFuture.runAsync(job::start);
        return job;
    }

    private final class Job implements Run {
        private final String id;
        private final JsonObject specification;
        private final Consumer<JsonObject> checkpoint;
        private final long started = System.nanoTime();
        private final CompletableFuture<JsonObject> result = new CompletableFuture<>();
        private final CancellationSource cancellation = new CancellationSource();
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private final AtomicBoolean stopping = new AtomicBoolean();
        private final AtomicReference<JsonObject> question = new AtomicReference<>();
        private final Map<CompletableFuture<Void>, String> pendingTools = new LinkedHashMap<>();
        private final Set<CompletableFuture<Void>> pendingModels = new HashSet<>();
        private final List<JsonObject> modelSpans = new ArrayList<>();
        private boolean toolAdmissionClosed;
        private int modelCalls;
        private int modelsSettled;
        private int toolCalls;
        private int toolsSettled;
        private long modelNanos;
        private long toolNanos;
        private BigInteger promptTokens = BigInteger.ZERO;
        private BigInteger completionTokens = BigInteger.ZERO;
        private BigInteger totalTokens = BigInteger.ZERO;
        private BigDecimal reportedCost = BigDecimal.ZERO;
        private int usageReported;
        private int usageInvalid;
        private int costReported;
        private int costInvalid;
        private Session session;
        private AgentRuntime runtime;
        private JsonObject setupFailure;

        Job(String id, JsonObject specification, Consumer<JsonObject> checkpoint) {
            this.id = id;
            this.specification = specification;
            this.checkpoint = checkpoint == null ? ignored -> { } : checkpoint;
        }

        void start() {
            try {
                if (cancelRequested.get()) {
                    settle(null, "CANCELLED");
                    return;
                }
                int steps = specification.get("max_steps").getAsBigDecimal().intValueExact();
                long timeout = specification.get("timeout_ms").getAsBigDecimal().longValueExact();
                if (steps < 1 || steps > 100 || timeout < 100 || timeout > 3_600_000) {
                    throw new IllegalArgumentException("Invalid worker bounds");
                }
                PreparedWorkerTask task = new PreparedWorkerTask(specification);
                var captureControl = com.codepilot1c.core.edt.development.SourceReceipt.Control
                        .forToken(cancellation, "worker-initialize");
                captureControl = new com.codepilot1c.core.edt.development.SourceReceipt.Control(
                        captureControl.cancelled(), started + timeout * 1_000_000, captureControl.purpose(),
                        captureControl.observer(), captureControl.registration());
                session = host.open(id, specification.deepCopy(), task, raised -> {
                    ArchitectQuestionTool.validate(raised);
                    if (!question.compareAndSet(null, raised.deepCopy())) {
                        throw new IllegalStateException("Architect question already raised");
                    }
                }, captureControl);
                List<ToolDefinition> definitions = session.tools().tools();
                Set<String> names = new HashSet<>();
                for (ToolDefinition definition : definitions) {
                    if (!names.add(definition.name())) throw new IllegalArgumentException("Duplicate worker tool");
                }
                if (!names.equals(task.tools())) throw new IllegalArgumentException("Worker catalog differs from assignment");
                runtime = new AgentRuntime(this::completeModel, new TrackedTools(),
                        new AgentRunConfig(steps, Duration.ofMillis(timeout)));
                AgentRequest request = task.request(id, specification);
                runtime.run(request, cancellation).whenComplete((value, failure) ->
                        settle(value, failure == null ? null : "EXECUTION_FAILED"));
            } catch (IOException | RuntimeException | LinkageError failure) {
                setupFailure = setupDiagnostics(failure);
                settle(null, "SETUP_FAILED");
            }
        }

        private JsonObject setupDiagnostics(Throwable failure) {
            JsonArray causes = new JsonArray();
            for (Throwable cause = failure; cause != null && causes.size() < 8; cause = cause.getCause()) {
                JsonObject item = new JsonObject();
                item.addProperty("type", cause.getClass().getName());
                JsonArray frames = new JsonArray();
                StackTraceElement[] stack = cause.getStackTrace();
                for (int index = 0; index < Math.min(stack.length, 12); index++) {
                    JsonObject frame = new JsonObject();
                    frame.addProperty("class", stack[index].getClassName());
                    frame.addProperty("method", stack[index].getMethodName());
                    frame.addProperty("line", stack[index].getLineNumber());
                    frames.add(frame);
                }
                item.add("frames", frames);
                causes.add(item);
            }
            JsonObject diagnostics = new JsonObject();
            diagnostics.addProperty("phase", "setup");
            diagnostics.add("causes", causes);
            return diagnostics;
        }

        private CompletionStage<AgentMessage.Assistant> completeModel(
                AgentModel.Request request, CancellationToken token) {
            CompletableFuture<Void> settled = new CompletableFuture<>();
            JsonObject span = new JsonObject();
            synchronized (this) {
                if (toolAdmissionClosed || token.isCancelled()) {
                    return CompletableFuture.failedFuture(new java.util.concurrent.CancellationException());
                }
                modelCalls++;
                pendingModels.add(settled);
                span.addProperty("request_index", modelCalls);
                span.addProperty("requested_model", PreparedWorkerTask.text(specification, "model"));
                span.addProperty("status", "RUNNING");
                span.addProperty("duration_complete", false);
                span.add("usage", JsonNull.INSTANCE);
                span.addProperty("usage_status", "unavailable");
                span.add("cost", JsonNull.INSTANCE);
                span.addProperty("cost_status", "unavailable");
                modelSpans.add(span);
            }
            publish();
            AtomicReference<CompletionAccounting> accounting = new AtomicReference<>();
            CompletableFuture<AgentMessage.Assistant> exposed = new CompletableFuture<>();
            final CompletionStage<AgentMessage.Assistant> actual;
            long beginning = System.nanoTime();
            try {
                actual = Objects.requireNonNull(session.model().completeObserved(request, token, accounting::set));
            } catch (RuntimeException | LinkageError failure) {
                modelFinished(settled, span, beginning, accounting.get(), false, token.isCancelled());
                return CompletableFuture.failedFuture(failure);
            }
            actual.whenComplete((value, failure) -> {
                modelFinished(settled, span, beginning, accounting.get(), failure == null, token.isCancelled());
                if (failure == null) exposed.complete(value);
                else exposed.completeExceptionally(failure);
            });
            return exposed;
        }

        private void modelFinished(CompletableFuture<Void> settled, JsonObject span, long beginning,
                CompletionAccounting accounting, boolean success, boolean cancelled) {
            synchronized (this) {
                pendingModels.remove(settled);
                modelsSettled++;
                long elapsed = System.nanoTime() - beginning;
                modelNanos += elapsed;
                span.addProperty("duration_ms", elapsed / 1_000_000.0);
                span.addProperty("duration_complete", true);
                String status = "FAILED";
                if (success) status = "COMPLETED";
                else if (cancelled) status = "CANCELLED";
                span.addProperty("status", status);
                span.addProperty("generation_id", accounting == null ? null : accounting.generationId());
                span.addProperty("resolved_model", accounting == null ? null : accounting.model());
                span.addProperty("finish_reason", accounting == null ? null : accounting.finishReason());
                if (accounting != null) retainAccounting(span, accounting);
            }
            settled.complete(null);
            publish();
        }

        private void retainAccounting(JsonObject span, CompletionAccounting accounting) {
            if (accounting.invalidUsage()) {
                usageInvalid++;
                span.addProperty("usage_status", "invalid");
            }
            accounting.usage().ifPresent(usage -> {
                usageReported++;
                promptTokens = promptTokens.add(BigInteger.valueOf(usage.inputTokens()));
                completionTokens = completionTokens.add(BigInteger.valueOf(usage.outputTokens()));
                totalTokens = totalTokens.add(BigInteger.valueOf(usage.totalTokens()));
                JsonObject values = new JsonObject();
                values.addProperty("prompt_tokens", usage.inputTokens());
                values.addProperty("completion_tokens", usage.outputTokens());
                values.addProperty("total_tokens", usage.totalTokens());
                span.add("usage", values);
                span.addProperty("usage_status", "reported");
            });
            if (accounting.invalidCost()) {
                costInvalid++;
                span.addProperty("cost_status", "invalid");
            }
            accounting.reportedCost().ifPresent(cost -> {
                costReported++;
                reportedCost = reportedCost.add(cost);
                span.addProperty("cost", cost);
                span.addProperty("cost_status", "reported");
            });
        }

        private final class TrackedTools implements ToolRuntime {
            @Override public List<ToolDefinition> tools() { return session.tools().tools(); }

            @Override public CompletionStage<ToolExecutionResult> execute(
                    String name, JsonObject arguments, CancellationToken token) {
                CompletableFuture<Void> settled = new CompletableFuture<>();
                synchronized (Job.this) {
                    if (toolAdmissionClosed || token.isCancelled()) {
                        return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_CANCELLED", "Worker cancelled"));
                    }
                    pendingTools.put(settled, name);
                    toolCalls++;
                }
                long beginning = System.nanoTime();
                CompletableFuture<ToolExecutionResult> exposed = new CompletableFuture<>();
                final CompletionStage<ToolExecutionResult> actual;
                try {
                    actual = Objects.requireNonNull(session.tools().execute(name, arguments, token));
                } catch (RuntimeException failure) {
                    toolFinished(settled, beginning);
                    return CompletableFuture.failedFuture(failure);
                }
                // Runtime cancellation may cancel exposed. Only actual completion settles the tool.
                actual.whenComplete((value, failure) -> {
                    toolFinished(settled, beginning);
                    if (failure == null) exposed.complete(value);
                    else exposed.completeExceptionally(failure);
                });
                return exposed;
            }
        }

        private void toolFinished(CompletableFuture<Void> settled, long beginning) {
            synchronized (this) {
                pendingTools.remove(settled);
                toolsSettled++;
                toolNanos += System.nanoTime() - beginning;
            }
            settled.complete(null);
            publish();
        }

        private void settle(AgentResult value, String error) {
            if (!stopping.compareAndSet(false, true)) return;
            CompletableFuture<?>[] pending;
            synchronized (this) {
                toolAdmissionClosed = true;
                List<CompletableFuture<Void>> operations = new ArrayList<>(pendingTools.keySet());
                operations.addAll(pendingModels);
                pending = operations.toArray(CompletableFuture[]::new);
            }
            cancellation.cancel();
            CompletableFuture.allOf(pending).whenComplete((ignored, failure) -> finish(value, error));
        }

        private void finish(AgentResult value, String error) {
            if (runtime != null) runtime.close();
            try {
                if (session != null) session.close();
            } catch (Exception | LinkageError closeFailure) {
                if (closeFailure instanceof InterruptedException) Thread.currentThread().interrupt();
                error = "RESOURCE_CLOSE_FAILED";
            }
            JsonObject verification = new JsonObject();
            try {
                if (session != null) verification = session.verification().get().deepCopy();
            } catch (RuntimeException | LinkageError unavailable) {
                error = "VERIFICATION_SNAPSHOT_FAILED";
            }
            String status;
            if (value != null && value.status() == AgentResult.Status.TIMED_OUT) status = "TIMED_OUT";
            else if (cancelRequested.get() || value != null && value.status() == AgentResult.Status.CANCELLED) status = "CANCELLED";
            else if (error != null || value == null || value.status() != AgentResult.Status.COMPLETED) status = "FAILED";
            else status = question.get() == null ? "COMPLETED" : "WAITING_ARCHITECT";
            JsonObject output = new JsonObject();
            output.addProperty("status", status);
            output.addProperty("response", value == null ? "" : value.text().orElse(""));
            if (setupFailure != null) output.add("failure_diagnostics", setupFailure.deepCopy());
            if (session != null) output.add("execution_info", session.executionInfo());
            if (!verification.isEmpty()) output.add("verification", verification);
            if (verification.has("requires_state_verification") && verification.get("requires_state_verification").getAsBoolean()) {
                output.addProperty("requires_state_verification", true);
            }
            if (question.get() != null) output.add("question", question.get().deepCopy());
            JsonObject metrics = metrics();
            metrics.addProperty("frozen", true);
            output.add("metrics", metrics);
            if (!Set.of("COMPLETED", "WAITING_ARCHITECT").contains(status)) {
                output.addProperty("error_code", error != null ? error
                        : value != null && value.error().isPresent() ? value.error().get().code().name() : status);
                if (!"FAILED".equals(status) || metrics.get("tool_calls").getAsInt() > 0
                        || "RESOURCE_CLOSE_FAILED".equals(error)) {
                    output.addProperty("requires_state_verification", true);
                }
            }
            result.complete(output);
        }

        private synchronized JsonObject metrics() {
            JsonObject value = new JsonObject();
            value.addProperty("wall_time_ms", (System.nanoTime() - started) / 1_000_000.0);
            value.addProperty("model_requests", modelCalls);
            value.addProperty("model_settled_calls", modelsSettled);
            value.addProperty("model_time_ms", modelNanos / 1_000_000.0);
            value.addProperty("tool_calls", toolCalls);
            value.addProperty("tool_settled_calls", toolsSettled);
            value.addProperty("tool_time_ms", toolNanos / 1_000_000.0);
            value.addProperty("durations_complete", pendingModels.isEmpty() && pendingTools.isEmpty());
            value.addProperty("frozen", false);
            value.add("usage", JsonNull.INSTANCE);
            if (usageReported > 0) {
                JsonObject usage = new JsonObject();
                usage.addProperty("prompt_tokens", promptTokens);
                usage.addProperty("completion_tokens", completionTokens);
                usage.addProperty("total_tokens", totalTokens);
                value.add("usage", usage);
            }
            value.addProperty("usage_status", accountingStatus(usageReported, usageInvalid));
            value.addProperty("usage_reported_requests", usageReported);
            value.addProperty("usage_invalid_requests", usageInvalid);
            value.add("cost", JsonNull.INSTANCE);
            if (costReported > 0) value.addProperty("cost", reportedCost);
            value.addProperty("cost_status", accountingStatus(costReported, costInvalid));
            value.addProperty("cost_reported_requests", costReported);
            value.addProperty("cost_invalid_requests", costInvalid);
            value.addProperty("cost_unit", "provider_reported");
            JsonArray spans = new JsonArray();
            for (JsonObject span : modelSpans) spans.add(span.deepCopy());
            value.add("model_spans", spans);
            return value;
        }

        @Override public synchronized Activity activity() {
            List<String> tools = pendingTools.values().stream().distinct().toList();
            Phase phase;
            if (stopping.get()) phase = Phase.FINISHING;
            else if (!tools.isEmpty()) phase = Phase.RUNNING_TOOL;
            else if (!pendingModels.isEmpty()) phase = Phase.WAITING_FOR_MODEL;
            else if (modelCalls == 0) phase = Phase.PREPARING;
            else phase = Phase.BETWEEN_CALLS;
            return new Activity(phase, tools);
        }

        @Override public synchronized Observation observation() {
            return new Observation(activity(), metrics());
        }

        private String accountingStatus(int reported, int invalid) {
            if (reported == 0) return invalid > 0 ? "invalid" : "unavailable";
            return reported == modelCalls ? "reported" : "partial";
        }

        private void publish() {
            if (result.isDone()) return;
            JsonObject event = new JsonObject();
            event.add("metrics", metrics());
            try { checkpoint.accept(event); }
            catch (RuntimeException ignored) { /* Queue owns persistence failure handling. */ }
        }

        @Override public CompletableFuture<JsonObject> result() { return result; }
        @Override public void cancel() { cancelRequested.set(true); cancellation.cancel(); }
    }
}

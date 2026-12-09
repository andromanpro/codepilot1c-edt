/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.cli.command;

import java.io.Reader;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.codepilot1c.cli.ExitCodes;
import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.AgentModelException;
import com.codepilot1c.runtime.agent.AgentRequest;
import com.codepilot1c.runtime.agent.AgentResult;
import com.codepilot1c.runtime.agent.AgentRunConfig;
import com.codepilot1c.runtime.agent.AgentRuntime;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.JobScopedMcpToolRuntime;
import com.codepilot1c.runtime.agent.OpenAiCompatibleAgentModel;
import com.codepilot1c.runtime.mcp.McpClient;
import com.codepilot1c.runtime.provider.RuntimeProviderFactory;
import com.google.gson.JsonObject;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** Process-scoped worker using only the host-issued catalog and local recording provider. */
@Command(name = "worker", mixinStandardHelpOptions = true, description = "Execute one private host-issued worker lease.")
final class AgentWorkerCommand implements java.util.concurrent.Callable<Integer> {
    private final RootCommand root;
    @Option(names = "--bootstrap", required = true) private Path bootstrapPath;

    AgentWorkerCommand(RootCommand root) { this.root = root; }

    @Override public Integer call() {
        try (WorkerJobBootstrap bootstrap = WorkerJobBootstrap.read(bootstrapPath);
                var mcpConfiguration = bootstrap.mcpConfiguration();
                McpClient client = new McpClient(mcpConfiguration, directClient());
                var providerConfiguration = bootstrap.providerConfiguration();
                var provider = new RuntimeProviderFactory(directClient()).create(providerConfiguration)) {
            await(client.initialize(), bootstrap);
            JsonObject result = run(bootstrap, JobScopedMcpToolRuntime.transport(client),
                    new OpenAiCompatibleAgentModel(provider), root.services().in());
            root.services().out().println(result.toString());
            root.services().out().flush();
            return result.get("finalize_acknowledged").getAsBoolean() && !result.has("failure_code") ? ExitCodes.OK : ExitCodes.FAILURE;
        } catch (Exception failure) {
            root.services().out().println("{\"status\":\"failed\",\"code\":\"WORKER_EXECUTION_FAILED\"}");
            root.services().out().flush();
            return ExitCodes.FAILURE;
        }
    }

    static JsonObject run(WorkerJobBootstrap bootstrap, JobScopedMcpToolRuntime.Transport transport,
            AgentModel model, Reader parentInput) throws Exception {
        CancellationSource cancellation = new CancellationSource();
        Path journal = bootstrap.output().resolve("controller-journal.ndjson");
        Files.createFile(journal);
        Path resultPath = bootstrap.output().resolve("controller-result.json");
        if (Files.exists(resultPath)) throw new IllegalStateException("OUTPUT_ALREADY_USED");
        Consumer<JsonObject> events = event -> {
            try {
                Files.writeString(journal, event.toString() + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            } catch (Exception failure) { throw new IllegalStateException("WORKER_JOURNAL_FAILED"); }
        };
        long started = System.nanoTime();
        JsonObject result = new JsonObject();
        result.addProperty("schema_version", 1);
        result.addProperty("finalize_acknowledged", false);
        BoundModel bounded = new BoundModel(model, bootstrap);
        try (ParentInputWatch watcher = new ParentInputWatch(parentInput, cancellation);
                JobScopedMcpToolRuntime tools = await(JobScopedMcpToolRuntime.connect(transport, bootstrap.identity(),
                        bootstrap::safeText, cancellation::cancel, events), bootstrap)) {
            AgentResult outcome;
            try (AgentRuntime runtime = new AgentRuntime(bounded, tools,
                    new AgentRunConfig(bootstrap.identity().maxSteps(), bootstrap.remaining()))) {
                outcome = runtime.run(new AgentRequest(bootstrap.identity().jobId(), tools.preparedMessages()), cancellation)
                        .get(bootstrap.remaining().plusSeconds(1).toNanos(), TimeUnit.NANOSECONDS);
            }
            awaitCleanup(bounded.settled(), bootstrap);
            awaitCleanup(tools.settled(), bootstrap);
            String reason = bounded.stepLimit ? "step_limit" : outcome.status().name().toLowerCase(Locale.ROOT);
            boolean completed = outcome.status() == AgentResult.Status.COMPLETED && tools.failureCode() == null && !bounded.stepLimit;
            String text = outcome.text().orElseGet(() -> outcome.error().map(error -> error.code().name()).orElse("WORKER_FAILED"));
            if (!bootstrap.safeText(text)) { text = "UNSAFE_CANDIDATE_REJECTED"; completed = false; }
            JsonObject execution = new JsonObject();
            execution.addProperty("termination_reason", reason);
            execution.addProperty("model_steps", bounded.offeredSteps);
            execution.addProperty("model_steps_scope", "offered_dynamic_calls_plus_final_answer");
            execution.addProperty("model_requests", outcome.steps());
            execution.addProperty("model_requests_scope", "agent_model_completions_started");
            execution.addProperty("model", "deepseek/deepseek-v4.1-flash");
            execution.addProperty("reasoning_effort", "none");
            execution.addProperty("max_output_tokens", 2048);
            execution.addProperty("network_route", "system-proxy");
            execution.addProperty("provenance", "controller");
            execution.addProperty("profile_manifest_sha256", bootstrap.profileHash());
            execution.addProperty("profile_manifest_authority", "host");
            execution.addProperty("duration_ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            execution.addProperty("state_verification_required", !completed && tools.toolCalls() > 0);
            JsonObject accounting = new JsonObject();
            accounting.addProperty("provenance", "host_recording_provider");
            accounting.addProperty("usage_status", "unavailable");
            accounting.addProperty("cost_status", "unavailable");
            accounting.addProperty("http_request_count_status", "unavailable");
            JsonObject candidate = new JsonObject();
            candidate.addProperty("protocol_version", 1);
            candidate.addProperty("catalog_sha256", bootstrap.identity().catalogSha256());
            candidate.addProperty("finalization_id", "final-1");
            candidate.addProperty("candidate_status", completed ? "COMPLETED" : "FAILED");
            candidate.addProperty("candidate_text", text);
            candidate.add("execution_receipt", execution);
            candidate.add("accounting_receipt", accounting);
            await(tools.finalizeCandidate(candidate), bootstrap);
            result.addProperty("candidate_status", completed ? "COMPLETED" : "FAILED");
            result.addProperty("termination_reason", reason);
            result.addProperty("model_steps", bounded.offeredSteps);
            result.addProperty("model_requests", outcome.steps());
            result.addProperty("native_calls", tools.toolCalls());
            result.addProperty("finalize_acknowledged", tools.finalizeAcknowledged());
            if (tools.failureCode() != null) result.addProperty("failure_code", tools.failureCode());
        } catch (Exception failure) {
            cancellation.cancel();
            result.addProperty("failure_code", "WORKER_EXECUTION_FAILED");
            try { awaitCleanup(bounded.settled(), bootstrap); }
            catch (Exception unsettled) { result.addProperty("cleanup_failure", "WORKER_MODEL_UNSETTLED"); }
        }
        Path temporary = Files.createTempFile(bootstrap.output(), "result-", ".tmp");
        try {
            Files.writeString(temporary, result.toString() + "\n", StandardCharsets.UTF_8);
            Files.move(temporary, resultPath, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temporary); }
        return result;
    }

    private static <T> T await(CompletionStage<T> stage, WorkerJobBootstrap bootstrap) throws Exception {
        return stage.toCompletableFuture().get(bootstrap.remaining().toNanos(), TimeUnit.NANOSECONDS);
    }
    private static void awaitCleanup(CompletionStage<Void> stage, WorkerJobBootstrap bootstrap) throws Exception {
        Duration budget = Duration.ofSeconds(5);
        try { if (bootstrap.remaining().compareTo(budget) > 0) budget = bootstrap.remaining(); }
        catch (IllegalStateException expired) { /* Resource settlement retains a short cleanup grace. */ }
        stage.toCompletableFuture().get(budget.plusSeconds(3).toNanos(), TimeUnit.NANOSECONDS);
    }
    private static HttpClient directClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(new ProxySelector() {
                    @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                    @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException failure) { }
                }).build();
    }

    /** A process-lifetime daemon owns the blocking pipe read. Normal exit never waits for an open parent pipe. */
    static final class ParentInputWatch implements AutoCloseable {
        private final AtomicBoolean open = new AtomicBoolean(true);
        ParentInputWatch(Reader input, CancellationSource cancellation) {
            Thread reader = new Thread(() -> {
                try { while (open.get() && input.read() != -1) { /* Parent uses EOF as the cancellation signal. */ } }
                catch (Exception failure) { /* A broken parent pipe is also cancellation. */ }
                if (open.getAndSet(false)) cancellation.cancel();
            }, "codepilot-worker-parent-input");
            reader.setDaemon(true);
            reader.start();
        }
        @Override public void close() { open.set(false); }
    }

    private static final class BoundModel implements AgentModel {
        private final AgentModel delegate;
        private final WorkerJobBootstrap bootstrap;
        private CompletableFuture<Void> settled = CompletableFuture.completedFuture(null);
        private int offeredSteps;
        private boolean stepLimit;
        BoundModel(AgentModel delegate, WorkerJobBootstrap bootstrap) { this.delegate = delegate; this.bootstrap = bootstrap; }
        synchronized CompletionStage<Void> settled() { return settled.copy(); }
        @Override public synchronized CompletionStage<AgentMessage.Assistant> complete(Request request, CancellationToken cancellation) {
            CompletionStage<AgentMessage.Assistant> actual = delegate.complete(request, cancellation);
            CompletableFuture<Void> drained = new CompletableFuture<>();
            settled = drained;
            CompletionStage<AgentMessage.Assistant> observed = actual.thenApply(assistant -> {
                int offered = Math.max(1, assistant.toolCalls().size());
                synchronized (this) {
                    if (offeredSteps + offered > bootstrap.identity().maxSteps()) {
                        stepLimit = true;
                        throw new AgentModelException(AgentModelException.Kind.MALFORMED_RESPONSE, "Worker step bound reached");
                    }
                    offeredSteps += offered;
                }
                boolean safe = assistant.text().map(bootstrap::safeText).orElse(true)
                        && assistant.reasoning().map(bootstrap::safeText).orElse(true)
                        && assistant.toolCalls().stream().allMatch(call -> bootstrap.safeText(call.name()) && bootstrap.safeText(call.argumentsJson()));
                if (!safe) throw new AgentModelException(AgentModelException.Kind.MALFORMED_RESPONSE, "Unsafe worker response rejected");
                return assistant;
            });
            observed.whenComplete((ignored, failure) -> drained.complete(null));
            // Cancel the delegate stage while keeping the observation's settlement separately owned.
            return new CompletableFuture<AgentMessage.Assistant>() {
                { observed.whenComplete((value, failure) -> { if (failure == null) complete(value); else completeExceptionally(failure); }); }
                @Override public boolean cancel(boolean interrupt) { actual.toCompletableFuture().cancel(interrupt); return false; }
            };
        }
    }
}

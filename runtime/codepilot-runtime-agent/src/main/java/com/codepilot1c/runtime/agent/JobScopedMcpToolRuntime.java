/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.runtime.agent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Predicate;

import com.codepilot1c.runtime.mcp.McpClient;
import com.codepilot1c.runtime.mcp.McpClientException;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Native tools projected from one host-owned worker facade lease. */
public final class JobScopedMcpToolRuntime implements ToolRuntime, AutoCloseable {
    private static final Gson JSON = new Gson();

    /** A successful service response, without its outer MCP envelope. */
    @FunctionalInterface public interface Transport {
        CompletionStage<JsonObject> call(String service, JsonObject arguments);
    }

    public record Identity(String jobId, String leaseId, int attempt, String specificationSha256,
            String catalogSha256, int maxSteps, long timeoutMillis, long deadlineEpochMillis) {
        public Identity {
            require(UUID.fromString(jobId).toString().equals(jobId) && UUID.fromString(leaseId).toString().equals(leaseId), "INVALID_JOB_IDENTITY");
            require(attempt >= 1 && maxSteps >= 1 && maxSteps <= 100 && timeoutMillis >= 100 && timeoutMillis <= 3_600_000
                    && deadlineEpochMillis > 0,
                    "INVALID_JOB_BOUNDS");
            require(specificationSha256.matches("[a-f0-9]{64}") && catalogSha256.matches("[a-f0-9]{64}"), "INVALID_JOB_DIGEST");
        }
    }

    public static final class ServiceFailure extends RuntimeException {
        private final String code;
        public ServiceFailure(String code) { super(code); this.code = code; }
        public String code() { return code; }
    }

    /** The request may have reached the host. Only result lookup is safe. */
    public static final class TransportUncertain extends RuntimeException {
        public TransportUncertain() { super("WORKER_RESPONSE_UNCERTAIN"); }
    }

    private final Transport transport;
    private final Identity identity;
    private final Predicate<String> safeText;
    private final Runnable abort;
    private final Consumer<JsonObject> journal;
    private final long deadline;
    private final List<ToolDefinition> definitions;
    private final Map<String, ToolDefinition> byName;
    private final List<AgentMessage> messages;
    private final ExecutorService executor;
    private CompletableFuture<Void> settled = CompletableFuture.completedFuture(null);
    private int sequence;
    private boolean active;
    private boolean admissionClosed;
    private String disposition = "CONTINUE";
    private String failureCode;
    private boolean acknowledged;
    private CompletableFuture<Void> finalization;
    private JsonObject finalCandidate;

    private JobScopedMcpToolRuntime(Transport transport, Identity identity, Predicate<String> safeText,
            Runnable abort, Consumer<JsonObject> journal, long deadline, JsonObject catalog) {
        this.transport = transport;
        this.identity = identity;
        this.safeText = safeText;
        this.abort = abort;
        this.journal = journal;
        this.deadline = deadline;
        require(integer(catalog, "protocol_version") == 1 && text(catalog, "job_id").equals(identity.jobId())
                && text(catalog, "lease_id").equals(identity.leaseId()) && integer(catalog, "attempt") == identity.attempt()
                && text(catalog, "specification_sha256").equals(identity.specificationSha256())
                && integer(catalog, "max_steps") == identity.maxSteps() && integer(catalog, "timeout_ms") == identity.timeoutMillis()
                && integer(catalog, "deadline_epoch_ms") == identity.deadlineEpochMillis(), "CATALOG_IDENTITY_MISMATCH");
        JsonArray prepared = catalog.getAsJsonArray("prepared_messages");
        require(prepared != null && prepared.size() == 2, "INVALID_PREPARED_MESSAGES");
        List<AgentMessage> input = new ArrayList<>();
        for (int index = 0; index < 2; index++) {
            JsonObject value = prepared.get(index).getAsJsonObject();
            AgentMessage.Role role = index == 0 ? AgentMessage.Role.SYSTEM : AgentMessage.Role.USER;
            String content = text(value, "content");
            require(text(value, "role").equals(role.name()) && safeText.test(content), "INVALID_PREPARED_MESSAGES");
            input.add(new AgentMessage.Text(role, content));
        }
        messages = List.copyOf(input);
        JsonArray tools = catalog.getAsJsonArray("tools");
        require(tools != null && tools.size() >= 1 && tools.size() <= 30, "INVALID_NATIVE_CATALOG");
        Map<String, ToolDefinition> selected = new LinkedHashMap<>();
        for (JsonElement element : tools) {
            JsonObject value = element.getAsJsonObject();
            String name = text(value, "name");
            require(name.matches("[A-Za-z_][A-Za-z0-9_.-]{0,119}") && !selected.containsKey(name), "INVALID_NATIVE_TOOL_NAME");
            JsonElement annotations = value.get("annotations");
            Optional<ToolAnnotations> hints = annotations == null || annotations.isJsonNull() ? Optional.empty()
                    : Optional.of(JSON.fromJson(annotations, ToolAnnotations.class));
            selected.put(name, new ToolDefinition(name, text(value, "description"), value.getAsJsonObject("input_schema"),
                    hints, bool(value, "returns_control")));
        }
        byName = Map.copyOf(selected);
        definitions = List.copyOf(selected.values());
        executor = Executors.newSingleThreadExecutor(action -> {
            Thread thread = new Thread(action, "codepilot-worker-facade");
            thread.setDaemon(true);
            return thread;
        });
    }

    public static CompletionStage<JobScopedMcpToolRuntime> connect(Transport transport, Identity identity,
            Predicate<String> safeText, Runnable abort, Consumer<JsonObject> journal) {
        long remaining = Math.min(identity.timeoutMillis(), identity.deadlineEpochMillis() - System.currentTimeMillis());
        require(remaining > 0, "WORKER_LEASE_EXPIRED");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remaining);
        JsonObject request = new JsonObject();
        request.addProperty("protocol_version", 1);
        request.addProperty("job_id", identity.jobId());
        request.addProperty("attempt", identity.attempt());
        request.addProperty("specification_sha256", identity.specificationSha256());
        return transport.call("worker_catalog", request).thenApply(response -> {
            String raw = text(response, "catalog_json");
            require(safeText.test(raw) && hash(raw).equals(identity.catalogSha256())
                    && identity.catalogSha256().equals(text(response, "catalog_sha256")), "CATALOG_HASH_MISMATCH");
            JsonObject catalog = JsonParser.parseString(raw).getAsJsonObject();
            require(safeText.test(catalog.toString()), "CAPABILITY_IN_CATALOG");
            return new JobScopedMcpToolRuntime(transport, identity, safeText, abort, journal, deadline, catalog);
        });
    }

    public static Transport transport(McpClient client) {
        return (service, arguments) -> client.callTool(service, arguments).handle((result, failure) -> {
            if (failure != null) {
                Throwable cause = unwrap(failure);
                if (cause instanceof McpClientException mcp && mcp.kind() == McpClientException.Kind.TRANSPORT) throw new TransportUncertain();
                throw new CompletionException(cause);
            }
            JsonObject raw = result.rawResult();
            JsonArray content = raw.getAsJsonArray("content");
            require(content != null && content.size() == 1 && text(content.get(0).getAsJsonObject(), "type").equals("text"), "INVALID_SERVICE_ENVELOPE");
            JsonObject body = JsonParser.parseString(text(content.get(0).getAsJsonObject(), "text")).getAsJsonObject();
            if (result.isError()) throw new ServiceFailure(text(body, "code"));
            return body;
        });
    }

    public List<AgentMessage> preparedMessages() { return messages; }
    @Override public List<ToolDefinition> tools() { return definitions; }
    public synchronized int toolCalls() { return sequence; }
    public synchronized String disposition() { return disposition; }
    public synchronized String failureCode() { return failureCode; }
    public synchronized boolean finalizeAcknowledged() { return acknowledged; }
    public synchronized CompletionStage<Void> settled() { return settled.copy(); }

    @Override public CompletionStage<ToolExecutionResult> execute(String name, JsonObject arguments, CancellationToken cancellation) {
        final int number;
        final CompletableFuture<Void> drained;
        synchronized (this) {
            require(!admissionClosed && !active && !cancellation.isCancelled(), "WORKER_ADMISSION_CLOSED");
            require(byName.containsKey(name) && sequence < identity.maxSteps() && safeText.test(arguments.toString()), "WORKER_CALL_NOT_ADMITTED");
            number = ++sequence;
            active = true;
            settled = drained = new CompletableFuture<>();
        }
        // AgentRuntime may cancel its observation. The actual host stage still drains.
        CompletableFuture<ToolExecutionResult> result = new CompletableFuture<>() {
            @Override public boolean cancel(boolean interrupt) { closeAdmission(); return false; }
        };
        Runnable action = () -> {
            ToolExecutionResult outcome = null;
            Throwable error = null;
            try (CancellationToken.Registration ignored = cancellation.onCancel(this::closeAdmission)) {
                outcome = call(number, name, arguments.deepCopy());
            } catch (Throwable failure) {
                String code = failure instanceof ServiceFailure service ? service.code() : "WORKER_PROTOCOL_FAILED";
                synchronized (this) {
                    failureCode = code != null && code.matches("[A-Z][A-Z0-9_]{0,119}") && safeText.test(code) ? code : "WORKER_PROTOCOL_FAILED";
                    admissionClosed = true;
                }
                error = new IllegalStateException(failureCode());
                try { abort.run(); }
                catch (RuntimeException ignored) { /* Admission is already closed. */ }
            } finally {
                synchronized (this) { active = false; }
                drained.complete(null);
            }
            if (error == null) result.complete(outcome);
            else result.completeExceptionally(error);
        };
        try { executor.execute(action); }
        catch (RejectedExecutionException closed) {
            synchronized (this) { active = false; admissionClosed = true; failureCode = "WORKER_ADMISSION_CLOSED"; }
            drained.complete(null);
            try { abort.run(); }
            catch (RuntimeException ignored) { /* Admission is already closed. */ }
            result.completeExceptionally(new IllegalStateException("WORKER_ADMISSION_CLOSED"));
        }
        return result;
    }

    private ToolExecutionResult call(int number, String name, JsonObject arguments) throws Exception {
        String id = "call-" + number;
        JsonObject dispatch = new JsonObject();
        dispatch.addProperty("protocol_version", 1);
        dispatch.addProperty("action", "dispatch");
        dispatch.addProperty("catalog_sha256", identity.catalogSha256());
        dispatch.addProperty("call_id", id);
        dispatch.addProperty("call_sequence", number);
        dispatch.addProperty("tool", name);
        dispatch.add("arguments", arguments);
        JsonObject claim = dispatch.deepCopy();
        claim.remove("protocol_version");
        claim.remove("action");
        String requestHash = hash(JSON.toJson(canonical(claim)));
        JsonObject operation = dispatch;
        JsonObject response;
        while (true) {
            require(System.nanoTime() < deadline, "WORKER_LEASE_EXPIRED");
            try {
                response = await(transport.call("worker_call", operation), deadline);
            } catch (TransportUncertain uncertain) {
                operation = lookup(id);
                pause();
                continue;
            } catch (ServiceFailure refused) {
                if (operation != dispatch && "WORKER_CALL_NOT_FOUND".equals(refused.code())) {
                    pause();
                    continue;
                }
                throw refused;
            }
            require(integer(response, "protocol_version") == 1 && text(response, "call_id").equals(id)
                    && text(response, "request_sha256").equals(requestHash), "WORKER_CALL_RECEIPT_MISMATCH");
            String state = text(response, "state");
            require(Set.of("CLAIMED", "RUNNING", "SETTLED").contains(state), "INVALID_WORKER_CALL_STATE");
            if (state.equals("SETTLED")) break;
            operation = lookup(id);
            pause();
        }
        String modelText = text(response, "model_result_text");
        JsonObject body = response.getAsJsonObject("tool_result");
        require(body != null && body.keySet().equals(Set.of("ok", "code", "message", "data")), "INVALID_NATIVE_RESULT");
        ToolExecutionResult result = new ToolExecutionResult(!bool(body, "ok"), text(body, "code"), text(body, "message"), body.get("data"));
        require(safeText.test(modelText) && hash(modelText).equals(text(response, "result_sha256"))
                && result.toJson().toString().equals(modelText), "WORKER_RESULT_RECEIPT_MISMATCH");
        String actual = text(response, "disposition");
        boolean control = byName.get(name).returnsControl() || result.returnsControl();
        String expected = control ? result.error() ? "STOP_ERROR" : "RETURN_CONTROL" : "CONTINUE";
        require(actual.equals(expected), "INVALID_WORKER_DISPOSITION");
        synchronized (this) { disposition = actual; admissionClosed |= control; }
        JsonObject receipt = new JsonObject();
        receipt.addProperty("event", "native_call_settled");
        receipt.addProperty("call_id", id);
        receipt.addProperty("request_sha256", requestHash);
        receipt.addProperty("result_sha256", hash(modelText));
        receipt.addProperty("disposition", actual);
        journal.accept(receipt);
        return result;
    }

    public CompletionStage<Void> finalizeCandidate(JsonObject candidate) {
        closeAdmission();
        JsonObject saved = candidate.deepCopy();
        require(safeText.test(saved.toString()) && integer(saved, "protocol_version") == 1
                && text(saved, "catalog_sha256").equals(identity.catalogSha256())
                && Set.of("COMPLETED", "FAILED").contains(text(saved, "candidate_status")), "INVALID_FINALIZATION");
        synchronized (this) {
            if (finalization != null) {
                require(saved.equals(finalCandidate), "FINALIZATION_CONFLICT");
                return finalization.copy();
            }
            finalCandidate = saved;
            finalization = CompletableFuture.runAsync(() -> {
            while (true) {
                try {
                    require(System.nanoTime() < deadline, "FINALIZE_UNACKNOWLEDGED");
                    JsonObject ack = await(transport.call("worker_finalize", saved.deepCopy()), deadline);
                    require(integer(ack, "protocol_version") == 1 && text(ack, "state").equals("ACKNOWLEDGED")
                            && text(ack, "finalization_id").equals(text(saved, "finalization_id")), "FINALIZE_ACK_MISMATCH");
                    synchronized (this) { acknowledged = true; }
                    return;
                } catch (TransportUncertain uncertain) {
                    require(System.nanoTime() < deadline, "FINALIZE_UNACKNOWLEDGED");
                    try { pause(); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new CompletionException(interrupted); }
                } catch (Exception failure) {
                    throw new CompletionException(failure);
                }
            }
            }, executor);
            return finalization.copy();
        }
    }

    private synchronized void closeAdmission() { admissionClosed = true; }
    @Override public void close() {
        closeAdmission();
        executor.shutdown();
        try {
            long remaining = Math.max(TimeUnit.SECONDS.toNanos(3), deadline - System.nanoTime());
            if (!executor.awaitTermination(remaining, TimeUnit.NANOSECONDS)) {
                executor.shutdownNow();
                throw new IllegalStateException("WORKER_TRANSPORT_UNSETTLED");
            }
        }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("WORKER_CLOSE_INTERRUPTED"); }
    }

    private void pause() throws InterruptedException { Thread.sleep(Math.min(20, Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())))); }
    private static JsonObject lookup(String id) {
        JsonObject result = new JsonObject();
        result.addProperty("protocol_version", 1);
        result.addProperty("action", "result");
        result.addProperty("call_id", id);
        return result;
    }
    private static JsonObject await(CompletionStage<JsonObject> stage, long deadline) throws Exception {
        CompletableFuture<JsonObject> future = stage.toCompletableFuture();
        try { return future.get(Math.max(1, Math.min(2000, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))), TimeUnit.MILLISECONDS); }
        catch (TimeoutException timeout) { future.cancel(true); throw new TransportUncertain(); }
        catch (ExecutionException failure) { Throwable cause = unwrap(failure); if (cause instanceof Exception error) throw error; throw failure; }
    }
    private static Throwable unwrap(Throwable value) {
        while ((value instanceof CompletionException || value instanceof ExecutionException) && value.getCause() != null) value = value.getCause();
        return value;
    }
    private static JsonElement canonical(JsonElement value) {
        if (value.isJsonObject()) {
            JsonObject result = new JsonObject();
            new TreeMap<>(value.getAsJsonObject().asMap()).forEach((key, item) -> result.add(key, canonical(item)));
            return result;
        }
        if (value.isJsonArray()) { JsonArray result = new JsonArray(); value.getAsJsonArray().forEach(item -> result.add(canonical(item))); return result; }
        return value.deepCopy();
    }
    public static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String text(JsonObject value, String key) {
        JsonElement item = value.get(key);
        require(item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString(), "INVALID_PROTOCOL_TEXT");
        return item.getAsString();
    }
    private static long integer(JsonObject value, String key) {
        JsonElement item = value.get(key);
        require(item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isNumber(), "INVALID_PROTOCOL_INTEGER");
        try { return item.getAsBigDecimal().longValueExact(); }
        catch (RuntimeException invalid) { throw new IllegalStateException("INVALID_PROTOCOL_INTEGER"); }
    }
    private static boolean bool(JsonObject value, String key) {
        JsonElement item = value.get(key);
        require(item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isBoolean(), "INVALID_PROTOCOL_BOOLEAN");
        return item.getAsBoolean();
    }
    private static void require(boolean valid, String code) { if (!valid) throw new IllegalStateException(code); }
}

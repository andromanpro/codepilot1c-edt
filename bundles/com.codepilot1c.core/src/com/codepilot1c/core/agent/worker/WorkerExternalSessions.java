/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import com.codepilot1c.core.mcp.host.McpHostConfig;
import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentRequest;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.codepilot1c.runtime.agent.ToolRuntime;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Per-server, capability-authenticated admission and durable results for owned external workers. */
public final class WorkerExternalSessions {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final int MAX_WIRE_BYTES = 16 * 1024 * 1024;
    private final Map<String, Attempt> attempts = new HashMap<>();
    private URI endpoint;
    private McpHostConfig.AuthMode authMode;
    private boolean revoked;

    public WorkerExternalSessions() { }

    public synchronized void bindEndpoint(URI value, McpHostConfig.AuthMode mode) {
        if (revoked || endpoint != null) throw failure("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", 409);
        if (value == null || !"http".equals(value.getScheme()) || value.getPort() < 1
                || value.getUserInfo() != null || value.getQuery() != null || value.getFragment() != null
                || !(value.getPath().isEmpty() || "/".equals(value.getPath()))) {
            throw failure("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", 400);
        }
        endpoint = value;
        authMode = java.util.Objects.requireNonNull(mode);
    }

    public synchronized URI requireEndpoint() {
        if (revoked || endpoint == null) throw failure("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", 503);
        if (!Set.of("127.0.0.1", "localhost", "::1", "[::1]").contains(endpoint.getHost())) {
            throw failure("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", 503);
        }
        if (authMode == McpHostConfig.AuthMode.NONE) throw failure("EXTERNAL_WORKER_AUTH_REQUIRED", 403);
        return endpoint;
    }

    public synchronized boolean hasActiveLeases() {
        return !attempts.isEmpty();
    }

    /** Signals cancellation asynchronously so server/manager monitors never wait on native listeners. */
    public void revoke(String reason) {
        List<Attempt> current;
        synchronized (this) {
            if (revoked) return;
            revoked = true;
            current = new ArrayList<>(attempts.values());
        }
        for (Attempt attempt : current) {
            attempt.closeAdmission();
            attempt.ownerCancellationRequested.set(true);
            CompletableFuture.runAsync(attempt::cancel);
        }
    }

    public Access authenticate(String jobId, String leaseId, String capability) {
        Attempt attempt;
        synchronized (this) {
            if (revoked || endpoint == null) throw failure("WORKER_LEASE_NOT_FOUND", 404);
            if (authMode == McpHostConfig.AuthMode.NONE) throw failure("WORKER_CAPABILITY_INVALID", 403);
            attempt = attempts.get(leaseId);
        }
        if (attempt == null || !attempt.jobId.equals(jobId)) throw failure("WORKER_LEASE_NOT_FOUND", 404);
        synchronized (attempt) {
            if (attempt.phase == Phase.SEALED || capability == null || capability.length() > 256
                    || !MessageDigest.isEqual(attempt.capabilityDigest, digest(capability.getBytes(StandardCharsets.UTF_8)))) {
                throw failure("WORKER_CAPABILITY_INVALID", 401);
            }
            if (System.nanoTime() >= attempt.deadlineNanos) throw failure("WORKER_LEASE_EXPIRED", 403);
            return new Access(this, attempt);
        }
    }

    public static JsonArray serviceTools() {
        JsonArray definitions = new JsonArray();
        definitions.add(definition("worker_catalog", "Read the immutable assigned worker catalog.",
                "\"protocol_version\":{\"type\":\"integer\",\"enum\":[1]},\"job_id\":{\"type\":\"string\"},"
                + "\"attempt\":{\"type\":\"integer\"},\"specification_sha256\":{\"type\":\"string\"}",
                "\"protocol_version\",\"job_id\",\"attempt\",\"specification_sha256\""));
        JsonObject call = definition("worker_call", "Claim one assigned call or read its existing result.",
                "\"protocol_version\":{\"type\":\"integer\",\"enum\":[1]},\"action\":{\"enum\":[\"dispatch\",\"result\"]},"
                + "\"call_id\":{\"type\":\"string\"},\"catalog_sha256\":{\"type\":\"string\"},"
                + "\"call_sequence\":{\"type\":\"integer\",\"minimum\":1},\"tool\":{\"type\":\"string\"},"
                + "\"arguments\":{\"type\":\"object\"}", "\"protocol_version\",\"action\",\"call_id\"");
        definitions.add(call);
        definitions.add(definition("worker_finalize", "Persist a candidate and acknowledge before owner exit.",
                "\"protocol_version\":{\"type\":\"integer\",\"enum\":[1]},\"catalog_sha256\":{\"type\":\"string\"},"
                + "\"finalization_id\":{\"type\":\"string\"},\"candidate_status\":{\"enum\":[\"COMPLETED\",\"FAILED\"]},"
                + "\"candidate_text\":{\"type\":\"string\"},\"execution_receipt\":{\"type\":\"object\"},"
                + "\"accounting_receipt\":{\"type\":\"object\"}",
                "\"protocol_version\",\"catalog_sha256\",\"finalization_id\",\"candidate_status\",\"candidate_text\",\"execution_receipt\",\"accounting_receipt\""));
        return definitions;
    }

    private static JsonObject definition(String name, String description, String properties, String required) {
        JsonObject result = new JsonObject();
        result.addProperty("name", name);
        result.addProperty("description", description);
        result.add("inputSchema", JsonParser.parseString("{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{"
                + properties + "},\"required\":[" + required + "]}"));
        return result;
    }

    public JsonObject catalog(Access access, JsonObject arguments) {
        Attempt attempt = checked(access);
        version(arguments);
        if (!arguments.keySet().equals(Set.of("protocol_version", "job_id", "attempt", "specification_sha256"))
                || !attempt.jobId.equals(text(arguments, "job_id"))
                || integer(arguments, "attempt") != attempt.number
                || !attempt.specificationHash.equals(text(arguments, "specification_sha256"))) {
            throw failure("WORKER_IDENTITY_MISMATCH", 409);
        }
        return attempt.catalog.deepCopy();
    }

    public JsonObject claimCall(Access access, JsonObject arguments) {
        Attempt attempt = checked(access);
        version(arguments);
        if (!arguments.keySet().equals(Set.of("protocol_version", "action", "catalog_sha256", "call_id", "call_sequence", "tool", "arguments"))
                || !"dispatch".equals(text(arguments, "action")) || !arguments.get("arguments").isJsonObject()) {
            throw failure("WORKER_INVALID_REQUEST", 400);
        }
        String callId = identifier(arguments, "call_id");
        JsonObject claim = arguments.deepCopy();
        claim.remove("protocol_version");
        claim.remove("action");
        String hash = WorkerService.specificationSha256(claim);
        CallEntry entry;
        synchronized (attempt) {
            entry = attempt.calls.get(callId);
            if (entry != null) {
                if (!entry.requestHash.equals(hash) || !entry.request.equals(claim)) {
                    throw failure("WORKER_CALL_CONFLICT", 409);
                }
                return entry.response();
            }
            if (attempt.admissionClosed.get() || attempt.phase != Phase.ACTIVE || attempt.cancellation.isCancelled()) {
                throw failure("WORKER_ADMISSION_CLOSED", 409);
            }
            if (!attempt.catalogHash.equals(text(arguments, "catalog_sha256"))) throw failure("WORKER_CATALOG_MISMATCH", 409);
            if (attempt.active != null) throw failure("BUSY", 409);
            if (integer(arguments, "call_sequence") != attempt.calls.size() + 1) throw failure("WORKER_CALL_SEQUENCE", 409);
            String name = text(arguments, "tool");
            ToolDefinition definition = attempt.definitions.get(name);
            if (definition == null) throw failure("WORKER_UNASSIGNED_TOOL", 403);
            entry = new CallEntry(callId, hash, claim);
            attempt.persist(entry);
            attempt.calls.put(callId, entry);
            attempt.active = entry;
            if (definition.returnsControl()) {
                attempt.closeAdmission();
                attempt.phase = Phase.DRAINING;
            }
        }
        CallEntry accepted = entry;
        CompletableFuture.runAsync(() -> attempt.execute(accepted));
        synchronized (attempt) { return entry.response(); }
    }

    public JsonObject readCall(Access access, JsonObject arguments) {
        Attempt attempt = checked(access);
        version(arguments);
        if (!arguments.keySet().equals(Set.of("protocol_version", "action", "call_id"))
                || !"result".equals(text(arguments, "action"))) throw failure("WORKER_INVALID_REQUEST", 400);
        synchronized (attempt) {
            CallEntry entry = attempt.calls.get(identifier(arguments, "call_id"));
            if (entry == null) throw failure("WORKER_CALL_NOT_FOUND", 404);
            return entry.response();
        }
    }

    public JsonObject finalizeAttempt(Access access, JsonObject arguments) {
        Attempt attempt = checked(access);
        version(arguments);
        if (!arguments.keySet().equals(Set.of("protocol_version", "catalog_sha256", "finalization_id", "candidate_status",
                "candidate_text", "execution_receipt", "accounting_receipt"))
                || !attempt.catalogHash.equals(text(arguments, "catalog_sha256"))
                || !Set.of("COMPLETED", "FAILED").contains(text(arguments, "candidate_status"))
                || !arguments.get("execution_receipt").isJsonObject() || !arguments.get("accounting_receipt").isJsonObject()
                || text(arguments, "candidate_text").length() > 1_000_000) throw failure("WORKER_INVALID_REQUEST", 400);
        String id = identifier(arguments, "finalization_id");
        synchronized (attempt) {
            if (attempt.finalization != null && !attempt.finalization.equals(arguments)) throw failure("WORKER_FINALIZATION_CONFLICT", 409);
            if (attempt.finalization == null) {
                write(attempt.directory.resolve("finalization.json"), arguments);
                attempt.finalization = arguments.deepCopy();
                attempt.drain();
            }
        }
        JsonObject ack = new JsonObject();
        ack.addProperty("protocol_version", 1);
        ack.addProperty("finalization_id", id);
        ack.addProperty("state", "ACKNOWLEDGED");
        return ack;
    }

    private Attempt checked(Access access) {
        if (access == null || access.owner != this) throw failure("WORKER_CAPABILITY_INVALID", 401);
        synchronized (this) {
            requireEndpoint();
            if (attempts.get(access.attempt.leaseId) != access.attempt) throw failure("WORKER_LEASE_NOT_FOUND", 404);
        }
        synchronized (access.attempt) {
            if (access.attempt.phase == Phase.SEALED || System.nanoTime() >= access.attempt.deadlineNanos) {
                throw failure("WORKER_LEASE_EXPIRED", 403);
            }
        }
        return access.attempt;
    }

    public synchronized Attempt openAttempt(String jobId, int number, String specificationHash, AgentRequest request,
            ToolRuntime tools, Path directory, long deadlineEpochMillis, long deadlineNanos,
            int maxSteps, long timeoutMillis, CancellationSource cancellation, Runnable cancelOwner) throws IOException {
        URI base = requireEndpoint();
        UUID.fromString(jobId);
        Attempt attempt = new Attempt(jobId, number, specificationHash, request, tools, directory,
                deadlineEpochMillis, deadlineNanos, maxSteps, timeoutMillis, cancellation, cancelOwner);
        attempt.uri = base.resolve("/worker/" + jobId + "/" + attempt.leaseId + "/mcp");
        attempts.put(attempt.leaseId, attempt);
        return attempt;
    }

    void seal(Attempt attempt) {
        synchronized (attempt) {
            attempt.phase = Phase.SEALED;
            attempt.capability = null;
            java.util.Arrays.fill(attempt.capabilityDigest, (byte) 0);
        }
        synchronized (this) { attempts.remove(attempt.leaseId, attempt); }
    }

    public static final class Access {
        private final WorkerExternalSessions owner;
        private final Attempt attempt;
        private Access(WorkerExternalSessions owner, Attempt attempt) { this.owner = owner; this.attempt = attempt; }
        public String jobId() { return attempt.jobId; }
        public String leaseId() { return attempt.leaseId; }
    }

    public static final class ProtocolException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;
        private final int status;
        private final JsonObject data;
        public ProtocolException(String code, int status, String message, JsonObject data) {
            super(message);
            this.code = code;
            this.status = status;
            this.data = data == null ? new JsonObject() : data.deepCopy();
        }
        public String code() { return code; }
        public int httpStatus() { return status; }
        public JsonObject data() { return data.deepCopy(); }
    }

    static ProtocolException failure(String code, int status) { return new ProtocolException(code, status, code, null); }
    private enum Phase { ACTIVE, DRAINING, SEALED }

    public static final class Attempt {
        final String jobId;
        final int number;
        final String specificationHash;
        final String leaseId = UUID.randomUUID().toString();
        final Path directory;
        final ToolRuntime tools;
        final CancellationSource cancellation;
        final Runnable cancelOwner;
        final long deadlineNanos;
        final Map<String, ToolDefinition> definitions = new HashMap<>();
        final Map<String, CallEntry> calls = new HashMap<>();
        final CompletableFuture<Void> drained = new CompletableFuture<>();
        final AtomicBoolean admissionClosed = new AtomicBoolean();
        final AtomicBoolean ownerCancellationRequested = new AtomicBoolean();
        final JsonObject catalog = new JsonObject();
        final String catalogHash;
        final byte[] capabilityDigest;
        String capability;
        URI uri;
        Phase phase = Phase.ACTIVE;
        CallEntry active;
        JsonObject finalization;
        String failureCode;
        String controlDisposition;
        long toolNanos;
        int settledCalls;

        public URI endpoint() { return uri; }
        public synchronized String capability() { return capability; }
        public String leaseId() { return leaseId; }
        public String catalogSha256() { return catalogHash; }
        /** Observation cannot cancel or complete the host's actual drain future. */
        public synchronized CompletableFuture<Void> settled() { return drained.copy(); }

        Attempt(String jobId, int number, String specificationHash, AgentRequest request, ToolRuntime tools,
                Path root, long deadlineEpochMillis, long deadlineNanos, int maxSteps, long timeoutMillis,
                CancellationSource cancellation, Runnable cancelOwner) throws IOException {
            this.jobId = jobId;
            this.number = number;
            this.specificationHash = specificationHash;
            this.tools = tools;
            this.directory = root.resolve(leaseId);
            Files.createDirectories(directory);
            this.deadlineNanos = deadlineNanos;
            this.cancellation = cancellation;
            this.cancelOwner = cancelOwner;
            byte[] secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            capability = HexFormat.of().formatHex(secret);
            java.util.Arrays.fill(secret, (byte) 0);
            capabilityDigest = digest(capability.getBytes(StandardCharsets.UTF_8));
            JsonObject payload = new JsonObject();
            payload.addProperty("protocol_version", 1);
            payload.addProperty("host_build", "codepilot-worker-facade-1");
            payload.addProperty("job_id", jobId);
            payload.addProperty("attempt", number);
            payload.addProperty("specification_sha256", specificationHash);
            payload.addProperty("lease_id", leaseId);
            payload.addProperty("deadline_epoch_ms", deadlineEpochMillis);
            payload.addProperty("max_steps", maxSteps);
            payload.addProperty("timeout_ms", timeoutMillis);
            JsonArray messages = new JsonArray();
            for (AgentMessage message : request.messages()) {
                if (!(message instanceof AgentMessage.Text text)) throw new IllegalArgumentException("Prepared text messages required");
                JsonObject value = new JsonObject();
                value.addProperty("role", text.role().name());
                value.addProperty("content", text.content());
                messages.add(value);
            }
            payload.add("prepared_messages", messages);
            JsonArray catalogTools = new JsonArray();
            for (ToolDefinition definition : tools.tools()) {
                if (definitions.put(definition.name(), definition) != null) throw new IllegalArgumentException("Duplicate worker tool");
                JsonObject value = new JsonObject();
                value.addProperty("name", definition.name());
                value.addProperty("description", definition.description());
                value.add("input_schema", definition.inputSchema());
                value.add("annotations", definition.annotations().isPresent() ? JSON.toJsonTree(definition.annotations().get()) : JsonNull.INSTANCE);
                value.addProperty("returns_control", definition.returnsControl());
                catalogTools.add(value);
            }
            payload.add("tools", catalogTools);
            String raw = JSON.toJson(payload);
            catalogHash = sha256(raw);
            catalog.addProperty("protocol_version", 1);
            catalog.addProperty("catalog_sha256", catalogHash);
            catalog.addProperty("catalog_json", raw);
            write(directory.resolve("catalog.json"), catalog);
        }

        void closeAdmission() { admissionClosed.set(true); }

        synchronized CompletableFuture<Void> drain() {
            closeAdmission();
            if (phase == Phase.ACTIVE) phase = Phase.DRAINING;
            if (active == null) drained.complete(null);
            return drained;
        }

        synchronized WorkerBackend.Activity activity() {
            if (active != null) {
                return new WorkerBackend.Activity(WorkerBackend.Phase.RUNNING_TOOL,
                        List.of(text(active.request, "tool")));
            }
            WorkerBackend.Phase observed = phase == Phase.ACTIVE
                    ? WorkerBackend.Phase.WAITING_FOR_CONTROLLER : WorkerBackend.Phase.FINISHING;
            return new WorkerBackend.Activity(observed, List.of());
        }

        void cancel() {
            ownerCancellationRequested.set(true);
            drain();
            cancelOwner.run();
            cancellation.cancel();
        }

        void persist(CallEntry entry) { write(directory.resolve(entry.id + ".json"), entry.document()); }

        void execute(CallEntry entry) {
            long started = System.nanoTime();
            synchronized (this) {
                entry.state = "RUNNING";
                entry.startedAt = Instant.now().toString();
            }
            CompletionStage<ToolExecutionResult> actual;
            try {
                actual = java.util.Objects.requireNonNull(tools.execute(text(entry.request, "tool"),
                        entry.request.getAsJsonObject("arguments").deepCopy(), cancellation));
            } catch (RuntimeException | LinkageError failure) {
                finishCall(entry, ToolExecutionResult.failure("TOOL_EXECUTION_FAILED", "Tool execution failed"), started);
                return;
            } catch (Error failure) {
                synchronized (this) {
                    failureCode = "TOOL_EXECUTION_FAILED";
                    closeAdmission();
                    phase = Phase.DRAINING;
                }
                finishCall(entry, ToolExecutionResult.failure("TOOL_EXECUTION_FAILED", "Tool execution failed"), started);
                throw failure;
            }
            actual.whenComplete((value, failure) -> finishCall(entry,
                    failure == null && value != null ? value
                            : ToolExecutionResult.failure("TOOL_EXECUTION_FAILED", "Tool execution failed"), started));
        }

        private synchronized void finishCall(CallEntry entry, ToolExecutionResult result, long started) {
            long executionNanos = System.nanoTime() - started;
            entry.settledAt = Instant.now().toString();
            entry.executionNanos = executionNanos;
            try {
                saveResult(entry, result);
            } catch (RuntimeException | LinkageError failure) {
                entry.refusal = "WORKER_RESULT_PERSISTENCE_FAILED";
                failureCode = entry.refusal;
                closeAdmission();
                phase = Phase.DRAINING;
            } finally {
                toolNanos += executionNanos;
                settledCalls++;
                active = null;
                if (phase != Phase.ACTIVE) drained.complete(null);
            }
        }

        private void saveResult(CallEntry entry, ToolExecutionResult result) {
            entry.result = result.toJson();
            entry.modelText = entry.result.toString();
            entry.resultHash = sha256(entry.modelText);
            boolean control = definitions.get(text(entry.request, "tool")).returnsControl() || result.returnsControl();
            entry.disposition = "CONTINUE";
            if (control) entry.disposition = result.error() ? "STOP_ERROR" : "RETURN_CONTROL";
            entry.state = "SETTLED";
            if (control) {
                closeAdmission();
                controlDisposition = entry.disposition;
                phase = Phase.DRAINING;
            }
            JsonObject full = entry.responseBody();
            JsonObject wrapper = new JsonObject();
            wrapper.addProperty("text", JSON.toJson(full));
            if (JSON.toJson(wrapper).getBytes(StandardCharsets.UTF_8).length > MAX_WIRE_BYTES - 4096) {
                entry.refusal = "RESULT_TOO_LARGE";
                failureCode = entry.refusal;
                closeAdmission();
                phase = Phase.DRAINING;
            }
            try { persist(entry); }
            catch (ProtocolException journalFailure) {
                entry.refusal = "WORKER_JOURNAL_FAILED";
                failureCode = entry.refusal;
                closeAdmission();
                phase = Phase.DRAINING;
            }
        }
    }

    private static final class CallEntry {
        final String id;
        final String requestHash;
        final JsonObject request;
        final String claimedAt = Instant.now().toString();
        String startedAt;
        String settledAt;
        long executionNanos;
        String state = "CLAIMED";
        JsonObject result;
        String modelText;
        String resultHash;
        String disposition;
        String refusal;
        CallEntry(String id, String requestHash, JsonObject request) {
            this.id = id;
            this.requestHash = requestHash;
            this.request = request.deepCopy();
        }
        JsonObject response() {
            if (refusal != null) throw failure(refusal, 409);
            return responseBody();
        }
        JsonObject responseBody() {
            JsonObject value = new JsonObject();
            value.addProperty("protocol_version", 1);
            value.addProperty("call_id", id);
            value.addProperty("request_sha256", requestHash);
            value.addProperty("state", state);
            if (result != null) {
                value.add("tool_result", result.deepCopy());
                value.addProperty("model_result_text", modelText);
                value.addProperty("result_sha256", resultHash);
                value.addProperty("disposition", disposition);
            }
            return value;
        }
        JsonObject document() {
            JsonObject value = responseBody();
            value.add("request", request.deepCopy());
            value.addProperty("claimed_at", claimedAt);
            if (startedAt != null) value.addProperty("started_at", startedAt);
            if (settledAt != null) {
                value.addProperty("settled_at", settledAt);
                value.addProperty("native_execution_ms", executionNanos / 1_000_000.0);
            }
            if (refusal != null) value.addProperty("refusal", refusal);
            return value;
        }
    }

    static void write(Path target, JsonObject value) {
        try {
            if (Files.isSymbolicLink(target)) throw new IOException("Journal link rejected");
            Path temporary = Files.createTempFile(target.getParent(), "external-worker-", ".tmp");
            try {
                Files.writeString(temporary, JSON.toJson(value), StandardCharsets.UTF_8);
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temporary); }
        } catch (IOException failure) { throw failure("WORKER_JOURNAL_FAILED", 500); }
    }

    static String sha256(String value) { return HexFormat.of().formatHex(digest(value.getBytes(StandardCharsets.UTF_8))); }
    static byte[] digest(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static void version(JsonObject arguments) {
        if (arguments == null || integer(arguments, "protocol_version") != 1) throw failure("WORKER_PROTOCOL_VERSION", 400);
    }
    static String text(JsonObject value, String key) {
        if (value == null || !value.has(key) || !value.get(key).isJsonPrimitive()
                || !value.getAsJsonPrimitive(key).isString()) throw failure("WORKER_INVALID_REQUEST", 400);
        return value.get(key).getAsString();
    }
    static int integer(JsonObject value, String key) {
        try {
            if (!value.has(key) || !value.get(key).isJsonPrimitive() || !value.getAsJsonPrimitive(key).isNumber()) {
                throw failure("WORKER_INVALID_REQUEST", 400);
            }
            return value.get(key).getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException failure) { throw failure("WORKER_INVALID_REQUEST", 400); }
    }
    private static String identifier(JsonObject value, String key) {
        String result = text(value, key);
        if (!result.matches("[A-Za-z0-9_.-]{1,120}")) throw failure("WORKER_INVALID_REQUEST", 400);
        return result;
    }
}

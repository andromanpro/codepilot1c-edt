/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.osgi.framework.FrameworkUtil;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Durable, single-owner worker queue. Interrupted work is retained for inspection. */
public final class WorkerService implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private static final Gson STORE_JSON = new com.google.gson.GsonBuilder().serializeNulls().create();
    private static final Set<String> TERMINAL = Set.of(
            "COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT", "INTERRUPTED", "WAITING_ARCHITECT");
    private static final Set<String> PROFILES = Set.of("code", "explore", "qa", "metadata");
    private static final Set<String> TEST_TOOLS = Set.of("run_yaxunit_tests", "edt_ui_run");
    private final Path directory;
    private final Path projectRoot;
    private final WorkerBackend backend;
    private final long cancellationGraceMillis;
    private final FileChannel ownershipChannel;
    private final FileLock ownership;
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "codepilot-embedded-worker");
        thread.setDaemon(true);
        return thread;
    });
    private boolean closed;
    private boolean requiresVerification;
    private boolean checkpointAdmissionClosed;
    private boolean acceptanceVerificationInProgress;

    public WorkerService(Path directory, Path projectRoot, WorkerBackend backend) throws IOException {
        this(directory, projectRoot, backend, 5000);
    }

    WorkerService(Path directory, Path projectRoot, WorkerBackend backend, long cancellationGraceMillis) throws IOException {
        if (cancellationGraceMillis <= 0) throw new IllegalArgumentException("Positive cancellation grace required");
        this.cancellationGraceMillis = cancellationGraceMillis;
        this.projectRoot = projectRoot.toRealPath();
        if (!Files.isDirectory(this.projectRoot)) throw new IOException("Invalid worker project root");
        Files.createDirectories(directory);
        this.directory = directory.toRealPath();
        this.backend = java.util.Objects.requireNonNull(backend);
        ownershipChannel = FileChannel.open(this.directory.resolve("owner.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock acquired;
        try {
            acquired = ownershipChannel.tryLock();
            if (acquired == null) throw new IOException("Worker store already has an owner");
        } catch (IOException | RuntimeException failure) {
            ownershipChannel.close();
            throw failure;
        }
        ownership = acquired;
        try {
            recover();
        } catch (IOException | RuntimeException failure) {
            ownership.release();
            ownershipChannel.close();
            executor.shutdownNow();
            throw failure;
        }
    }

    public synchronized JsonObject submit(JsonObject specification) throws IOException {
        return submit(specification, false);
    }

    /** Normal MCP admission requires source evidence while preserving legacy retries and continuations. */
    public synchronized JsonObject submitPrepared(JsonObject specification) throws IOException {
        return submit(specification, true);
    }

    private JsonObject submit(JsonObject specification, boolean requireVersionedContext) throws IOException {
        ensureOpen();
        JsonObject spec = specification.deepCopy();
        validate(spec, true);
        String digest = specificationSha256(spec);
        String requestId = spec.get("request_id").getAsString();
        for (Job job : jobs.values()) {
            if (requestId.equals(job.spec().get("request_id").getAsString())) {
                if (!digest.equals(job.document.get("specification_sha256").getAsString())) {
                    throw new IllegalArgumentException("request_id conflicts with an existing specification");
                }
                return view(job, false);
            }
        }
        if (requiresVerification) throw new IllegalStateException("Worker requires verification after interrupted execution");
        if (checkpointAdmissionClosed) throw new IllegalStateException("Worker admission closed for workspace checkpoint");
        if (acceptanceVerificationInProgress) throw new IllegalStateException("Native acceptance verification is in progress");
        validateContinuation(spec);
        if (requireVersionedContext && !WorkerContextEvidence.enabled(spec)) {
            Job previous = spec.has("architect_answer_id") ? find(required(spec, "previous_job_id")) : null;
            if (previous == null || !previous.spec().has("assignment") || WorkerContextEvidence.enabled(previous.spec())) {
                throw new IllegalArgumentException("New MCP assignments require schema 2 context evidence");
            }
        }
        if (requireVersionedContext && spec.getAsJsonArray("allowed_tools").asList().stream()
                .anyMatch(value -> "run_yaxunit_tests".equals(value.getAsString()))
                && !WorkerTestEvidence.required(spec)) {
            Job previous = spec.has("architect_answer_id") ? find(required(spec, "previous_job_id")) : null;
            if (previous == null || WorkerTestEvidence.required(previous.spec())) {
                throw new IllegalArgumentException("New native test assignments require expected_delivery or delivery authorization");
            }
        }
        String id = UUID.randomUUID().toString();
        JsonObject document = new JsonObject();
        document.addProperty("schema_version", 1);
        document.addProperty("job_id", id);
        document.addProperty("status", "QUEUED");
        document.addProperty("submitted_at", Instant.now().toString());
        document.addProperty("specification_sha256", digest);
        document.add("specification", spec);
        document.add("inputs_before", inputs(spec, true));
        if (WorkerContextEvidence.enabled(spec)) document.add("context_before", contextInputs(spec, true));
        document.add("environment", environment());
        Job job = new Job(document);
        persist(job);
        jobs.put(id, job);
        executor.execute(() -> execute(job));
        return view(job, false);
    }

    public synchronized JsonObject status(String id, boolean includeResult) {
        ensureOpen();
        return view(find(id), includeResult);
    }

    public synchronized java.util.Optional<String> jobIdByRequest(String requestId) {
        ensureOpen();
        return jobs.values().stream()
                .filter(job -> requestId.equals(required(job.spec(), "request_id")))
                .findFirst().map(Job::id);
    }

    /** Follow only continuations linked to an architect's recorded answer. */
    public synchronized String latestArchitectContinuation(String firstJobId) {
        ensureOpen();
        Job latest = find(firstJobId);
        while (latest.document.has("architect_answer")) {
            String previous = latest.id();
            String answer = required(latest.document.getAsJsonObject("architect_answer"), "answer_id");
            Job next = jobs.values().stream()
                    .filter(job -> job.spec().has("architect_answer_id")
                            && answer.equals(required(job.spec(), "architect_answer_id"))
                            && previous.equals(required(job.spec(), "previous_job_id")))
                    .findFirst().orElse(null);
            if (next == null) {
                break;
            }
            latest = next;
        }
        return latest.id();
    }

    /** Builds a local user draft from the accepted revision and its verified test assignment. */
    public synchronized JsonObject draftReleaseNotes(String id) {
        ensureOpen();
        Job job = find(id);
        JsonArray audits = job.document.getAsJsonArray("audits");
        if (!"COMPLETED".equals(job.state()) || audits == null || audits.isEmpty()
                || !"accepted".equals(required(audits.get(audits.size() - 1).getAsJsonObject(), "verdict"))) {
            throw new IllegalStateException("Release notes require an accepted completed job");
        }
        JsonObject audit = audits.get(audits.size() - 1).getAsJsonObject();
        JsonObject assignment = job.spec().getAsJsonObject("assignment");
        Set<String> unitCases = assignment != null && (assignment.has("delivery") || assignment.has("expected_delivery"))
                ? PreparedWorkerTask.strings(assignment, "tests", 500) : Set.of();
        Set<String> uiCases = assignment != null && assignment.has("ui_execution")
                ? PreparedWorkerTask.strings(assignment.getAsJsonObject("ui_execution"), "cases", 32) : Set.of();

        var changedFiles = new java.util.TreeSet<String>();
        JsonObject sourceHashes = new JsonObject();
        JsonObject before = job.document.getAsJsonObject("inputs_before");
        job.document.getAsJsonObject("inputs_after").entrySet().stream()
                .filter(entry -> !entry.getValue().equals(before.get(entry.getKey())))
                .forEach(entry -> {
                    changedFiles.add(entry.getKey());
                    if (entry.getValue().getAsString().matches("[a-f0-9]{64}")) {
                        sourceHashes.add(entry.getKey(), entry.getValue());
                    }
                });
        JsonObject created = job.document.getAsJsonObject("new_outputs_after");
        if (created != null) {
            created.entrySet().stream().filter(entry -> !"missing".equals(entry.getValue().getAsString()))
                    .forEach(entry -> {
                        changedFiles.add(entry.getKey());
                        if (entry.getValue().getAsString().matches("[a-f0-9]{64}")) {
                            sourceHashes.add(entry.getKey(), entry.getValue());
                        }
                    });
        }

        String task = required(job.spec(), "task");
        var markdown = new StringBuilder("## Что нового\n\n");
        task.lines().forEach(line -> markdown.append("> ").append(line).append('\n'));
        markdown.append("\n### Что проверили\n\n");
        unitCases.stream().sorted().forEach(test -> markdown.append("- YAxUnit · ").append(test).append('\n'));
        uiCases.stream().sorted().forEach(test -> markdown.append("- Интерфейсный сценарий · ").append(test).append('\n'));
        if (unitCases.isEmpty() && uiCases.isEmpty()) {
            markdown.append("В карточке приёмки нет результатов автоматических тестов.\n");
        }
        return JSON.toJsonTree(Map.of("status", "draft", "job_id", id, "markdown", markdown.toString(),
                "accepted_at", required(audit, "recorded_at"), "artifact_sha256", required(audit, "artifact_sha256"),
                "confirmed_changed_files", changedFiles, "changed_source_sha256", sourceHashes,
                "yaxunit_cases", unitCases, "ui_cases", uiCases)).getAsJsonObject();
    }

    /** Local review data scoped by the physical project captured by the chat. */
    public synchronized java.util.List<com.codepilot1c.core.session.AgentReviewJournal.WorkerTask> reviewJobs(Path project)
            throws IOException {
        Path location = project.toRealPath();
        var found = new java.util.ArrayList<com.codepilot1c.core.session.AgentReviewJournal.WorkerTask>();
        var recent = new java.util.ArrayList<>(jobs.values());
        java.util.Collections.reverse(recent);
        for (Job job : recent) {
            if (!location.equals(Path.of(required(job.spec(), "project_path")))) {
                continue;
            }
            JsonObject question = "WAITING_ARCHITECT".equals(job.state()) && !isRejected(job)
                    && !job.document.has("architect_answer") ? job.document.getAsJsonObject("question") : null;
            found.add(new com.codepilot1c.core.session.AgentReviewJournal.WorkerTask(
                    job.id(), job.state(), required(job.spec(), "request_id"),
                    question == null ? null : required(question, "question_id"),
                    question == null ? null : required(question, "question"),
                    question == null ? null : required(question, "evidence"),
                    question == null ? null : required(question, "impact"),
                    question == null ? null : required(question, "options")));
            if (found.size() >= 40) {
                break;
            }
        }
        return java.util.List.copyOf(found);
    }

    public synchronized JsonArray list() {
        ensureOpen();
        JsonArray result = new JsonArray();
        jobs.values().forEach(job -> result.add(view(job, false)));
        return result;
    }

    /** Save only an idle, verified worker state and prevent new work until this host exits. */
    public synchronized JsonObject checkpoint(Runnable saveWorkspace) {
        ensureOpen();
        if (requiresVerification || acceptanceVerificationInProgress
                || jobs.values().stream().anyMatch(job -> !TERMINAL.contains(job.state()))) {
            throw new IllegalStateException("Workspace checkpoint requires an idle verified worker");
        }
        WorkerToolOperations.requireIdleBelow(projectRoot);
        checkpointAdmissionClosed = true;
        java.util.Objects.requireNonNull(saveWorkspace).run();
        JsonObject result = new JsonObject();
        result.addProperty("saved", true);
        result.addProperty("full_save", true);
        result.addProperty("admission_closed", true);
        result.addProperty("saved_at", Instant.now().toString());
        return result;
    }

    public JsonObject cancel(String id) throws IOException {
        WorkerBackend.Run run;
        JsonObject result;
        synchronized (this) {
            ensureOpen();
            Job job = find(id);
            if ("WAITING_ARCHITECT".equals(job.state())) {
                job.document.addProperty("status", "CANCELLED");
                job.document.addProperty("cancelled_at", Instant.now().toString());
                job.document.add("result", withStatus(job.document.getAsJsonObject("result"), "CANCELLED"));
                boolean started = job.startedNanos != 0 || job.document.has("started_at");
                job.document.addProperty("requires_state_verification", started);
                requiresVerification |= started;
                persist(job);
                return view(job, false);
            }
            if (TERMINAL.contains(job.state())) return view(job, false);
            if (job.document.has("cancel_requested")) return view(job, false);
            job.document.addProperty("cancel_requested", true);
            if ("QUEUED".equals(job.state())) {
                finish(job, terminal("CANCELLED", "cancelled_before_start"));
            } else {
                job.document.addProperty("status", "CANCELLING");
                persist(job);
                CompletableFuture.delayedExecutor(cancellationGraceMillis, TimeUnit.MILLISECONDS)
                        .execute(() -> expireCancellation(job));
            }
            run = job.run;
            result = view(job, false);
        }
        if (run != null) run.cancel();
        return result;
    }

    private synchronized void expireCancellation(Job job) {
        if (closed || TERMINAL.contains(job.state())) return;
        requiresVerification = true;
        JsonObject result = terminal("CANCELLED", "backend_stop_unconfirmed");
        result.addProperty("requires_state_verification", true);
        try {
            finish(job, result);
        } catch (IOException failure) {
            job.document.addProperty("persistence_failed", true);
        }
    }

    public JsonObject recordAudit(String id, JsonObject audit) throws IOException {
        return recordAudit(id, audit, com.codepilot1c.core.edt.development.SourceReceipt.Control.none("worker-audit")
                .bounded(com.codepilot1c.core.edt.development.SourceReceipt.budget().captureTimeoutMs()));
    }

    public JsonObject recordAudit(String id, JsonObject audit,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        control.check();
        JsonObject submitted = audit.deepCopy();
        long elapsed = auditElapsed(submitted);
        JsonObject specification;
        JsonObject result;
        synchronized (this) {
            ensureOpen();
            Job job = find(id);
            boolean accepted = "accepted".equals(required(submitted, "verdict"));
            if (accepted && acceptanceVerificationInProgress) {
                throw new IllegalStateException("Another acceptance verification is in progress");
            }
            if (!accepted || !WorkerTestEvidence.required(job.spec())) {
                return storeAudit(id, submitted, elapsed, control);
            }
            if (acceptanceVerificationInProgress || jobs.values().stream().anyMatch(candidate ->
                    !TERMINAL.contains(candidate.state())
                            || candidate.run != null && !candidate.run.result().isDone())) {
                throw new IllegalStateException("Native acceptance requires an idle worker");
            }
            if (!"COMPLETED".equals(job.state())) throw new IllegalStateException("Native assignment is incomplete");
            specification = job.spec().deepCopy();
            result = job.document.getAsJsonObject("result").deepCopy();
            acceptanceVerificationInProgress = true;
        }
        try {
            // Native verification may need the EDT UI thread. Status readers must remain available.
            verifyNativeAcceptance(specification, result, control);
            return storeAudit(id, submitted, elapsed, control);
        } finally {
            synchronized (this) { acceptanceVerificationInProgress = false; }
        }
    }

    private void verifyNativeAcceptance(JsonObject specification, JsonObject result,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        class NativeVerification implements java.util.concurrent.ForkJoinPool.ManagedBlocker {
            private boolean completed;
            private IOException failure;

            @Override public boolean block() {
                try {
                    WorkerTestEvidence.verify(specification, result);
                    backend.verifyAcceptance(specification, result, control);
                    control.check();
                }
                catch (IOException unavailable) { failure = unavailable; }
                finally { completed = true; }
                return true;
            }

            @Override public boolean isReleasable() { return completed; }
        }
        NativeVerification verification = new NativeVerification();
        try {
            // Native state reads may block on EDT or disk. Preserve capacity for status requests.
            java.util.concurrent.ForkJoinPool.managedBlock(verification);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Native acceptance verification interrupted", interrupted);
        }
        if (verification.failure != null) throw verification.failure;
    }

    private synchronized JsonObject storeAudit(String id, JsonObject audit, long elapsed,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        ensureOpen();
        Job job = find(id);
        if (!TERMINAL.contains(job.state())) throw new IllegalStateException("Job is still running");
        String verdict = required(audit, "verdict");
        if (!Set.of("accepted", "changes_required", "rejected").contains(verdict)) {
            throw new IllegalArgumentException("Invalid audit verdict");
        }
        if (job.document.has("question") && "accepted".equals(verdict)) {
            throw new IllegalStateException("A clarification attempt cannot be accepted as completed work");
        }
        boolean accepted = "accepted".equals(verdict);
        if (accepted && !"COMPLETED".equals(job.state())) {
            throw new IllegalStateException("Only completed jobs can be accepted");
        }
        String artifact = required(audit, "artifact_sha256");
        if (!artifact.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid audit artifact hash");
        if (audit.has("state_verified") && (!audit.get("state_verified").isJsonPrimitive()
                || !audit.getAsJsonPrimitive("state_verified").isBoolean())) {
            throw new IllegalArgumentException("state_verified must be a boolean");
        }
        boolean stateVerified = audit.has("state_verified") && audit.get("state_verified").getAsBoolean();
        if (stateVerified || accepted) {
            WorkerToolOperations.requireIdleBelow(projectRoot);
            if (jobs.values().stream().anyMatch(candidate -> !TERMINAL.contains(candidate.state())
                    || candidate.run != null && !candidate.run.result().isDone())) {
                throw new IllegalStateException("Acceptance and state verification require idle worker backends");
            }
        }
        if (accepted) {
            if (job.document.has("result_persisted") && !job.document.get("result_persisted").getAsBoolean()) {
                throw new IllegalStateException("The original terminal result was not persisted");
            }
            if (!stateVerified && job.document.has("requires_state_verification")
                    && job.document.get("requires_state_verification").getAsBoolean()) {
                throw new IllegalStateException("Worker state must be verified before acceptance");
            }
            JsonObject specification = job.spec();
            JsonObject result = job.document.getAsJsonObject("result");
            if (!"complete".equals(required(job.document, "input_snapshot_status"))
                    || !inputs(specification, false).equals(job.document.get("inputs_after"))
                    || job.document.has("new_outputs_after")
                            && !newOutputs(specification).equals(job.document.get("new_outputs_after"))
                    || WorkerContextEvidence.enabled(specification)
                            && !contextInputs(specification, false).equals(job.document.get("context_after"))
                    || !discoveredContextIsCurrent(specification, result)) {
                throw new IllegalStateException("A complete and current source snapshot is required for acceptance");
            }
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("verdict", verdict);
        entry.addProperty("artifact_sha256", artifact);
        entry.addProperty("elapsed_ms", elapsed);
        entry.addProperty("recorded_at", Instant.now().toString());
        if (stateVerified) entry.addProperty("state_verified", true);
        JsonObject updated = job.document.deepCopy();
        JsonArray audits = updated.has("audits") ? updated.getAsJsonArray("audits") : new JsonArray();
        control.check();
        if (stateVerified) WorkerTestEvidence.confirmNativeState(job.document.getAsJsonObject("result"));
        audits.add(entry);
        updated.add("audits", audits);
        if (stateVerified) updated.addProperty("requires_state_verification", false);
        persist(job.id(), updated);
        job.document = updated;
        if (stateVerified) {
            requiresVerification = jobs.values().stream().anyMatch(candidate ->
                    candidate.document.has("requires_state_verification")
                            && candidate.document.get("requires_state_verification").getAsBoolean());
        }
        return view(job, false);
    }

    private static long auditElapsed(JsonObject audit) {
        JsonElement value = audit.get("elapsed_ms");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Invalid audit elapsed_ms");
        }
        try {
            long elapsed = value.getAsBigDecimal().longValueExact();
            if (elapsed >= 0) return elapsed;
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid audit elapsed_ms", invalid);
        }
        throw new IllegalArgumentException("Invalid audit elapsed_ms");
    }

    /** Records an immutable architect reply. Resumption is a separate, idempotent submit. */
    public synchronized JsonObject recordAnswer(String id, JsonObject answer) throws IOException {
        ensureOpen();
        Job job = find(id);
        if (!"WAITING_ARCHITECT".equals(job.state())) throw new IllegalStateException("Job is not awaiting an architect");
        if (isRejected(job)) throw new IllegalStateException("The clarification attempt was rejected");
        if (job.run != null && !job.run.result().isDone()) throw new IllegalStateException("Worker backend is still running");
        JsonObject reply = answer.deepCopy();
        Set<String> requiredFields = Set.of("answer_id", "question_id", "specification_sha256", "message",
                "classification", "elapsed_ms", "verified_inputs");
        java.util.HashSet<String> allowedFields = new java.util.HashSet<>(requiredFields);
        allowedFields.add("revised_assignment");
        allowedFields.add("verified_context");
        if (!reply.keySet().containsAll(requiredFields) || !allowedFields.containsAll(reply.keySet())) {
            throw new IllegalArgumentException("Invalid architect answer fields");
        }
        String answerId = required(reply, "answer_id");
        if (!answerId.matches("[A-Za-z0-9_.-]{1,120}")) throw new IllegalArgumentException("Invalid answer_id");
        if (!required(reply, "question_id").equals(job.document.getAsJsonObject("question").get("question_id").getAsString())
                || !required(reply, "specification_sha256").equals(job.document.get("specification_sha256").getAsString())) {
            throw new IllegalArgumentException("Architect answer identity mismatch");
        }
        if (required(reply, "message").length() > 100_000) throw new IllegalArgumentException("Architect answer is too large");
        if (!Set.of("preparation_omission", "new_execution_fact", "source_conflict", "context_already_sufficient")
                .contains(required(reply, "classification"))) throw new IllegalArgumentException("Invalid clarification classification");
        if (!reply.has("elapsed_ms") || !reply.get("elapsed_ms").isJsonPrimitive()
                || !reply.getAsJsonPrimitive("elapsed_ms").isNumber()
                || reply.get("elapsed_ms").getAsBigDecimal().signum() < 0
                || reply.get("elapsed_ms").getAsBigDecimal().stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("Invalid architect elapsed_ms");
        }
        JsonObject revised = job.spec().deepCopy();
        if (reply.has("revised_assignment")) {
            revised.add("assignment", reply.get("revised_assignment").deepCopy());
        }
        String digest = hash(JSON.toJson(canonical(reply)).getBytes(StandardCharsets.UTF_8));
        if (job.document.has("architect_answer")) {
            if (!digest.equals(job.document.getAsJsonObject("architect_answer").get("answer_sha256").getAsString())) {
                throw new IllegalArgumentException("Architect answer conflicts with an existing reply");
            }
            return view(job, false);
        }
        if (reply.has("revised_assignment") || WorkerContextEvidence.enabled(revised)) new PreparedWorkerTask(revised);
        if (!reply.has("verified_inputs") || !reply.get("verified_inputs").equals(inputs(job.spec(), true))) {
            throw new IllegalArgumentException("Architect answer must verify the current input hashes");
        }
        if (WorkerContextEvidence.enabled(revised)) {
            if (!reply.has("verified_context") || !reply.get("verified_context").equals(contextInputs(revised, true))) {
                throw new IllegalArgumentException("Architect answer must verify the current context sources");
            }
        } else if (reply.has("verified_context")) {
            throw new IllegalArgumentException("Versioned context verification requires assignment schema 2");
        }
        reply.addProperty("answer_sha256", digest);
        reply.addProperty("recorded_at", Instant.now().toString());
        job.document.add("architect_answer", reply);
        try {
            persist(job);
        } catch (IOException failure) {
            job.document.remove("architect_answer");
            throw failure;
        }
        return view(job, false);
    }

    private void validateContinuation(JsonObject spec) throws IOException {
        if (!spec.has("architect_answer_id")) {
            Job previous = spec.has("previous_job_id") ? jobs.get(required(spec, "previous_job_id")) : null;
            if (previous != null && "WAITING_ARCHITECT".equals(previous.state())) {
                throw new IllegalArgumentException("Continuation requires the architect answer identity");
            }
            return;
        }
        Job previous = find(required(spec, "previous_job_id"));
        if (!"WAITING_ARCHITECT".equals(previous.state()) || !previous.document.has("architect_answer")) {
            throw new IllegalStateException("Architect clarification has not been recorded");
        }
        if (isRejected(previous)) throw new IllegalStateException("The clarification attempt was rejected");
        JsonObject answer = previous.document.getAsJsonObject("architect_answer");
        if (!required(spec, "architect_answer_id").equals(answer.get("answer_id").getAsString())
                || !spec.get("project_path").equals(previous.spec().get("project_path"))) {
            throw new IllegalArgumentException("Continuation identity mismatch");
        }
        JsonElement authorizedAssignment = answer.has("revised_assignment")
                ? answer.get("revised_assignment") : previous.spec().get("assignment");
        if (authorizedAssignment != null && (!authorizedAssignment.equals(spec.get("assignment"))
                || !previous.spec().get("allowed_tools").equals(spec.get("allowed_tools")))) {
            throw new IllegalArgumentException("Continuation differs from the architect-approved assignment");
        }
        int previousAttempt = previous.spec().has("attempt") ? previous.spec().get("attempt").getAsInt() : 1;
        if (!spec.has("attempt") || spec.get("attempt").getAsInt() != previousAttempt + 1) {
            throw new IllegalArgumentException("Continuation must increment the previous attempt");
        }
        if (!inputs(spec, true).equals(answer.get("verified_inputs"))) {
            throw new IllegalStateException("Verified inputs changed before continuation");
        }
        if (WorkerContextEvidence.enabled(spec) && !contextInputs(spec, true).equals(answer.get("verified_context"))) {
            throw new IllegalStateException("Verified context changed before continuation");
        }
        if (jobs.values().stream().anyMatch(candidate -> candidate.spec().has("architect_answer_id")
                && candidate.spec().get("previous_job_id").equals(spec.get("previous_job_id")))) {
            throw new IllegalStateException("An architect answer already has a continuation");
        }
    }

    private void execute(Job job) {
        try {
            synchronized (this) {
                if (closed || !"QUEUED".equals(job.state())) return;
                if (requiresVerification) {
                    finish(job, terminal("INTERRUPTED", "previous_execution_requires_verification"));
                    return;
                }
                if (!inputs(job.spec(), true).equals(job.document.get("inputs_before"))) {
                    finish(job, terminal("FAILED", "inputs_changed_before_start"));
                    return;
                }
                if (WorkerContextEvidence.enabled(job.spec())
                        && !contextInputs(job.spec(), true).equals(job.document.get("context_before"))) {
                    finish(job, terminal("FAILED", "context_changed_before_start"));
                    return;
                }
                job.document.addProperty("status", "RUNNING");
                job.document.addProperty("started_at", Instant.now().toString());
                long queueMs = Math.max(0, java.time.Duration.between(
                        Instant.parse(job.document.get("submitted_at").getAsString()), Instant.now()).toMillis());
                job.document.addProperty("queue_ms", queueMs);
                job.startedNanos = System.nanoTime();
                persist(job);
                job.backendStarting = true;
            }
            JsonObject execution = job.spec().deepCopy();
            synchronized (this) {
                if (execution.has("architect_answer_id")) {
                    Job previous = find(required(execution, "previous_job_id"));
                    execution.add("architect_clarification", previous.document.getAsJsonObject("architect_answer").deepCopy());
                    execution.add("architect_question", previous.document.getAsJsonObject("question").deepCopy());
                }
            }
            WorkerBackend.Run run = backend.start(job.id(), execution, update -> checkpoint(job, update));
            synchronized (this) {
                job.run = java.util.Objects.requireNonNull(run);
                job.backendStarting = false;
                if (closed) retainBackendSettlement(job);
                if (closed || job.document.has("cancel_requested")) run.cancel();
            }
            JsonObject result;
            boolean stopUnconfirmed = false;
            try {
                result = run.result().get(job.spec().get("timeout_ms").getAsLong(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                synchronized (this) {
                    if (!closed && !TERMINAL.contains(job.state())) {
                        job.document.addProperty("timeout_exceeded", true);
                        job.document.addProperty("status", "CANCELLING");
                        requiresVerification = true;
                        persist(job);
                    }
                }
                run.cancel();
                // An unresponsive backend leaves the store quarantined. Queued jobs cannot start.
                try {
                    result = run.result().get(cancellationGraceMillis, TimeUnit.MILLISECONDS);
                } catch (TimeoutException unconfirmedStop) {
                    stopUnconfirmed = true;
                    result = terminal("TIMED_OUT", "backend_stop_unconfirmed");
                    result.addProperty("requires_state_verification", true);
                }
            }
            synchronized (this) {
                if (closed) return;
                if (TERMINAL.contains(job.state())) {
                    recordBackendSettlement(job, result);
                    return;
                }
                if (job.document.has("timeout_exceeded")) result = withStatus(result, "TIMED_OUT");
                if (job.document.has("cancel_requested")
                        && Set.of("COMPLETED", "WAITING_ARCHITECT").contains(result.get("status").getAsString())) {
                    result = withStatus(result, "CANCELLED");
                }
                try {
                    finish(job, result);
                } finally {
                    if (stopUnconfirmed) retainBackendSettlement(job);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            synchronized (this) {
                if (closed) return;
                try {
                    String code = failure instanceof ExecutionException ? "backend_execution_failed" : "worker_execution_failed";
                    if (job.run != null) {
                        requiresVerification = true;
                        job.document.addProperty("requires_state_verification", true);
                    }
                    JsonObject error = terminal("FAILED", code);
                    error.addProperty("failure_type", failure.getClass().getSimpleName());
                    if (failure.getCause() != null) error.addProperty("cause_type", failure.getCause().getClass().getSimpleName());
                    finish(job, error);
                } catch (IOException persistenceFailure) {
                    requiresVerification = true;
                }
            }
        } finally {
            synchronized (this) { job.backendStarting = false; }
        }
    }

    private void recordBackendSettlement(Job job, JsonObject result) throws IOException {
        JsonObject updated = job.document.deepCopy();
        updated.add("backend_settlement", result.deepCopy());
        updated.addProperty("backend_settled_at", Instant.now().toString());
        if (result.has("metrics")) updated.add("metrics", result.get("metrics").deepCopy());
        persist(job.id(), updated);
        job.document = updated;
    }

    private void retainBackendSettlement(Job job) {
        if (job.lateSettlement != null) return;
        job.lateSettlement = job.run.result().handle((result, failure) -> {
            synchronized (this) {
                JsonObject settlement = result;
                if (settlement == null) {
                    settlement = terminal("FAILED", "backend_settlement_unavailable");
                    if (failure != null) settlement.addProperty("failure_type", failure.getClass().getSimpleName());
                }
                try {
                    recordBackendSettlement(job, settlement);
                } catch (IOException | RuntimeException unavailable) {
                    java.lang.System.getLogger(WorkerService.class.getName()).log(java.lang.System.Logger.Level.WARNING,
                            "Could not persist late settlement for worker job " + job.id());
                }
            }
            return null;
        });
    }

    private synchronized void checkpoint(Job job, JsonObject update) {
        if (closed || TERMINAL.contains(job.state())) return;
        if (update.has("metrics")) job.document.add("metrics", update.get("metrics").deepCopy());
        try {
            persist(job);
        } catch (IOException failure) {
            requiresVerification = true;
            job.document.addProperty("persistence_failed", true);
            if (job.run != null) job.run.cancel();
        }
    }

    private void finish(Job job, JsonObject result) throws IOException {
        if (TERMINAL.contains(job.state())) return;
        String status = required(result, "status");
        if (!TERMINAL.contains(status)) throw new IllegalArgumentException("Invalid backend terminal status");
        if ("WAITING_ARCHITECT".equals(status)) {
            ArchitectQuestionTool.validate(result.getAsJsonObject("question"));
            UUID.fromString(required(result.getAsJsonObject("question"), "question_id"));
        }
        job.document.add("result", result.deepCopy());
        job.document.addProperty("status", status);
        if (result.has("metrics")) job.document.add("metrics", result.get("metrics").deepCopy());
        if (result.has("requires_state_verification") && result.get("requires_state_verification").getAsBoolean()) {
            job.document.addProperty("requires_state_verification", true);
            requiresVerification = true;
        }
        job.document.addProperty("completed_at", Instant.now().toString());
        if (job.startedNanos != 0) {
            job.document.addProperty("execution_wall_ms", Math.max(0, (System.nanoTime() - job.startedNanos) / 1_000_000));
        }
        try {
            JsonObject inputsAfter = inputs(job.spec(), false);
            job.document.add("inputs_after", inputsAfter);
            JsonObject newOutputs = newOutputs(job.spec());
            if (!newOutputs.isEmpty()) job.document.add("new_outputs_after", newOutputs);
            String change = null;
            if (WorkerContextEvidence.enabled(job.spec())) {
                JsonObject contextAfter = contextInputs(job.spec(), false);
                job.document.add("context_after", contextAfter);
                if (!contextAfter.equals(job.document.get("context_before"))) change = "context_changed_during_execution";
            }
            if ("COMPLETED".equals(status)) {
                if (change == null && readOnlyInputsChanged(job, inputsAfter)) {
                    change = "readonly_inputs_changed_during_execution";
                }
                if (change == null && !discoveredContextIsCurrent(job.spec(), result)) {
                    change = "discovered_context_changed_during_execution";
                }
                if (change != null) {
                    JsonObject failed = withStatus(result, "FAILED");
                    failed.addProperty("error_code", change);
                    job.document.add("result", failed);
                    job.document.addProperty("status", "FAILED");
                    job.document.addProperty("requires_state_verification", true);
                    requiresVerification = true;
                }
            }
            job.document.addProperty("input_snapshot_status", "complete");
        } catch (IOException | RuntimeException snapshotFailure) {
            job.document.addProperty("input_snapshot_status", "unavailable");
            job.document.addProperty("requires_state_verification", true);
            requiresVerification = true;
            if (Set.of("COMPLETED", "WAITING_ARCHITECT").contains(status)) {
                job.document.add("result", withStatus(result, "FAILED"));
                job.document.getAsJsonObject("result").addProperty("error_code", "post_run_snapshot_failed");
                job.document.addProperty("status", "FAILED");
            }
        }
        if ("WAITING_ARCHITECT".equals(job.state())) {
            JsonObject question = result.getAsJsonObject("question").deepCopy();
            question.addProperty("specification_sha256", job.document.get("specification_sha256").getAsString());
            question.addProperty("raised_at", Instant.now().toString());
            question.add("inputs_sha256", job.document.get("inputs_after").deepCopy());
            if (job.document.has("context_after")) question.add("context_sha256", job.document.get("context_after").deepCopy());
            job.document.add("question", question);
        }
        if (job.document.has("cancel_requested") || Set.of("CANCELLED", "INTERRUPTED", "TIMED_OUT").contains(status)) {
            job.document.addProperty("requires_state_verification", job.startedNanos != 0 || job.document.has("started_at"));
            requiresVerification |= job.document.get("requires_state_verification").getAsBoolean();
        }
        try {
            persist(job);
        } catch (IOException failure) {
            job.document.addProperty("result_persisted", false);
            job.document.addProperty("requires_state_verification", true);
            requiresVerification = true;
            throw failure;
        }
    }

    private void recover() throws IOException {
        try (var files = Files.list(directory)) {
            for (Path path : files.filter(file -> file.getFileName().toString().matches("[a-f0-9-]{36}\\.json")).sorted().toList()) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 16 * 1024 * 1024) {
                    throw new IOException("Invalid worker record");
                }
                Job job = new Job(JsonParser.parseString(Files.readString(path)).getAsJsonObject());
                UUID.fromString(job.id());
                validate(job.spec(), false);
                String actualHash = specificationSha256(job.spec());
                if (!actualHash.equals(job.document.get("specification_sha256").getAsString())) {
                    throw new IOException("Worker specification hash mismatch");
                }
                if (!path.getFileName().toString().equals(job.id() + ".json")) throw new IOException("Worker record identity mismatch");
                validateDialogue(job);
                jobs.put(job.id(), job);
                if (!TERMINAL.contains(job.state())) {
                    boolean hadStarted = job.document.has("started_at");
                    finish(job, terminal("INTERRUPTED", "worker_restarted"));
                    requiresVerification |= hadStarted;
                }
                requiresVerification |= job.document.has("requires_state_verification")
                        && job.document.get("requires_state_verification").getAsBoolean();
            }
        }
    }

    private static void validateDialogue(Job job) throws IOException {
        if (!job.document.has("question")) {
            if ("WAITING_ARCHITECT".equals(job.state())) throw new IOException("Missing worker question");
            return;
        }
        JsonObject question = job.document.getAsJsonObject("question");
        ArchitectQuestionTool.validate(question);
        UUID.fromString(required(question, "question_id"));
        if (!job.document.get("specification_sha256").equals(question.get("specification_sha256"))
                || !job.document.get("inputs_after").equals(question.get("inputs_sha256"))
                || WorkerContextEvidence.enabled(job.spec())
                        && !java.util.Objects.equals(job.document.get("context_after"), question.get("context_sha256"))) {
            throw new IOException("Worker question identity mismatch");
        }
        if (job.document.has("architect_answer")) {
            JsonObject answer = job.document.getAsJsonObject("architect_answer").deepCopy();
            String digest = required(answer, "answer_sha256");
            answer.remove("answer_sha256");
            answer.remove("recorded_at");
            if (!digest.equals(hash(JSON.toJson(canonical(answer)).getBytes(StandardCharsets.UTF_8)))
                    || !question.get("question_id").equals(answer.get("question_id"))
                    || !job.document.get("specification_sha256").equals(answer.get("specification_sha256"))) {
                throw new IOException("Architect answer identity mismatch");
            }
        }
    }

    private void validate(JsonObject spec, boolean verifyPreparedInputs) throws IOException {
        String requestId = required(spec, "request_id");
        if (!requestId.matches("[A-Za-z0-9_.-]{1,120}")) throw new IllegalArgumentException("Invalid request_id");
        String task = required(spec, "task");
        if (task.length() > 100_000) throw new IllegalArgumentException("Task is too large");
        if (!PROFILES.contains(required(spec, "profile"))) throw new IllegalArgumentException("Invalid worker profile");
        executionMode(spec);
        required(spec, "provider_id");
        required(spec, "model");
        required(spec, "experiment_arm");
        if (spec.has("attempt")) {
            if (!spec.get("attempt").isJsonPrimitive() || !spec.getAsJsonPrimitive("attempt").isNumber()
                    || spec.get("attempt").getAsBigDecimal().intValueExact() < 1) {
                throw new IllegalArgumentException("Invalid worker attempt");
            }
        }
        Path project = Path.of(required(spec, "project_path"));
        if (!project.isAbsolute() || !project.toRealPath().startsWith(projectRoot) || !Files.isDirectory(project)) {
            throw new IllegalArgumentException("Project must belong to the isolated worker root");
        }
        spec.addProperty("project_path", project.toRealPath().toString());
        if (!spec.has("max_steps") || !spec.get("max_steps").isJsonPrimitive()
                || !spec.getAsJsonPrimitive("max_steps").isNumber()
                || !spec.has("timeout_ms") || !spec.get("timeout_ms").isJsonPrimitive()
                || !spec.getAsJsonPrimitive("timeout_ms").isNumber()) {
            throw new IllegalArgumentException("Integer worker bounds required");
        }
        int steps = spec.get("max_steps").getAsBigDecimal().intValueExact();
        long timeout = spec.get("timeout_ms").getAsBigDecimal().longValueExact();
        if (steps < 1 || steps > 100 || timeout < 100 || timeout > 3_600_000) {
            throw new IllegalArgumentException("Invalid worker bounds");
        }
        JsonArray allowed = spec.getAsJsonArray("allowed_tools");
        if (allowed == null || allowed.isEmpty() || allowed.size() > 30) throw new IllegalArgumentException("Explicit allowed_tools required");
        for (JsonElement tool : allowed) {
            if (!tool.isJsonPrimitive() || !tool.getAsJsonPrimitive().isString() || !WorkerToolCatalog.supports(tool.getAsString())) {
                throw new IllegalArgumentException("Unsupported worker tool");
            }
        }
        JsonArray inputs = spec.getAsJsonArray("input_files");
        if (inputs == null || inputs.isEmpty() || inputs.size() > 100) throw new IllegalArgumentException("Explicit input_files required");
        for (String field : List.of("architect_clarification", "architect_question")) {
            if (spec.has(field)) throw new IllegalArgumentException("Architect context is resolved by the worker service");
        }
        if (verifyPreparedInputs && spec.has("assignment")) new PreparedWorkerTask(spec);
    }

    private JsonObject contextInputs(JsonObject spec, boolean requireExisting) throws IOException {
        return WorkerContextEvidence.parse(spec).snapshot(requireExisting);
    }

    private static boolean readOnlyInputsChanged(Job job, JsonObject after) {
        if (!job.spec().has("assignment")) return false;
        Set<Path> writable = PreparedWorkerTask.strings(job.spec().getAsJsonObject("assignment"), "write_files", 500)
                .stream().map(name -> Path.of(name.replace('\\', '/')).normalize())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        JsonObject before = job.document.getAsJsonObject("inputs_before");
        return before.entrySet().stream().anyMatch(entry ->
                !writable.contains(Path.of(entry.getKey().replace('\\', '/')).normalize())
                        && !entry.getValue().equals(after.get(entry.getKey())));
    }

    private static boolean discoveredContextIsCurrent(JsonObject specification, JsonObject result) throws IOException {
        JsonObject verification = result.getAsJsonObject("verification");
        if (verification == null || !verification.has("discovered_context")) return true;
        return PreparedWorkerTask.forAcceptance(specification, verification)
                .matchesDiscoveredContext(verification.getAsJsonObject("discovered_context"));
    }

    private JsonObject inputs(JsonObject spec, boolean requireExisting) throws IOException {
        Path project = Path.of(spec.get("project_path").getAsString()).toRealPath();
        JsonObject result = new JsonObject();
        for (JsonElement entry : spec.getAsJsonArray("input_files")) {
            String name = entry.getAsString();
            Path file = project.resolve(name).normalize();
            if (Path.of(name).isAbsolute() || !file.startsWith(project)) {
                throw new IllegalArgumentException("Input file must belong to the worker project");
            }
            if (!requireExisting && !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                result.addProperty(name, "missing");
                continue;
            }
            if (!file.toRealPath().startsWith(project) || !Files.isRegularFile(file) || Files.size(file) > 10 * 1024 * 1024) {
                throw new IllegalArgumentException("Invalid worker input file");
            }
            result.addProperty(name, hash(Files.readAllBytes(file)));
        }
        return result;
    }

    private static JsonObject newOutputs(JsonObject spec) throws IOException {
        JsonObject result = new JsonObject();
        JsonObject assignment = spec.getAsJsonObject("assignment");
        if (assignment == null) return result;

        Path project = Path.of(spec.get("project_path").getAsString()).toRealPath();
        Set<Path> initialInputs = new java.util.HashSet<>();
        for (JsonElement input : spec.getAsJsonArray("input_files")) {
            initialInputs.add(project.resolve(input.getAsString().replace('\\', '/')).normalize());
        }
        for (String name : PreparedWorkerTask.strings(assignment, "write_files", 500)) {
            Path file = PreparedWorkerTask.resolveFile(project, name, false);
            if (initialInputs.contains(file)) continue;
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                result.addProperty(name, "missing");
            } else if (!file.equals(file.toRealPath()) || Files.size(file) > 10 * 1024 * 1024) {
                throw new IOException("Invalid worker output for acceptance");
            } else {
                result.addProperty(name, hash(Files.readAllBytes(file)));
            }
        }
        return result;
    }

    private void persist(Job job) throws IOException {
        persist(job.id(), job.document);
    }

    private void persist(String id, JsonObject document) throws IOException {
        Path target = directory.resolve(id + ".json");
        if (Files.isSymbolicLink(target)) throw new IOException("Invalid worker record link");
        Path temporary = Files.createTempFile(directory, "worker-", ".tmp");
        try {
            Files.writeString(temporary, STORE_JSON.toJson(document), StandardCharsets.UTF_8);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private JsonObject view(Job job, boolean includeResult) {
        JsonObject view = job.document.deepCopy();
        view.remove("specification");
        JsonObject identity = new JsonObject();
        for (String key : List.of("request_id", "profile", "provider_id", "model", "experiment_arm", "attempt", "previous_job_id", "architect_answer_id")) {
            if (job.spec().has(key)) identity.add(key, job.spec().get(key).deepCopy());
        }
        view.add("execution", identity);
        JsonArray audits = job.document.has("audits") ? job.document.getAsJsonArray("audits") : null;
        view.addProperty("acceptance_status", audits == null || audits.isEmpty() ? "not_reviewed"
                : audits.get(audits.size() - 1).getAsJsonObject().get("verdict").getAsString());
        if ("WAITING_ARCHITECT".equals(job.state())) {
            view.addProperty("acceptance_status", isRejected(job) ? "rejected"
                    : job.document.has("architect_answer") ? "awaiting_continuation" : "needs_clarification");
        }
        if (!includeResult) {
            view.remove("result");
            view.remove("backend_settlement");
        }
        String state = job.state();
        WorkerBackend.Activity activity = new WorkerBackend.Activity(WorkerBackend.Phase.PREPARING, List.of());
        if (job.run != null && ("RUNNING".equals(state) || "CANCELLING".equals(state))) {
            WorkerBackend.Observation observation = job.run.observation();
            activity = observation.activity();
            if (observation.metrics() != null) view.add("metrics", observation.metrics());
        }
        view.add("progress", progress(state, activity));
        view.addProperty("worker_requires_verification", requiresVerification);
        view.addProperty("host_tool_operations_pending", WorkerToolOperations.pendingBelow(projectRoot));
        return view;
    }

    private static JsonObject progress(String state, WorkerBackend.Activity activity) {
        JsonObject progress = new JsonObject();
        String phase = switch (state) {
            case "QUEUED" -> "queued";
            case "WAITING_ARCHITECT" -> "waiting_for_architect";
            case "CANCELLING" -> "waiting_for_cancellation";
            case "RUNNING" -> runningPhase(activity);
            default -> "finished";
        };
        progress.addProperty("phase", phase);
        progress.add("active_tools", JSON.toJsonTree(activity.tools()));
        return progress;
    }

    private static String runningPhase(WorkerBackend.Activity activity) {
        if (activity.phase() != WorkerBackend.Phase.RUNNING_TOOL) {
            return activity.phase().name().toLowerCase(java.util.Locale.ROOT);
        }
        if (!activity.tools().isEmpty() && TEST_TOOLS.containsAll(activity.tools())) {
            return "running_tests";
        }
        if (!activity.tools().isEmpty() && ScopedWorkerToolRuntime.DELIVERY_TOOLS.containsAll(activity.tools())) {
            return "delivering";
        }
        return "running_tool";
    }

    private static boolean isRejected(Job job) {
        JsonArray audits = job.document.getAsJsonArray("audits");
        return audits != null && !audits.isEmpty()
                && "rejected".equals(audits.get(audits.size() - 1).getAsJsonObject().get("verdict").getAsString());
    }

    private Job find(String id) {
        Job result = jobs.get(id);
        if (result == null) throw new IllegalArgumentException("Unknown worker job");
        return result;
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Worker is closed");
    }

    private static String required(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive() || !object.get(name).getAsJsonPrimitive().isString()
                || object.get(name).getAsString().isBlank()) throw new IllegalArgumentException("Required field " + name);
        return object.get(name).getAsString();
    }

    private static JsonObject environment() {
        JsonObject result = new JsonObject();
        for (String key : List.of("java.version", "java.vm.name", "java.vendor", "os.name", "os.arch")) {
            result.addProperty(key, System.getProperty(key, "unknown"));
        }
        result.addProperty("edt_build", System.getProperty("codepilot.worker.edtBuild", "unknown"));
        var bundle = FrameworkUtil.getBundle(WorkerService.class);
        result.addProperty("worker_build", bundle == null
                ? System.getProperty("codepilot.worker.build", "development") : bundle.getVersion().toString());
        result.addProperty("worker_build_source", bundle == null ? "launch_property" : "osgi_bundle");
        return result;
    }

    static String executionMode(JsonObject spec) {
        if (!spec.has("execution_mode")) return "embedded";
        JsonElement mode = spec.get("execution_mode");
        if (!mode.isJsonPrimitive() || !mode.getAsJsonPrimitive().isString()
                || !Set.of("embedded", "external").contains(mode.getAsString())) {
            throw new IllegalArgumentException("Invalid worker execution mode");
        }
        return mode.getAsString();
    }

    static String specificationSha256(JsonObject spec) {
        return hash(JSON.toJson(canonical(spec)).getBytes(StandardCharsets.UTF_8));
    }

    private static JsonElement canonical(JsonElement element) {
        if (element.isJsonObject()) {
            JsonObject result = new JsonObject();
            new TreeMap<>(element.getAsJsonObject().asMap()).forEach((key, value) -> result.add(key, canonical(value)));
            return result;
        }
        if (element.isJsonArray()) {
            JsonArray result = new JsonArray();
            element.getAsJsonArray().forEach(value -> result.add(canonical(value)));
            return result;
        }
        return element;
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static JsonObject terminal(String status, String code) {
        JsonObject result = new JsonObject();
        result.addProperty("status", status);
        result.addProperty("error_code", code);
        return result;
    }

    private static JsonObject withStatus(JsonObject result, String status) {
        JsonObject copy = result.deepCopy();
        copy.addProperty("backend_status", result.get("status").getAsString());
        copy.addProperty("status", status);
        return copy;
    }

    @Override public void close() throws IOException {
        List<WorkerBackend.Run> active = new ArrayList<>();
        IOException persistenceFailure = null;
        synchronized (this) {
            if (closed) return;
            closed = true;
            for (Job job : jobs.values()) {
                boolean interrupted = !TERMINAL.contains(job.state());
                if (interrupted) {
                    try {
                        finish(job, terminal("INTERRUPTED", "worker_stopped"));
                    } catch (IOException failure) {
                        persistenceFailure = failure;
                    }
                }
                if (job.run != null && (interrupted || !job.run.result().isDone())) {
                    retainBackendSettlement(job);
                    if (!job.run.result().isDone()) active.add(job.run);
                }
            }
        }
        try {
            active.forEach(WorkerBackend.Run::cancel);
        } finally {
            executor.shutdownNow();
            synchronized (this) {
                boolean pending = jobs.values().stream().anyMatch(job -> job.backendStarting
                        || job.lateSettlement != null && !job.lateSettlement.isDone());
                if (pending || WorkerToolOperations.pendingBelow(projectRoot) > 0) {
                    Thread drain = new Thread(this::releaseAfterShutdown, "codepilot-worker-shutdown");
                    drain.setDaemon(true);
                    drain.start();
                } else {
                    releaseOwnership();
                }
            }
        }
        if (persistenceFailure != null) throw persistenceFailure;
    }

    private void releaseAfterShutdown() {
        try {
            if (!executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)) return;
            CompletableFuture<?>[] settlements;
            synchronized (this) {
                settlements = jobs.values().stream().map(job -> job.lateSettlement)
                        .filter(java.util.Objects::nonNull).toArray(CompletableFuture<?>[]::new);
            }
            CompletableFuture.allOf(settlements).join();
            WorkerToolOperations.awaitIdleBelow(projectRoot);
            releaseOwnership();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException unavailable) {
            java.lang.System.getLogger(WorkerService.class.getName()).log(java.lang.System.Logger.Level.WARNING,
                    "Could not release worker store after shutdown");
        }
    }

    private void releaseOwnership() throws IOException {
        try {
            ownership.release();
        } finally {
            ownershipChannel.close();
        }
    }

    private static final class Job {
        JsonObject document;
        WorkerBackend.Run run;
        boolean backendStarting;
        CompletableFuture<Void> lateSettlement;
        long startedNanos;
        Job(JsonObject document) { this.document = document; }
        String id() { return document.get("job_id").getAsString(); }
        String state() { return document.get("status").getAsString(); }
        JsonObject spec() { return document.getAsJsonObject("specification"); }
    }
}

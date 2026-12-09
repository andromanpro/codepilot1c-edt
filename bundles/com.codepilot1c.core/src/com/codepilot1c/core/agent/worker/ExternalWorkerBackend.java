/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

import com.codepilot1c.core.edt.development.SourceReceipt;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/** Owns an external loop while native scope, evidence and final acceptance remain in the host. */
public final class ExternalWorkerBackend implements WorkerBackend {
    private static final long CONTROLLER_FORCE_GRACE_NANOS = TimeUnit.SECONDS.toNanos(45);
    private final EdtWorkerSessionHost host;
    private final Supplier<WorkerExternalSessions> sessions;
    private final Path providersDirectory;
    private final ControllerLauncher launcher;
    private final long forceGraceNanos;
    private final LongSupplier stopClock;

    public ExternalWorkerBackend(EdtWorkerSessionHost host, Supplier<WorkerExternalSessions> sessions,
            Path providersDirectory) {
        this(host, sessions, providersDirectory, ProcessController::start);
    }

    ExternalWorkerBackend(EdtWorkerSessionHost host, Supplier<WorkerExternalSessions> sessions,
            Path providersDirectory, ControllerLauncher launcher) {
        this(host, sessions, providersDirectory, launcher, CONTROLLER_FORCE_GRACE_NANOS, System::nanoTime);
    }

    ExternalWorkerBackend(EdtWorkerSessionHost host, Supplier<WorkerExternalSessions> sessions,
            Path providersDirectory, ControllerLauncher launcher, long forceGraceNanos, LongSupplier stopClock) {
        this.host = Objects.requireNonNull(host);
        this.sessions = Objects.requireNonNull(sessions);
        this.providersDirectory = Objects.requireNonNull(providersDirectory).toAbsolutePath().normalize();
        this.launcher = Objects.requireNonNull(launcher);
        if (forceGraceNanos <= 0) throw new IllegalArgumentException("Positive controller grace required");
        this.forceGraceNanos = forceGraceNanos;
        this.stopClock = Objects.requireNonNull(stopClock);
    }

    @Override public Run start(String jobId, JsonObject specification, Consumer<JsonObject> checkpoint) {
        Job job = new Job(jobId, specification.deepCopy(), checkpoint == null ? ignored -> { } : checkpoint);
        try {
            Thread execution = new Thread(job::execute, "codepilot-external-worker");
            execution.setDaemon(true);
            execution.start();
        } catch (RuntimeException | Error startFailure) {
            job.error = "EXTERNAL_WORKER_START_FAILED";
            job.finish();
        }
        return job;
    }

    @Override public void verifyAcceptance(JsonObject specification, JsonObject result) throws IOException {
        verifyAcceptance(specification, result, SourceReceipt.Control.none("worker-audit"));
    }
    @Override public void verifyAcceptance(JsonObject specification, JsonObject result, SourceReceipt.Control control)
            throws IOException {
        control.check();
        WorkerTestEvidence.verify(specification, result);
        host.verifyAcceptance(specification, result, control);
        control.check();
    }

    @FunctionalInterface
    interface ControllerLauncher {
        Controller start(List<String> command, Path directory, Path stdout, Path stderr) throws IOException;
    }
    interface Controller {
        boolean settled();
        int exitValue();
        void stop(boolean force);
        default String failureCode() { return null; }
    }

    private final class Job implements Run {
        private final String id;
        private final JsonObject specification;
        private final Consumer<JsonObject> checkpoint;
        private final long startedNanos = System.nanoTime();
        private final long startedMillis = System.currentTimeMillis();
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private final CancellationSource cancellation = new CancellationSource();
        private final AtomicReference<JsonObject> question = new AtomicReference<>();
        private final CompletableFuture<JsonObject> result = new CompletableFuture<>();
        private WorkerExternalSessions registry;
        private volatile WorkerExternalSessions.Attempt attempt;
        private ScopedWorkerToolRuntime tools;
        private Controller controller;
        private JsonObject executionInfo = new JsonObject();
        private String error;
        private boolean timedOut;
        private long deadline;
        private long lastCheckpoint;

        Job(String id, JsonObject specification, Consumer<JsonObject> checkpoint) {
            this.id = id;
            this.specification = specification;
            this.checkpoint = checkpoint;
        }

        void execute() {
            try {
                long timeout = specification.get("timeout_ms").getAsBigDecimal().longValueExact();
                int steps = specification.get("max_steps").getAsBigDecimal().intValueExact();
                if (steps < 1 || steps > 100 || timeout < 100 || timeout > 3_600_000) throw new IllegalArgumentException("Invalid worker bounds");
                deadline = startedNanos + timeout * 1_000_000;
                if (cancelRequested.get()) { finish(); return; }
                Path stateParent = providersDirectory.getParent();
                if (stateParent == null) stateParent = providersDirectory;
                Path state = stateParent.resolve("external-workers");
                ExternalWorkerProfiles.Profile profile = ExternalWorkerProfiles.load(providersDirectory, state,
                        PreparedWorkerTask.text(specification, "provider_id"), PreparedWorkerTask.text(specification, "model"));
                registry = sessions.get();
                if (registry == null) throw WorkerExternalSessions.failure("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE", 503);
                registry.requireEndpoint();
                checkCancellation();
                PreparedWorkerTask task = new PreparedWorkerTask(specification);
                SourceReceipt.Control control = SourceReceipt.Control.forToken(cancellation, "external-worker-initialize");
                control = new SourceReceipt.Control(() -> cancelRequested.get() || cancellation.isCancelled(), deadline,
                        control.purpose(), control.observer(), control.registration());
                tools = host.openTools(id, specification, task, raised -> {
                    ArchitectQuestionTool.validate(raised);
                    if (!question.compareAndSet(null, raised.deepCopy())) throw new IllegalStateException("Architect question already raised");
                }, control);
                Set<String> names = new java.util.HashSet<>();
                for (var definition : tools.tools()) {
                    if (!names.add(definition.name())) throw new IllegalArgumentException("Duplicate worker tool");
                }
                if (!names.equals(task.tools())) throw new IllegalArgumentException("Worker catalog differs from assignment");
                checkCancellation();
                JsonObject persisted = specification.deepCopy();
                persisted.remove("architect_clarification");
                persisted.remove("architect_question");
                String specHash = WorkerService.specificationSha256(persisted);
                Path journal = ExternalWorkerProfiles.privateDirectory(state.resolve("attempts").resolve(id));
                attempt = registry.openAttempt(id, specification.has("attempt") ? specification.get("attempt").getAsInt() : 1,
                        specHash, task.request(id, specification), tools, journal, startedMillis + timeout, deadline,
                        steps, timeout, cancellation, () -> cancelRequested.set(true));
                ExternalWorkerProfiles.privateDirectory(attempt.directory);
                JsonObject configuration = profile.controller();
                configuration.addProperty("working_directory", attempt.directory.toString());
                Path output = ExternalWorkerProfiles.privateDirectory(attempt.directory.resolve("controller"));
                configuration.addProperty("output_directory", output.toString());
                Path bootstrap = attempt.directory.resolve("bootstrap.json");
                JsonObject bootstrapValue = bootstrap(configuration, specHash, steps, timeout);
                WorkerExternalSessions.write(bootstrap, bootstrapValue);
                ExternalWorkerProfiles.restrict(bootstrap, false);
                executionInfo = configuration.deepCopy();
                executionInfo.addProperty("provider_source", "runtime-agent".equals(configuration.get("kind").getAsString())
                        ? "runtime" : configuration.get("kind").getAsString());
                executionInfo.addProperty("execution_mode", "external");
                executionInfo.addProperty("lease_id", attempt.leaseId());
                executionInfo.addProperty("catalog_sha256", attempt.catalogSha256());
                checkCancellation();
                controller = launcher.start(profile.command(bootstrap), attempt.directory,
                        attempt.directory.resolve("stdout.log"), attempt.directory.resolve("stderr.log"));
                if (System.nanoTime() >= deadline) timedOut = true;
                supervise();
            } catch (WorkerExternalSessions.ProtocolException failure) {
                error = failure.code();
            } catch (IOException | RuntimeException | LinkageError failure) {
                if (error == null) error = controller == null ? "SETUP_FAILED" : "EXECUTION_FAILED";
            }
            settleAfterFailure();
            finish();
        }

        private JsonObject bootstrap(JsonObject configuration, String specificationHash, int steps, long timeout) {
            JsonObject value = new JsonObject();
            value.addProperty("schema_version", 1);
            value.addProperty("protocol_version", 1);
            value.addProperty("endpoint", attempt.endpoint().toString());
            value.addProperty("capability", attempt.capability());
            value.addProperty("job_id", id);
            value.addProperty("attempt", attempt.number);
            value.addProperty("lease_id", attempt.leaseId());
            value.addProperty("specification_sha256", specificationHash);
            value.addProperty("catalog_sha256", attempt.catalogSha256());
            value.addProperty("deadline_epoch_ms", startedMillis + timeout);
            value.addProperty("max_steps", steps);
            value.addProperty("timeout_ms", timeout);
            value.add("controller", configuration);
            return value;
        }

        private void checkCancellation() throws IOException {
            if (System.nanoTime() >= deadline) timedOut = true;
            if (timedOut || cancelRequested.get()) {
                cancellation.cancel();
                throw new IOException("External worker initialization stopped");
            }
        }

        private void supervise() {
            long stopStarted = 0;
            boolean stopRequested = false;
            while (!controller.settled()) {
                if (attempt.ownerCancellationRequested.get()) cancelRequested.set(true);
                if (System.nanoTime() >= deadline) timedOut = true;
                String nativeFailure;
                synchronized (attempt) { nativeFailure = attempt.failureCode; }
                if (timedOut || cancelRequested.get() || nativeFailure != null) {
                    if (nativeFailure != null) error = nativeFailure;
                    if (!stopRequested) {
                        attempt.drain();
                        stopStarted = stopClock.getAsLong();
                        stopRequested = true;
                        controller.stop(false);
                        cancellation.cancel();
                    } else if (stopClock.getAsLong() - stopStarted >= forceGraceNanos) {
                        controller.stop(true);
                    }
                }
                publish();
                pause();
            }
            if (!timedOut && !cancelRequested.get() && controller.exitValue() != 0 && error == null) {
                error = "CONTROLLER_FAILED";
            }
            if (controller.failureCode() != null) error = controller.failureCode();
            synchronized (attempt) {
                if (!timedOut && !cancelRequested.get() && attempt.finalization == null && error == null) {
                    error = "CONTROLLER_FINALIZATION_MISSING";
                }
            }
        }

        /** Actual controller and native stages settle even when an exposed RPC or future disappeared. */
        private void settleAfterFailure() {
            if (attempt != null) attempt.drain();
            if (error != null || cancelRequested.get() || timedOut) cancellation.cancel();
            if (controller != null) {
                long stopping = stopClock.getAsLong();
                if (!controller.settled()) controller.stop(false);
                while (!controller.settled()) {
                    if (stopClock.getAsLong() - stopping >= forceGraceNanos) {
                        controller.stop(true);
                    }
                    pause();
                }
            }
            if (attempt != null) {
                CompletableFuture<Void> drained = attempt.drain();
                while (!drained.isDone()) {
                    if (System.nanoTime() >= deadline) timedOut = true;
                    if (cancelRequested.get() || timedOut || error != null) cancellation.cancel();
                    publish();
                    pause();
                }
            }
        }

        private void pause() {
            try { Thread.sleep(50); }
            catch (InterruptedException interrupted) { cancelRequested.set(true); }
        }

        private void finish() {
            if (controller != null && controller.failureCode() != null) error = controller.failureCode();
            JsonObject verification = new JsonObject();
            try { if (tools != null) verification = tools.verification(); }
            catch (RuntimeException | LinkageError failure) { error = "VERIFICATION_SNAPSHOT_FAILED"; }
            JsonObject candidate = null;
            String control = null;
            if (attempt != null) synchronized (attempt) {
                if (attempt.ownerCancellationRequested.get()) cancelRequested.set(true);
                candidate = attempt.finalization == null ? null : attempt.finalization.deepCopy();
                control = attempt.controlDisposition;
                if (attempt.failureCode != null) error = attempt.failureCode;
            }
            if (error == null && candidate != null && "FAILED".equals(candidate.get("candidate_status").getAsString())) {
                JsonObject receipt = candidate.getAsJsonObject("execution_receipt");
                if (receipt.has("termination_reason") && receipt.get("termination_reason").isJsonPrimitive()
                        && receipt.getAsJsonPrimitive("termination_reason").isString()
                        && "step_limit".equals(receipt.get("termination_reason").getAsString())) {
                    error = "STEP_LIMIT";
                }
            }
            String status = "COMPLETED";
            if (timedOut) status = "TIMED_OUT";
            else if (cancelRequested.get()) status = "CANCELLED";
            else if (error != null || candidate == null || "FAILED".equals(candidate.get("candidate_status").getAsString())
                    || "STOP_ERROR".equals(control)) status = "FAILED";
            else if (question.get() != null && "RETURN_CONTROL".equals(control)) status = "WAITING_ARCHITECT";
            else if (question.get() != null) { status = "FAILED"; error = "CONTROL_OUTCOME_MISSING"; }
            JsonObject value = new JsonObject();
            value.addProperty("status", status);
            value.addProperty("response", candidate == null ? "" : candidate.get("candidate_text").getAsString());
            value.add("execution_info", executionInfo.deepCopy());
            if (!verification.isEmpty()) value.add("verification", verification);
            if (question.get() != null) value.add("question", question.get().deepCopy());
            if (candidate != null) {
                value.add("controller_execution_receipt", candidate.getAsJsonObject("execution_receipt").deepCopy());
                value.add("controller_accounting_receipt", candidate.getAsJsonObject("accounting_receipt").deepCopy());
            }
            JsonObject metrics = metrics(true);
            value.add("metrics", metrics);
            boolean failed = !Set.of("COMPLETED", "WAITING_ARCHITECT").contains(status);
            if (failed) value.addProperty("error_code", error == null ? status : error);
            if (verification.has("requires_state_verification") && verification.get("requires_state_verification").getAsBoolean()
                    || failed && (metrics.get("tool_calls").getAsInt() > 0 || timedOut || cancelRequested.get()
                            || "RESOURCE_CLOSE_FAILED".equals(error))) {
                value.addProperty("requires_state_verification", true);
            }
            if (attempt != null) {
                try { Files.deleteIfExists(attempt.directory.resolve("bootstrap.json")); }
                catch (IOException failure) {
                    value.addProperty("status", "FAILED");
                    value.addProperty("error_code", "RESOURCE_CLOSE_FAILED");
                    value.addProperty("requires_state_verification", true);
                }
                registry.seal(attempt);
            }
            result.complete(value);
        }

        private JsonObject metrics(boolean frozen) {
            JsonObject value = new JsonObject();
            value.addProperty("wall_time_ms", (System.nanoTime() - startedNanos) / 1_000_000.0);
            value.addProperty("tool_calls", 0);
            value.addProperty("tool_settled_calls", 0);
            value.addProperty("tool_time_ms", 0);
            value.addProperty("model_requests", 0);
            value.addProperty("model_settled_calls", 0);
            value.add("model_time_ms", JsonNull.INSTANCE);
            value.addProperty("model_metrics_provenance", "controller");
            value.addProperty("model_metrics_status", "unavailable");
            value.add("controller_steps", JsonNull.INSTANCE);
            value.addProperty("controller_steps_status", "unavailable");
            value.addProperty("controller_steps_scope", "offered_dynamic_calls_plus_final_answer");
            value.addProperty("frozen", frozen);
            value.addProperty("durations_complete", frozen);
            value.add("usage", JsonNull.INSTANCE);
            value.addProperty("usage_status", "unavailable");
            value.add("cost", JsonNull.INSTANCE);
            value.addProperty("cost_status", "unavailable");
            if (attempt != null) synchronized (attempt) {
                value.addProperty("tool_calls", attempt.calls.size());
                value.addProperty("tool_settled_calls", attempt.settledCalls);
                value.addProperty("tool_time_ms", attempt.toolNanos / 1_000_000.0);
                if (attempt.finalization != null) {
                    JsonObject receipt = attempt.finalization.getAsJsonObject("execution_receipt");
                    if (receipt.has("model_steps") && receipt.get("model_steps").isJsonPrimitive()
                            && receipt.getAsJsonPrimitive("model_steps").isNumber()) {
                        try {
                            int steps = receipt.get("model_steps").getAsBigDecimal().intValueExact();
                            if (steps >= 0 && steps <= specification.get("max_steps").getAsInt()) {
                                value.addProperty("controller_steps", steps);
                                value.addProperty("controller_steps_status", "reported");
                            }
                        } catch (ArithmeticException ignored) { /* Invalid external metric remains unavailable. */ }
                    }
                }
            }
            return value;
        }

        private void publish() {
            long now = System.nanoTime();
            if (lastCheckpoint != 0 && now - lastCheckpoint < 1_000_000_000L) return;
            lastCheckpoint = now;
            JsonObject event = new JsonObject();
            event.add("metrics", metrics(false));
            try { checkpoint.accept(event); }
            catch (RuntimeException ignored) { /* WorkerService owns durable checkpoint failure handling. */ }
        }
        @Override public CompletableFuture<JsonObject> result() { return result; }
        @Override public Activity activity() {
            WorkerExternalSessions.Attempt current = attempt;
            return current == null ? new Activity(Phase.PREPARING, List.of()) : current.activity();
        }
        @Override public Observation observation() {
            WorkerExternalSessions.Attempt current = attempt;
            if (current == null) return Run.super.observation();
            synchronized (current) {
                return new Observation(current.activity(), metrics(false));
            }
        }
        @Override public void cancel() {
            cancelRequested.set(true);
            WorkerExternalSessions.Attempt current = attempt;
            if (current != null) current.closeAdmission();
        }
    }

    /** Redirected OS streams close with the process. Descendant handles retain their start identity. */
    private static final class ProcessController implements Controller {
        private final Process process;
        private final Map<Long, ProcessHandle> owned = new HashMap<>();
        private boolean stdinClosed;
        private boolean closeFailed;
        private ProcessController(Process process) { this.process = process; observe(); }
        static Controller start(List<String> command, Path directory, Path stdout, Path stderr) throws IOException {
            ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
                    .redirectOutput(stdout.toFile()).redirectError(stderr.toFile());
            builder.environment().remove("CODEPILOT_JIRA_TOKEN");
            Process process = builder.start();
            return new ProcessController(process);
        }
        private void observe() {
            owned.putIfAbsent(process.pid(), process.toHandle());
            for (ProcessHandle handle : new ArrayList<>(owned.values())) {
                if (handle.isAlive()) handle.descendants().forEach(child -> owned.putIfAbsent(child.pid(), child));
            }
        }
        @Override public synchronized boolean settled() {
            observe();
            boolean stopped = !process.isAlive() && owned.values().stream().noneMatch(ProcessHandle::isAlive);
            if (stopped) closeStdin();
            return stopped;
        }
        @Override public int exitValue() { return process.exitValue(); }
        @Override public synchronized String failureCode() { return closeFailed ? "RESOURCE_CLOSE_FAILED" : null; }
        @Override public synchronized void stop(boolean force) {
            observe();
            closeStdin();
            if (!force && !closeFailed) return;
            for (ProcessHandle handle : owned.values()) {
                if (handle.pid() == process.pid() || !handle.isAlive()) continue;
                if (force) handle.destroyForcibly(); else handle.destroy();
            }
            if (process.isAlive()) {
                if (force) process.destroyForcibly(); else process.destroy();
            }
        }
        private void closeStdin() {
            if (stdinClosed) return;
            try {
                process.getOutputStream().close();
                stdinClosed = true;
            } catch (IOException failure) { closeFailed = true; }
        }
    }
}

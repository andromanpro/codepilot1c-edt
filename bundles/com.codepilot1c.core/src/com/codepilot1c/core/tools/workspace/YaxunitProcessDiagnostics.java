// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.codepilot1c.core.edt.development.StartupTimeline;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Per-operation timing and process identities, with best-effort persistence. */
final class YaxunitProcessDiagnostics {
    private final Path path;
    private final StartupTimeline timeline;
    private final java.util.function.Consumer<Map<String, Object>> publish;
    private final JsonObject state = new JsonObject();
    private final JsonArray cleanupEvents = new JsonArray();
    private final JsonArray failures = new JsonArray();
    private record DescendantIdentity(Long pid, String startedAt, Object unverifiedHandleToken) { }
    private final Map<DescendantIdentity, ProcessHandle> capturedDescendants = new LinkedHashMap<>();
    private final Map<ProcessHandle, DescendantIdentity> descendantIdentities = new IdentityHashMap<>();

    YaxunitProcessDiagnostics(File runDirectory, String operationId) {
        this(runDirectory, operationId, new StartupTimeline());
    }

    YaxunitProcessDiagnostics(File runDirectory, String operationId, StartupTimeline timeline) {
        this(runDirectory, operationId, timeline, progress -> { });
    }

    YaxunitProcessDiagnostics(File runDirectory, String operationId, StartupTimeline timeline,
            java.util.function.Consumer<Map<String, Object>> publish) {
        this.publish = publish;
        this.path = runDirectory.toPath().resolve("process-diagnostics.json");
        this.timeline = timeline;
        state.addProperty("schema_version", 1);
        state.addProperty("op_id", operationId);
        state.addProperty("terminal", false);
        state.addProperty("startup_observed", false);
        state.add("cleanup_events", cleanupEvents);
        state.add("failures", failures);
        phase("preparing_launch");
    }

    void phase(String phase) {
        timeline.next(phase);
        if (!phase.startsWith("cleanup_")) {
            publish.accept(Map.of("stage", phase));
        }
        persist();
    }

    void started(Process process) {
        timeline.next("observing_process_identity");
        state.add("process", process(process));
        phase("awaiting_startup");
    }

    void started(Process process, long startCallNanos) {
        state.addProperty("process_start_call_ms", TimeUnit.NANOSECONDS.toMillis(Math.max(0, startCallNanos)));
        started(process);
    }

    void startupObserved() {
        state.addProperty("startup_observed", true);
        phase("executing_tests");
    }

    void cleanup(String trigger, String stage, Process process, List<ProcessHandle> descendants) {
        for (ProcessHandle descendant : descendants) retain(descendant);
        JsonObject event = new JsonObject();
        event.addProperty("trigger", trigger);
        event.addProperty("stage", stage);
        event.add("process", process(process));
        event.add("descendants", descendants(descendants));
        cleanupEvents.add(event);
        phase("cleanup_" + trigger + "_" + stage);
    }

    void failed(Throwable failure) {
        JsonObject event = new JsonObject();
        event.addProperty("type", failure.getClass().getName());
        event.add("timeline", new Gson().toJsonTree(timeline.snapshot()));
        failures.add(event);
        persist();
    }

    void finish(Process process, boolean baseReservationReleased) {
        if (process != null) state.add("final_process", process(process));
        state.add("final_descendants", retainedDescendants());
        state.addProperty("base_reservation_release_attempted", baseReservationReleased);
        state.addProperty("terminal", true);
        timeline.finish("finished");
        persist();
    }

    void attach(JsonObject result) {
        result.addProperty("process_diagnostics_path", path.toString());
        JsonObject captured = snapshot();
        captured.addProperty("capture_scope", "before_final_cleanup");
        result.add("process_diagnostics", captured);
        if (state.has("process")) {
            JsonObject process = state.getAsJsonObject("process");
            if (process.has("pid")) result.add("pid", process.get("pid"));
            if (process.has("process_started_at")) result.add("process_started_at", process.get("process_started_at"));
            if (!result.has("startup_confirmed")) result.add("startup_confirmed", state.get("startup_observed"));
        }
    }

    JsonObject snapshot() {
        JsonObject result = state.deepCopy();
        result.add("timeline", new Gson().toJsonTree(timeline.snapshot()));
        return result;
    }

    private void persist() {
        try {
            Files.writeString(path, new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(snapshot()), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException unavailable) {
            state.addProperty("persistence_error_type", unavailable.getClass().getName());
        }
    }

    private static JsonObject process(Process process) {
        try {
            return identity(process.toHandle());
        } catch (RuntimeException unavailable) {
            JsonObject result = new JsonObject();
            result.addProperty("observation_error_type", unavailable.getClass().getName());
            try { result.addProperty("pid", process.pid()); }
            catch (RuntimeException missing) { result.addProperty("pid_error_type", missing.getClass().getName()); }
            try { result.addProperty("alive", process.isAlive()); }
            catch (RuntimeException missing) { result.addProperty("alive_error_type", missing.getClass().getName()); }
            return result;
        }
    }

    private static JsonArray descendants(List<ProcessHandle> processes) {
        JsonArray result = new JsonArray();
        for (ProcessHandle process : processes) result.add(identity(process));
        return result;
    }

    private void retain(ProcessHandle process) {
        JsonObject observed = identity(process);
        Long pid = observed.has("pid") ? observed.get("pid").getAsLong() : null;
        String startedAt = observed.has("process_started_at") && !observed.get("process_started_at").isJsonNull()
                ? observed.get("process_started_at").getAsString() : null;
        DescendantIdentity previous = descendantIdentities.get(process);
        DescendantIdentity key = previous;
        if (pid != null && startedAt != null) key = new DescendantIdentity(pid, startedAt, null);
        if (key == null) key = new DescendantIdentity(pid, startedAt, new Object());
        if (previous != null && previous.unverifiedHandleToken() != null && key.unverifiedHandleToken() == null) {
            capturedDescendants.remove(previous);
        }
        capturedDescendants.put(key, process);
        descendantIdentities.put(process, key);
    }

    private JsonArray retainedDescendants() {
        JsonArray result = new JsonArray();
        for (var entry : capturedDescendants.entrySet()) {
            JsonObject observed = identity(entry.getValue());
            observed.addProperty("captured_pid", entry.getKey().pid());
            observed.addProperty("captured_process_started_at", entry.getKey().startedAt());
            observed.addProperty("captured_identity_complete", entry.getKey().unverifiedHandleToken() == null);
            result.add(observed);
        }
        return result;
    }

    private static JsonObject identity(ProcessHandle process) {
        JsonObject result = new JsonObject();
        try { result.addProperty("pid", process.pid()); }
        catch (RuntimeException missing) { result.addProperty("pid_error_type", missing.getClass().getName()); }
        try { result.addProperty("alive", process.isAlive()); }
        catch (RuntimeException missing) { result.addProperty("alive_error_type", missing.getClass().getName()); }
        try { result.addProperty("process_started_at", process.info().startInstant().map(Object::toString).orElse(null)); }
        catch (RuntimeException missing) { result.addProperty("start_error_type", missing.getClass().getName()); }
        try { result.addProperty("parent_pid", process.parent().map(ProcessHandle::pid).orElse(null)); }
        catch (RuntimeException missing) { result.addProperty("parent_error_type", missing.getClass().getName()); }
        return result;
    }
}

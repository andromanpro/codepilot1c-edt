// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import static org.junit.Assert.*;
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.edt.development.StartupTimeline;
import com.codepilot1c.core.edt.runtime.EdtToolErrorCode;
import com.codepilot1c.core.edt.runtime.EdtToolException;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.*;

public class YaxunitProcessDiagnosticsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String BIRTH = "2026-11-11T17:47:18.100Z";

    private static ProcessHandle handle(long pid, AtomicBoolean alive, ProcessHandle parent, boolean missingBirth) {
        return handle(pid, alive, parent, missingBirth ? null : BIRTH);
    }

    private static ProcessHandle handle(long pid, AtomicBoolean alive, ProcessHandle parent, String birth) {
        ProcessHandle.Info info = (ProcessHandle.Info) Proxy.newProxyInstance(ProcessHandle.Info.class.getClassLoader(),
            new Class<?>[] {ProcessHandle.Info.class}, (proxy, method, arguments) -> {
                if (method.getName().equals("startInstant")) return birth == null ? Optional.empty() : Optional.of(Instant.parse(birth));
                throw new AssertionError("Sensitive or unrelated process information requested: " + method.getName());
            });
        return (ProcessHandle) Proxy.newProxyInstance(ProcessHandle.class.getClassLoader(), new Class<?>[] {ProcessHandle.class},
            (proxy, method, arguments) -> switch (method.getName()) {
                case "pid" -> pid;
                case "isAlive" -> alive.get();
                case "info" -> info;
                case "parent" -> Optional.ofNullable(parent);
                default -> throw new AssertionError("Process observation attempted an unrelated action: " + method.getName());
            });
    }

    private static Process process(long pid, AtomicBoolean alive, ProcessHandle handle) {
        return new Process() {
            public OutputStream getOutputStream() { throw new AssertionError("Unexpected process stream access"); }
            public InputStream getInputStream() { throw new AssertionError("Unexpected process stream access"); }
            public InputStream getErrorStream() { throw new AssertionError("Unexpected process stream access"); }
            public int waitFor() { throw new AssertionError("Unexpected process wait"); }
            public int exitValue() { throw new AssertionError("Unexpected process exit access"); }
            public void destroy() { throw new AssertionError("Diagnostics attempted to stop a process"); }
            public boolean isAlive() { return alive.get(); }
            public long pid() { return pid; }
            public ProcessHandle toHandle() {
                if (handle == null) throw new UnsupportedOperationException("synthetic observer gap");
                return handle;
            }
        };
    }

    @Test public void monotonicTimelineDistinguishesStartCallFromStartupWait() throws Exception {
        AtomicLong clock = new AtomicLong();
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic", new StartupTimeline(clock::get));
        diagnostics.phase("starting_process");
        clock.addAndGet(TimeUnit.SECONDS.toNanos(59));
        AtomicBoolean alive = new AtomicBoolean(true);
        diagnostics.started(process(77, alive, handle(77, alive, null, false)), TimeUnit.SECONDS.toNanos(59));
        clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
        diagnostics.startupObserved();
        JsonObject phases = diagnostics.snapshot().getAsJsonObject("timeline").getAsJsonObject("phase_timings_ms");
        assertEquals(59000, phases.get("starting_process").getAsLong());
        assertEquals(1000, phases.get("awaiting_startup").getAsLong());
        assertEquals(59000, diagnostics.snapshot().get("process_start_call_ms").getAsLong());
        assertTrue(diagnostics.snapshot().get("startup_observed").getAsBoolean());
    }

    @Test public void capturedTreeRetainsParentChildBirthAndStopStage() throws Exception {
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic");
        AtomicBoolean parentAlive = new AtomicBoolean(false), childAlive = new AtomicBoolean(true);
        ProcessHandle parent = handle(77, parentAlive, null, false);
        ProcessHandle child = handle(78, childAlive, parent, false);
        Process process = process(77, parentAlive, parent);
        diagnostics.started(process);
        diagnostics.cleanup("startup_deadline", "forced_wait_finished", process, List.of(child));
        diagnostics.failed(new EdtToolException(EdtToolErrorCode.PROCESS_STOP_FAILED, "synthetic"));
        JsonObject event = diagnostics.snapshot().getAsJsonArray("cleanup_events").get(0).getAsJsonObject();
        assertFalse(event.getAsJsonObject("process").get("alive").getAsBoolean());
        assertTrue(event.getAsJsonArray("descendants").get(0).getAsJsonObject().get("alive").getAsBoolean());
        assertEquals(77, event.getAsJsonArray("descendants").get(0).getAsJsonObject().get("parent_pid").getAsLong());
        assertEquals(BIRTH, event.getAsJsonArray("descendants").get(0).getAsJsonObject().get("process_started_at").getAsString());
        assertEquals("forced_wait_finished", event.get("stage").getAsString());
        childAlive.set(false);
        diagnostics.finish(process, true);
        assertFalse(diagnostics.snapshot().getAsJsonArray("final_descendants").get(0).getAsJsonObject().get("alive").getAsBoolean());
        assertTrue(diagnostics.snapshot().get("terminal").getAsBoolean());
    }

    @Test public void missingHandlePreservesAvailablePidAndObservationGap() throws Exception {
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic");
        diagnostics.started(process(77, new AtomicBoolean(true), null));
        JsonObject result = new JsonObject();
        diagnostics.attach(result);
        assertEquals(77, result.get("pid").getAsLong());
        assertEquals(UnsupportedOperationException.class.getName(),
            diagnostics.snapshot().getAsJsonObject("process").get("observation_error_type").getAsString());
        assertFalse(result.has("process_started_at"));
    }

    @Test public void finalSnapshotRetainsAChildMissingFromTheSecondCleanupEnumeration() throws Exception {
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic");
        AtomicBoolean parentAlive = new AtomicBoolean(false), childAlive = new AtomicBoolean(true);
        ProcessHandle parent = handle(77, parentAlive, null, false);
        ProcessHandle child = handle(78, childAlive, parent, false);
        Process process = process(77, parentAlive, parent);
        diagnostics.started(process);
        diagnostics.cleanup("startup_deadline", "forced_wait_finished", process, List.of(child));
        diagnostics.cleanup("final_cleanup", "forced_wait_finished", process, List.of());
        diagnostics.finish(process, true);
        JsonArray retained = diagnostics.snapshot().getAsJsonArray("final_descendants");
        assertEquals("A survivor from the first cleanup must remain observable", 1, retained.size());
        assertEquals(78, retained.get(0).getAsJsonObject().get("captured_pid").getAsLong());
        assertEquals(BIRTH, retained.get(0).getAsJsonObject().get("captured_process_started_at").getAsString());
        assertTrue(retained.get(0).getAsJsonObject().get("alive").getAsBoolean());
    }

    @Test public void finalSnapshotKeepsDifferentBirthsForTheSamePid() throws Exception {
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic");
        AtomicBoolean alive = new AtomicBoolean(true);
        Process process = process(77, alive, null);
        ProcessHandle earlier = handle(78, alive, null, BIRTH);
        String laterBirth = "2026-11-11T17:48:18.100Z";
        ProcessHandle later = handle(78, alive, null, laterBirth);
        diagnostics.cleanup("startup_deadline", "forced_wait_finished", process, List.of(earlier));
        diagnostics.cleanup("final_cleanup", "forced_wait_finished", process, List.of(later));
        diagnostics.finish(process, true);
        JsonArray retained = diagnostics.snapshot().getAsJsonArray("final_descendants");
        assertEquals("PID equality must preserve distinct process births", 2, retained.size());
        assertEquals(BIRTH, retained.get(0).getAsJsonObject().get("captured_process_started_at").getAsString());
        assertEquals(laterBirth, retained.get(1).getAsJsonObject().get("captured_process_started_at").getAsString());
    }

    @Test public void finalSnapshotUnifiesRepeatedHandlesWithTheSamePidAndBirth() throws Exception {
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic");
        AtomicBoolean alive = new AtomicBoolean(true);
        Process process = process(77, alive, null);
        ProcessHandle first = handle(78, alive, null, BIRTH);
        ProcessHandle second = handle(78, alive, null, BIRTH);
        diagnostics.cleanup("startup_deadline", "forced_wait_finished", process, List.of(first, second));
        diagnostics.finish(process, true);
        assertEquals(1, diagnostics.snapshot().getAsJsonArray("final_descendants").size());
    }

    @Test public void unavailableBirthRemainsUnknown() throws Exception {
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic");
        AtomicBoolean alive = new AtomicBoolean(true);
        diagnostics.started(process(77, alive, handle(77, alive, null, true)));
        assertTrue(diagnostics.snapshot().getAsJsonObject("process").get("process_started_at").isJsonNull());
    }

    @Test public void firstAndFinalCleanupFailuresRemainSeparate() throws Exception {
        var diagnostics = new YaxunitProcessDiagnostics(temporary.newFolder(), "synthetic");
        Process process = process(77, new AtomicBoolean(true), null);
        diagnostics.started(process);
        diagnostics.cleanup("startup_deadline", "forced_wait_finished", process, List.of());
        diagnostics.failed(new IllegalStateException("first"));
        diagnostics.cleanup("final_cleanup", "forced_wait_finished", process, List.of());
        diagnostics.failed(new UnsupportedOperationException("second"));
        diagnostics.finish(process, true);
        assertEquals(2, diagnostics.snapshot().getAsJsonArray("failures").size());
        assertEquals(2, diagnostics.snapshot().getAsJsonArray("cleanup_events").size());
        assertTrue(diagnostics.snapshot().getAsJsonObject("final_process").get("alive").getAsBoolean());
    }

    @Test public void persistenceFailureRetainsOriginalObservationInMemory() throws Exception {
        File nonDirectory = temporary.newFile();
        var diagnostics = new YaxunitProcessDiagnostics(nonDirectory, "synthetic");
        diagnostics.started(process(77, new AtomicBoolean(true), null));
        diagnostics.failed(new EdtToolException(EdtToolErrorCode.PROCESS_STOP_FAILED, "synthetic"));
        assertTrue(diagnostics.snapshot().has("persistence_error_type"));
        JsonObject result = new JsonObject();
        diagnostics.attach(result);
        assertEquals(77, result.get("pid").getAsLong());
    }

    @Test public void actualFailurePayloadKeepsPidBirthAndPreCleanupSnapshot() throws Exception {
        File run = temporary.newFolder();
        var diagnostics = new YaxunitProcessDiagnostics(run, "synthetic");
        AtomicBoolean alive = new AtomicBoolean(true);
        Process process = process(77, alive, handle(77, alive, null, false));
        diagnostics.started(process);
        diagnostics.cleanup("startup_deadline", "forced_wait_finished", process, List.of());
        diagnostics.failed(new EdtToolException(EdtToolErrorCode.PROCESS_STOP_FAILED, "synthetic"));
        var method = Arrays.stream(RunYaxunitTestsTool.class.getDeclaredMethods()).filter(candidate -> candidate.getName().equals("failure"))
            .findFirst().orElseThrow();
        method.setAccessible(true);
        List<Object> arguments = new ArrayList<>(Arrays.asList("synthetic", "Synthetic", "Synthetic", run, run,
            new File(run, "junit.xml"), new File(run, "yaxunit.log"), EdtToolErrorCode.PROCESS_STOP_FAILED, "synthetic", System.currentTimeMillis()));
        if (method.getParameterCount() > arguments.size()) arguments.add(diagnostics);
        if (method.getParameterCount() > arguments.size()) arguments.add(null);
        ToolResult result = (ToolResult) method.invoke(new RunYaxunitTestsTool(null, null, null), arguments.toArray());
        JsonObject body = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("PROCESS_STOP_FAILED", body.get("error_code").getAsString());
        assertTrue("The failed native payload must retain its actual process id", body.has("pid"));
        assertEquals(77, body.get("pid").getAsLong());
        assertEquals(BIRTH, body.get("process_started_at").getAsString());
        assertFalse(body.getAsJsonObject("process_diagnostics").get("terminal").getAsBoolean());
        assertEquals("before_final_cleanup", body.getAsJsonObject("process_diagnostics").get("capture_scope").getAsString());
        diagnostics.finish(process, true);
        JsonObject latest = JsonParser.parseString(Files.readString(Path.of(body.get("process_diagnostics_path").getAsString()))).getAsJsonObject();
        assertTrue(latest.get("terminal").getAsBoolean());
        assertTrue(latest.getAsJsonObject("final_process").get("alive").getAsBoolean());
        assertEquals(body, JsonParser.parseString(Files.readString(run.toPath().resolve("result.json"))));
    }

    @Test public void finalResultPreservesNullProcessFieldsInItsPrimaryReport() throws Exception {
        File run = temporary.newFolder();
        var diagnostics = new YaxunitProcessDiagnostics(run, "synthetic");
        AtomicBoolean alive = new AtomicBoolean(false);
        diagnostics.finish(process(77, alive, handle(77, alive, null, true)), true);
        JsonObject body = new JsonObject();
        body.addProperty("run_dir", run.toString());
        body.addProperty("project_name", "Synthetic");
        body.addProperty("status", "completed");
        var method = RunYaxunitTestsTool.class.getDeclaredMethod("finalizeResult", ToolResult.class,
                long.class, YaxunitProcessDiagnostics.class, BslSnippetExchange.class);
        method.setAccessible(true);
        ToolResult result = (ToolResult) method.invoke(new RunYaxunitTestsTool(null, null, null),
                ToolResult.success(body.toString(), body), System.nanoTime(), diagnostics, null);
        JsonObject returned = result.getStructuredData();
        JsonObject finalProcess = returned.getAsJsonObject("process_diagnostics").getAsJsonObject("final_process");
        assertTrue(finalProcess.get("parent_pid").isJsonNull());
        assertTrue(finalProcess.get("process_started_at").isJsonNull());
        assertEquals(returned, JsonParser.parseString(Files.readString(run.toPath().resolve("result.json"))));
        assertEquals(returned, JsonParser.parseString(result.getContent()));
    }

    @Test public void persistedDiagnosticsPreserveNullIdentityFields() throws Exception {
        File run = temporary.newFolder();
        var diagnostics = new YaxunitProcessDiagnostics(run, "synthetic");
        AtomicBoolean alive = new AtomicBoolean(false);
        diagnostics.finish(process(77, alive, handle(77, alive, null, true)), true);
        JsonObject persisted = JsonParser.parseString(Files.readString(
                run.toPath().resolve("process-diagnostics.json"))).getAsJsonObject();
        assertEquals(diagnostics.snapshot().get("final_process"), persisted.get("final_process"));
    }

    @Test public void startupDeadlineRetainsExistingPublicBounds() {
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(false, 59999, 120));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 60000, 120));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 1000, 1));
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(true, 60001, 120));
    }
}

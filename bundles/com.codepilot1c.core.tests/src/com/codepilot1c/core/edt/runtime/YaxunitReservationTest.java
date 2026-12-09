package com.codepilot1c.core.edt.runtime;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonParser;

public class YaxunitReservationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final Map<Long, ProcessHandle> handles = new HashMap<>();

    private EdtLaunchProcessRegistry registry() {
        return new EdtLaunchProcessRegistry(pid -> Optional.ofNullable(handles.get(pid)));
    }

    private Path workspace() throws Exception {
        return temporary.newFolder().toPath();
    }

    @Test public void exitedRootKeepsReservationUntilOperationFinishes() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-a1");
        StubProcess process = process(11, 1);
        reservation.started(process);
        process.stop();
        var failure = assertThrows(EdtToolException.class,
                () -> registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-a2"));
        assertEquals(EdtToolErrorCode.INVALID_ARGUMENT, failure.getCode());
        assertTrue(reservation.finish());
        assertTrue(registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-a3").finish());
    }

    @Test public void liveCapturedChildRetainsBaseAndLateExitAllowsRetry() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-b1");
        StubProcess process = process(21, 1);
        StubHandle child = handle(22, 2);
        process.children.add(child);
        reservation.started(process);
        process.stop();
        process.children.clear();
        assertFalse(reservation.finish());
        var failure = assertThrows(EdtToolException.class,
                () -> registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-b2"));
        assertEquals(EdtToolErrorCode.PROCESS_STOP_FAILED, failure.getCode());
        child.alive = false;
        assertTrue(registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-b3").finish());
        assertEquals(0, child.stopCalls);
    }

    @Test public void anotherBaseCanRunWhileFirstTreeRemainsAlive() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base-a", "yaxunit-run-c1");
        reservation.started(process(31, 1));
        assertFalse(reservation.finish());
        assertTrue(registry.reserveYaxunit(workspace.toFile(), "base-b", "yaxunit-run-c2").finish());
    }

    @Test public void restoredReservationReconcilesLateProcessExit() throws Exception {
        Path workspace = workspace();
        var reservation = registry().reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-d1");
        StubProcess process = process(41, 1);
        StubHandle child = handle(42, 2);
        process.children.add(child);
        reservation.started(process);
        process.stop();
        assertFalse(reservation.finish());
        child.alive = false;
        assertTrue(registry().reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-d2").finish());
    }

    @Test public void reusedPidDoesNotKeepOldReservationOrStopNewProcess() throws Exception {
        Path workspace = workspace();
        var reservation = registry().reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-e1");
        StubProcess process = process(51, 1);
        StubHandle child = handle(52, 2);
        process.children.add(child);
        reservation.started(process);
        process.stop();
        assertFalse(reservation.finish());
        StubHandle unrelated = handle(52, 3);
        assertTrue(registry().reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-e2").finish());
        assertTrue(unrelated.alive);
        assertEquals(0, unrelated.stopCalls);
    }

    @Test public void unresolvedLaunchAcrossHostExitRequiresStateVerification() throws Exception {
        Path workspace = workspace();
        var reservation = registry().reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-f1");
        reservation.launching();
        Path file = Path.of(reservation.snapshot().get("reservation_path").getAsString());
        var saved = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        saved.addProperty("host_pid", 998877);
        Files.writeString(file, saved.toString());
        var restored = registry();
        var failure = assertThrows(EdtToolException.class,
                () -> restored.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-f2"));
        assertEquals(EdtToolErrorCode.PROCESS_STOP_FAILED, failure.getCode());
        assertTrue(Files.isRegularFile(file));
        restored.confirmYaxunitStopped(((EdtLaunchProcessRegistry.YaxunitReservationException) failure).reservation());
        assertFalse(Files.exists(file));
        assertTrue(restored.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-f3").finish());
    }

    @Test public void explicitFailureBeforeProcessStartReleasesReservation() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-11");
        reservation.launching();
        reservation.failedToStart();
        assertTrue(reservation.finish());
        assertTrue(registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-12").finish());
    }

    @Test public void architectAuditRefusesAKnownLiveChild() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-21");
        StubProcess process = process(61, 1);
        StubHandle child = handle(62, 2);
        process.children.add(child);
        reservation.started(process);
        process.stop();
        assertFalse(reservation.finish());
        assertThrows(java.io.IOException.class, () -> registry.confirmYaxunitStopped(reservation.snapshot()));
        child.alive = false;
        registry.confirmYaxunitStopped(reservation.snapshot());
        assertTrue(registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-22").finish());
    }

    @Test public void architectAuditCanReconcileAnUnobservableStoppedTree() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-31");
        StubProcess process = process(71, 1);
        process.descendantFailure = true;
        reservation.started(process);
        process.stop();
        assertFalse(reservation.finish());
        registry.confirmYaxunitStopped(reservation.snapshot());
        var proof = JsonParser.parseString(Files.readString(workspace.resolve(
                ".codepilot/runs/yaxunit/yaxunit-run-31/reservation-reconciled.json"))).getAsJsonObject();
        assertFalse(proof.get("architect_verified_at").isJsonNull());
        assertTrue(registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-32").finish());
    }

    @Test public void pluginCleanupNeverStopsAReusedChildPid() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-41");
        StubProcess process = process(81, 1);
        StubHandle oldChild = handle(82, 2);
        process.children.add(oldChild);
        reservation.started(process);
        process.stop();
        assertFalse(reservation.finish());
        StubHandle unrelated = handle(82, 3);
        registry.cleanupAll();
        assertEquals(0, unrelated.stopCalls);
        assertEquals(0, oldChild.stopCalls);
        assertTrue(unrelated.alive);
    }

    @Test public void differentCredentialsShareTheSameInfobaseReservation() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        String first = com.codepilot1c.core.edt.development.ClientBindingVerifier.targetHash(
                "File=\"C:/synthetic-base\";Usr=\"one\";Pwd=\"secret-one\";");
        String second = com.codepilot1c.core.edt.development.ClientBindingVerifier.targetHash(
                "File=\"C:/synthetic-base\";Usr=\"two\";Pwd=\"secret-two\";");
        var reservation = registry.reserveYaxunit(workspace.toFile(), first, "yaxunit-run-51");
        assertThrows(EdtToolException.class,
                () -> registry.reserveYaxunit(workspace.toFile(), second, "yaxunit-run-52"));
        assertFalse(reservation.snapshot().toString().contains("secret-"));
        assertTrue(reservation.finish());
    }

    @Test public void concurrentRequestsHaveOneOwner() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        AtomicInteger admitted = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(4);
        try {
            List<CompletableFuture<Void>> requests = new ArrayList<>();
            for (int index = 0; index < 20; index++) {
                String opId = "yaxunit-run-" + Integer.toHexString(index);
                requests.add(CompletableFuture.runAsync(() -> {
                    try {
                        registry.reserveYaxunit(workspace.toFile(), "base", opId);
                        admitted.incrementAndGet();
                    } catch (EdtToolException busy) {
                        assertEquals(EdtToolErrorCode.INVALID_ARGUMENT, busy.getCode());
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                }, pool));
            }
            CompletableFuture.allOf(requests.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
            assertEquals(1, admitted.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void knownLiveChildContributesLaterDescendantsAfterRootExit() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-61");
        StubProcess process = process(91, 1);
        StubHandle child = handle(92, 2);
        process.children.add(child);
        reservation.started(process);
        process.stop();
        process.children.clear();
        StubHandle later = handle(93, 3);
        child.children.add(later);
        reservation.observe();
        assertTrue(reservation.snapshot().getAsJsonArray("identities").asList().stream()
                .anyMatch(item -> item.getAsJsonObject().get("pid").getAsLong() == later.pid()));
        child.alive = false;
        child.children.clear();
        assertFalse(reservation.finish());
        var blocked = assertThrows(EdtLaunchProcessRegistry.YaxunitReservationException.class,
                () -> registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-62"));
        assertEquals(EdtToolErrorCode.PROCESS_STOP_FAILED, blocked.getCode());
        assertThrows(java.io.IOException.class, () -> registry.confirmYaxunitStopped(reservation.snapshot()));
        later.alive = false;
        registry.confirmYaxunitStopped(reservation.snapshot());
        assertTrue(registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-63").finish());
        assertEquals(0, child.stopCalls);
        assertEquals(0, later.stopCalls);
    }

    @Test public void reusedKnownParentPidCannotDonateUnrelatedDescendants() throws Exception {
        var registry = registry();
        Path workspace = workspace();
        var reservation = registry.reserveYaxunit(workspace.toFile(), "base", "yaxunit-run-71");
        StubProcess process = process(101, 1);
        StubHandle oldChild = handle(102, 2);
        process.children.add(oldChild);
        reservation.started(process);
        process.stop();
        process.children.clear();
        StubHandle replacement = handle(102, 3);
        StubHandle unrelated = handle(103, 4);
        oldChild.children.add(unrelated);
        replacement.children.add(unrelated);
        reservation.observe();
        assertFalse(reservation.snapshot().getAsJsonArray("identities").asList().stream()
                .anyMatch(item -> item.getAsJsonObject().get("pid").getAsLong() == unrelated.pid()));
        assertTrue(reservation.finish());
        assertTrue(replacement.alive);
        assertTrue(unrelated.alive);
        assertEquals(0, replacement.stopCalls);
        assertEquals(0, unrelated.stopCalls);
    }

    private StubHandle handle(long pid, int birth) {
        StubHandle handle = new StubHandle(pid, Instant.ofEpochSecond(birth));
        handles.put(pid, handle);
        return handle;
    }

    private StubProcess process(long pid, int birth) {
        return new StubProcess(handle(pid, birth));
    }

    private static final class StubProcess extends Process {
        private final StubHandle handle;
        private final List<ProcessHandle> children = new ArrayList<>();
        private final CompletableFuture<Process> exit = new CompletableFuture<>();
        private boolean descendantFailure;

        private StubProcess(StubHandle handle) { this.handle = handle; }
        private void stop() { handle.alive = false; exit.complete(this); }
        @Override public ProcessHandle toHandle() { return handle; }
        @Override public long pid() { return handle.pid(); }
        @Override public boolean isAlive() { return handle.alive; }
        @Override public Stream<ProcessHandle> descendants() {
            if (descendantFailure) throw new UnsupportedOperationException("Synthetic unavailable observation");
            return children.stream();
        }
        @Override public CompletableFuture<Process> onExit() { return exit; }
        @Override public InputStream getInputStream() { return InputStream.nullInputStream(); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { throw new AssertionError("No process stop is allowed in these fixtures"); }
    }

    private static final class StubHandle implements ProcessHandle {
        private final long pid;
        private final Instant birth;
        private final List<ProcessHandle> children = new ArrayList<>();
        private boolean alive = true;
        private int stopCalls;

        private StubHandle(long pid, Instant birth) { this.pid = pid; this.birth = birth; }
        @Override public long pid() { return pid; }
        @Override public boolean isAlive() { return alive; }
        @Override public Optional<ProcessHandle> parent() { return Optional.empty(); }
        @Override public Stream<ProcessHandle> children() { return children.stream(); }
        @Override public Stream<ProcessHandle> descendants() { return children.stream(); }
        @Override public CompletableFuture<ProcessHandle> onExit() { return new CompletableFuture<>(); }
        @Override public boolean supportsNormalTermination() { return true; }
        @Override public boolean destroy() { stopCalls++; alive = false; return true; }
        @Override public boolean destroyForcibly() { return destroy(); }
        @Override public int compareTo(ProcessHandle other) { return Long.compare(pid, other.pid()); }
        @Override public Info info() {
            return new Info() {
                public Optional<String> command() { return Optional.empty(); }
                public Optional<String> commandLine() { return Optional.empty(); }
                public Optional<String[]> arguments() { return Optional.empty(); }
                public Optional<Instant> startInstant() { return Optional.of(birth); }
                public Optional<Duration> totalCpuDuration() { return Optional.empty(); }
                public Optional<String> user() { return Optional.empty(); }
            };
        }
    }
}

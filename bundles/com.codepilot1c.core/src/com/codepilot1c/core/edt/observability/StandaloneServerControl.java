package com.codepilot1c.core.edt.observability;

import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.wst.server.core.IServer;
import org.eclipse.wst.server.core.ServerUtil;

import com.codepilot1c.core.edt.infobase.InfobasePaths;
import com.codepilot1c.core.edt.infobase.InfobaseWorkflow;
import com.codepilot1c.core.edt.runtime.EdtRuntimeGateway;

public final class StandaloneServerControl {
    public enum Action { start, stop, restart }

    private static final Duration PROOF_TIMEOUT = Duration.ofSeconds(20);
    private static final String APP_KEY = "com._1c.g5.v8.dt.debug.core.ATTR_APPLICATION_ID";
    private static final String PROJECT_KEY = "com._1c.g5.v8.dt.debug.core.ATTR_PROJECT_NAME";
    private final EdtRuntimeGateway gateway = new EdtRuntimeGateway();

    private record Inspection(int state, boolean nativeJobPending, StandaloneServerTarget.LaunchState launch,
            Map<String, Object> fields,
            String fingerprint) { }

    public Map<String, Object> preview(Action action, String project, String application) throws Exception {
        return response("preview", inspect(action, StandaloneServerTarget.resolve(gateway, project, application)));
    }

    public Map<String, Object> execute(Action action, String project, String application, String approval,
            Consumer<Map<String, Object>> progress) throws Exception {
        StandaloneServerTarget selected = StandaloneServerTarget.resolve(gateway, project, application);
        List<String> keys = new ArrayList<>(InfobaseWorkflow.resourceKeys(project, selected.base()));
        keys.add("standalone-server:" + selected.server().getId());
        try (var lease = new InfobaseWorkflow(keys, progress)) {
            lease.stage("confirm_target_and_preview");
            StandaloneServerTarget exact = StandaloneServerTarget.resolve(gateway, project, application);
            if (!exact.binding().equals(selected.binding())) throw stale();
            Inspection before = inspect(action, exact);
            if (!before.fingerprint().equals(approval)) throw stale();
            validateState(before);
            validateHold(exact);
            if (action == Action.start && before.state() == IServer.STATE_STARTED) {
                StandaloneServerHold.release(exact.base());
                return response("already_running", inspect(action, exact));
            }
            if (action != Action.start && before.state() == IServer.STATE_STARTED) {
                stop(exact, action, before.launch().process(), lease);
            }
            if (action == Action.stop) {
                StandaloneServerHold.save(exact, "held", "stop", null);
                return response(before.state() == IServer.STATE_STOPPED ? "already_stopped" : "stopped",
                        inspect(action, exact));
            }
            start(exact, action, lease);
            StandaloneServerHold.release(exact.base());
            return response(action == Action.restart ? "restarted" : "started", inspect(action, exact));
        }
    }

    private static void stop(StandaloneServerTarget target, Action requested, StandaloneServerTarget.NativeProcess prior,
            InfobaseWorkflow lease) throws Exception {
        lease.stage("stop_native_server");
        StandaloneServerHold.save(target, "dispatching", requested.name(), prior);
        IStatus status = target.service().stopServer(target.server(), null);
        StandaloneServerHold.save(target, "observe", requested.name(), prior);
        verifiedStatus(status, "stop");
        lease.stage("confirm_original_process_exit");
        await(() -> StandaloneServerHold.processExited(prior.pid(), prior.startedAt())
                && target.server().getServerState() == IServer.STATE_STOPPED
                && !nativeWorkPending(target.server())
                && "no_live_launch".equals(target.launchState().status()),
                "EDT did not confirm exit of the original standalone server");
    }

    private static void start(StandaloneServerTarget target, Action requested, InfobaseWorkflow lease) throws Exception {
        lease.stage("start_native_server");
        StandaloneServerHold.save(target, "dispatching", requested.name(), null);
        IStatus status = StandaloneServerHold.withAuthorizedNativeStart(target.server().getId(),
                () -> target.service().startServer(target.server(), "run", null));
        StandaloneServerHold.save(target, "observe", requested.name(), null);
        verifiedStatus(status, "start");
        lease.stage("confirm_started_process_identity");
        await(() -> target.server().getServerState() == IServer.STATE_STARTED
                && !nativeWorkPending(target.server())
                && "verified".equals(target.launchState().status()), "EDT did not confirm the new server process");
    }

    private static void validateHold(StandaloneServerTarget target) throws Exception {
        var current = StandaloneServerHold.read(target.base());
        if (current == null) return;
        if (!current.binding().equals(target.binding())) {
            throw new IllegalStateException("This infobase has a hold for a different standalone application");
        }
        if ("dispatching".equals(current.phase()) && current.ownedByCurrentHost()) {
            throw new IllegalStateException("Previous standalone operation may still be running in EDT");
        }
        if (current.priorProcessAlive()) {
            throw new IllegalStateException("The previous standalone process has not exited");
        }
    }

    private static void validateState(Inspection view) {
        if (view.nativeJobPending()) {
            throw new IllegalStateException("An EDT job for this standalone server is still pending");
        }
        if (view.state() == IServer.STATE_STARTED && "verified".equals(view.launch().status())) return;
        if (view.state() == IServer.STATE_STOPPED && "no_live_launch".equals(view.launch().status())) return;
        throw new IllegalStateException("EDT server state and launch identity are not stable");
    }

    private Inspection inspect(Action action, StandaloneServerTarget target) throws Exception {
        int state = target.server().getServerState();
        boolean pending = nativeWorkPending(target.server());
        var launch = target.launchState();
        var fields = new LinkedHashMap<String, Object>();
        fields.put("action", action.name());
        fields.put("project", target.project().getName());
        fields.put("application_id", target.applicationId());
        fields.put("server_id", target.server().getId());
        fields.put("base_uuid", target.base().getUuid().toString());
        fields.put("target_binding_sha256", target.binding());
        fields.put("config_sha256", configDigest(target));
        fields.put("state", switch (state) {
            case IServer.STATE_STARTED -> "started";
            case IServer.STATE_STOPPED -> "stopped";
            case IServer.STATE_STARTING -> "starting";
            case IServer.STATE_STOPPING -> "stopping";
            default -> "unknown";
        });
        fields.put("launch_identity", launch.status());
        fields.put("native_job_pending", pending);
        fields.put("server_debug_targets", launch.debugTargetCount());
        fields.put("affected_edt_clients", clients(target));
        if (launch.process() != null) {
            fields.put("pid", launch.process().pid());
            fields.put("process_started_at", launch.process().startedAt().toString());
        }
        fields.put("sessions", state == IServer.STATE_STOPPED && "no_live_launch".equals(launch.status())
                ? Map.of("state", "server_stopped", "count", 0)
                : StandaloneSessionSnapshot.inspect(gateway, target, launch));
        var hold = StandaloneServerHold.read(target.base());
        fields.put("hold", hold == null ? "none" : hold.phase());
        if (target.server().getServerState() != state || nativeWorkPending(target.server()) != pending
                || !target.launchState().equals(launch)) throw stale();
        return new Inspection(state, pending, launch, fields, InfobasePaths.fingerprintHash(fields));
    }

    static boolean nativeWorkPending(IServer server) {
        // WST assigns the exact server as the scheduling rule for start and stop jobs.
        return Arrays.stream(Job.getJobManager().find(ServerUtil.SERVER_JOB_FAMILY))
                .anyMatch(job -> job.getState() != Job.NONE && Objects.equals(server, job.getRule()));
    }

    private static Map<String, Object> response(String status, Inspection view) {
        var out = new LinkedHashMap<>(view.fields());
        out.put("status", status);
        out.put("preview_sha256", view.fingerprint());
        return out;
    }

    private static Object clients(StandaloneServerTarget target) {
        DebugPlugin debug = DebugPlugin.getDefault();
        if (debug == null) return Map.of("state", "unverified");
        List<String> named = new ArrayList<>();
        List<String> unscoped = new ArrayList<>();
        try {
            for (var launch : debug.getLaunchManager().getLaunches()) {
                if (launch.isTerminated() || launch == target.server().getLaunch()) continue;
                var config = launch.getLaunchConfiguration();
                if (config == null || !target.applicationId().equals(config.getAttribute(APP_KEY, ""))) continue;
                String owner = config.getAttribute(PROJECT_KEY, "");
                if (target.project().getName().equals(owner)) named.add(config.getName());
                else if (owner.isBlank()) unscoped.add(config.getName());
            }
            return Map.of("state", unscoped.isEmpty() ? "observed" : "partial",
                    "matched", named.stream().sorted().toList(), "unscoped", unscoped.stream().sorted().toList());
        } catch (Exception badLaunch) {
            return Map.of("state", "unverified");
        }
    }

    private static String configDigest(StandaloneServerTarget target) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(Files.newInputStream(target.configPath()), digest)) {
            stream.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static IllegalStateException stale() {
        return new IllegalStateException("Standalone server preview changed. Read its current impact before retrying.");
    }

    private static void verifiedStatus(IStatus status, String action) {
        if (status == null || !status.isOK()) {
            throw new IllegalStateException("EDT could not verify native standalone " + action
                    + (status == null ? "" : " (code " + status.getCode() + ")"));
        }
    }

    private static void await(java.util.function.BooleanSupplier observation, String message)
            throws InterruptedException {
        long deadline = System.nanoTime() + PROOF_TIMEOUT.toNanos();
        do {
            if (observation.getAsBoolean()) return;
            Thread.sleep(150);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException(message);
    }
}

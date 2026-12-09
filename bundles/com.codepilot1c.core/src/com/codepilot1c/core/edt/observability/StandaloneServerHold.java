package com.codepilot1c.core.edt.observability;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.wst.server.core.IServer;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.infobase.InfobasePaths;
import com.codepilot1c.core.internal.VibeCorePlugin;
import com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.StandaloneServerInfobase;
import com.google.gson.Gson;

/** Workspace-persistent hold keyed by the same base identity as InfobaseWorkflow. */
public final class StandaloneServerHold {
    private static final Gson JSON = new Gson();
    private static final String WST_START = "org.eclipse.wst.server.core.internal.Server$StartJob";
    private static final String WST_RESTART = "org.eclipse.wst.server.core.internal.Server$RestartJob";
    private static final ConcurrentHashMap<String, AtomicBoolean> START_PERMITS = new ConcurrentHashMap<>();
    private static final JobChangeAdapter NATIVE_START_GUARD = new JobChangeAdapter() {
        @Override
        public void aboutToRun(IJobChangeEvent event) {
            guardNativeStart(event.getJob());
        }
    };

    private StandaloneServerHold() { }

    public static void installNativeStartGuard() {
        Job.getJobManager().addJobChangeListener(NATIVE_START_GUARD);
    }

    public static void removeNativeStartGuard() {
        Job.getJobManager().removeJobChangeListener(NATIVE_START_GUARD);
        START_PERMITS.clear();
    }

    static IStatus withAuthorizedNativeStart(String serverId, Supplier<IStatus> dispatch) {
        var permit = new AtomicBoolean();
        if (START_PERMITS.putIfAbsent(serverId, permit) != null) {
            throw new IllegalStateException("This standalone server already has a pending start");
        }
        try {
            return dispatch.get();
        } finally {
            START_PERMITS.remove(serverId, permit);
        }
    }

    static boolean claimNativeStart(String serverId, boolean restart) {
        if (restart) return false;
        var permit = START_PERMITS.get(serverId);
        return permit != null && permit.compareAndSet(false, true);
    }

    private static void guardNativeStart(Job job) {
        String kind = job.getClass().getName();
        if (!kind.equals(WST_START) && !kind.equals(WST_RESTART)) return;
        try {
            // StartJob has the server rule. RestartJob acquires the same rule inside run().
            IServer server = job.getRule() instanceof IServer scoped ? scoped
                    : (IServer) job.getClass().getMethod("getServer").invoke(job);
            for (var module : server.getModules()) {
                if (!(module instanceof StandaloneServerInfobase standalone)) continue;
                Object reference = standalone.getAdapter(InfobaseReference.class);
                if (!(reference instanceof InfobaseReference)) {
                    reference = standalone.loadAdapter(InfobaseReference.class, new NullProgressMonitor());
                }
                if (!(reference instanceof InfobaseReference base) || read(base) == null) continue;
                if (!claimNativeStart(server.getId(), kind.equals(WST_RESTART))) {
                    job.cancel();
                    VibeCorePlugin.logInfo("Skipped native WST startup for held standalone server " + server.getId());
                }
                return;
            }
        } catch (IOException invalidHold) {
            job.cancel();
            VibeCorePlugin.logWarn("Skipped native WST startup because the standalone hold could not be read", invalidHold);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            VibeCorePlugin.logWarn("Unable to verify the target of a native WST startup", unavailable);
        }
    }

    record State(String binding, String phase, String action, long hostPid, String hostStartedAt,
            long priorPid, String priorStartedAt) {
        boolean ownedByCurrentHost() {
            ProcessHandle host = ProcessHandle.current();
            return host.pid() == hostPid && host.info().startInstant().map(Instant::toString)
                    .filter(hostStartedAt::equals).isPresent();
        }

        boolean priorProcessAlive() {
            if (priorPid == 0) return false;
            return !processExited(priorPid, Instant.parse(priorStartedAt));
        }
    }

    static boolean processExited(long pid, Instant startedAt) {
        return ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
                .map(handle -> handle.info().startInstant().map(actual -> !actual.equals(startedAt)).orElse(false))
                .orElse(true);
    }

    private static Path file(InfobaseReference base) {
        VibeCorePlugin plugin = VibeCorePlugin.getDefault();
        if (plugin == null || base == null || base.getConnectionString() == null) return null;
        String identity = InfobasePaths.connectionIdentity(base.getConnectionString().asConnectionString());
        return plugin.getStateLocation().toFile().toPath().resolve("standalone-server-holds")
                .resolve(InfobasePaths.hash(identity) + ".json");
    }

    static State read(InfobaseReference base) throws IOException {
        Path path = file(base);
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid server hold marker");
        try {
            State state = JSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), State.class);
            if (state == null || state.binding() == null || state.action() == null || state.hostStartedAt() == null
                    || !java.util.Set.of("held", "dispatching", "observe").contains(state.phase())
                    || (state.priorPid() > 0 && state.priorStartedAt() == null)) {
                throw new IOException("Invalid standalone server hold state");
            }
            return state;
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid standalone server hold state", invalid);
        }
    }

    static void save(StandaloneServerTarget target, String phase, String action,
            StandaloneServerTarget.NativeProcess prior) throws IOException {
        Path path = file(target.base());
        if (path == null) throw new IOException("Standalone server hold storage is unavailable");
        ProcessHandle host = ProcessHandle.current();
        String birth = host.info().startInstant().map(Instant::toString)
                .orElseThrow(() -> new IOException("Cannot determine this EDT process identity"));
        State state = new State(target.binding(), phase, action, host.pid(), birth,
                prior == null ? 0 : prior.pid(), prior == null ? null : prior.startedAt().toString());
        Files.createDirectories(path.getParent());
        Path tmp = Files.createTempFile(path.getParent(), "standalone-", ".tmp");
        try {
            Files.writeString(tmp, JSON.toJson(state), StandardCharsets.UTF_8);
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static void release(InfobaseReference base) throws IOException {
        Path path = file(base);
        if (path == null) throw new IOException("Standalone server hold storage is unavailable");
        Files.deleteIfExists(path);
    }

    public static void requireAvailable(InfobaseReference base) throws IOException {
        State state = read(base);
        if (state != null) {
            throw new IllegalStateException("Standalone server is held (" + state.phase()
                    + "). Inspect and start it explicitly with edt_standalone_server.");
        }
    }
}

package com.codepilot1c.core.edt.observability;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.wst.server.core.IModule;
import org.eclipse.wst.server.core.IServer;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.infobase.InfobasePaths;
import com.codepilot1c.core.edt.runtime.EdtRuntimeGateway;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.wst.IServerApplication;
import com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.IStandaloneServerService;
import com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.StandaloneServerInfobase;

/** Exact WST application binding for standalone server observation and control. */
public record StandaloneServerTarget(IProject project, String applicationId, IServer server,
        StandaloneServerInfobase module, InfobaseReference base, IStandaloneServerService service,
        Path configPath, Path serverDataPath, String binding) {

    public static StandaloneServerTarget resolve(EdtRuntimeGateway gateway, String projectName, String applicationId)
            throws Exception {
        if (projectName == null || projectName.isBlank()) {
            throw new IllegalArgumentException("project is required");
        }
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !project.isOpen() || project.getLocation() == null
                || !projectName.equals(project.getName())) {
            throw new IllegalArgumentException("An open local EDT project is required");
        }

        var applications = gateway.getApplicationManager();
        IApplication application = (applicationId == null || applicationId.isBlank()
                ? applications.getDefaultApplication(project) : applications.getApplication(project, applicationId))
                .orElseThrow(() -> new IllegalArgumentException("EDT application was not found in the selected project"));
        if (!(application instanceof IServerApplication bound) || !project.equals(application.getProject())
                || application.getType() == null || !"com.e1c.g5.dt.applications.type.wst-server".equals(application.getType().getId())
                || (applicationId != null && !applicationId.equals(application.getId()))) {
            throw new IllegalArgumentException("The selected EDT application is not the requested wst-server application");
        }

        var service = gateway.getStandaloneServerService();
        IServer server = bound.getServer();
        if (server == null || !service.isStandaloneServer(server)
                || !(bound.getModule() instanceof StandaloneServerInfobase module)) {
            throw new IllegalStateException("EDT did not expose a standalone server and infobase module for this application");
        }
        requireExclusiveModule(project, server, module);
        IServer registered = service.findServer(module)
                .orElseThrow(() -> new IllegalStateException("Standalone server is no longer registered for the infobase"));
        if (!identifier(server.getId()).equals(registered.getId())) {
            throw new IllegalStateException("EDT application points to a different standalone server than the infobase");
        }

        Object adapted = module.getAdapter(InfobaseReference.class);
        if (!(adapted instanceof InfobaseReference)) {
            adapted = module.loadAdapter(InfobaseReference.class, new NullProgressMonitor());
        }
        if (!(adapted instanceof InfobaseReference base) || base.getUuid() == null || base.getConnectionString() == null) {
            throw new IllegalStateException("The standalone infobase identity is unavailable");
        }
        Path storage = absolutePath(service.getServerDataLocation(server));
        // WST's standalone behaviour delegate resolves config.yaml under its server data location.
        Path config = absolutePath(storage.resolve("config.yaml"));
        String connection = InfobasePaths.connectionIdentity(base.getConnectionString().asConnectionString());
        String binding = InfobasePaths.fingerprintHash(Map.of(
                "project_path", project.getLocation().toFile().toPath().toRealPath().toString(),
                "application_id", identifier(application.getId()),
                "server_id", identifier(server.getId()),
                "module_id", identifier(module.getId()),
                "base_uuid", base.getUuid().toString(),
                "connection_sha256", InfobasePaths.hash(connection),
                "config_path", config.toString(),
                "server_data_path", storage.toString()));
        return new StandaloneServerTarget(project, application.getId(), server, module, base, service, config, storage,
                binding);
    }

    static void requireExclusiveModule(IProject project, IServer server, StandaloneServerInfobase selected) {
        IModule[] modules = server.getModules();
        // A stop acts on the whole WST server. Refuse another module even when it has no active clients.
        if (modules == null || modules.length != 1
                || !(modules[0] instanceof StandaloneServerInfobase installed)
                || !identifier(selected.getId()).equals(installed.getId())
                || !project.equals(selected.getProject()) || !project.equals(installed.getProject())) {
            throw new IllegalStateException("Standalone server does not exclusively host the selected project's infobase");
        }
    }

    private static String identifier(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("EDT supplied an empty target identifier");
        }
        return value;
    }

    private static Path absolutePath(Path path) throws Exception {
        if (path == null || !path.isAbsolute()) {
            throw new IllegalStateException("EDT standalone server path is unavailable");
        }
        return InfobasePaths.absolute(path.toString());
    }

    public record NativeProcess(long pid, Instant startedAt, Path executable) {
        public static NativeProcess read(long pid) {
            ProcessHandle handle = ProcessHandle.of(pid).filter(ProcessHandle::isAlive).orElse(null);
            if (handle == null) return null;
            var info = handle.info();
            return info.startInstant().flatMap(start -> info.command()
                    .map(command -> new NativeProcess(pid, start, Path.of(command)))).orElse(null);
        }

        boolean isStandaloneServer() {
            String file = executable.getFileName().toString();
            return "ibsrv".equalsIgnoreCase(file) || "ibsrv.exe".equalsIgnoreCase(file);
        }
    }

    public record LaunchState(String status, NativeProcess process, int liveProcessCount, int debugTargetCount) { }

    public LaunchState launchState() {
        return observeLaunch(server.getLaunch(), NativeProcess::read);
    }

    static LaunchState observeLaunch(ILaunch launch, java.util.function.LongFunction<NativeProcess> lookup) {
        if (launch == null || launch.isTerminated()) {
            return new LaunchState("no_live_launch", null, 0, 0);
        }
        List<IProcess> live = Arrays.stream(launch.getProcesses()).filter(Objects::nonNull)
                .filter(process -> !process.isTerminated()).toList();
        int debug = (int) Arrays.stream(launch.getDebugTargets()).filter(Objects::nonNull)
                .filter(target -> !target.isTerminated()).count();
        NativeProcess exact = null;
        boolean unknown = false;
        for (IProcess process : live) {
            NativeProcess nativeProcess = processOf(launch, process, lookup);
            if (nativeProcess == null) {
                unknown = true;
            } else if (nativeProcess.isStandaloneServer()) {
                if (exact != null) return new LaunchState("ambiguous", null, live.size(), debug);
                exact = nativeProcess;
            }
        }
        if (unknown || exact == null) {
            return new LaunchState("identity_unavailable", null, live.size(), debug);
        }
        return new LaunchState("verified", exact, live.size(), debug);
    }

    private static NativeProcess processOf(ILaunch launch, IProcess process,
            java.util.function.LongFunction<NativeProcess> lookup) {
        if (process.getLaunch() != launch) return null;
        try {
            long pid = Long.parseLong(process.getAttribute(IProcess.ATTR_PROCESS_ID));
            if (pid <= 0) return null;
            NativeProcess nativeProcess = lookup.apply(pid);
            if (nativeProcess != null && nativeProcess.pid() == pid && !process.isTerminated()
                    && nativeProcess.equals(lookup.apply(pid))) {
                return nativeProcess;
            }
        } catch (NumberFormatException ignored) {
            // The launch has no local PID.
        }
        return null;
    }
}

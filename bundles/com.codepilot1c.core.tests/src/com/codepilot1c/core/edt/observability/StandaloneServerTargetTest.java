package com.codepilot1c.core.edt.observability;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.wst.server.core.IModule;
import org.eclipse.wst.server.core.IServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.runtime.EdtRuntimeGateway;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.IApplicationType;
import com.e1c.g5.dt.applications.wst.IServerApplication;
import com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.IStandaloneServerService;
import com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.StandaloneServerInfobase;

public class StandaloneServerTargetTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();

    @Test
    public void explicitStartPermitsOneNativeStartForTheSameServer() {
        String id = UUID.randomUUID().toString();
        assertFalse(StandaloneServerHold.claimNativeStart(id, false));
        StandaloneServerHold.withAuthorizedNativeStart(id, () -> {
            assertFalse(StandaloneServerHold.claimNativeStart("another-server", false));
            assertFalse(StandaloneServerHold.claimNativeStart(id, true));
            assertTrue(StandaloneServerHold.claimNativeStart(id, false));
            assertFalse(StandaloneServerHold.claimNativeStart(id, false));
            return org.eclipse.core.runtime.Status.OK_STATUS;
        });
        assertFalse(StandaloneServerHold.claimNativeStart(id, false));
    }

    @Test
    public void removesUnusedNativeStartPermitWhenTheDispatchFails() {
        String id = UUID.randomUUID().toString();
        assertThrows(IllegalStateException.class, () -> StandaloneServerHold.withAuthorizedNativeStart(id, () -> {
            throw new IllegalStateException("Native dispatch failed");
        }));
        assertFalse(StandaloneServerHold.claimNativeStart(id, false));
    }

    @Test
    public void bindsExactApplicationServerModuleAndInfobase() throws Exception {
        Fixture fixture = new Fixture();
        var target = StandaloneServerTarget.resolve(fixture.gateway, "ERP", "application-1");
        assertSame(fixture.server, target.server());
        assertEquals("application-1", target.applicationId());
        assertEquals(fixture.uuid, target.base().getUuid());
        assertEquals("module-1", target.module().getId());
        assertEquals(fixture.home.resolve("server-data/config.yaml"), target.configPath());
        assertEquals(target.binding(),
                StandaloneServerTarget.resolve(fixture.gateway, "ERP", null).binding());
        fixture.uuid = UUID.randomUUID();
        assertNotEquals(target.binding(),
                StandaloneServerTarget.resolve(fixture.gateway, "ERP", "application-1").binding());
    }

    @Test
    public void webPublicationRequiresTheAssignedBaseAndRejectsAChangedUrl() throws Exception {
        Fixture fixture = new Fixture();
        var service = new EdtRuntimeService(fixture.gateway);
        String base = fixture.uuid.toString();
        var bound = service.resolveBoundWebClient("ERP", "application-1", base, null);
        assertEquals(base, bound.baseUuid());
        assertEquals("application-1", bound.applicationId());
        assertEquals(fixture.webUrl.toString(), bound.info().webClientUrl());
        assertTrue(bound.info().serverRunning());
        assertEquals(bound.binding(),
                service.resolveBoundWebClient("ERP", "application-1", base, bound.binding()).binding());
        assertThrows(IllegalStateException.class, () ->
                service.resolveBoundWebClient("ERP", "application-1", UUID.randomUUID().toString(), null));
        fixture.webUrl = URI.create("http://127.0.0.1:8125/test/");
        assertThrows(IllegalStateException.class, () ->
                service.resolveBoundWebClient("ERP", "application-1", base, bound.binding()));
    }

    @Test
    public void rejectsModulesFromOtherProjectsAndSharedServers() throws Exception {
        Fixture fixture = new Fixture();
        fixture.modules = new IModule[]{fixture.module, fixture.module(fixture.project, "other")};
        assertThrows(IllegalStateException.class,
                () -> StandaloneServerTarget.resolve(fixture.gateway, "ERP", "application-1"));
        IProject other = project(fixture.home, "Other");
        fixture.modules = new IModule[]{fixture.module(other, "module-1")};
        assertThrows(IllegalStateException.class,
                () -> StandaloneServerTarget.resolve(fixture.gateway, "ERP", "application-1"));
    }

    @Test
    public void refusesApplicationThatDoesNotMatchRegisteredServer() throws Exception {
        Fixture fixture = new Fixture();
        fixture.registered = proxy(IServer.class, (method, args) -> "getId".equals(method) ? "another-server" : null);
        assertThrows(IllegalStateException.class,
                () -> StandaloneServerTarget.resolve(fixture.gateway, "ERP", "application-1"));
        assertThrows(IllegalArgumentException.class,
                () -> StandaloneServerTarget.resolve(fixture.gateway, "ERP", "unknown-application"));
    }

    @Test
    public void observesPidAndStartTimeFromTheNativeLaunch() {
        var process = new StandaloneServerTarget.NativeProcess(42, Instant.parse("2026-01-01T00:00:00Z"),
                Path.of("runtime", "ibsrv.exe"));
        var state = StandaloneServerTarget.observeLaunch(launch(42), pid -> pid == 42 ? process : null);
        assertEquals("verified", state.status());
        assertEquals(process, state.process());
    }

    @Test
    public void pidReuseDuringObservationProducesNoIdentity() {
        AtomicInteger reads = new AtomicInteger();
        var state = StandaloneServerTarget.observeLaunch(launch(42),
                pid -> new StandaloneServerTarget.NativeProcess(pid, Instant.ofEpochSecond(reads.incrementAndGet()),
                        Path.of("runtime", "ibsrv.exe")));
        assertEquals("identity_unavailable", state.status());
        assertNull(state.process());
    }

    @Test
    public void twoLiveStandaloneProcessesAreAmbiguous() {
        var state = StandaloneServerTarget.observeLaunch(launch(42, 43),
                pid -> new StandaloneServerTarget.NativeProcess(pid, Instant.EPOCH, Path.of("runtime", "ibsrv")));
        assertEquals("ambiguous", state.status());
        assertNull(state.process());
    }

    private static ILaunch launch(long... pids) {
        IProcess[] processes = new IProcess[pids.length];
        ILaunch launch = proxy(ILaunch.class, (method, args) -> switch (method) {
            case "isTerminated" -> false;
            case "getProcesses" -> processes;
            case "getDebugTargets" -> new IDebugTarget[0];
            default -> null;
        });
        for (int i = 0; i < pids.length; i++) {
            long pid = pids[i];
            processes[i] = proxy(IProcess.class, (method, args) -> switch (method) {
                case "isTerminated" -> false;
                case "getLaunch" -> launch;
                case "getAttribute" -> IProcess.ATTR_PROCESS_ID.equals(args[0]) ? String.valueOf(pid) : null;
                default -> null;
            });
        }
        return launch;
    }

    private static IProject project(Path path, String name) {
        return proxy(IProject.class, (method, args) -> switch (method) {
            case "isOpen" -> true;
            case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(path.toString());
            case "getName" -> name;
            default -> null;
        });
    }

    private final class Fixture {
        final Path home = directory.getRoot().toPath().toRealPath();
        final IProject project = project(home, "ERP");
        UUID uuid = UUID.randomUUID();
        URI webUrl = URI.create("http://127.0.0.1:8124/test/");
        final FileConnectionString connection = proxy(FileConnectionString.class, (method, args) ->
                "asConnectionString".equals(method) ? "File=\"" + home.resolve("fixture") + "\";" : null);
        final InfobaseReference base = proxy(InfobaseReference.class, (method, args) -> switch (method) {
            case "getUuid" -> uuid;
            case "getConnectionString" -> connection;
            default -> null;
        });
        final StandaloneServerInfobase module = module(project, "module-1");
        IModule[] modules = {module};
        final IServer server = proxy(IServer.class, (method, args) -> switch (method) {
            case "getId" -> "server-1";
            case "getModules" -> modules;
            case "getServerState" -> IServer.STATE_STARTED;
            default -> null;
        });
        IServer registered = server;
        final IApplicationType type = proxy(IApplicationType.class, (method, args) ->
                "getId".equals(method) ? "com.e1c.g5.dt.applications.type.wst-server" : null);
        final IServerApplication app = proxy(IServerApplication.class, (method, args) -> switch (method) {
            case "getId" -> "application-1";
            case "getType" -> type;
            case "getProject" -> project;
            case "getServer" -> server;
            case "getModule" -> module;
            default -> null;
        });
        final EdtRuntimeGateway gateway = new EdtRuntimeGateway() {
            @Override public IProject resolveProject(String name) {
                return "ERP".equals(name) ? project : null;
            }

            @Override public IApplicationManager getApplicationManager() {
                return proxy(IApplicationManager.class, (method, args) -> switch (method) {
                    case "getDefaultApplication" -> Optional.of(app);
                    case "getApplication" -> "application-1".equals(args[1]) ? Optional.of(app) : Optional.empty();
                    default -> null;
                });
            }

            @Override public IStandaloneServerService getStandaloneServerService() {
                return proxy(IStandaloneServerService.class, (method, args) -> switch (method) {
                    case "isStandaloneServer" -> args[0] == server;
                    case "findServer" -> Optional.of(registered);
                    case "getServerDataLocation" -> home.resolve("server-data");
                    case "getInfobaseUrl" -> args[0] == module ? webUrl : null;
                    default -> null;
                });
            }
        };

        Fixture() throws Exception { }

        StandaloneServerInfobase module(IProject owner, String id) {
            return new StandaloneServerInfobase() {
                @Override public IProject getProject() { return owner; }
                @Override public String getId() { return id; }
                @Override public Object getAdapter(Class type) { return type == InfobaseReference.class ? base : null; }
            };
        }
    }

    @FunctionalInterface private interface Call { Object call(String method, Object[] args); }

    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) ->
                switch (method.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    default -> call.call(method.getName(), args);
                }));
    }
}

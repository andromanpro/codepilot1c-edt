package com.codepilot1c.core.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.lang.reflect.Proxy;

import org.junit.Test;

import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;
import com.codepilot1c.core.mcp.host.IMcpHostServer;
import com.codepilot1c.core.mcp.host.McpHostManager;
import com.codepilot1c.core.mcp.host.McpHostConfig;
import com.codepilot1c.core.mcp.host.McpHostConfigStore;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;

public class HeadlessApplicationTest {

    @Test
    public void stopsNativeWorkspaceAfterHostAndOnlyOnce() throws Exception {
        java.util.List<String> order = new java.util.ArrayList<>();
        var host = lease(() -> order.add("host"));
        var coordinator = new CoreHeadlessApplicationCoordinator(new CountDownLatch(1),
                () -> { }, () -> host, () -> order.add("workspace"));
        coordinator.start();
        coordinator.stop();
        coordinator.stop();
        assertEquals(java.util.List.of("host", "workspace"), order);
    }

    @Test
    public void retriesNativeWorkspaceCleanupAndPreservesFailure() throws Exception {
        AtomicInteger hostCloses = new AtomicInteger();
        AtomicInteger workspaceCloses = new AtomicInteger();
        var host = lease(hostCloses::incrementAndGet);
        var coordinator = new CoreHeadlessApplicationCoordinator(new CountDownLatch(1),
                () -> { }, () -> host, () -> {
                    if (workspaceCloses.incrementAndGet() == 1) throw new IllegalStateException("workspace stop failed");
                });
        coordinator.start();
        RuntimeException original = assertThrows(RuntimeException.class, coordinator::stop);
        assertSame(original, assertThrows(RuntimeException.class, coordinator::stop));
        assertSame(original, assertThrows(RuntimeException.class, coordinator::stop));
        assertEquals(1, hostCloses.get());
        assertEquals(2, workspaceCloses.get());
    }

    @Test
    public void stopsInitializedWorkspaceWhenHostStartupFails() {
        AtomicInteger workspaceCloses = new AtomicInteger();
        var coordinator = new CoreHeadlessApplicationCoordinator(new CountDownLatch(1),
                () -> { }, () -> { throw new IllegalStateException("host startup failed"); },
                workspaceCloses::incrementAndGet);
        assertThrows(IllegalStateException.class, coordinator::start);
        coordinator.stop();
        assertEquals(1, workspaceCloses.get());
    }

    @Test
    public void nativeWorkspaceShutdownUsesEdtLifecycleAndWaitsForWorker() {
        java.util.List<String> order = new java.util.ArrayList<>();
        org.eclipse.core.resources.IProject project = (org.eclipse.core.resources.IProject) Proxy.newProxyInstance(
                org.eclipse.core.resources.IProject.class.getClassLoader(),
                new Class<?>[] {org.eclipse.core.resources.IProject.class},
                (proxy, method, arguments) -> null);
        IWorkspaceOrchestrator orchestrator = (IWorkspaceOrchestrator) Proxy.newProxyInstance(
                IWorkspaceOrchestrator.class.getClassLoader(), new Class<?>[] {IWorkspaceOrchestrator.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("stopWorkspaceProjects")) {
                        order.add("workspace");
                        @SuppressWarnings("unchecked")
                        var requests = (java.util.List<com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStopRequest>) arguments[0];
                        assertEquals(1, requests.size());
                        assertSame(project, requests.get(0).getWorkspaceProject());
                        assertEquals(com._1c.g5.v8.dt.core.lifecycle.ProjectStopType.IDE_SHUTDOWN,
                                requests.get(0).getStopType());
                    }
                    return null;
                });
        new HeadlessWorkspaceShutdown(() -> order.add("worker"), () -> order.add("synchronization"),
                () -> new org.eclipse.core.resources.IProject[] {project},
                () -> orchestrator).run();
        assertEquals(java.util.List.of("worker", "synchronization", "workspace"), order);
    }

    @Test
    public void cleanupFailurePreservesOriginalErrorAndRestoresSignal() {
        String previousHeadless = System.getProperty(HeadlessModeSignal.HEADLESS_PROPERTY);
        String previousApplication = System.getProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY);
        IllegalStateException original = new IllegalStateException("start failed");
        IllegalStateException cleanup = new IllegalStateException("cleanup failed");
        HeadlessApplicationCoordinator coordinator = new HeadlessApplicationCoordinator() {
            @Override public void start() { throw original; }
            @Override public void awaitStop() { }
            @Override public void stop() { throw cleanup; }
        };
        try {
            Exception thrown = assertThrows(IllegalStateException.class,
                    () -> new HeadlessApplication(coordinator).start(null));
            assertSame(original, thrown);
            assertEquals(1, thrown.getSuppressed().length);
            assertSame(cleanup, thrown.getSuppressed()[0]);
            assertEquals(previousHeadless, System.getProperty(HeadlessModeSignal.HEADLESS_PROPERTY));
            assertEquals(previousApplication, System.getProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY));
        } finally {
            restoreProperty(HeadlessModeSignal.HEADLESS_PROPERTY, previousHeadless);
            restoreProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY, previousApplication);
        }
    }

    @Test
    public void hostCleanupFailureReleasesWaiterAndRemainsVisible() throws Exception {
        IllegalStateException cleanup = new IllegalStateException("host stop failed");
        McpHostManager.ApplicationHostLease lease = lease(() -> { throw cleanup; });
        CoreHeadlessApplicationCoordinator coordinator = new CoreHeadlessApplicationCoordinator(
                new CountDownLatch(1), () -> { }, () -> lease);
        coordinator.start();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            try { coordinator.awaitStop(); } catch (Throwable e) { failure.set(e); }
            finally { done.countDown(); }
        });
        waiter.start();
        try {
            RuntimeException thrown = assertThrows(RuntimeException.class, coordinator::stop);
            assertTrue(done.await(2, TimeUnit.SECONDS));
            assertSame(thrown, failure.get());
            assertSame(cleanup, thrown.getCause());
        } finally {
            waiter.interrupt();
            waiter.join(2000);
        }
    }

    @Test
    public void concurrentStopsWaitForTheActualHostCleanup() throws Exception {
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger closes = new AtomicInteger();
        McpHostManager.ApplicationHostLease lease = lease(() -> {
            closes.incrementAndGet();
            closing.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test close timed out");
            } catch (InterruptedException e) { throw new IllegalStateException(e); }
        });
        CoreHeadlessApplicationCoordinator coordinator = new CoreHeadlessApplicationCoordinator(
                new CountDownLatch(1), () -> { }, () -> lease);
        coordinator.start();
        Thread waiter = new Thread(() -> {
            try { coordinator.awaitStop(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { done.countDown(); }
        });
        Thread first = new Thread(coordinator::stop);
        Thread second = new Thread(coordinator::stop);
        waiter.start();
        first.start();
        try {
            assertTrue(closing.await(2, TimeUnit.SECONDS));
            second.start();
            assertFalse(done.await(200, TimeUnit.MILLISECONDS));
        } finally {
            release.countDown();
            first.join(2000);
            second.join(2000);
            waiter.join(2000);
        }
        assertEquals(0, done.getCount());
        assertEquals(1, closes.get());
        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
    }

    @Test
    public void stoppedCoordinatorCannotStartAnotherHost() {
        AtomicInteger starts = new AtomicInteger();
        CoreHeadlessApplicationCoordinator coordinator = new CoreHeadlessApplicationCoordinator(
                new CountDownLatch(1), () -> { }, () -> { starts.incrementAndGet(); return null; });
        coordinator.stop();
        assertThrows(IllegalStateException.class, coordinator::start);
        assertEquals(0, starts.get());
    }

    private static McpHostManager.ApplicationHostLease lease(Runnable close) throws Exception {
        McpHostManager manager = new McpHostManager();
        IMcpHostServer server = (IMcpHostServer) Proxy.newProxyInstance(
                IMcpHostServer.class.getClassLoader(), new Class<?>[] {IMcpHostServer.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("stop")) close.run();
                    return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
                });
        var field = McpHostManager.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(manager, server);
        var constructor = McpHostManager.ApplicationHostLease.class.getDeclaredConstructor(
                McpHostManager.class, IMcpHostServer.class);
        constructor.setAccessible(true);
        return constructor.newInstance(manager, server);
    }

    @Test
    public void applicationLeaseRetriesFailedCleanupAndThenClosesOnce() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        McpHostManager.ApplicationHostLease lease = lease(() -> {
            if (attempts.incrementAndGet() == 1) throw new IllegalStateException("first cleanup failed");
        });
        assertThrows(IllegalStateException.class, lease::close);
        lease.close();
        lease.close();
        assertEquals(2, attempts.get());
    }

    @Test
    public void managerPreservesStartupFailureWhenCleanupThrowsError() throws Exception {
        LinkageError startup = new LinkageError("startup failed");
        AssertionError cleanup = new AssertionError("cleanup failed");
        McpHostManager manager = new McpHostManager();
        IMcpHostServer server = (IMcpHostServer) Proxy.newProxyInstance(
                IMcpHostServer.class.getClassLoader(), new Class<?>[] {IMcpHostServer.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("start")) throw startup;
                    if (method.getName().equals("stop")) throw cleanup;
                    return null;
                });
        var serverField = McpHostManager.class.getDeclaredField("server");
        serverField.setAccessible(true);
        serverField.set(manager, server);
        var storeField = McpHostConfigStore.class.getDeclaredField("instance");
        storeField.setAccessible(true);
        Object previousStore = storeField.get(null);
        try {
            storeField.set(null, new McpHostConfigStore() {
                @Override public McpHostConfig load() { return McpHostConfig.defaults(); }
            });
            assertSame(startup, assertThrows(LinkageError.class, manager::startForApplication));
            assertEquals(1, startup.getSuppressed().length);
            assertSame(cleanup, startup.getSuppressed()[0]);
            assertNull(serverField.get(manager));
        } finally {
            storeField.set(null, previousStore);
        }
    }

    @Test
    public void startSetsSignalBlocksAndStopsThroughInjectedCoordinator() throws Exception {
        clearSignalProperties();
        TestCoordinator coordinator = new TestCoordinator();
        HeadlessApplication application = new HeadlessApplication(coordinator);
        AtomicReference<Object> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread applicationThread = new Thread(() -> {
            try {
                result.set(application.start((IApplicationContext) null));
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        applicationThread.start();

        assertTrue(coordinator.awaitEntered.await(2, TimeUnit.SECONDS));
        assertTrue(Boolean.parseBoolean(System.getProperty(HeadlessModeSignal.HEADLESS_PROPERTY)));
        assertEquals(HeadlessModeSignal.APPLICATION_ID,
                System.getProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY));
        assertTrue(applicationThread.isAlive());

        application.stop();
        applicationThread.join(2000L);

        assertFalse(applicationThread.isAlive());
        assertNull(failure.get());
        assertEquals(IApplication.EXIT_OK, result.get());
        assertEquals(1, coordinator.startCount);
        assertEquals(1, coordinator.stopCount);
        assertNull(System.getProperty(HeadlessModeSignal.HEADLESS_PROPERTY));
        assertNull(System.getProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY));
    }

    @Test
    public void startFailureStillReleasesCoordinatorAndRestoresSignal() throws Exception {
        String previousHeadless = System.getProperty(HeadlessModeSignal.HEADLESS_PROPERTY);
        String previousApplication = System.getProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY);
        try {
            System.setProperty(HeadlessModeSignal.HEADLESS_PROPERTY, "false"); //$NON-NLS-1$
            System.setProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY, "other.application"); //$NON-NLS-1$
            TestCoordinator coordinator = new TestCoordinator();
            coordinator.failure = new IllegalStateException("synthetic start failure"); //$NON-NLS-1$

            try {
                new HeadlessApplication(coordinator).start(null);
            } catch (IllegalStateException expected) {
                // expected
            }

            assertEquals(1, coordinator.startCount);
            assertEquals(1, coordinator.stopCount);
            assertEquals("false", System.getProperty(HeadlessModeSignal.HEADLESS_PROPERTY)); //$NON-NLS-1$
            assertEquals("other.application",
                    System.getProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY)); //$NON-NLS-1$
        } finally {
            restoreProperty(HeadlessModeSignal.HEADLESS_PROPERTY, previousHeadless);
            restoreProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY, previousApplication);
        }
    }

    @Test
    public void productionCoordinatorMakesHostStartupFailureReadable() {
        CoreHeadlessApplicationCoordinator coordinator = new CoreHeadlessApplicationCoordinator(
                new CountDownLatch(1),
                () -> { },
                () -> {
                    throw new IllegalStateException("bind failed"); //$NON-NLS-1$
                });

        try {
            coordinator.start();
        } catch (IllegalStateException e) {
            assertEquals("Failed to start headless MCP host", e.getMessage()); //$NON-NLS-1$
            assertEquals("bind failed", e.getCause().getMessage()); //$NON-NLS-1$
            coordinator.stop();
            return;
        }
        throw new AssertionError("Expected headless host startup failure"); //$NON-NLS-1$
    }

    @Test
    public void productionCoordinatorRunsEdtBootstrapBeforeStartingTheHost() {
        List<String> order = new ArrayList<>();
        CoreHeadlessApplicationCoordinator coordinator = new CoreHeadlessApplicationCoordinator(
                new CountDownLatch(1),
                () -> order.add("bootstrap"), //$NON-NLS-1$
                () -> {
                    order.add("host"); //$NON-NLS-1$
                    throw new IllegalStateException("stop after recording order"); //$NON-NLS-1$
                });

        try {
            coordinator.start();
        } catch (IllegalStateException expected) {
            // expected: the host starter test double always throws once it records its entry
        }

        assertEquals(List.of("bootstrap", "host"), order); //$NON-NLS-1$ //$NON-NLS-2$
        coordinator.stop();
    }

    @Test
    public void productionCoordinatorNeverStartsTheHostWhenEdtBootstrapFails() {
        AtomicBoolean hostStarted = new AtomicBoolean();
        CoreHeadlessApplicationCoordinator coordinator = new CoreHeadlessApplicationCoordinator(
                new CountDownLatch(1),
                () -> {
                    throw new IllegalStateException("IConfigurationProvider is unavailable in EDT runtime"); //$NON-NLS-1$
                },
                () -> {
                    hostStarted.set(true);
                    return null;
                });

        try {
            coordinator.start();
        } catch (IllegalStateException e) {
            assertEquals("Failed to bootstrap EDT runtime services", e.getMessage()); //$NON-NLS-1$
            assertEquals("IConfigurationProvider is unavailable in EDT runtime", e.getCause().getMessage()); //$NON-NLS-1$
            assertFalse(hostStarted.get());
            coordinator.stop();
            return;
        }
        throw new AssertionError("Expected EDT bootstrap failure"); //$NON-NLS-1$
    }

    private static void clearSignalProperties() {
        System.clearProperty(HeadlessModeSignal.HEADLESS_PROPERTY);
        System.clearProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY);
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    private static final class TestCoordinator implements HeadlessApplicationCoordinator {

        private final CountDownLatch awaitEntered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean stopped = new AtomicBoolean();
        private int startCount;
        private int stopCount;
        private RuntimeException failure;

        @Override
        public void start() {
            startCount++;
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void awaitStop() throws InterruptedException {
            awaitEntered.countDown();
            release.await(2, TimeUnit.SECONDS);
        }

        @Override
        public void stop() {
            if (stopped.compareAndSet(false, true)) {
                stopCount++;
                release.countDown();
            }
        }
    }
}

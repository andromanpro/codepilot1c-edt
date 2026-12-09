// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.mcp;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.Test;

import com.codepilot1c.core.mcp.config.McpServerConfig;
import com.codepilot1c.core.mcp.model.McpMessage;
import com.codepilot1c.core.mcp.model.McpServerState;
import com.codepilot1c.core.mcp.transport.FallbackMcpTransport;
import com.codepilot1c.core.mcp.transport.IMcpTransport;
import com.codepilot1c.core.mcp.transport.McpHttpException;
import com.codepilot1c.core.tools.ToolRegistry;

public class McpServerManagerLifecycleTest {
    private static final String SERVER_ID = "lifecycle-fixture";
    private static final McpServerConfig CONFIG = McpServerConfig.builder()
            .id(SERVER_ID).name("LifecycleFixture").command("fixture").build();

    @Test
    public void concurrentStartsShareAReservationBeforeSchedulingCompletes() throws Exception {
        var transport = new FixtureTransport("initial");
        var submitted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var tasks = new AtomicInteger();
        var manager = new McpServerManager(config -> transport, task -> {
            tasks.incrementAndGet();
            submitted.countDown();
            await(release);
            task.run();
        });
        var caller = Executors.newSingleThreadExecutor();
        try {
            var firstCall = caller.submit(() -> manager.startServer(CONFIG));
            assertTrue(submitted.await(3, TimeUnit.SECONDS));
            var second = manager.startServer(CONFIG);
            assertEquals(1, tasks.get());
            assertFalse(second.isDone());
            release.countDown();
            assertSame(second, firstCall.get(3, TimeUnit.SECONDS));
            assertSame(second.get(3, TimeUnit.SECONDS), manager.getClient(SERVER_ID));
            assertEquals(1, transport.connections.get());
            assertEquals(McpServerState.RUNNING, manager.getServerState(SERVER_ID));
        } finally {
            release.countDown();
            caller.shutdownNow();
            manager.stopAllServers();
        }
    }

    @Test
    public void stopBeforeScheduledConnectDoesNotCreateTransport() {
        Queue<Runnable> tasks = new ArrayDeque<>();
        var creations = new AtomicInteger();
        var manager = new McpServerManager(config -> {
            creations.incrementAndGet();
            return new FixtureTransport("initial");
        }, tasks::add);
        var start = manager.startServer(CONFIG);
        manager.stopServer(SERVER_ID);
        tasks.remove().run();

        assertNull(start.join());
        assertEquals(0, creations.get());
        assertEquals(McpServerState.STOPPED, manager.getServerState(SERVER_ID));
    }

    @Test
    public void stopDuringConnectClosesTransportWhenConnectReturns() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transport = new FixtureTransport("late") {
            @Override
            public void connect() throws IOException {
                entered.countDown();
                await(release);
                super.connect();
            }
        };
        var startup = Executors.newSingleThreadExecutor();
        var manager = new McpServerManager(config -> transport, startup);
        try {
            var start = manager.startServer(CONFIG);
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            manager.stopServer(SERVER_ID);
            assertNull(start.get(3, TimeUnit.SECONDS));
            release.countDown();
            startup.submit(() -> {}).get(3, TimeUnit.SECONDS);
            assertEquals(1, transport.closes.get());
            assertFalse(transport.isConnected());
            assertNull(manager.getClient(SERVER_ID));
        } finally {
            release.countDown();
            startup.shutdownNow();
            manager.stopAllServers();
        }
    }

    @Test
    public void stopAllInvalidatesInitializationAndAllowsNewStart() {
        var oldTransport = new FixtureTransport("late");
        oldTransport.initialization = new CompletableFuture<>();
        var newTransport = new FixtureTransport("replacement");
        Queue<FixtureTransport> transports = new ArrayDeque<>(List.of(oldTransport, newTransport));
        var manager = new McpServerManager(config -> transports.remove(), Runnable::run);
        try {
            var oldStart = manager.startServer(CONFIG);
            assertFalse(oldStart.isDone());
            manager.stopAllServers();
            assertNull(oldStart.join());
            assertEquals(1, oldTransport.closes.get());
            assertEquals(McpServerState.STOPPED, manager.getServerState(SERVER_ID));

            var replacement = manager.startServer(CONFIG).join();
            assertNotNull(replacement);
            oldTransport.initialization.complete(null);
            assertSame(replacement, manager.getClient(SERVER_ID));
            assertEquals(1, oldTransport.closes.get());
            assertNotNull(tool("replacement"));
            assertNull(tool("late"));
        } finally {
            manager.stopAllServers();
        }
    }

    @Test
    public void lateToolRefreshCannotRemoveReplacementTools() {
        var oldTransport = new FixtureTransport("original");
        var newTransport = new FixtureTransport("replacement");
        Queue<FixtureTransport> transports = new ArrayDeque<>(List.of(oldTransport, newTransport));
        var manager = new McpServerManager(config -> transports.remove(), Runnable::run);
        try {
            assertNotNull(manager.startServer(CONFIG).join());
            assertNotNull(tool("original"));
            var lateRefresh = new CompletableFuture<McpMessage>();
            oldTransport.toolList = lateRefresh;
            oldTransport.notifyToolsChanged();

            manager.stopServer(SERVER_ID);
            assertNotNull(manager.startServer(CONFIG).join());
            var registeredTool = tool("replacement");
            lateRefresh.complete(toolList("late"));

            assertNotNull(registeredTool);
            assertSame(registeredTool, tool("replacement"));
            assertNull(tool("late"));
            assertNull(tool("original"));
            newTransport.toolList = CompletableFuture.completedFuture(toolList("refreshed"));
            newTransport.notifyToolsChanged();
            assertNull(tool("replacement"));
            assertNotNull(tool("refreshed"));
        } finally {
            manager.stopAllServers();
        }
        assertNull(tool("refreshed"));
    }

    @Test
    public void immediateFailureClearsReservationForRetry() {
        var calls = new AtomicInteger();
        var transport = new FixtureTransport("replacement");
        var manager = new McpServerManager(config -> {
            if (calls.getAndIncrement() == 0) {
                throw new IllegalArgumentException("Fixture factory failure");
            }
            return transport;
        }, Runnable::run);
        try {
            assertNull(manager.startServer(CONFIG).join());
            assertEquals(McpServerState.ERROR, manager.getServerState(SERVER_ID));
            assertEquals("Fixture factory failure", manager.getServerError(SERVER_ID));
            assertNotNull(manager.startServer(CONFIG).join());
            assertEquals(McpServerState.RUNNING, manager.getServerState(SERVER_ID));
            assertNull(manager.getServerError(SERVER_ID));
        } finally {
            manager.stopAllServers();
        }
    }

    @Test
    public void lateHttpFailureCannotReconnectClosedFallback() throws Exception {
        var primary = new FixtureTransport("original");
        var fallback = new FixtureTransport("fallback");
        primary.toolList = new CompletableFuture<>();
        var transport = new FallbackMcpTransport(primary, fallback);
        transport.connect();
        var request = new McpMessage();
        request.setMethod("tools/list");
        var response = transport.send(request);
        transport.close();

        primary.toolList.completeExceptionally(new McpHttpException("Fixture unsupported protocol", 415));

        assertTrue(response.isCompletedExceptionally());
        assertEquals(0, fallback.connections.get());
        assertFalse(transport.isConnected());
    }

    private static Object tool(String name) {
        return ToolRegistry.getInstance().getTool("mcp_lifecyclefixture_" + name);
    }

    private static McpMessage toolList(String name) {
        return response(Map.of("tools", List.of(Map.of("name", name, "description", "Fixture MCP tool",
                "inputSchema", Map.of("type", "object")))));
    }

    private static McpMessage response(Map<String, ?> payload) {
        var message = new McpMessage();
        message.setResult(payload);
        return message;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue("Timed out in fixture", latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static class FixtureTransport implements IMcpTransport {
        final AtomicInteger connections = new AtomicInteger();
        final AtomicInteger closes = new AtomicInteger();
        volatile boolean connected;
        CompletableFuture<Void> initialization = CompletableFuture.completedFuture(null);
        CompletableFuture<McpMessage> toolList;
        private Consumer<McpMessage> notifications;

        FixtureTransport(String toolName) {
            toolList = CompletableFuture.completedFuture(toolList(toolName));
        }

        @Override
        public void connect() throws IOException {
            connections.incrementAndGet();
            connected = true;
        }

        @Override
        public void disconnect() {
            connected = false;
        }

        @Override
        public void close() {
            closes.incrementAndGet();
            disconnect();
        }

        @Override
        public boolean isConnected() {
            return connected;
        }

        @Override
        public CompletableFuture<Void> initializeSession() {
            return initialization;
        }

        @Override
        public CompletableFuture<McpMessage> send(McpMessage message) {
            if (!connected) {
                return CompletableFuture.failedFuture(new IOException("Fixture disconnected"));
            }
            return switch (message.getMethod()) {
                case "initialize" -> CompletableFuture.completedFuture(response(Map.of("capabilities", Map.of("tools", Map.of()))));
                case "tools/list" -> toolList;
                default -> throw new AssertionError(message.getMethod());
            };
        }

        @Override
        public CompletableFuture<Void> sendNotification(McpMessage message) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void setNotificationHandler(Consumer<McpMessage> handler) {
            notifications = handler;
        }

        void notifyToolsChanged() {
            var message = new McpMessage();
            message.setMethod("notifications/tools/list_changed");
            notifications.accept(message);
        }
    }
}

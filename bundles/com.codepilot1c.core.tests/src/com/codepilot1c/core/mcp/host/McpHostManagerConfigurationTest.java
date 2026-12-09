package com.codepilot1c.core.mcp.host;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.codepilot1c.core.mcp.host.session.McpHostSession;

public class McpHostManagerConfigurationTest {
    @Test
    public void busyPortKeepsStoredSettingsAndRestoresPreviousListener() throws IOException {
        int previousPort;
        try (ServerSocket available = socket(0)) {
            previousPort = available.getLocalPort();
        }
        McpHostConfig previous = McpHostConfig.defaults();
        previous.setPort(previousPort);
        TestStore store = new TestStore(previous);
        McpHostManager manager = new McpHostManager(() -> store, Listener::new);
        manager.startIfEnabled();
        Listener original = (Listener) manager.getServer();
        ServerSocket originalSocket = original.listener;
        McpHostConfig next = previous.copy();
        try {
            try (ServerSocket occupied = socket(0)) {
                next.setPort(occupied.getLocalPort());
                IllegalStateException failure = assertThrows(IllegalStateException.class,
                        () -> manager.applyConfiguration(next));
                assertTrue(failure.getMessage().contains("порт MCP " + next.getPort()));
                assertTrue(failure.getMessage().contains("Прежнее состояние восстановлено"));
                assertEquals(previousPort, store.loadStored().getPort());
                assertEquals(0, store.saves);
                assertSame(original, manager.getServer());
                assertSame(originalSocket, original.listener);
                assertTrue(manager.isRunning());
                assertThrows(IOException.class, () -> {
                    try (ServerSocket unexpected = socket(previousPort)) {
                        fail("The previous port should be bound to the restored listener");
                    }
                });
            }
            manager.applyConfiguration(next);
            assertNotSame(original, manager.getServer());
            assertTrue(manager.isRunning());
            assertEquals(next.getPort(), store.loadStored().getPort());
            assertEquals(1, store.saves);
        } finally {
            manager.stopAll();
        }
    }

    @Test
    public void savingUnchangedSettingsKeepsTheExactRunningListener() throws IOException {
        McpHostConfig configuration = McpHostConfig.defaults();
        try (ServerSocket available = socket(0)) {
            configuration.setPort(available.getLocalPort());
        }
        TestStore store = new TestStore(configuration);
        McpHostManager manager = new McpHostManager(() -> store, Listener::new);
        manager.startIfEnabled();
        try {
            Listener listener = (Listener) manager.getServer();
            ServerSocket endpoint = listener.listener;
            manager.applyConfiguration(configuration.copy());
            assertSame(listener, manager.getServer());
            assertSame(endpoint, listener.listener);
            assertEquals(1, store.saves);
        } finally {
            manager.stopAll();
        }
    }

    private static ServerSocket socket(int port) throws IOException {
        return new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"));
    }

    private static final class TestStore extends McpHostConfigStore {
        private McpHostConfig stored;
        private int saves;

        TestStore(McpHostConfig config) { stored = config.copy(); }

        @Override public McpHostConfig load() { return loadStored(); }
        @Override public McpHostConfig loadStored() { return stored.copy(); }
        @Override McpHostConfig effectiveConfig(McpHostConfig config) { return config.copy(); }
        @Override public void save(McpHostConfig config) { stored = config.copy(); saves++; }
    }

    private static final class Listener implements IMcpHostServer {
        private final McpHostConfig config;
        private ServerSocket listener;

        Listener(McpHostConfig config) { this.config = config.copy(); }

        @Override public void start() {
            try {
                listener = socket(config.getPort());
            } catch (IOException failure) {
                throw new IllegalStateException("Bind failed", failure);
            }
        }

        @Override public void stop() {
            if (listener == null) return;
            try {
                listener.close();
            } catch (IOException failure) {
                throw new IllegalStateException("Close failed", failure);
            } finally {
                listener = null;
            }
        }

        @Override public boolean isRunning() { return listener != null; }
        @Override public boolean matchesRunningConfiguration(McpHostConfig candidate) {
            return isRunning() && config.sameRuntimeSettings(candidate);
        }
        @Override public int boundHttpPort() { return isRunning() ? listener.getLocalPort() : -1; }
        @Override public void reloadConfig() {}
        @Override public Map<String, Object> getCapabilities() { return Map.of(); }
        @Override public List<McpHostSession> getSessions() { return List.of(); }
    }
}

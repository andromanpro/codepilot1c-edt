/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.mcp;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Function;

import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.mcp.client.McpClient;
import com.codepilot1c.core.mcp.config.McpServerConfig;
import com.codepilot1c.core.mcp.config.McpServerConfigStore;
import com.codepilot1c.core.mcp.model.McpServerState;
import com.codepilot1c.core.mcp.model.McpTool;
import com.codepilot1c.core.mcp.transport.IMcpTransport;
import com.codepilot1c.core.mcp.transport.McpTransportFactory;
import com.codepilot1c.core.tools.ToolRegistry;

/**
 * Manages MCP server lifecycle and tool registration.
 *
 * <p>This class handles starting/stopping MCP servers and registering
 * their tools with the ToolRegistry.</p>
 */
public class McpServerManager {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(McpServerManager.class);

    private static McpServerManager instance;

    private final Map<String, McpClient> clients = new ConcurrentHashMap<>();
    private final Map<String, McpServerState> serverStates = new ConcurrentHashMap<>();
    private final Map<String, String> serverErrors = new ConcurrentHashMap<>();
    private final Object lifecycle = new Object();
    private final Map<String, StartAttempt> activeServers = new HashMap<>();
    private final List<IMcpServerListener> listeners = new CopyOnWriteArrayList<>();
    private final Function<McpServerConfig, IMcpTransport> transportFactory;
    private final Executor startExecutor;

    private static final class StartAttempt {
        final CompletableFuture<McpClient> result = new CompletableFuture<>();
        // The startup thread owns the transport until connect() returns and hands it off.
        McpClient client;
    }

    /**
     * Returns the singleton instance.
     *
     * @return the instance
     */
    public static synchronized McpServerManager getInstance() {
        if (instance == null) {
            instance = new McpServerManager();
        }
        return instance;
    }

    private McpServerManager() {
        this(new McpTransportFactory()::create, task -> CompletableFuture.runAsync(task));
    }

    McpServerManager(Function<McpServerConfig, IMcpTransport> transportFactory, Executor startExecutor) {
        this.transportFactory = transportFactory;
        this.startExecutor = startExecutor;
    }

    /**
     * Starts all enabled MCP servers.
     */
    public void startEnabledServers() {
        List<McpServerConfig> configs = McpServerConfigStore.getInstance().getEnabledServers();
        LOG.info("Starting %d enabled MCP servers", configs.size());
        for (McpServerConfig config : configs) {
            startServer(config);
        }
    }

    /**
     * Starts a specific MCP server.
     *
     * @param config the server configuration
     * @return a future containing the client
     */
    public CompletableFuture<McpClient> startServer(McpServerConfig config) {
        String serverId = config.getId();
        StartAttempt attempt;
        synchronized (lifecycle) {
            McpClient running = clients.get(serverId);
            if (running != null) {
                return CompletableFuture.completedFuture(running);
            }
            StartAttempt existing = activeServers.get(serverId);
            if (existing != null) {
                return existing.result;
            }
            attempt = new StartAttempt();
            activeServers.put(serverId, attempt);
            serverStates.put(serverId, McpServerState.STARTING);
            serverErrors.remove(serverId);
            notifyStateChanged(config, McpServerState.STARTING);
        }
        LOG.info("Starting MCP server: %s", config.getName());
        try {
            startExecutor.execute(() -> connect(config, attempt));
        } catch (RuntimeException e) {
            finishStart(config, attempt, e);
        }
        return attempt.result;
    }

    private void connect(McpServerConfig config, StartAttempt attempt) {
        String serverId = config.getId();
        if (!isActive(serverId, attempt)) {
            return;
        }
        IMcpTransport transport = null;
        boolean handedOff = false;
        try {
            transport = transportFactory.apply(config);
            var client = new McpClient(config.getName(), transport,
                    config.getPreferredProtocolVersion(), config.getSupportedProtocolVersions());
            if (!isActive(serverId, attempt)) {
                return;
            }
            transport.connect();
            synchronized (lifecycle) {
                if (activeServers.get(serverId) == attempt) {
                    attempt.client = client;
                    handedOff = true;
                }
            }
            if (handedOff) {
                client.initialize().whenComplete((ignored, error) -> finishStart(config, attempt, error));
            }
        } catch (Exception e) {
            finishStart(config, attempt, e);
        } finally {
            if (transport != null && !handedOff) {
                try {
                    transport.close();
                } catch (Exception e) {
                    LOG.warn("Error closing unpublished MCP transport", e);
                }
            }
        }
    }

    private boolean isActive(String serverId, StartAttempt attempt) {
        synchronized (lifecycle) {
            return activeServers.get(serverId) == attempt;
        }
    }

    private void finishStart(McpServerConfig config, StartAttempt attempt, Throwable error) {
        String serverId = config.getId();
        McpClient client;
        synchronized (lifecycle) {
            if (activeServers.get(serverId) != attempt) {
                return;
            }
            client = attempt.client;
            if (error == null) {
                try {
                    registerToolsFromServer(config, attempt);
                    clients.put(serverId, client);
                } catch (RuntimeException e) {
                    unregisterToolsFromServer(client);
                    error = e;
                }
            }
            if (error == null) {
                serverStates.put(serverId, McpServerState.RUNNING);
                notifyStateChanged(config, McpServerState.RUNNING);
            } else {
                activeServers.remove(serverId);
                LOG.error("Failed to start MCP server '%s': %s", config.getName(), error.getMessage());
                serverStates.put(serverId, McpServerState.ERROR);
                serverErrors.put(serverId, error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName());
                notifyStateChanged(config, McpServerState.ERROR);
            }
        }
        if (error == null) {
            attempt.result.complete(client);
        } else {
            closeAttempt(attempt);
        }
    }

    /**
     * Stops a specific MCP server.
     *
     * @param serverId the server ID
     */
    public void stopServer(String serverId) {
        StartAttempt attempt;
        synchronized (lifecycle) {
            attempt = detachServer(serverId);
            if (attempt != null) {
                notifyServerStopped(serverId);
            }
        }
        if (attempt != null) {
            closeAttempt(attempt);
        }
    }

    /**
     * Stops all MCP servers, including attempts that are still connecting.
     */
    public void stopAllServers() {
        List<StartAttempt> stopped = new ArrayList<>();
        synchronized (lifecycle) {
            List<String> serverIds = new ArrayList<>(activeServers.keySet());
            for (String serverId : serverIds) {
                stopped.add(detachServer(serverId));
            }
            serverIds.forEach(this::notifyServerStopped);
        }
        stopped.forEach(this::closeAttempt);
    }

    private StartAttempt detachServer(String serverId) {
        StartAttempt attempt = activeServers.remove(serverId);
        if (attempt != null) {
            McpClient running = clients.remove(serverId);
            if (running != null) {
                unregisterToolsFromServer(running);
            }
            serverStates.put(serverId, McpServerState.STOPPED);
            serverErrors.remove(serverId);
            LOG.info("MCP server stopped: %s", serverId);
        }
        return attempt;
    }

    private void closeAttempt(StartAttempt attempt) {
        if (attempt.client != null) {
            attempt.client.close();
        }
        attempt.result.complete(null);
    }

    /**
     * Gets the state of a server.
     *
     * @param serverId the server ID
     * @return the state
     */
    public McpServerState getServerState(String serverId) {
        return serverStates.getOrDefault(serverId, McpServerState.STOPPED);
    }

    /**
     * Gets the error message for a server in ERROR state.
     *
     * @param serverId the server ID
     * @return the error message, or null
     */
    public String getServerError(String serverId) {
        return serverErrors.get(serverId);
    }

    /**
     * Gets all running clients.
     *
     * @return unmodifiable collection of clients
     */
    public Collection<McpClient> getRunningClients() {
        return Collections.unmodifiableCollection(clients.values());
    }

    /**
     * Gets a client by server ID.
     *
     * @param serverId the server ID
     * @return the client, or null if not running
     */
    public McpClient getClient(String serverId) {
        return clients.get(serverId);
    }

    /**
     * Checks if a server is running.
     *
     * @param serverId the server ID
     * @return true if running
     */
    public boolean isServerRunning(String serverId) {
        return serverStates.get(serverId) == McpServerState.RUNNING;
    }

    /**
     * Adds a listener.
     *
     * @param listener the listener
     */
    public void addListener(IMcpServerListener listener) {
        listeners.add(listener);
    }

    /**
     * Removes a listener.
     *
     * @param listener the listener
     */
    public void removeListener(IMcpServerListener listener) {
        listeners.remove(listener);
    }

    private void registerToolsFromServer(McpServerConfig config, StartAttempt attempt) {
        McpClient client = attempt.client;
        client.setToolsChangedListener(newTools -> {
            synchronized (lifecycle) {
                if (activeServers.get(config.getId()) == attempt && clients.get(config.getId()) == client) {
                    unregisterToolsFromServer(client);
                    registerTools(config, client, newTools);
                }
            }
        });
        registerTools(config, client, client.getTools());
    }

    private void registerTools(McpServerConfig config, McpClient client, List<McpTool> tools) {
        ToolRegistry registry = ToolRegistry.getInstance();
        for (McpTool tool : tools) {
            McpToolAdapter adapter = new McpToolAdapter(client, tool, config.isTrustedReadOnlyTool(tool.getName()));
            registry.registerDynamicTool(adapter, adapter.getDynamicToolCapability());
            LOG.debug("Registered MCP tool: %s", adapter.getName());
        }
    }

    private void unregisterToolsFromServer(McpClient client) {
        ToolRegistry registry = ToolRegistry.getInstance();
        String prefix = "mcp_" + client.getServerName().replaceAll("[^a-zA-Z0-9_]", "_").toLowerCase() + "_";
        registry.unregisterToolsByPrefix(prefix);
    }

    private void notifyStateChanged(McpServerConfig config, McpServerState state) {
        for (IMcpServerListener listener : listeners) {
            try {
                listener.onServerStateChanged(config, state);
            } catch (Exception e) {
                LOG.warn("Listener error", e);
            }
        }
    }

    private void notifyServerStopped(String serverId) {
        for (IMcpServerListener listener : listeners) {
            try {
                listener.onServerStopped(serverId);
            } catch (Exception e) {
                LOG.warn("Listener error", e);
            }
        }
    }
}

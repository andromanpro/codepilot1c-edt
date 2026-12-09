package com.codepilot1c.core.mcp.host;

import java.net.BindException;
import java.util.function.Function;
import java.util.function.Supplier;

import com.codepilot1c.core.agent.worker.WorkerExternalSessions;
import com.codepilot1c.core.logging.VibeLogger;

/**
 * Singleton manager for MCP host lifecycle.
 */
public class McpHostManager {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(McpHostManager.class);

    private static McpHostManager instance;

    private final Supplier<McpHostConfigStore> configStore;
    private final Function<McpHostConfig, IMcpHostServer> serverFactory;
    private IMcpHostServer server;

    public McpHostManager() {
        this(McpHostConfigStore::getInstance, McpHostServer::new);
    }

    McpHostManager(Supplier<McpHostConfigStore> configStore, Function<McpHostConfig, IMcpHostServer> serverFactory) {
        this.configStore = configStore;
        this.serverFactory = serverFactory;
    }

    public static synchronized McpHostManager getInstance() {
        if (instance == null) {
            instance = new McpHostManager();
        }
        return instance;
    }

    public synchronized void startIfEnabled() {
        startIfEnabledLocked();
    }

    /**
     * Starts or adopts the shared MCP host for one explicit application invocation.
     *
     * <p>The returned lease is the only application-scoped stop boundary. Closing it stops the
     * server only if it is still the same server that this invocation started or adopted; it
     * cannot stop a replacement server or call the manager-wide shutdown.</p>
     */
    public synchronized ApplicationHostLease startForApplication() {
        return new ApplicationHostLease(this, startIfEnabledLocked(true));
    }

    public synchronized void restart() {
        stopAll();
        startIfEnabled();
    }

    /** Apply preferences only after the replacement host has started. */
    public synchronized void applyConfiguration(McpHostConfig config) {
        McpHostConfigStore store = configStore.get();
        McpHostConfig previousPreferences = store.loadStored();
        McpHostConfig effective = store.effectiveConfig(config);
        IMcpHostServer previousServer = server;
        if (previousServer != null && previousServer.matchesRunningConfiguration(effective)) {
            try {
                store.save(config);
            } catch (RuntimeException | LinkageError failure) {
                throw applicationFailure(effective, restorePreferences(store, previousPreferences, failure), failure);
            }
            return;
        }
        int previousPort = previousServer != null ? previousServer.boundHttpPort() : -1;
        if (previousPort > 0 && effective.isEnabled() && effective.isHttpEnabled()
                && previousPort != effective.getPort()) {
            replaceOnNewPort(store, config, effective, previousPreferences, previousServer);
            return;
        }
        if (previousServer != null
                && previousServer.getWorkerExternalSessions().map(WorkerExternalSessions::hasActiveLeases).orElse(false)) {
            throw new IllegalStateException("Дождитесь завершения активных исполнителей перед перезапуском MCP.");
        }
        boolean saving = false;
        stopAll();
        try {
            startConfigured(effective);
            saving = true;
            store.save(config);
        } catch (RuntimeException | LinkageError failure) {
            boolean restored = restoreConfiguration(store, previousServer, saving ? previousPreferences : null, failure);
            throw applicationFailure(effective, restored, failure);
        }
    }

    private void replaceOnNewPort(McpHostConfigStore store, McpHostConfig config, McpHostConfig effective,
            McpHostConfig previousPreferences, IMcpHostServer previousServer) {
        IMcpHostServer replacement = null;
        boolean saving = false;
        boolean stoppingPrevious = false;
        try {
            replacement = serverFactory.apply(effective);
            replacement.startUnpublished();
            saving = true;
            store.save(config);
            stoppingPrevious = true;
            previousServer.stop();
        } catch (RuntimeException | LinkageError failure) {
            boolean restored = true;
            if (replacement != null) {
                try {
                    replacement.stop();
                } catch (RuntimeException | LinkageError cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                    restored = false;
                }
            }
            McpHostConfig preferencesToRestore = saving ? previousPreferences : null;
            if (stoppingPrevious) {
                restored &= restoreConfiguration(store, previousServer, preferencesToRestore, failure);
            } else {
                restored &= restorePreferences(store, preferencesToRestore, failure);
            }
            throw applicationFailure(effective, restored, failure);
        }
        server = replacement;
        replacement.publishInstance();
    }

    private static IllegalStateException applicationFailure(McpHostConfig effective, boolean restored, Throwable failure) {
        LOG.error("Failed to apply MCP host preferences", failure);
        String message = bindingFailed(failure)
                ? "Не удалось занять порт MCP " + effective.getPort() + ". Проверьте, свободен ли он."
                : "Параметры MCP не применились.";
        return new IllegalStateException(message + (restored ? " Прежнее состояние восстановлено."
                : " Проверьте состояние сервера и журнал EDT."), failure);
    }

    private boolean restoreConfiguration(McpHostConfigStore store, IMcpHostServer previousServer,
            McpHostConfig previousPreferences, Throwable failure) {
        boolean restored = restorePreferences(store, previousPreferences, failure);
        try {
            stopAll();
            if (previousServer != null) {
                server = previousServer;
                startServer();
            }
        } catch (RuntimeException | LinkageError restoreError) {
            failure.addSuppressed(restoreError);
            restored = false;
        }
        return restored;
    }

    private static boolean restorePreferences(McpHostConfigStore store, McpHostConfig previousPreferences,
            Throwable failure) {
        if (previousPreferences == null) return true;
        try {
            store.save(previousPreferences);
            return true;
        } catch (RuntimeException | LinkageError restoreError) {
            failure.addSuppressed(restoreError);
            return false;
        }
    }

    private static boolean bindingFailed(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BindException) return true;
        }
        return false;
    }

    public synchronized void stopAll() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    public synchronized boolean isRunning() {
        return server != null && server.isRunning();
    }

    public synchronized IMcpHostServer getServer() {
        return server;
    }

    private IMcpHostServer startIfEnabledLocked() {
        return startIfEnabledLocked(false);
    }

    private IMcpHostServer startIfEnabledLocked(boolean forceEnabled) {
        McpHostConfig cfg = configStore.get().load();
        if (forceEnabled) {
            // An explicit -application launch is an opt-in request for this host. Keep the
            // object in memory and do not write the user's GUI preference back to storage.
            cfg.setEnabled(true);
        }
        return startConfigured(cfg);
    }

    private IMcpHostServer startConfigured(McpHostConfig cfg) {
        if (!cfg.isEnabled()) {
            LOG.info("MCP host is disabled by preference"); //$NON-NLS-1$
            return null;
        }
        if (server == null) {
            server = serverFactory.apply(cfg);
        }
        return startServer();
    }

    private IMcpHostServer startServer() {
        try {
            server.start();
        } catch (RuntimeException | LinkageError e) {
            IMcpHostServer failedServer = server;
            server = null;
            try {
                failedServer.stop();
            } catch (RuntimeException | Error cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
        return server;
    }

    private synchronized void stopApplicationHost(ApplicationHostLease lease) {
        if (lease == null || lease.owner != this || lease.server == null || server != lease.server) {
            return;
        }
        server.stop();
        server = null;
    }

    /** A scoped stop handle for the host associated with one application invocation. */
    public static final class ApplicationHostLease implements AutoCloseable {

        private final McpHostManager owner;
        private final IMcpHostServer server;
        private boolean closed;

        private ApplicationHostLease(McpHostManager owner, IMcpHostServer server) {
            this.owner = owner;
            this.server = server;
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            owner.stopApplicationHost(this);
            closed = true;
        }
    }
}

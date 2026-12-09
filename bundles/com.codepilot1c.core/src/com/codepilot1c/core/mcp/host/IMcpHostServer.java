package com.codepilot1c.core.mcp.host;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.codepilot1c.core.agent.worker.WorkerExternalSessions;
import com.codepilot1c.core.mcp.host.session.McpHostSession;

public interface IMcpHostServer {

    void start();

    void stop();

    boolean isRunning();

    default boolean matchesRunningConfiguration(McpHostConfig config) {
        return false;
    }

    default int boundHttpPort() {
        return -1;
    }

    default void startUnpublished() {
        start();
    }

    default void publishInstance() {
    }

    void reloadConfig();

    Map<String, Object> getCapabilities();

    List<McpHostSession> getSessions();

    default Optional<WorkerExternalSessions> getWorkerExternalSessions() {
        return Optional.empty();
    }
}

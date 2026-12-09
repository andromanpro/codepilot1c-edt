package com.codepilot1c.core.mcp.host;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Objects;

/**
 * MCP host configuration.
 */
public class McpHostConfig {

    public static final int DEFAULT_SESSION_IDLE_TIMEOUT_SECONDS = 30 * 60;

    public enum AuthMode {
        OAUTH_OR_BEARER,
        OAUTH_ONLY,
        BEARER_ONLY,
        NONE;

        public static AuthMode from(String value) {
            if (value == null || value.isBlank()) {
                return OAUTH_OR_BEARER;
            }
            try {
                return AuthMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return OAUTH_OR_BEARER;
            }
        }
    }

    public enum MutationPolicy {
        ASK,
        DENY,
        ALLOW;

        public static MutationPolicy from(String value) {
            if (value == null || value.isBlank()) {
                return ALLOW;
            }
            try {
                return MutationPolicy.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return ALLOW;
            }
        }
    }

    private boolean enabled;
    private boolean httpEnabled;
    private String bindAddress;
    private int port;
    private String bearerToken;
    private AuthMode authMode;
    private boolean llmEnabled;
    private MutationPolicy mutationPolicy;
    private String sessionProfileId;
    private String exposedToolsFilter;
    private int sessionIdleTimeoutSeconds;

    McpHostConfig copy() {
        McpHostConfig copy = new McpHostConfig();
        copy.enabled = enabled;
        copy.httpEnabled = httpEnabled;
        copy.bindAddress = bindAddress;
        copy.port = port;
        copy.bearerToken = bearerToken;
        copy.authMode = authMode;
        copy.llmEnabled = llmEnabled;
        copy.mutationPolicy = mutationPolicy;
        copy.sessionProfileId = sessionProfileId;
        copy.exposedToolsFilter = exposedToolsFilter;
        copy.sessionIdleTimeoutSeconds = sessionIdleTimeoutSeconds;
        return copy;
    }

    boolean sameRuntimeSettings(McpHostConfig other) {
        return enabled == other.enabled && httpEnabled == other.httpEnabled
                && port == other.port && llmEnabled == other.llmEnabled
                && sessionIdleTimeoutSeconds == other.sessionIdleTimeoutSeconds
                && authMode == other.authMode && mutationPolicy == other.mutationPolicy
                && Objects.equals(bindAddress, other.bindAddress)
                && Objects.equals(bearerToken, other.bearerToken)
                && Objects.equals(sessionProfileId, other.sessionProfileId)
                && Objects.equals(exposedToolsFilter, other.exposedToolsFilter);
    }

    public static McpHostConfig defaults() {
        McpHostConfig cfg = new McpHostConfig();
        cfg.enabled = true;
        cfg.httpEnabled = true;
        cfg.bindAddress = "127.0.0.1"; //$NON-NLS-1$
        cfg.port = 8765;
        cfg.bearerToken = generateToken();
        cfg.authMode = AuthMode.BEARER_ONLY;
        cfg.llmEnabled = false;
        cfg.mutationPolicy = MutationPolicy.ALLOW;
        cfg.sessionProfileId = ""; //$NON-NLS-1$
        cfg.exposedToolsFilter = "*"; //$NON-NLS-1$
        cfg.sessionIdleTimeoutSeconds = DEFAULT_SESSION_IDLE_TIMEOUT_SECONDS;
        return cfg;
    }

    public static String generateToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", Byte.valueOf(b))); //$NON-NLS-1$
        }
        return sb.toString();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isHttpEnabled() {
        return httpEnabled;
    }

    public void setHttpEnabled(boolean httpEnabled) {
        this.httpEnabled = httpEnabled;
    }

    public String getBindAddress() {
        return bindAddress;
    }

    public void setBindAddress(String bindAddress) {
        this.bindAddress = bindAddress;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getBearerToken() {
        return bearerToken;
    }

    public void setBearerToken(String bearerToken) {
        this.bearerToken = bearerToken;
    }

    public AuthMode getAuthMode() {
        return authMode;
    }

    public void setAuthMode(AuthMode authMode) {
        this.authMode = authMode;
    }

    public boolean isLlmEnabled() {
        return llmEnabled;
    }

    public void setLlmEnabled(boolean llmEnabled) {
        this.llmEnabled = llmEnabled;
    }

    public MutationPolicy getMutationPolicy() {
        return mutationPolicy;
    }

    public void setMutationPolicy(MutationPolicy mutationPolicy) {
        this.mutationPolicy = mutationPolicy;
    }

    /**
     * Legacy persisted setting. Inbound MCP tool policy ignores agent profiles.
     *
     * @return the previously configured identifier, if any
     */
    public String getSessionProfileId() {
        return sessionProfileId;
    }

    public void setSessionProfileId(String sessionProfileId) {
        this.sessionProfileId = sessionProfileId;
    }

    public String getExposedToolsFilter() {
        return exposedToolsFilter;
    }

    public void setExposedToolsFilter(String exposedToolsFilter) {
        this.exposedToolsFilter = exposedToolsFilter;
    }

    /**
     * Returns how long an inactive HTTP MCP session is retained.
     */
    public int getSessionIdleTimeoutSeconds() {
        return sessionIdleTimeoutSeconds;
    }

    /**
     * Sets the inactive HTTP MCP session timeout. Non-positive values keep the
     * safe default so an invalid preference cannot disable cleanup.
     */
    public void setSessionIdleTimeoutSeconds(int sessionIdleTimeoutSeconds) {
        this.sessionIdleTimeoutSeconds = sessionIdleTimeoutSeconds > 0
            ? sessionIdleTimeoutSeconds
            : DEFAULT_SESSION_IDLE_TIMEOUT_SECONDS;
    }
}

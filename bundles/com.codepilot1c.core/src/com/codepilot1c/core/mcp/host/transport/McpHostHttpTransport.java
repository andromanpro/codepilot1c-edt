package com.codepilot1c.core.mcp.host.transport;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import com.codepilot1c.core.evaluation.trace.AgentTraceSession;
import com.codepilot1c.core.evaluation.trace.TraceEventType;
import com.codepilot1c.core.agent.worker.WorkerExternalSessions;
import com.codepilot1c.core.agent.worker.WorkerExternalSessions.Access;
import com.codepilot1c.core.agent.worker.WorkerExternalSessions.ProtocolException;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.mcp.host.IMcpHostTransport;
import com.codepilot1c.core.mcp.host.McpHostRequestRouter;
import com.codepilot1c.core.mcp.host.McpReadiness;
import com.codepilot1c.core.mcp.host.llm.McpHostLlmBroker;
import com.codepilot1c.core.mcp.host.session.McpHostSession;
import com.codepilot1c.core.mcp.model.McpError;
import com.codepilot1c.core.mcp.model.McpMessage;
import com.codepilot1c.core.mcp.host.transport.McpHostOAuthService.OAuthResponse;
import com.codepilot1c.core.remote.AgentSessionController;

/**
 * Embedded HTTP endpoint for inbound MCP requests.
 */
public class McpHostHttpTransport implements IMcpHostTransport {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(McpHostHttpTransport.class);

    private final String bindAddress;
    private final int port;
    private final McpHostOAuthService oauthService;
    private final McpHostRequestRouter router;
    private final com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode;
    private final Duration sessionIdleTimeout;
    private final Clock clock;
    private final Gson gson = new com.google.gson.GsonBuilder().setObjectToNumberStrategy(com.google.gson.ToNumberPolicy.BIG_DECIMAL).create();
    private final Gson workerGson = new com.google.gson.GsonBuilder().serializeNulls()
            .setObjectToNumberStrategy(com.google.gson.ToNumberPolicy.BIG_DECIMAL).create();
    private final Map<String, McpHostSession> sessions = new ConcurrentHashMap<>();
    private final McpHostOriginPolicy originPolicy;
    private final RemoteWebController remoteWebController;
    private final McpHostLlmBroker llmBroker;
    private final WorkerExternalSessions externalSessions;
    private final Map<String, WorkerMcpSession> workerSessions = new ConcurrentHashMap<>();

    static final int MAX_REQUEST_BYTES = 16 * 1024 * 1024;
    private java.util.concurrent.ExecutorService requestExecutor;
    private final Map<Thread, HttpExchange> sseStreams = new ConcurrentHashMap<>();

    private HttpServer server;
    private ScheduledExecutorService sessionCleanupExecutor;
    private volatile boolean running;

    public McpHostHttpTransport(String bindAddress, int port, McpHostOAuthService oauthService,
            McpHostRequestRouter router, com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode) {
        this(bindAddress, port, oauthService, router, authMode,
                Duration.ofSeconds(com.codepilot1c.core.mcp.host.McpHostConfig.DEFAULT_SESSION_IDLE_TIMEOUT_SECONDS),
                new McpHostLlmBroker(true));
    }

    /**
     * Creates a transport with a bounded lifetime for inactive HTTP sessions.
     */
    public McpHostHttpTransport(String bindAddress, int port, McpHostOAuthService oauthService,
            McpHostRequestRouter router, com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode,
            Duration sessionIdleTimeout) {
        this(bindAddress, port, oauthService, router, authMode, sessionIdleTimeout,
                new McpHostLlmBroker(true));
    }

    /** Creates a transport with an explicitly configured LLM broker. */
    public McpHostHttpTransport(String bindAddress, int port, McpHostOAuthService oauthService,
            McpHostRequestRouter router, com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode,
            Duration sessionIdleTimeout, McpHostLlmBroker llmBroker) {
        this(bindAddress, port, oauthService, router, authMode, sessionIdleTimeout, Clock.systemUTC(), llmBroker);
    }

    /** Creates a transport with an isolated, per-server external worker facade. */
    public McpHostHttpTransport(String bindAddress, int port, McpHostOAuthService oauthService,
            McpHostRequestRouter router, com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode,
            Duration sessionIdleTimeout, McpHostLlmBroker llmBroker, WorkerExternalSessions externalSessions) {
        this(bindAddress, port, oauthService, router, authMode, sessionIdleTimeout, Clock.systemUTC(),
                llmBroker, externalSessions);
    }

    McpHostHttpTransport(String bindAddress, int port, McpHostOAuthService oauthService,
            McpHostRequestRouter router, com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode,
            Duration sessionIdleTimeout, Clock clock) {
        this(bindAddress, port, oauthService, router, authMode, sessionIdleTimeout, clock,
                new McpHostLlmBroker(true));
    }

    McpHostHttpTransport(String bindAddress, int port, McpHostOAuthService oauthService,
            McpHostRequestRouter router, com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode,
            Duration sessionIdleTimeout, Clock clock, McpHostLlmBroker llmBroker) {
        this(bindAddress, port, oauthService, router, authMode, sessionIdleTimeout, clock, llmBroker, null);
    }

    McpHostHttpTransport(String bindAddress, int port, McpHostOAuthService oauthService,
            McpHostRequestRouter router, com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode authMode,
            Duration sessionIdleTimeout, Clock clock, McpHostLlmBroker llmBroker,
            WorkerExternalSessions externalSessions) {
        this.bindAddress = bindAddress;
        this.originPolicy = new McpHostOriginPolicy(bindAddress);
        this.port = port;
        this.oauthService = oauthService;
        this.router = router;
        this.authMode = authMode != null ? authMode : com.codepilot1c.core.mcp.host.McpHostConfig.AuthMode.OAUTH_OR_BEARER;
        this.sessionIdleTimeout = sessionIdleTimeout != null && !sessionIdleTimeout.isZero()
                && !sessionIdleTimeout.isNegative()
            ? sessionIdleTimeout
            : Duration.ofSeconds(com.codepilot1c.core.mcp.host.McpHostConfig.DEFAULT_SESSION_IDLE_TIMEOUT_SECONDS);
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.remoteWebController = new RemoteWebController(oauthService, this.authMode, AgentSessionController.getInstance());
        this.llmBroker = llmBroker != null ? llmBroker : new McpHostLlmBroker(false);
        this.externalSessions = externalSessions;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        try {
            server = HttpServer.create(new InetSocketAddress(bindAddress, port), 0);
            server.createContext("/mcp", createMcpHandler()); //$NON-NLS-1$
            if (externalSessions != null) {
                server.createContext("/worker/", createWorkerMcpHandler()); //$NON-NLS-1$
            }
            server.createContext("/health", exchange -> writeText(exchange, 200, "ok")); //$NON-NLS-1$ //$NON-NLS-2$
            server.createContext("/health/ready", new ReadinessHandler()); //$NON-NLS-1$
            server.createContext("/llm/v1/capabilities", new LlmEndpointHandler(true)); //$NON-NLS-1$
            server.createContext("/llm/v1/chat", new LlmEndpointHandler(false)); //$NON-NLS-1$
            server.createContext("/.well-known/oauth-authorization-server", new AuthorizationMetadataHandler()); //$NON-NLS-1$
            server.createContext("/.well-known/openid-configuration", new AuthorizationMetadataHandler()); //$NON-NLS-1$
            server.createContext("/.well-known/oauth-protected-resource", new ProtectedResourceMetadataHandler()); //$NON-NLS-1$
            server.createContext("/.well-known/oauth-protected-resource/", new ProtectedResourceMetadataHandler()); //$NON-NLS-1$
            server.createContext("/oauth/register", new RegistrationHandler()); //$NON-NLS-1$
            server.createContext("/register", new RegistrationHandler()); //$NON-NLS-1$
            server.createContext("/oauth/authorize", new AuthorizeHandler()); //$NON-NLS-1$
            server.createContext("/authorize", new AuthorizeHandler()); //$NON-NLS-1$
            server.createContext("/oauth/token", new TokenHandler()); //$NON-NLS-1$
            server.createContext("/token", new TokenHandler()); //$NON-NLS-1$
            server.createContext("/remote/api", remoteWebController.apiHandler()); //$NON-NLS-1$
            server.createContext("/remote/", remoteWebController.staticHandler()); //$NON-NLS-1$
            server.createContext("/remote", remoteWebController.staticHandler()); //$NON-NLS-1$
            server.createContext("/.well-known/", new NotFoundHandler()); //$NON-NLS-1$
            // Catch-all context to force JSON 404 for unknown endpoints (no HTML fallback).
            server.createContext("/", new NotFoundHandler()); //$NON-NLS-1$
            requestExecutor = new java.util.concurrent.ThreadPoolExecutor(4, 16, 60,
                    TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(64), task -> {
                        Thread thread = new Thread(task, "edt-mcp-http");
                        thread.setDaemon(true);
                        return thread;
                    }, new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
            server.setExecutor(requestExecutor);
            server.start();
            if (externalSessions != null) {
                externalSessions.bindEndpoint(workerEndpoint(), authMode);
            }
            running = true;
            startSessionCleanup();
            LOG.info("MCP host HTTP transport started on %s:%d", bindAddress, Integer.valueOf(port)); //$NON-NLS-1$
        } catch (IOException | RuntimeException e) {
            stop();
            throw new IllegalStateException("Failed to start MCP host HTTP transport", e); //$NON-NLS-1$
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (externalSessions != null) {
            externalSessions.revoke("HTTP transport stopped");
        }
        stopSessionCleanup();
        if (server != null) {
            server.stop(0);
            server = null;
        }
        sseStreams.forEach((thread, exchange) -> {
            thread.interrupt();
            exchange.close();
        });
        sseStreams.clear();
        if (requestExecutor != null) {
            requestExecutor.shutdownNow();
            requestExecutor = null;
        }
        sessions.values().forEach(this::closeTraceSession);
        sessions.clear();
        workerSessions.clear();
        llmBroker.cancelActive();
        remoteWebController.dispose();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void close() {
        stop();
    }

    public List<McpHostSession> getSessionsSnapshot() {
        cleanupInactiveSessions();
        return new ArrayList<>(sessions.values());
    }

    /**
     * Returns the actual bound port, including when the transport was started
     * with port zero by an embedding test or launcher.
     */
    public synchronized int getBoundPort() {
        return server != null ? server.getAddress().getPort() : -1;
    }

    HttpHandler createMcpHandler() {
        return new McpHandler();
    }

    HttpHandler createWorkerMcpHandler() {
        return new WorkerMcpHandler();
    }

    private URI workerEndpoint() {
        var address = server.getAddress().getAddress();
        String host = address.getHostAddress();
        if (address.isAnyLocalAddress()) {
            host = address instanceof java.net.Inet6Address ? "::1" : "127.0.0.1";
        }
        if (host.contains(":")) {
            host = "[" + host.replace("%", "%25") + "]";
        }
        return URI.create("http://" + host + ":" + server.getAddress().getPort());
    }

    private record WorkerMcpSession(String jobId, String leaseId, McpHostSession session) {
        boolean matches(Access access) {
            return jobId.equals(access.jobId()) && leaseId.equals(access.leaseId());
        }
    }

    /** Dispatches only the three job-scoped service tools, independently of the global router. */
    private final class WorkerMcpHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonElement requestId = JsonNull.INSTANCE;
            try {
                String[] path = exchange.getRequestURI().getRawPath().split("/", -1);
                if (externalSessions == null || path.length != 5 || !path[0].isEmpty() || !"worker".equals(path[1])
                        || !path[2].matches("[A-Za-z0-9_.-]{1,120}")
                        || !path[3].matches("[A-Za-z0-9_.-]{1,120}") || !"mcp".equals(path[4])
                        || exchange.getRequestURI().getRawQuery() != null) {
                    writeWorkerJson(exchange, 404, Map.of("error", "not_found"));
                    return;
                }
                if (!isLoopback(exchange)) {
                    writeWorkerJson(exchange, 403, Map.of("error", "loopback_required"));
                    return;
                }
                if (!originPolicy.allows(exchange.getRequestHeaders())) {
                    writeWorkerJson(exchange, 403, Map.of("error", "invalid_origin"));
                    return;
                }
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                String capability = authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                        ? authorization.substring(7) : "";
                Access access = externalSessions.authenticate(path[2], path[3], capability);
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    writeWorkerJson(exchange, 405, Map.of("error", "method_not_allowed"));
                    return;
                }
                if (!hasSupportedProtocolVersion(exchange)) {
                    writeUnsupportedProtocolVersion(exchange);
                    return;
                }
                String body = readRequestBody(exchange);
                if (body == null) {
                    return;
                }
                if (body.isBlank()) {
                    writeWorkerJson(exchange, 400, workerRpcError(JsonNull.INSTANCE, -32700, "Parse error"));
                    return;
                }
                JsonElement parsed = workerGson.fromJson(body, JsonElement.class);
                if (parsed == null || !parsed.isJsonObject()) {
                    writeWorkerJson(exchange, 400, workerRpcError(requestId, -32600, "Invalid request"));
                    return;
                }
                JsonObject request = parsed.getAsJsonObject();
                if (request.has("id")) {
                    requestId = request.get("id");
                }
                String method = workerString(request, "method");
                if (!"2.0".equals(workerString(request, "jsonrpc")) || method == null
                        || (!requestId.isJsonNull() && (!requestId.isJsonPrimitive()
                            || requestId.getAsJsonPrimitive().isBoolean()))) {
                    writeWorkerJson(exchange, 400, workerRpcError(JsonNull.INSTANCE, -32600, "Invalid request"));
                    return;
                }
                boolean notification = !request.has("id");
                cleanupInactiveSessions();
                String sessionId = exchange.getRequestHeaders().getFirst("Mcp-Session-Id");
                WorkerMcpSession workerSession;
                if (sessionId == null || sessionId.isBlank()) {
                    if (!"initialize".equals(method) || notification) {
                        writeWorkerJson(exchange, 400, Map.of("error", "session_required"));
                        return;
                    }
                    workerSession = createAndRegisterWorkerSession(access);
                    sessionId = workerSession.session().getSessionId();
                } else {
                    workerSession = workerSessions.get(sessionId);
                }
                if (workerSession == null || !workerSession.matches(access)) {
                    writeWorkerJson(exchange, 404, Map.of("error", "session_not_found"));
                    return;
                }
                McpHostSession session = workerSession.session();
                synchronized (session) {
                    if (workerSessions.get(sessionId) != workerSession) {
                        writeWorkerJson(exchange, 404, Map.of("error", "session_not_found"));
                        return;
                    }
                    String protocol = exchange.getRequestHeaders().getFirst("MCP-Protocol-Version");
                    if (session.getProtocolVersion() != null && !session.getProtocolVersion().equals(protocol)) {
                        writeWorkerJson(exchange, 400, Map.of("error", "protocol_version_mismatch"));
                        return;
                    }
                    updateSessionRequestMetadata(session, exchange);
                    exchange.getResponseHeaders().add("Mcp-Session-Id", sessionId);
                    if (notification) {
                        if ("notifications/initialized".equals(method)) {
                            session.setInitialized(true);
                        }
                        exchange.sendResponseHeaders(202, -1);
                        return;
                    }
                    JsonObject response = routeWorkerRequest(request, session, access);
                    if (session.getProtocolVersion() == null) {
                        workerSessions.remove(sessionId, workerSession);
                    }
                    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                    deliverMcpResponse(exchange, workerGson.toJson(response).getBytes(StandardCharsets.UTF_8),
                            LogSanitizer.newId("worker-mcp-http"), exchange.getRequestMethod(), method,
                            requestId.toString(), sessionId, String.valueOf(exchange.getRemoteAddress()));
                }
            } catch (ProtocolException e) {
                writeWorkerJson(exchange, e.httpStatus(), workerFailure(e));
            } catch (JsonSyntaxException e) {
                writeWorkerJson(exchange, 400, workerRpcError(JsonNull.INSTANCE, -32700, "Parse error"));
            } catch (Exception e) {
                LOG.error("Worker MCP HTTP request failed");
                writeWorkerJson(exchange, 500, workerRpcError(requestId, -32603, "Internal error"));
            } finally {
                exchange.close();
            }
        }
    }

    private JsonObject routeWorkerRequest(JsonObject request, McpHostSession session, Access access) {
        JsonElement requestId = request.get("id");
        String method = workerString(request, "method");
        JsonElement rawParams = request.get("params");
        if (rawParams != null && !rawParams.isJsonObject()) {
            return workerRpcError(requestId, -32602, "Invalid params");
        }
        JsonObject params = rawParams != null ? rawParams.getAsJsonObject() : new JsonObject();
        switch (method) {
            case "initialize":
                if (session.getProtocolVersion() != null) {
                    return workerRpcError(requestId, -32600, "Session already initialized");
                }
                String requestedProtocol = workerString(params, "protocolVersion");
                String protocol = McpHostRequestRouter.isSupportedProtocolVersion(requestedProtocol)
                        ? requestedProtocol : McpHostRequestRouter.supportedProtocolVersions().get(0);
                session.setProtocolVersion(protocol);
                return workerRpcResult(requestId, workerGson.toJsonTree(Map.of(
                        "protocolVersion", protocol,
                        "capabilities", Map.of("tools", Map.of("listChanged", false)),
                        "serverInfo", Map.of("name", "codepilot-worker", "version", "1"))));
            case "ping":
                return workerRpcResult(requestId, new JsonObject());
            case "tools/list":
                JsonObject catalog = new JsonObject();
                catalog.add("tools", WorkerExternalSessions.serviceTools());
                return workerRpcResult(requestId, catalog);
            case "tools/call":
                return callWorkerService(requestId, params, access);
            default:
                return workerRpcError(requestId, -32601, "Method not found");
        }
    }

    private JsonObject callWorkerService(JsonElement requestId, JsonObject params, Access access) {
        String name = workerString(params, "name");
        JsonElement rawArguments = params.get("arguments");
        if (name == null || rawArguments == null || !rawArguments.isJsonObject()) {
            return workerRpcError(requestId, -32602, "Invalid tool params");
        }
        JsonObject arguments = rawArguments.getAsJsonObject();
        JsonObject result;
        boolean isError = false;
        try {
            switch (name) {
                case "worker_catalog":
                    result = externalSessions.catalog(access, arguments);
                    break;
                case "worker_call":
                    String action = workerString(arguments, "action");
                    if ("dispatch".equals(action)) {
                        result = externalSessions.claimCall(access, arguments);
                    } else if ("result".equals(action)) {
                        result = externalSessions.readCall(access, arguments);
                    } else {
                        return workerRpcError(requestId, -32602, "Invalid worker_call action");
                    }
                    break;
                case "worker_finalize":
                    result = externalSessions.finalizeAttempt(access, arguments);
                    break;
                default:
                    return workerRpcError(requestId, -32602, "Unknown worker service tool");
            }
        } catch (ProtocolException e) {
            result = workerFailure(e);
            isError = true;
        }
        JsonObject toolResult = new JsonObject();
        toolResult.addProperty("isError", isError);
        toolResult.add("content", workerGson.toJsonTree(List.of(Map.of("type", "text", "text", workerGson.toJson(result)))));
        return workerRpcResult(requestId, toolResult);
    }

    private static String workerString(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    private static JsonObject workerRpcResult(JsonElement requestId, JsonElement result) {
        JsonObject response = new JsonObject();
        response.addProperty("jsonrpc", "2.0");
        response.add("id", requestId);
        response.add("result", result);
        return response;
    }

    private static JsonObject workerRpcError(JsonElement requestId, int code, String message) {
        JsonObject response = new JsonObject();
        response.addProperty("jsonrpc", "2.0");
        response.add("id", requestId);
        JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message);
        response.add("error", error);
        return response;
    }

    private static JsonObject workerFailure(ProtocolException failure) {
        JsonObject result = new JsonObject();
        result.addProperty("ok", false);
        result.addProperty("code", failure.code());
        result.addProperty("message", failure.getMessage());
        result.add("data", failure.data());
        return result;
    }

    private WorkerMcpSession createAndRegisterWorkerSession(Access access) {
        while (true) {
            WorkerMcpSession session = new WorkerMcpSession(access.jobId(), access.leaseId(),
                    new McpHostSession(null, clock));
            if (workerSessions.putIfAbsent(session.session().getSessionId(), session) == null) {
                return session;
            }
        }
    }

    private void writeWorkerJson(HttpExchange exchange, int status, Object payload) throws IOException {
        writeJson(exchange, status, payload, workerGson);
    }

    private final class ReadinessHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) { //$NON-NLS-1$
                writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            McpReadiness readiness = router.readiness();
            Map<String, Object> response = new LinkedHashMap<>(readiness.asHealthResponse());
            boolean llmAvailable = llmBroker.isEnabled();
            response.put("llmBrokerStatus", llmAvailable ? "available" : "disabled"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (llmAvailable) {
                response.put("capabilities", List.of(McpHostLlmBroker.CAPABILITY_ID)); //$NON-NLS-1$
            }
            writeJson(exchange, readiness.ready() ? 200 : 503, response);
        }
    }

    private final class LlmEndpointHandler implements HttpHandler {
        private final boolean capabilities;

        LlmEndpointHandler(boolean capabilities) {
            this.capabilities = capabilities;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String expectedPath = capabilities ? "/llm/v1/capabilities" : "/llm/v1/chat"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!expectedPath.equals(exchange.getRequestURI().getPath()) || !llmBroker.isEnabled()) {
                writeJson(exchange, 404, Map.of("error", "not_found")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            String expectedMethod = capabilities ? "GET" : "POST"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!expectedMethod.equalsIgnoreCase(exchange.getRequestMethod())) {
                writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            if (!originPolicy.allows(exchange.getRequestHeaders())) {
                writeJson(exchange, 403, Map.of("error", "invalid_origin")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            if (!isAuthorized(exchange)) {
                writeUnauthorized(exchange);
                return;
            }
            if (capabilities) {
                llmBroker.handleCapabilities(exchange);
            } else {
                llmBroker.handleChat(exchange);
            }
        }
    }

    private String readRequestBody(HttpExchange exchange) throws IOException {
        String declaredLength = exchange.getRequestHeaders().getFirst("Content-Length");
        if (declaredLength != null && Long.parseLong(declaredLength) > MAX_REQUEST_BYTES) {
            writeJson(exchange, 413, Map.of("error", "request_too_large", "max_bytes", MAX_REQUEST_BYTES));
            return null;
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
        if (bytes.length > MAX_REQUEST_BYTES) {
            writeJson(exchange, 413, Map.of("error", "request_too_large", "max_bytes", MAX_REQUEST_BYTES));
            return null;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private final class McpHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String opId = LogSanitizer.newId("mcp-http"); //$NON-NLS-1$
            String requestMethod = null;
            String rpcMethod = null;
            String requestId = null;
            String sessionId = null;
            String remoteAddress = null;
            try {
                if (!originPolicy.allows(exchange.getRequestHeaders())) {
                    writeJson(exchange, 403, Map.of("error", "invalid_origin")); //$NON-NLS-1$ //$NON-NLS-2$
                    return;
                }
                requestMethod = exchange.getRequestMethod();
                remoteAddress = exchange.getRemoteAddress() != null
                        ? String.valueOf(exchange.getRemoteAddress())
                        : null;
                if (!isAuthorized(exchange)) {
                    writeUnauthorized(exchange);
                    return;
                }
                if ("GET".equalsIgnoreCase(requestMethod) && acceptsSse(exchange)) { //$NON-NLS-1$
                    if (!hasSupportedProtocolVersion(exchange)) {
                        writeUnsupportedProtocolVersion(exchange);
                        return;
                    }
                    writeSseReady(exchange);
                    return;
                }
                if (!"POST".equalsIgnoreCase(requestMethod) && !"DELETE".equalsIgnoreCase(requestMethod)) { //$NON-NLS-1$ //$NON-NLS-2$
                    writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                    return;
                }
                if (!hasSupportedProtocolVersion(exchange)) {
                    writeUnsupportedProtocolVersion(exchange);
                    return;
                }

                cleanupInactiveSessions();
                if ("DELETE".equalsIgnoreCase(requestMethod)) { //$NON-NLS-1$
                    deleteSession(exchange);
                    return;
                }

                String body = readRequestBody(exchange);
                if (body == null) return;
                McpMessage request = gson.fromJson(body, McpMessage.class);
                rpcMethod = request != null ? request.getMethod() : null;
                requestId = request != null ? request.getId() : null;
                String requestedSessionId = exchange.getRequestHeaders().getFirst("Mcp-Session-Id"); //$NON-NLS-1$
                sessionId = requestedSessionId;
                McpHostSession session;
                String responseSessionId;
                if (requestedSessionId != null && !requestedSessionId.isBlank()) {
                    session = sessions.get(requestedSessionId);
                    if (session == null) {
                        writeJson(exchange, 404, Map.of("error", "session_not_found")); //$NON-NLS-1$ //$NON-NLS-2$
                        return;
                    }
                    responseSessionId = requestedSessionId;
                } else {
                    if (request == null || !"initialize".equals(request.getMethod())) { //$NON-NLS-1$
                        writeJson(exchange, 400, Map.of("error", "session_required")); //$NON-NLS-1$ //$NON-NLS-2$
                        return;
                    }
                    session = createAndRegisterSession(exchange);
                    responseSessionId = session.getSessionId();
                }
                sessionId = responseSessionId;
                synchronized (session) {
                    // A DELETE or TTL cleanup may have removed the session after get().
                    if (sessions.get(responseSessionId) != session) {
                        writeJson(exchange, 404, Map.of("error", "session_not_found")); //$NON-NLS-1$ //$NON-NLS-2$
                        return;
                    }
                    updateSessionRequestMetadata(session, exchange);
                    exchange.getResponseHeaders().add("Mcp-Session-Id", responseSessionId); //$NON-NLS-1$
                    McpMessage response = router.route(request, session);
                    if (request != null && request.isNotification()) {
                        // JSON-RPC notifications must not produce a response message body.
                        exchange.sendResponseHeaders(202, -1);
                        return;
                    }
                    String json = encodeMcpResponse(response);
                    String accept = exchange.getRequestHeaders().getFirst("Accept"); //$NON-NLS-1$
                    boolean wantsSse = accept != null && accept.contains("text/event-stream"); //$NON-NLS-1$
                    boolean initializeRequest = request != null && "initialize".equals(request.getMethod()); //$NON-NLS-1$

                    byte[] bytes;
                    if (wantsSse && !initializeRequest) {
                        // Keep SSE framing for streamable-http clients.
                        // Initialize remains plain JSON because some clients (Codex MCP)
                        // reject SSE-framed initialize responses.
                        String sse = "event: message\n" //$NON-NLS-1$
                                + "data: " + json + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
                        exchange.getResponseHeaders().add("Content-Type", "text/event-stream"); //$NON-NLS-1$ //$NON-NLS-2$
                        bytes = sse.getBytes(StandardCharsets.UTF_8);
                    } else {
                        exchange.getResponseHeaders().add("Content-Type", "application/json"); //$NON-NLS-1$ //$NON-NLS-2$
                        bytes = json.getBytes(StandardCharsets.UTF_8);
                    }
                    deliverMcpResponse(exchange, bytes, opId, requestMethod, rpcMethod,
                            requestId, sessionId, remoteAddress);
                }
            } catch (JsonSyntaxException e) {
                McpMessage error = new McpMessage();
                error.setError(new McpError(-32700, "Parse error", null)); //$NON-NLS-1$
                writeJson(exchange, 400, error);
            } catch (Exception e) {
                LOG.error(String.format("[%s] Unhandled MCP HTTP handler error: " //$NON-NLS-1$
                        + "httpMethod=%s rpcMethod=%s requestId=%s sessionId=%s remote=%s", //$NON-NLS-1$
                        opId, logContext(requestMethod), logContext(rpcMethod), logContext(requestId),
                        logContext(sessionId), logContext(remoteAddress)), e);
                writeJson(exchange, 500, Map.of("error", "internal_error")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /** The only phase where an expected client disconnect may be downgraded. */
    private void deliverMcpResponse(HttpExchange exchange, byte[] bytes, String opId,
            String requestMethod, String rpcMethod, String requestId, String sessionId,
            String remoteAddress) {
        try {
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        } catch (Exception e) {
            IOException disconnect = McpHttpClientDisconnects.findExpected(e);
            if (disconnect != null) {
                LOG.info("[%s] MCP HTTP client disconnected before response completed: " //$NON-NLS-1$
                        + "httpMethod=%s rpcMethod=%s requestId=%s sessionId=%s remote=%s cause=%s", //$NON-NLS-1$
                        opId, logContext(requestMethod), logContext(rpcMethod), logContext(requestId),
                        logContext(sessionId), logContext(remoteAddress), disconnectSummary(disconnect));
                return;
            }
            LOG.error(String.format("[%s] MCP HTTP response delivery error: " //$NON-NLS-1$
                    + "httpMethod=%s rpcMethod=%s requestId=%s sessionId=%s remote=%s", //$NON-NLS-1$
                    opId, logContext(requestMethod), logContext(rpcMethod), logContext(requestId),
                    logContext(sessionId), logContext(remoteAddress)), e);
        }
    }

    private static String logContext(Object value) {
        String singleLine = (value != null ? String.valueOf(value) : "[null]") //$NON-NLS-1$
                .replace('\r', ' ').replace('\n', ' ');
        return LogSanitizer.redactSecrets(LogSanitizer.truncate(singleLine, LogSanitizer.PATH_MAX_LENGTH));
    }

    private static String disconnectSummary(IOException disconnect) {
        String message = disconnect.getMessage();
        return logContext(disconnect.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private final class AuthorizationMetadataHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) { //$NON-NLS-1$
                writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            writeJson(exchange, 200, oauthService.authorizationServerMetadata());
        }
    }

    private final class ProtectedResourceMetadataHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) { //$NON-NLS-1$
                writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            writeJson(exchange, 200, oauthService.protectedResourceMetadata());
        }
    }

    private final class RegistrationHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) { //$NON-NLS-1$
                writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            try {
                String body = readRequestBody(exchange);
                if (body == null) return;
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = body.isBlank()
                    ? Map.of()
                    : gson.fromJson(body, Map.class);
                OAuthResponse response = oauthService.registerClient(payload != null ? payload : Map.of());
                writeOAuthResponse(exchange, response);
            } catch (JsonSyntaxException e) {
                writeJson(exchange, 400, Map.of( //$NON-NLS-1$
                    "error", "invalid_client_metadata", //$NON-NLS-1$ //$NON-NLS-2$
                    "error_description", "Invalid JSON body")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    private final class AuthorizeHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) { //$NON-NLS-1$
                writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            Map<String, String> query = parseUrlEncoded(exchange.getRequestURI().getRawQuery());
            OAuthResponse response = oauthService.authorize(query);
            writeOAuthResponse(exchange, response);
        }
    }

    private final class TokenHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) { //$NON-NLS-1$
                writeJson(exchange, 405, Map.of("error", "method_not_allowed")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            String body = readRequestBody(exchange);
            if (body == null) return;
            Map<String, String> form = parseUrlEncoded(body);
            OAuthResponse response = oauthService.exchangeToken(form);
            writeOAuthResponse(exchange, response);
        }
    }

    private final class NotFoundHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            writeJson(exchange, 404, Map.of("error", "not_found")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private boolean acceptsSse(HttpExchange exchange) {
        String accept = exchange.getRequestHeaders().getFirst("Accept"); //$NON-NLS-1$
        return accept != null && accept.contains("text/event-stream"); //$NON-NLS-1$
    }

    private boolean hasSupportedProtocolVersion(HttpExchange exchange) {
        String protocolVersion = exchange.getRequestHeaders().getFirst("MCP-Protocol-Version"); //$NON-NLS-1$
        return protocolVersion == null || protocolVersion.isBlank()
            || McpHostRequestRouter.isSupportedProtocolVersion(protocolVersion);
    }

    private void writeUnsupportedProtocolVersion(HttpExchange exchange) throws IOException {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", "unsupported_protocol_version"); //$NON-NLS-1$ //$NON-NLS-2$
        error.put("message", "Unsupported MCP-Protocol-Version"); //$NON-NLS-1$ //$NON-NLS-2$
        error.put("supported", McpHostRequestRouter.supportedProtocolVersions()); //$NON-NLS-1$
        writeJson(exchange, 400, error);
    }

    private void deleteSession(HttpExchange exchange) throws IOException {
        String sessionId = exchange.getRequestHeaders().getFirst("Mcp-Session-Id"); //$NON-NLS-1$
        if (sessionId == null || sessionId.isBlank()) {
            writeJson(exchange, 400, Map.of("error", "missing_session_id")); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        McpHostSession session = sessions.get(sessionId);
        if (session == null) {
            writeJson(exchange, 404, Map.of("error", "session_not_found")); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        synchronized (session) {
            if (!sessions.remove(sessionId, session)) {
                writeJson(exchange, 404, Map.of("error", "session_not_found")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            closeTraceSession(session);
        }
        exchange.sendResponseHeaders(204, -1);
        exchange.close();
    }

    private synchronized void startSessionCleanup() {
        if (sessionCleanupExecutor != null) {
            return;
        }
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "mcp-session-cleanup"); //$NON-NLS-1$
            thread.setDaemon(true);
            return thread;
        };
        sessionCleanupExecutor = Executors.newSingleThreadScheduledExecutor(threadFactory);
        long intervalMillis = Math.max(10L, sessionIdleTimeout.toMillis() / 2L);
        sessionCleanupExecutor.scheduleWithFixedDelay(this::cleanupInactiveSessions,
                intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    private synchronized void stopSessionCleanup() {
        if (sessionCleanupExecutor != null) {
            sessionCleanupExecutor.shutdownNow();
            sessionCleanupExecutor = null;
        }
    }

    void cleanupInactiveSessions() {
        Instant cutoff = clock.instant().minus(sessionIdleTimeout);
        for (Map.Entry<String, McpHostSession> entry : sessions.entrySet()) {
            McpHostSession session = entry.getValue();
            Instant observedActivity = session.getLastActivityAt();
            long observedActivityVersion = session.getActivityVersion();
            if (observedActivity.isAfter(cutoff)) {
                continue;
            }
            synchronized (session) {
                // A touch after this pass observed the session wins over expiry.
                if (observedActivityVersion == session.getActivityVersion()
                        && observedActivity.equals(session.getLastActivityAt())
                        && sessions.remove(entry.getKey(), session)) {
                    closeTraceSession(session);
                }
            }
        }
        for (Map.Entry<String, WorkerMcpSession> entry : workerSessions.entrySet()) {
            McpHostSession session = entry.getValue().session();
            Instant observedActivity = session.getLastActivityAt();
            long observedActivityVersion = session.getActivityVersion();
            if (observedActivity.isAfter(cutoff)) {
                continue;
            }
            synchronized (session) {
                if (observedActivityVersion == session.getActivityVersion()
                        && observedActivity.equals(session.getLastActivityAt())) {
                    workerSessions.remove(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    private McpHostSession createSession(String sessionId, HttpExchange exchange) {
        McpHostSession session = new McpHostSession(sessionId, clock);
        session.setTransport("http"); //$NON-NLS-1$
        session.setRemoteAddress(exchange != null && exchange.getRemoteAddress() != null
                ? String.valueOf(exchange.getRemoteAddress())
                : null);
        session.setLastRequestPath(exchange != null && exchange.getRequestURI() != null
                ? exchange.getRequestURI().getPath()
                : null);
        AgentTraceSession traceSession = AgentTraceSession.startMcpSession(
                session.getSessionId(),
                session.getTransport(),
                session.getRemoteAddress(),
                session.getLastRequestPath());
        session.setTraceSession(traceSession);
        if (traceSession != null) {
            Map<String, Object> payload = new HashMap<>();
            payload.put("transport", session.getTransport()); //$NON-NLS-1$
            payload.put("remote_address", session.getRemoteAddress()); //$NON-NLS-1$
            payload.put("request_path", session.getLastRequestPath()); //$NON-NLS-1$
            traceSession.writeMcpEvent(TraceEventType.MCP_SESSION_CREATED, null, payload);
        }
        return session;
    }

    /**
     * Registers a newly generated session before accepting work for it. UUID
     * collisions are vanishingly unlikely, but an instance that loses a
     * putIfAbsent race is closed before a new id is tried.
     */
    private McpHostSession createAndRegisterSession(HttpExchange exchange) {
        while (true) {
            McpHostSession session = createSession(null, exchange);
            if (sessions.putIfAbsent(session.getSessionId(), session) == null) {
                return session;
            }
            closeTraceSession(session);
        }
    }

    private void updateSessionRequestMetadata(McpHostSession session, HttpExchange exchange) {
        if (session == null || exchange == null) {
            return;
        }
        session.setLastRequestPath(exchange.getRequestURI() != null ? exchange.getRequestURI().getPath() : null);
        session.setRemoteAddress(exchange.getRemoteAddress() != null ? String.valueOf(exchange.getRemoteAddress()) : null);
        session.touch();
        session.incrementRequestCount();
    }

    private void closeTraceSession(McpHostSession session) {
        if (session == null || session.getTraceSession() == null) {
            return;
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("request_count", Long.valueOf(session.getRequestCount())); //$NON-NLS-1$
        payload.put("client_name", session.getClientName()); //$NON-NLS-1$
        payload.put("client_version", session.getClientVersion()); //$NON-NLS-1$
        session.getTraceSession().writeMcpEvent(TraceEventType.MCP_SESSION_CLOSED, null, payload);
        session.getTraceSession().markCompleted("STOPPED", null); //$NON-NLS-1$
    }

    private boolean isAuthorized(HttpExchange exchange) {
        switch (authMode) {
            case NONE:
                if (isLoopback(exchange)) {
                    return true;
                }
                LOG.warn("Anonymous MCP request rejected for non-local address"); //$NON-NLS-1$
                return false;
            case BEARER_ONLY:
                return oauthService.isStaticBearerAuthorized(exchange.getRequestHeaders());
            case OAUTH_ONLY:
                return oauthService.isAuthorized(exchange.getRequestHeaders());
            case OAUTH_OR_BEARER:
            default:
                return oauthService.isAuthorized(exchange.getRequestHeaders());
        }
    }

    private void writeUnauthorized(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("WWW-Authenticate", oauthService.buildWwwAuthenticateHeader()); //$NON-NLS-1$
        writeJson(exchange, 401, Map.of( //$NON-NLS-1$
            "error", "unauthorized", //$NON-NLS-1$ //$NON-NLS-2$
            "error_description", "Bearer token is missing, invalid or expired")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean isLoopback(HttpExchange exchange) {
        try {
            var address = exchange.getRemoteAddress();
            if (address == null || address.getAddress() == null) {
                return false;
            }
            return address.getAddress().isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    private void writeSseReady(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.getResponseHeaders().add("Cache-Control", "no-cache"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.getResponseHeaders().add("Connection", "keep-alive"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.getResponseHeaders().add("X-Accel-Buffering", "no"); //$NON-NLS-1$ //$NON-NLS-2$
        // Use chunked encoding to keep the SSE stream open.
        exchange.sendResponseHeaders(200, 0);

        OutputStream os = exchange.getResponseBody();
        Thread heartbeat = new Thread(() -> {
            try {
                writeSseEvent(os, "ready", "{\"status\":\"ok\"}"); //$NON-NLS-1$ //$NON-NLS-2$
                while (running) {
                    Thread.sleep(15000);
                    writeSseEvent(os, "ping", "{\"status\":\"ok\"}"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            } catch (IOException e) {
                // Client disconnected or stream closed.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                try {
                    os.close();
                } catch (IOException e) {
                    // Ignore close failures.
                }
                exchange.close();
                sseStreams.remove(Thread.currentThread());
            }
        }, "mcp-sse-heartbeat"); //$NON-NLS-1$
        heartbeat.setDaemon(true);
        synchronized (this) {
            if (!running) {
                exchange.close();
                return;
            }
            sseStreams.put(heartbeat, exchange);
            heartbeat.start();
        }
    }

    private void writeSseEvent(OutputStream os, String event, String json) throws IOException {
        String payload = "event: " + event + "\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "data: " + json + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
        os.write(payload.getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    private Map<String, String> parseUrlEncoded(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        String[] pairs = raw.split("&"); //$NON-NLS-1$
        for (String pair : pairs) {
            if (pair.isBlank()) {
                continue;
            }
            int separator = pair.indexOf('=');
            String rawKey = separator >= 0 ? pair.substring(0, separator) : pair;
            String rawValue = separator >= 0 ? pair.substring(separator + 1) : ""; //$NON-NLS-1$
            String key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            String value = URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
            out.put(key, value);
        }
        return out;
    }

    private void writeOAuthResponse(HttpExchange exchange, OAuthResponse response) throws IOException {
        if (response.isRedirect()) {
            exchange.getResponseHeaders().add("Location", response.getRedirectLocation()); //$NON-NLS-1$
            exchange.getResponseHeaders().add("Cache-Control", "no-store"); //$NON-NLS-1$ //$NON-NLS-2$
            exchange.getResponseHeaders().add("Pragma", "no-cache"); //$NON-NLS-1$ //$NON-NLS-2$
            exchange.sendResponseHeaders(response.getStatusCode(), -1);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().add("Cache-Control", "no-store"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.getResponseHeaders().add("Pragma", "no-cache"); //$NON-NLS-1$ //$NON-NLS-2$
        writeJson(exchange, response.getStatusCode(), response.getJsonBody() != null ? response.getJsonBody() : Map.of());
    }

    private void writeJson(HttpExchange exchange, int status, Object payload) throws IOException {
        writeJson(exchange, status, payload, gson);
    }

    private String encodeMcpResponse(McpMessage response) {
        JsonObject envelope = gson.toJsonTree(response).getAsJsonObject();
        if (response.getResult() instanceof Map<?, ?> result && result.get("structuredContent") != null) {
            envelope.getAsJsonObject("result").add("structuredContent",
                    workerGson.toJsonTree(result.get("structuredContent")));
        }
        return workerGson.toJson(envelope);
    }

    private void writeJson(HttpExchange exchange, int status, Object payload, Gson codec) throws IOException {
        byte[] bytes = codec.toJson(payload).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void writeText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}

package com.codepilot1c.core.mcp.host.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.agent.worker.WorkerExternalSessions;
import com.codepilot1c.core.agent.worker.WorkerExternalSessions.Attempt;
import com.codepilot1c.core.agent.worker.WorkerExternalSessions.ProtocolException;
import com.codepilot1c.core.mcp.host.McpHostConfig;
import com.codepilot1c.core.mcp.host.McpHostRequestRouter;
import com.codepilot1c.core.mcp.host.llm.McpHostLlmBroker;
import com.codepilot1c.core.mcp.host.session.McpHostSession;
import com.codepilot1c.core.mcp.model.McpMessage;
import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentRequest;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.codepilot1c.runtime.agent.ToolRuntime;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;

/** Wire and authorization contracts for the isolated external-worker MCP facade. */
public class WorkerMcpTransportTest {
    private static final String JOB = "11111111-1111-4111-8111-111111111111";
    private static final String OTHER_JOB = "33333333-3333-4333-8333-333333333333";
    private static final String SPEC = "1".repeat(64);
    private static final String GLOBAL_TOKEN = "global-transport-fixture-token";
    private static final String PROTOCOL = "2025-11-25";
    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-11-25\"}}";
    private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}";
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void bindsActualPortAndReturnsOnlyServiceToolsWithoutGlobalRouting() throws Exception {
        try (Fixture fixture = fixture()) {
            assertEquals(fixture.transport.getBoundPort(), fixture.registry.requireEndpoint().getPort());
            assertEquals("127.0.0.1", fixture.registry.requireEndpoint().getHost());
            HttpResponse<String> initialized = fixture.initialize();
            assertEquals(200, initialized.statusCode());
            assertEquals(PROTOCOL, json(initialized.body()).getAsJsonObject("result")
                    .get("protocolVersion").getAsString());
            JsonObject listed = json(fixture.worker(TOOLS_LIST).body()).getAsJsonObject("result");
            assertEquals(WorkerExternalSessions.serviceTools(), listed.getAsJsonArray("tools"));
            assertEquals(3, listed.getAsJsonArray("tools").size());
            assertEquals(0, fixture.globalRoutes.get());
            assertTrue(fixture.transport.getSessionsSnapshot().isEmpty());
        }
    }

    @Test
    public void catalogIsSingleExactTextBlockWithVerifiableDigest() throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.initialize();
            JsonObject result = serviceResult(fixture.worker(call("worker_catalog", identity())));
            assertFalse(result.get("isError").getAsBoolean());
            JsonArray content = result.getAsJsonArray("content");
            assertEquals(1, content.size());
            assertEquals("text", content.get(0).getAsJsonObject().get("type").getAsString());
            JsonObject envelope = textPayload(result);
            String catalog = envelope.get("catalog_json").getAsString();
            assertEquals(sha256(catalog), envelope.get("catalog_sha256").getAsString());
            assertTrue(catalog.contains("Fixture.bsl"));
            assertEquals("Use assigned tools. Кириллица <>&", json(catalog).getAsJsonArray("prepared_messages")
                    .get(0).getAsJsonObject().get("content").getAsString());
            assertEquals(0, fixture.globalRoutes.get());
        }
    }

    @Test
    public void requiresCurrentLeaseCapabilityAndExactPath() throws Exception {
        try (Fixture fixture = fixture()) {
            assertAuthRejected(fixture.send(fixture.attempt.endpoint(), INITIALIZE, "wrong", Map.of()));
            assertAuthRejected(fixture.send(fixture.attempt.endpoint(), INITIALIZE, GLOBAL_TOKEN, Map.of()));
            String path = fixture.attempt.endpoint().getRawPath();
            assertAuthRejected(fixture.send(fixture.uri(path.replace(JOB, OTHER_JOB)), INITIALIZE,
                    fixture.attempt.capability(), Map.of()));
            for (String suffix : List.of("/", "/extra", "?extra=1")) {
                assertEquals(404, fixture.send(fixture.uri(path + suffix), INITIALIZE,
                        fixture.attempt.capability(), Map.of()).statusCode());
            }
            assertEquals(0, fixture.tools.executions.get());
            assertEquals(0, fixture.globalRoutes.get());
        }
    }

    @Test
    public void rejectsNonLoopbackPeerAndForeignOriginBeforeDispatch() throws Exception {
        try (Fixture fixture = fixture()) {
            MemoryExchange remote = new MemoryExchange(fixture.attempt.endpoint(), INITIALIZE,
                    fixture.attempt.capability(), "192.0.2.42");
            fixture.transport.createWorkerMcpHandler().handle(remote);
            assertEquals(403, remote.status);
            assertTrue(remote.closed);
            assertEquals(403, fixture.send(fixture.attempt.endpoint(), INITIALIZE,
                    fixture.attempt.capability(), Map.of("Origin", "http://attacker.example")).statusCode());
            assertEquals(200, fixture.send(fixture.attempt.endpoint(), INITIALIZE,
                    fixture.attempt.capability(), Map.of("Origin", "http://localhost:3000")).statusCode());
            assertEquals(0, fixture.tools.executions.get());
        }
    }

    @Test
    public void pinsSessionToLeaseAndKeepsGlobalSessionsIndependent() throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.initialize();
            Attempt other = fixture.open(OTHER_JOB);
            assertEquals(404, fixture.send(other.endpoint(), PING, other.capability(),
                    fixture.sessionHeaders()).statusCode());
            HttpResponse<String> global = fixture.send(fixture.uri("/mcp"), INITIALIZE, GLOBAL_TOKEN, Map.of());
            assertEquals(200, global.statusCode());
            String globalSession = global.headers().firstValue("Mcp-Session-Id").orElseThrow();
            assertEquals(404, fixture.send(fixture.attempt.endpoint(), PING, fixture.attempt.capability(),
                    Map.of("Mcp-Session-Id", globalSession, "MCP-Protocol-Version", PROTOCOL)).statusCode());
            assertEquals(404, fixture.send(fixture.uri("/mcp"), PING, GLOBAL_TOKEN,
                    fixture.sessionHeaders()).statusCode());
            assertEquals(200, fixture.worker(PING).statusCode());
            assertEquals(1, fixture.globalRoutes.get());
        }
    }

    @Test
    public void requiresInitializeAndPinsNegotiatedProtocolOnLaterRequests() throws Exception {
        try (Fixture fixture = fixture()) {
            assertEquals(400, fixture.worker(PING).statusCode());
            assertEquals(400, fixture.send(fixture.attempt.endpoint(), INITIALIZE, fixture.attempt.capability(),
                    Map.of("MCP-Protocol-Version", "1999-01-01")).statusCode());
            fixture.initialize();
            assertEquals(400, fixture.send(fixture.attempt.endpoint(), PING, fixture.attempt.capability(),
                    Map.of("Mcp-Session-Id", fixture.sessionId)).statusCode());
            assertEquals(400, fixture.send(fixture.attempt.endpoint(), PING, fixture.attempt.capability(),
                    Map.of("Mcp-Session-Id", fixture.sessionId,
                            "MCP-Protocol-Version", "2025-06-18")).statusCode());
            assertEquals(200, fixture.worker(PING).statusCode());
        }
    }

    @Test
    public void notificationsReturnEmpty202AndCannotDispatchTools() throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.initialize();
            HttpResponse<String> response = fixture.worker(
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            assertEquals(202, response.statusCode());
            assertEquals("", response.body());
            JsonObject notification = json(call("worker_call", dispatch(fixture, "notify", 1)));
            notification.remove("id");
            assertEquals(202, fixture.worker(GSON.toJson(notification)).statusCode());
            assertEquals(0, fixture.tools.executions.get());
        }
    }

    @Test
    public void handlesParseUnknownMethodAndInvalidParamsAsRpcErrors() throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.initialize();
            JsonObject parseError = json(fixture.worker("{").body());
            assertEquals(-32700, parseError.getAsJsonObject("error").get("code").getAsInt());
            assertTrue(parseError.has("id"));
            assertTrue(parseError.get("id").isJsonNull());
            assertEquals(-32601, json(fixture.worker(
                    "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"resources/list\"}")
                    .body()).getAsJsonObject("error").get("code").getAsInt());
            assertEquals(-32602, json(fixture.worker(
                    "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":[]}")
                    .body()).getAsJsonObject("error").get("code").getAsInt());
            assertEquals(-32602, json(fixture.worker(call("global_tool", new JsonObject()))
                    .body()).getAsJsonObject("error").get("code").getAsInt());
            assertEquals(0, fixture.tools.executions.get());
        }
    }

    @Test
    public void serviceFailureUsesMcpIsErrorAndHttp200() throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.initialize();
            JsonObject invalid = identity();
            invalid.addProperty("specification_sha256", "2".repeat(64));
            HttpResponse<String> response = fixture.worker(call("worker_catalog", invalid));
            JsonObject result = serviceResult(response);
            assertTrue(result.get("isError").getAsBoolean());
            JsonObject failure = textPayload(result);
            assertFalse(failure.get("ok").getAsBoolean());
            assertNotNull(failure.get("code"));
            assertNotNull(failure.get("message"));
            assertNotNull(failure.get("data"));
            assertEquals(0, fixture.tools.executions.get());
        }
    }

    @Test
    public void ordinaryToolFailureRemainsSuccessfulServiceCallAndContinues() throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.tools.result.set(CompletableFuture.completedFuture(
                    ToolExecutionResult.failure("EXPECTED_FAILURE", "Fixture failure Кириллица <>&")));
            fixture.initialize();
            JsonObject settled = fixture.settle("first", 1);
            assertFalse(settled.getAsJsonObject("tool_result").get("ok").getAsBoolean());
            assertTrue(settled.getAsJsonObject("tool_result").has("data"));
            assertTrue(settled.getAsJsonObject("tool_result").get("data").isJsonNull());
            assertEquals("CONTINUE", settled.get("disposition").getAsString());
            assertEquals(sha256(settled.get("model_result_text").getAsString()),
                    settled.get("result_sha256").getAsString());
            assertEquals("Fixture failure Кириллица <>&", json(settled.get("model_result_text").getAsString())
                    .get("message").getAsString());
            assertEquals("SETTLED", fixture.settle("second", 2).get("state").getAsString());
            assertEquals(2, fixture.tools.executions.get());
        }
    }

    @Test
    public void finalizeAcknowledgesBeforeActiveToolSettles() throws Exception {
        try (Fixture fixture = fixture()) {
            CompletableFuture<ToolExecutionResult> active = new CompletableFuture<>();
            fixture.tools.result.set(active);
            fixture.initialize();
            try {
                assertFalse(serviceResult(fixture.worker(call("worker_call", dispatch(fixture, "active", 1))))
                        .get("isError").getAsBoolean());
                long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                while (fixture.tools.executions.get() == 0 && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                }
                assertEquals(1, fixture.tools.executions.get());
                JsonObject arguments = new JsonObject();
                arguments.addProperty("protocol_version", 1);
                arguments.addProperty("catalog_sha256", fixture.attempt.catalogSha256());
                arguments.addProperty("finalization_id", "final-1");
                arguments.addProperty("candidate_status", "COMPLETED");
                arguments.addProperty("candidate_text", "fixture");
                JsonObject receipt = new JsonObject();
                receipt.addProperty("termination_reason", "model_final");
                arguments.add("execution_receipt", receipt);
                arguments.add("accounting_receipt", new JsonObject());
                JsonObject result = serviceResult(fixture.worker(call("worker_finalize", arguments)));
                assertFalse(result.get("isError").getAsBoolean());
                assertEquals("ACKNOWLEDGED", textPayload(result).get("state").getAsString());
                assertFalse(active.isDone());
            } finally {
                active.complete(ToolExecutionResult.success(new JsonObject()));
            }
        }
    }

    @Test
    public void jobTokenCannotAuthorizeGlobalMcpLlmOrRemoteApiLogin() throws Exception {
        try (Fixture fixture = fixture()) {
            String token = fixture.attempt.capability();
            assertEquals(401, fixture.send(fixture.uri("/mcp"), INITIALIZE, token, Map.of()).statusCode());
            assertEquals(401, fixture.send(fixture.uri("/llm/v1/chat"), "{}", token, Map.of()).statusCode());
            assertEquals(401, fixture.send(fixture.uri("/remote/api/bootstrap"), "{}", token,
                    Map.of()).statusCode());
            JsonObject login = new JsonObject();
            login.addProperty("token", token);
            HttpResponse<String> rejected = fixture.send(fixture.uri("/remote/api/auth/login"),
                    GSON.toJson(login), token, Map.of());
            assertEquals(403, rejected.statusCode());
            assertTrue(rejected.headers().allValues("Set-Cookie").isEmpty());
            assertEquals(0, fixture.globalRoutes.get());
            assertEquals(0, fixture.tools.executions.get());
        }
    }

    @Test
    public void revokedRegistryRejectsExistingSessionBeforeDispatch() throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.initialize();
            fixture.registry.revoke("fixture shutdown");
            assertAuthRejected(fixture.worker(call("worker_call", dispatch(fixture, "after-revoke", 1))));
            assertEquals(0, fixture.tools.executions.get());
        }
    }

    @Test
    public void anonymousHostKeepsGlobalMcpAndRejectsExternalStart() throws Exception {
        WorkerExternalSessions registry = new WorkerExternalSessions();
        try (McpHostHttpTransport transport = transport(McpHostConfig.AuthMode.NONE, registry, Clock.systemUTC(),
                new AtomicInteger())) {
            transport.start();
            try {
                registry.requireEndpoint();
                fail("Anonymous host must reject external start");
            } catch (ProtocolException expected) {
                assertEquals("EXTERNAL_WORKER_AUTH_REQUIRED", expected.code());
            }
            HttpResponse<String> global = send(URI.create("http://127.0.0.1:" + transport.getBoundPort() + "/mcp"),
                    INITIALIZE, "", Map.of());
            assertEquals(200, global.statusCode());
        }
    }

    @Test
    public void legacyConstructorLeavesWorkerFacadeOff() throws Exception {
        AtomicInteger routes = new AtomicInteger();
        try (McpHostHttpTransport transport = new McpHostHttpTransport("127.0.0.1", 0,
                new McpHostOAuthService("127.0.0.1", 0, GLOBAL_TOKEN), router(routes),
                McpHostConfig.AuthMode.BEARER_ONLY, Duration.ofMinutes(1), new McpHostLlmBroker(true))) {
            transport.start();
            URI base = URI.create("http://127.0.0.1:" + transport.getBoundPort());
            assertEquals(404, send(base.resolve("/worker/" + JOB + "/lease/mcp"), INITIALIZE,
                    GLOBAL_TOKEN, Map.of()).statusCode());
            assertEquals(200, send(base.resolve("/mcp"), INITIALIZE, GLOBAL_TOKEN, Map.of()).statusCode());
            assertEquals(1, routes.get());
        }
    }

    @Test
    public void failedStartRevokesRegistryAndReleasesListener() throws Exception {
        WorkerExternalSessions registry = new WorkerExternalSessions();
        registry.bindEndpoint(URI.create("http://127.0.0.1:8766"), McpHostConfig.AuthMode.BEARER_ONLY);
        try (McpHostHttpTransport transport = transport(McpHostConfig.AuthMode.BEARER_ONLY, registry,
                Clock.systemUTC(), new AtomicInteger())) {
            try {
                transport.start();
                fail("A registry already bound to another listener must refuse rebinding");
            } catch (IllegalStateException expected) {
                assertFalse(transport.isRunning());
                assertEquals(-1, transport.getBoundPort());
            }
            try {
                registry.requireEndpoint();
                fail("Failed transport start must revoke its registry");
            } catch (ProtocolException expected) {
                assertNotNull(expected.code());
            }
        }
    }

    @Test
    public void repeatedStopOfOldTransportCannotRevokeNewRegistry() throws Exception {
        try (Fixture old = fixture(); Fixture current = fixture()) {
            old.transport.stop();
            old.transport.stop();
            assertEquals(200, current.initialize().statusCode());
            assertEquals(200, current.worker(PING).statusCode());
            assertEquals(current.transport.getBoundPort(), current.registry.requireEndpoint().getPort());
        }
    }

    @Test
    public void enforcesSharedRequestLimitAndClosesExchange() throws Exception {
        try (Fixture fixture = fixture()) {
            MemoryExchange exchange = new MemoryExchange(fixture.attempt.endpoint(), "",
                    fixture.attempt.capability(), "127.0.0.1");
            exchange.requestHeaders.add("Content-Length", String.valueOf(McpHostHttpTransport.MAX_REQUEST_BYTES + 1));
            fixture.transport.createWorkerMcpHandler().handle(exchange);
            assertEquals(413, exchange.status);
            assertTrue(exchange.closed);
            assertEquals(0, fixture.tools.executions.get());
        }
    }

    @Test
    public void workerSessionExpiresAtIdleTtl() throws Exception {
        MutableClock clock = new MutableClock();
        try (Fixture fixture = new Fixture(clock)) {
            fixture.initialize();
            clock.instant.set(clock.instant().plusSeconds(60));
            fixture.transport.cleanupInactiveSessions();
            assertEquals(404, fixture.worker(PING).statusCode());
        }
    }

    private Fixture fixture() throws Exception {
        return new Fixture(Clock.systemUTC());
    }

    private final class Fixture implements AutoCloseable {
        final WorkerExternalSessions registry = new WorkerExternalSessions();
        final AtomicInteger globalRoutes = new AtomicInteger();
        final FakeTools tools = new FakeTools();
        final McpHostHttpTransport transport;
        final Attempt attempt;
        String sessionId;

        Fixture(Clock clock) throws Exception {
            transport = transport(McpHostConfig.AuthMode.BEARER_ONLY, registry, clock, globalRoutes);
            transport.start();
            try {
                attempt = open(JOB);
            } catch (Exception | Error failure) {
                transport.stop();
                throw failure;
            }
        }

        Attempt open(String job) throws Exception {
            Path journal = temporary.newFolder().toPath();
            AgentRequest request = new AgentRequest("transport-fixture", List.of(
                    new AgentMessage.Text(AgentMessage.Role.SYSTEM, "Use assigned tools. Кириллица <>&"),
                    new AgentMessage.Text(AgentMessage.Role.USER, "Read Fixture.bsl.")));
            return registry.openAttempt(job, 1, SPEC, request, tools, journal,
                    System.currentTimeMillis() + 60000L, System.nanoTime() + Duration.ofSeconds(60).toNanos(),
                    4, 60000L, new CancellationSource(), () -> { });
        }

        HttpResponse<String> initialize() throws Exception {
            HttpResponse<String> response = send(attempt.endpoint(), INITIALIZE, attempt.capability(), Map.of());
            sessionId = response.headers().firstValue("Mcp-Session-Id").orElseThrow();
            return response;
        }

        HttpResponse<String> worker(String body) throws Exception {
            return send(attempt.endpoint(), body, attempt.capability(), sessionHeaders());
        }

        Map<String, String> sessionHeaders() {
            return sessionId == null ? Map.of()
                    : Map.of("Mcp-Session-Id", sessionId, "MCP-Protocol-Version", PROTOCOL);
        }

        HttpResponse<String> send(URI uri, String body, String token, Map<String, String> headers) throws Exception {
            return WorkerMcpTransportTest.send(uri, body, token, headers);
        }

        URI uri(String path) {
            return URI.create("http://127.0.0.1:" + transport.getBoundPort() + path);
        }

        JsonObject settle(String callId, int sequence) throws Exception {
            JsonObject result = serviceResult(worker(call("worker_call", dispatch(this, callId, sequence))));
            assertFalse(result.get("isError").getAsBoolean());
            JsonObject payload = textPayload(result);
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (!"SETTLED".equals(payload.get("state").getAsString()) && System.nanoTime() < deadline) {
                Thread.sleep(5);
                JsonObject arguments = new JsonObject();
                arguments.addProperty("protocol_version", 1);
                arguments.addProperty("action", "result");
                arguments.addProperty("call_id", callId);
                result = serviceResult(worker(call("worker_call", arguments)));
                assertFalse(result.get("isError").getAsBoolean());
                payload = textPayload(result);
            }
            assertEquals("SETTLED", payload.get("state").getAsString());
            return payload;
        }

        @Override
        public void close() throws Exception {
            transport.stop();
            tools.result.get().complete(ToolExecutionResult.success(new JsonObject()));
            attempt.settled().get(5, TimeUnit.SECONDS);
        }
    }

    private static McpHostHttpTransport transport(McpHostConfig.AuthMode mode, WorkerExternalSessions registry,
            Clock clock, AtomicInteger routes) {
        return new McpHostHttpTransport("127.0.0.1", 0,
                new McpHostOAuthService("127.0.0.1", 0, GLOBAL_TOKEN), router(routes), mode,
                Duration.ofMinutes(1), clock, new McpHostLlmBroker(true), registry);
    }

    private static McpHostRequestRouter router(AtomicInteger routes) {
        return new McpHostRequestRouter(null, List.of(), null, McpHostConfig.MutationPolicy.ALLOW) {
            @Override
            public McpMessage route(McpMessage request, McpHostSession session) {
                routes.incrementAndGet();
                McpMessage result = new McpMessage();
                result.setRawId(request.getRawId());
                result.setResult(Map.of());
                return result;
            }
        };
    }

    private static final class FakeTools implements ToolRuntime {
        final AtomicInteger executions = new AtomicInteger();
        final AtomicReference<CompletableFuture<ToolExecutionResult>> result = new AtomicReference<>(
                CompletableFuture.completedFuture(ToolExecutionResult.success(new JsonObject())));

        @Override
        public List<ToolDefinition> tools() {
            return List.of(new ToolDefinition("read_file", "Read fixture file",
                    json("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}")));
        }

        @Override
        public CompletionStage<ToolExecutionResult> execute(String name, JsonObject arguments,
                CancellationToken cancellation) {
            executions.incrementAndGet();
            return result.get();
        }
    }

    private static JsonObject identity() {
        JsonObject result = new JsonObject();
        result.addProperty("protocol_version", 1);
        result.addProperty("job_id", JOB);
        result.addProperty("attempt", 1);
        result.addProperty("specification_sha256", SPEC);
        return result;
    }

    private static JsonObject dispatch(Fixture fixture, String callId, int sequence) {
        JsonObject result = new JsonObject();
        result.addProperty("protocol_version", 1);
        result.addProperty("action", "dispatch");
        result.addProperty("catalog_sha256", fixture.attempt.catalogSha256());
        result.addProperty("call_id", callId);
        result.addProperty("call_sequence", sequence);
        result.addProperty("tool", "read_file");
        result.add("arguments", new JsonObject());
        return result;
    }

    private static String call(String name, JsonObject arguments) {
        JsonObject request = json("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\"}");
        JsonObject params = new JsonObject();
        params.addProperty("name", name);
        params.add("arguments", arguments);
        request.add("params", params);
        return GSON.toJson(request);
    }

    private static JsonObject serviceResult(HttpResponse<String> response) {
        assertEquals(200, response.statusCode());
        JsonObject envelope = json(response.body());
        assertFalse(envelope.has("error"));
        return envelope.getAsJsonObject("result");
    }

    private static JsonObject textPayload(JsonObject result) {
        return json(result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());
    }

    private static JsonObject json(String value) {
        return JsonParser.parseString(value).getAsJsonObject();
    }

    private static String sha256(String value) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static void assertAuthRejected(HttpResponse<String> response) {
        assertTrue("Expected authentication/lease refusal, got " + response.statusCode(),
                List.of(401, 403, 404).contains(response.statusCode()));
    }

    private static HttpResponse<String> send(URI uri, String body, String token,
            Map<String, String> headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                .header("Accept", "application/json").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (!token.isEmpty()) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static final class MutableClock extends Clock {
        final AtomicReference<Instant> instant = new AtomicReference<>(Instant.now());

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant.get(); }
    }

    private static final class MemoryExchange extends HttpExchange {
        final Headers requestHeaders = new Headers();
        final Headers responseHeaders = new Headers();
        final ByteArrayOutputStream response = new ByteArrayOutputStream();
        final URI uri;
        final InputStream request;
        final InetSocketAddress remote;
        int status;
        boolean closed;

        MemoryExchange(URI uri, String body, String token, String peer) throws Exception {
            this.uri = uri;
            this.request = new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
            this.remote = new InetSocketAddress(InetAddress.getByName(peer), 12345);
            requestHeaders.add("Authorization", "Bearer " + token);
        }

        @Override public Headers getRequestHeaders() { return requestHeaders; }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return uri; }
        @Override public String getRequestMethod() { return "POST"; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { closed = true; }
        @Override public InputStream getRequestBody() { return request; }
        @Override public OutputStream getResponseBody() { return response; }
        @Override public void sendResponseHeaders(int code, long length) { status = code; }
        @Override public InetSocketAddress getRemoteAddress() { return remote; }
        @Override public int getResponseCode() { return status; }
        @Override public InetSocketAddress getLocalAddress() { return new InetSocketAddress("127.0.0.1", 8766); }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) { }
        @Override public void setStreams(InputStream input, OutputStream output) { }
        @Override public HttpPrincipal getPrincipal() { return null; }
    }
}

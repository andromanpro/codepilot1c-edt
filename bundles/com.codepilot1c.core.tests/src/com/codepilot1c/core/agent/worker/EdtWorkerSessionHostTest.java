/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import com.codepilot1c.core.provider.config.LlmProviderConfig;
import com.codepilot1c.core.provider.config.ProviderType;

public class EdtWorkerSessionHostTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void toolOnlySessionNeedsNoProviderManifestOrModel() throws Exception {
        EmbeddedWorkerBackendTest.Fixture fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        JsonObject specification = fixture.spec("tools-only");
        PreparedWorkerTask task = new PreparedWorkerTask(specification);
        Path absentProviders = temporary.getRoot().toPath().resolve("absent-providers");
        EdtWorkerSessionHost host = new EdtWorkerSessionHost(absentProviders, ignored -> fixture.project,
                fixture.available::get, direct());
        ScopedWorkerToolRuntime runtime = host.openTools("tools-only", specification, task, ignored -> { },
                com.codepilot1c.core.edt.development.SourceReceipt.Control.none("test"));
        assertEquals(task.tools(), runtime.tools().stream().map(com.codepilot1c.runtime.agent.ToolDefinition::name)
                .collect(java.util.stream.Collectors.toSet()));
        assertEquals(0, fixture.dispatches.get());
        assertFalse(Files.exists(absentProviders));
    }

    @Test public void preparedRequestPreservesTheExistingSystemUserAndClarificationText() throws Exception {
        EmbeddedWorkerBackendTest.Fixture fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        JsonObject specification = fixture.spec("prepared-request");
        PreparedWorkerTask task = new PreparedWorkerTask(specification);
        String expected = "Follow the architect assignment and its configuration, BSP, rules and acceptance criteria."
                + " Use only assigned tools and files. File tools use workspace-relative project paths."
                + " The host applies an architect-approved allow_supported_object_edit only to assigned writable files."
                + " Ask the architect before dependent changes if information is missing, sources conflict,"
                + " or the implementation would compromise the approved architecture."
                + " WORKER_CONTEXT_CHANGED requires an architect question before dependent actions."
                + " With an assigned delivery policy, call its assigned native delivery tool with an empty object after edits"
                + " and before tests. The host fixes its target and records a fresh delivery pin."
                + " WORKER_DELIVERY_REQUIRED means the current changes need this delivery first."
                + " Context source versions are architect assertions backed by file hashes."
                + " Check their meaning against the cited content and report contradictions."
                + " A successful tool call alone does not prove acceptance.\n" + task.context();
        var request = task.request("same-operation", specification);
        assertEquals("same-operation", request.operationId());
        var system = (com.codepilot1c.runtime.agent.AgentMessage.Text) request.messages().get(0);
        var user = (com.codepilot1c.runtime.agent.AgentMessage.Text) request.messages().get(1);
        assertEquals(com.codepilot1c.runtime.agent.AgentMessage.Role.SYSTEM, system.role());
        assertEquals(expected, system.content());
        assertEquals(com.codepilot1c.runtime.agent.AgentMessage.Role.USER, user.role());
        assertEquals(specification.get("task").getAsString(), user.content());
        specification.add("architect_question", JsonParser.parseString("{\"question\":\"Confirm\"}"));
        specification.add("architect_clarification", JsonParser.parseString("{\"message\":\"Approved\"}"));
        var continued = (com.codepilot1c.runtime.agent.AgentMessage.Text) task.request("continued", specification).messages().get(1);
        assertEquals(specification.get("task").getAsString() + "\nPrevious architect question\n"
                + specification.get("architect_question") + "\nRecorded architect reply\nApproved", continued.content());
    }

    @Test public void nativeAcceptancePreservesHostEvidenceForANewAssignedFile() throws Exception {
        EmbeddedWorkerBackendTest.Fixture fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        JsonObject specification = fixture.spec("new-assigned-file");
        JsonObject assignment = specification.getAsJsonObject("assignment");
        assignment.getAsJsonArray("write_files").add("Code.md");
        specification.getAsJsonArray("allowed_tools").add("run_yaxunit_tests");
        JsonObject pin = new JsonObject();
        pin.addProperty("target_binding", "a".repeat(64));
        pin.addProperty("generation_id", "generation-one");
        pin.addProperty("source_sha256", "b".repeat(64));
        assignment.add("expected_delivery", pin);
        PreparedWorkerTask dispatched = new PreparedWorkerTask(specification);
        WorkerTestEvidence evidence = new WorkerTestEvidence(dispatched, "LogicalProject");
        Files.writeString(fixture.root.resolve("Code.md"), "Approved output");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(specification));
        JsonObject result = new JsonObject();
        result.add("verification", evidence.snapshot());
        EdtWorkerSessionHost host = new EdtWorkerSessionHost(temporary.newFolder().toPath(), ignored -> null,
                fixture.available::get, direct());
        java.io.IOException unavailable = assertThrows(java.io.IOException.class,
                () -> host.verifyAcceptance(specification, result));
        assertEquals("Assigned project is unavailable at native acceptance", unavailable.getMessage());
        JsonObject invalid = result.deepCopy();
        invalid.getAsJsonObject("verification").getAsJsonArray("initially_absent_writable").add("src/Hidden.bsl");
        assertThrows(IllegalArgumentException.class, () -> host.verifyAcceptance(specification, invalid));
        result.getAsJsonObject("verification").remove("initially_absent_writable");
        assertThrows(IllegalArgumentException.class, () -> host.verifyAcceptance(specification, result));
    }

    @Test public void failedSetupClosesEveryAllocatedResourceAndPreservesThePrimaryFailure() {
        var closed = new java.util.ArrayList<String>();
        IllegalArgumentException failure = new IllegalArgumentException("Synthetic setup failure");
        java.io.IOException cleanup = new java.io.IOException("Synthetic close failure");
        EdtWorkerSessionHost.closeFailedSetup(failure, null, () -> {
            closed.add("provider");
            throw cleanup;
        }, () -> closed.add("client"));
        assertEquals(List.of("provider", "client"), closed);
        assertArrayEquals(new Throwable[] {cleanup}, failure.getSuppressed());
        assertEquals("Synthetic setup failure", failure.getMessage());
    }

    @Test public void directRouteUsesTargetAndIgnoresSystemProxyAndGlobalProviderOverrides() throws Exception {
        try (Endpoint target = new Endpoint(); Endpoint proxy = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "direct");
            String previous = System.getProperty("codepilot.provider.baseUri");
            System.setProperty("codepilot.provider.baseUri", proxy.url());
            try {
                JsonObject result = fixture.run(proxy.selector());
                assertEquals("COMPLETED", result.get("status").getAsString());
                assertEquals(1, target.requests.get());
                assertEquals(0, proxy.requests.get());
                assertEquals("approved-model", target.body.get().get("model").getAsString());
                assertEquals("Bearer synthetic-worker-test-key", target.authorization.get());
                assertEquals("direct", result.getAsJsonObject("execution_info").get("network_route").getAsString());
                assertEquals("explicit_direct", result.getAsJsonObject("execution_info").get("proxy_source").getAsString());
                assertTrue(Files.readString(fixture.config).contains("provider.model=unchanged-default"));
                assertFalse(result.toString().contains("synthetic-worker-test-key"));
            } finally {
                if (previous == null) System.clearProperty("codepilot.provider.baseUri");
                else System.setProperty("codepilot.provider.baseUri", previous);
            }
        }
    }

    @Test public void systemRouteUsesSelectedHttpProxyForTheModelRequest() throws Exception {
        try (Endpoint target = new Endpoint(); Endpoint proxy = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "system-proxy");
            JsonObject result = fixture.run(proxy.selector());
            assertEquals(result.toString(), "COMPLETED", result.get("status").getAsString());
            assertEquals(1, proxy.requests.get());
            assertEquals(0, target.requests.get());
            assertEquals("approved-model", proxy.body.get().get("model").getAsString());
            assertEquals("jvm_system_selector", result.getAsJsonObject("execution_info").get("proxy_source").getAsString());
            assertEquals("127.0.0.1:" + proxy.server.getAddress().getPort(),
                    result.getAsJsonObject("execution_info").get("selected_proxy").getAsString());
        }
    }

    @Test public void configuredSystemProxyIsUsedAndUnavailableProxyDoesNotFallBack() throws Exception {
        try (Endpoint target = new Endpoint()) {
            int closedPort;
            try (Endpoint proxy = new Endpoint()) {
                Fixture fixture = new Fixture(target.url(), "system-proxy");
                fixture.entry.addProperty("proxy_uri", proxy.url().replace("/v1", "/"));
                fixture.save();
                assertEquals("COMPLETED", fixture.run(direct()).get("status").getAsString());
                assertEquals(1, proxy.requests.get());
                closedPort = proxy.server.getAddress().getPort();
            }
            Fixture fixture = new Fixture(target.url(), "system-proxy");
            fixture.entry.addProperty("proxy_uri", "http://127.0.0.1:" + closedPort);
            fixture.save();
            JsonObject result = fixture.run(direct());
            assertEquals("FAILED", result.get("status").getAsString());
            assertEquals(0, target.requests.get());
            assertEquals(1, result.getAsJsonObject("metrics").get("model_requests").getAsInt());
        }
    }

    @Test public void remoteSystemRouteCannotSilentlyUseDirectConnection() throws Exception {
        Fixture fixture = new Fixture("https://model.invalid/v1", "system-proxy");
        JsonObject result = fixture.run(direct());
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals("SETUP_FAILED", result.get("error_code").getAsString());
        assertEquals(0, result.getAsJsonObject("metrics").get("model_requests").getAsInt());
    }

    @Test public void missingToolsAreRejectedBeforeOpeningProviderConfiguration() throws Exception {
        EmbeddedWorkerBackendTest.Fixture project = new EmbeddedWorkerBackendTest.Fixture(temporary);
        JsonObject specification = project.spec("preflight");
        EdtWorkerSessionHost host = new EdtWorkerSessionHost(temporary.getRoot().toPath().resolve("missing"),
                ignored -> project.project, ignored -> null, direct());
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> host.open("job", specification, new PreparedWorkerTask(specification), ignored -> { }));
        assertEquals("Assigned tool unavailable", failure.getMessage());
    }

    @Test public void unregisteredModelAndConfigurationEscapeFailBeforeAnyRequest() throws Exception {
        try (Endpoint target = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "direct");
            fixture.specification.addProperty("model", "unregistered-model");
            assertEquals("SETUP_FAILED", fixture.run(direct()).get("error_code").getAsString());
            fixture.specification.addProperty("model", "approved-model");
            fixture.entry.addProperty("configuration_file", "../outside.properties");
            fixture.save();
            assertEquals("SETUP_FAILED", fixture.run(direct()).get("error_code").getAsString());
            assertEquals(0, target.requests.get());
        }
    }

    @Test public void configuredCodePilotProviderUsesDedicatedDirectRouteAndPreservesStoredDefaults() throws Exception {
        try (Endpoint target = new Endpoint(); Endpoint proxy = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "direct");
            LlmProviderConfig stored = fixture.codePilot(target.url());
            JsonObject result = fixture.runCodePilot(proxy.selector(), stored);
            assertEquals(result.toString(), "COMPLETED", result.get("status").getAsString());
            assertEquals(1, target.requests.get());
            assertEquals(0, proxy.requests.get());
            assertEquals("approved-model", target.body.get().get("model").getAsString());
            assertEquals("stored-default", stored.getModel());
            assertEquals("Bearer synthetic-codepilot-key", target.authorization.get());
            assertEquals("codepilot", result.getAsJsonObject("execution_info").get("provider_source").getAsString());
            assertTrue(result.getAsJsonObject("execution_info").get("provider_configuration_sha256")
                    .getAsString().matches("[a-f0-9]{64}"));
            assertFalse(result.toString().contains("synthetic-codepilot-key"));
        }
    }

    @Test public void configuredCodePilotProviderUsesTheApprovedProxy() throws Exception {
        try (Endpoint target = new Endpoint(); Endpoint proxy = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "system-proxy");
            LlmProviderConfig stored = fixture.codePilot(target.url());
            JsonObject result = fixture.runCodePilot(proxy.selector(), stored);
            assertEquals(result.toString(), "COMPLETED", result.get("status").getAsString());
            assertEquals(1, proxy.requests.get());
            assertEquals(0, target.requests.get());
        }
    }

    @Test public void configuredProviderCannotBypassAnUnavailableProxy() throws Exception {
        int closedPort;
        try (Endpoint proxy = new Endpoint()) { closedPort = proxy.server.getAddress().getPort(); }
        try (Endpoint target = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "system-proxy");
            LlmProviderConfig stored = fixture.codePilot(target.url());
            fixture.entry.addProperty("proxy_uri", "http://127.0.0.1:" + closedPort);
            fixture.save();
            JsonObject result = fixture.runCodePilot(direct(), stored);
            assertEquals("FAILED", result.get("status").getAsString());
            assertEquals(0, target.requests.get());
        }
    }

    @Test public void configuredProviderSetupCanBeOpenedAndClosedWithoutARequest() throws Exception {
        try (Endpoint target = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "direct");
            LlmProviderConfig stored = fixture.codePilot(target.url());
            var host = new EdtWorkerSessionHost(fixture.directory, ignored -> fixture.project.project,
                    fixture.project.available::get, direct(), ignored -> null, ignored -> stored);
            try (var session = host.open("setup", fixture.specification,
                    new PreparedWorkerTask(fixture.specification), ignored -> { })) {
                assertNotNull(session.model());
            }
            assertEquals(0, target.requests.get());
        }
    }

    @Test public void configuredProviderModelCanCompleteWithItsNormalEntryPoint() throws Exception {
        try (Endpoint target = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "direct");
            LlmProviderConfig stored = fixture.codePilot(target.url());
            var host = new EdtWorkerSessionHost(fixture.directory, ignored -> fixture.project.project,
                    fixture.project.available::get, direct(), ignored -> null, ignored -> stored);
            try (var session = host.open("direct-model", fixture.specification,
                    new PreparedWorkerTask(fixture.specification), ignored -> { })) {
                var request = new com.codepilot1c.runtime.agent.AgentModel.Request(
                        List.of(new com.codepilot1c.runtime.agent.AgentMessage.Text(
                                com.codepilot1c.runtime.agent.AgentMessage.Role.USER, "synthetic task")), List.of());
                assertEquals("Done", session.model().complete(request, new com.codepilot1c.runtime.agent.CancellationSource())
                        .toCompletableFuture().get(3, TimeUnit.SECONDS).text().orElseThrow());
            }
            assertEquals(1, target.requests.get());
        }
    }

    @Test public void configuredProviderCannotMixSourcesOrUseAnUnregisteredIdentity() throws Exception {
        try (Endpoint target = new Endpoint()) {
            Fixture fixture = new Fixture(target.url(), "direct");
            LlmProviderConfig stored = fixture.codePilot(target.url());
            fixture.entry.addProperty("configuration_file", "fixture.properties");
            fixture.save();
            assertEquals("SETUP_FAILED", fixture.runCodePilot(direct(), stored).get("error_code").getAsString());
            fixture.entry.remove("configuration_file");
            fixture.save();
            assertEquals("SETUP_FAILED", fixture.runCodePilot(direct(), null).get("error_code").getAsString());
            stored.setId("different-provider");
            assertEquals("SETUP_FAILED", fixture.runCodePilot(direct(), stored).get("error_code").getAsString());
            assertEquals(0, target.requests.get());
        }
    }

    @Test public void codexTransportUsesTheAssignedProxyAndExplicitAuthenticationRoot() throws Exception {
        Fixture fixture = new Fixture("https://unused.invalid", "system-proxy");
        fixture.entry.remove("configuration_file");
        fixture.entry.addProperty("provider_source", "codex-app-server");
        fixture.entry.addProperty("executable", Path.of(System.getProperty("java.home"), "bin", "java.exe").toString());
        fixture.entry.addProperty("codex_home", fixture.directory.toString());
        fixture.entry.addProperty("proxy_uri", "http://127.0.0.1:10809");
        fixture.save();
        var host = new EdtWorkerSessionHost(fixture.directory, ignored -> fixture.project.project,
                fixture.project.available::get, direct());
        try (var session = host.open("codex-setup", fixture.specification,
                new PreparedWorkerTask(fixture.specification), ignored -> { })) {
            assertTrue(session.model() instanceof CodexWorkerModel);
            assertEquals("codex-app-server", session.executionInfo().get("provider_source").getAsString());
            assertEquals("system-proxy", session.executionInfo().get("network_route").getAsString());
            assertEquals("127.0.0.1:10809", session.executionInfo().get("selected_proxy").getAsString());
            assertEquals("app_server_worker_handoffs", session.executionInfo().get("accounting_scope").getAsString());
        }
        try (var attempts = Files.list(fixture.directory.resolve("codex-attempts"))) {
            assertEquals(1, attempts.count());
        }
    }

    @Test public void codexTransportRefusesDirectRoutingAndMixedConfigurationSources() throws Exception {
        Fixture fixture = new Fixture("https://unused.invalid", "direct");
        fixture.entry.remove("configuration_file");
        fixture.entry.addProperty("provider_source", "codex-app-server");
        fixture.entry.addProperty("executable", Path.of(System.getProperty("java.home"), "bin", "java.exe").toString());
        fixture.entry.addProperty("codex_home", fixture.directory.toString());
        fixture.save();
        assertEquals("SETUP_FAILED", fixture.run(direct()).get("error_code").getAsString());
        fixture.entry.addProperty("network_route", "system-proxy");
        fixture.entry.addProperty("configuration_file", "fixture.properties");
        fixture.save();
        assertEquals("SETUP_FAILED", fixture.run(direct()).get("error_code").getAsString());
        assertFalse(Files.exists(fixture.directory.resolve("codex-attempts")));
    }

    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture project = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final Path directory = temporary.newFolder().toPath();
        final Path config = directory.resolve("fixture.properties");
        final JsonObject entry = new JsonObject();
        final JsonObject specification = project.spec("host");

        Fixture(String endpoint, String route) throws Exception {
            Path key = directory.resolve("key.txt");
            Files.writeString(key, "synthetic-worker-test-key");
            Files.writeString(config, "provider.baseUri=" + endpoint + "\nprovider.model=unchanged-default\n"
                    + "provider.requestTimeoutMillis=2000\nprovider.connectTimeoutMillis=1000\n"
                    + "provider.apiKeyFile=" + key.toString().replace('\\', '/') + "\n");
            JsonArray models = new JsonArray();
            models.add("approved-model");
            entry.add("models", models);
            entry.addProperty("configuration_file", "fixture.properties");
            entry.addProperty("network_route", route);
            specification.addProperty("provider_id", "fixture");
            specification.addProperty("model", "approved-model");
            save();
        }

        void save() throws Exception {
            JsonObject providers = new JsonObject();
            providers.add("fixture", entry);
            JsonObject manifest = new JsonObject();
            manifest.addProperty("schema_version", 1);
            manifest.add("providers", providers);
            Files.writeString(directory.resolve("providers.json"), manifest.toString());
        }

        JsonObject run(ProxySelector proxy) throws Exception {
            EdtWorkerSessionHost host = new EdtWorkerSessionHost(directory, ignored -> project.project,
                    project.available::get, proxy);
            return new EmbeddedWorkerBackend(host).start("host", specification, null).result().get(6, TimeUnit.SECONDS);
        }

        LlmProviderConfig codePilot(String endpoint) throws Exception {
            entry.remove("configuration_file");
            entry.addProperty("provider_source", "codepilot");
            save();
            return new LlmProviderConfig("fixture", "Synthetic provider", ProviderType.OPENAI_COMPATIBLE,
                    endpoint, "synthetic-codepilot-key", "stored-default", 2048);
        }

        JsonObject runCodePilot(ProxySelector proxy, LlmProviderConfig stored) throws Exception {
            EdtWorkerSessionHost host = new EdtWorkerSessionHost(directory, ignored -> project.project,
                    project.available::get, proxy, ignored -> null, ignored -> stored);
            return new EmbeddedWorkerBackend(host).start("host", specification, null).result().get(6, TimeUnit.SECONDS);
        }
    }

    private static final class Endpoint implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger requests = new AtomicInteger();
        final AtomicReference<JsonObject> body = new AtomicReference<>();
        final AtomicReference<String> authorization = new AtomicReference<>();

        Endpoint() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                requests.incrementAndGet();
                body.set(JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject());
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] response = "{\"id\":\"synthetic\",\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"Done\"}}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                try (var output = exchange.getResponseBody()) { output.write(response); }
                exchange.close();
            });
            server.start();
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1"; }
        ProxySelector selector() { return ProxySelector.of(server.getAddress()); }
        @Override public void close() { server.stop(0); }
    }

    private static ProxySelector direct() {
        return new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
            @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException failure) { }
        };
    }
}

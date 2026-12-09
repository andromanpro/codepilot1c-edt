/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.OpenAiCompatibleAgentModel;
import com.codepilot1c.runtime.agent.ToolCall;
import com.codepilot1c.runtime.provider.ProviderConfiguration;
import com.codepilot1c.runtime.provider.RuntimeProviderFactory;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

public class EmbeddedWorkerBackendTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void missingProviderDependencyTerminatesSetupInsteadOfLeavingTheJobPending() throws Exception {
        Fixture fixture = new Fixture(temporary);
        EmbeddedWorkerBackend backend = new EmbeddedWorkerBackend((id, specification, task, questions) -> {
            throw new NoClassDefFoundError("synthetic missing dependency");
        });
        JsonObject result = backend.start("missing-dependency", fixture.spec("missing-dependency"), null)
                .result().get(1, TimeUnit.SECONDS);
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals("SETUP_FAILED", result.get("error_code").getAsString());
        assertEquals(0, result.getAsJsonObject("metrics").get("model_requests").getAsInt());
    }

    @Test public void missingModelDependencySettlesItsRequestBeforeClosingTheJob() throws Exception {
        Fixture fixture = new Fixture(temporary);
        AgentModel model = (request, token) -> { throw new NoClassDefFoundError("synthetic model dependency"); };
        AtomicInteger closed = new AtomicInteger();
        JsonObject result = fixture.backend(model, closed).start("model-dependency", fixture.spec("model-dependency"), null)
                .result().get(1, TimeUnit.SECONDS);
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals(1, result.getAsJsonObject("metrics").get("model_settled_calls").getAsInt());
        assertTrue(result.getAsJsonObject("metrics").get("durations_complete").getAsBoolean());
        assertEquals(1, closed.get());
    }

    @Test public void modelDurationExcludesTheCheckpointBeforeItsInvocation() throws Exception {
        Fixture fixture = new Fixture(temporary);
        AtomicBoolean delayed = new AtomicBoolean();
        AgentModel model = (request, token) -> CompletableFuture.completedFuture(AgentMessage.Assistant.text("Done"));
        JsonObject result = fixture.backend(model, new AtomicInteger()).start("timing", fixture.spec("timing"), event -> {
            JsonObject metrics = event.getAsJsonObject("metrics");
            if (metrics.get("model_requests").getAsInt() == 1 && metrics.get("model_settled_calls").getAsInt() == 0
                    && delayed.compareAndSet(false, true)) {
                try { Thread.sleep(500); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        }).result().get(3, TimeUnit.SECONDS);
        assertTrue(delayed.get());
        assertTrue(result.getAsJsonObject("metrics").get("wall_time_ms").getAsDouble() >= 500);
        assertTrue("Pre-invocation persistence is host overhead", result.getAsJsonObject("metrics")
                .get("model_time_ms").getAsDouble() < 400);
    }

    @Test public void reportedUsageAndCostAreAccumulatedFromActualModelResponses() throws Exception {
        JsonObject result = accountingAttempt(200, List.of(
                accountingResponse("gen-one", "{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12,\"cost\":0.0001}", true),
                accountingResponse("gen-two", "{\"prompt_tokens\":20,\"completion_tokens\":3,\"total_tokens\":23,\"cost\":0.0002}", false)));
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertEquals("reported", metrics.get("usage_status").getAsString());
        assertEquals("reported", metrics.get("cost_status").getAsString());
        assertEquals(30, metrics.getAsJsonObject("usage").get("prompt_tokens").getAsInt());
        assertEquals(5, metrics.getAsJsonObject("usage").get("completion_tokens").getAsInt());
        assertEquals(35, metrics.getAsJsonObject("usage").get("total_tokens").getAsInt());
        assertEquals(0, new BigDecimal("0.0003").compareTo(metrics.get("cost").getAsBigDecimal()));
        assertEquals(2, metrics.getAsJsonArray("model_spans").size());
        JsonObject first = metrics.getAsJsonArray("model_spans").get(0).getAsJsonObject();
        assertEquals("gen-one", first.get("generation_id").getAsString());
        assertEquals("fake-model", first.get("requested_model").getAsString());
        assertEquals("provider-resolved-model", first.get("resolved_model").getAsString());
        assertEquals("tool_calls", first.get("finish_reason").getAsString());
        assertTrue(metrics.get("durations_complete").getAsBoolean());
    }

    @Test public void missingResponseAccountingRemainsPartialInsteadOfBecomingZero() throws Exception {
        JsonObject result = accountingAttempt(200, List.of(
                accountingResponse("gen-one", "{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12,\"cost\":0.0001}", true),
                accountingResponse("gen-two", null, false)));
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertEquals("partial", metrics.get("usage_status").getAsString());
        assertEquals("partial", metrics.get("cost_status").getAsString());
        assertEquals(12, metrics.getAsJsonObject("usage").get("total_tokens").getAsInt());
        assertEquals(1, metrics.get("usage_reported_requests").getAsInt());
        assertEquals(1, metrics.get("cost_reported_requests").getAsInt());
        assertEquals("unavailable", metrics.getAsJsonArray("model_spans").get(1)
                .getAsJsonObject().get("cost_status").getAsString());
    }

    @Test public void explicitlyReportedZeroCostAndUsageRemainKnownValues() throws Exception {
        JsonObject result = accountingAttempt(200, List.of(accountingResponse("gen-zero",
                "{\"prompt_tokens\":0,\"completion_tokens\":0,\"total_tokens\":0,\"cost\":0}", false)));
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertEquals("reported", metrics.get("usage_status").getAsString());
        assertEquals("reported", metrics.get("cost_status").getAsString());
        assertEquals(0, metrics.getAsJsonObject("usage").get("total_tokens").getAsInt());
        assertEquals(0, metrics.get("cost").getAsBigDecimal().signum());
    }

    @Test public void invalidAccountingIsIdentifiedWithoutDiscardingAValidAssistantResponse() throws Exception {
        JsonObject result = accountingAttempt(200, List.of(accountingResponse("gen-invalid",
                "{\"prompt_tokens\":1,\"completion_tokens\":2,\"total_tokens\":9,\"cost\":-1}", false)));
        assertEquals("COMPLETED", result.get("status").getAsString());
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertEquals("invalid", metrics.get("usage_status").getAsString());
        assertEquals("invalid", metrics.get("cost_status").getAsString());
        assertTrue(metrics.get("usage").isJsonNull());
        assertTrue(metrics.get("cost").isJsonNull());
    }

    @Test public void httpFailureRetainsReportedAccountingAndItsGenerationIdentity() throws Exception {
        JsonObject result = accountingAttempt(500, List.of(accountingResponse("gen-failed",
                "{\"prompt_tokens\":7,\"completion_tokens\":1,\"total_tokens\":8,\"cost\":0.00009}", false)));
        assertEquals("FAILED", result.get("status").getAsString());
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertEquals("reported", metrics.get("usage_status").getAsString());
        assertEquals("reported", metrics.get("cost_status").getAsString());
        assertEquals("gen-failed", metrics.getAsJsonArray("model_spans").get(0)
                .getAsJsonObject().get("generation_id").getAsString());
    }

    @Test public void unreportedSubscriptionCostStaysUnavailableWhenTokenUsageIsKnown() throws Exception {
        JsonObject result = accountingAttempt(200, List.of(accountingResponse("gen-subscription",
                "{\"prompt_tokens\":7,\"completion_tokens\":1,\"total_tokens\":8}", false)));
        JsonObject metrics = result.getAsJsonObject("metrics");
        assertEquals("reported", metrics.get("usage_status").getAsString());
        assertEquals("unavailable", metrics.get("cost_status").getAsString());
        assertTrue(metrics.get("cost").isJsonNull());
    }

    private JsonObject accountingAttempt(int status, List<String> responses) throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("Assigned source"));
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = responses.get(requests.getAndIncrement()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        var configuration = ProviderConfiguration.builder().id("fixture").displayName("Fixture")
                .baseUri(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1"))
                .defaultModel("fake-model").build();
        try (var provider = new RuntimeProviderFactory().create(configuration)) {
            EmbeddedWorkerBackend backend = fixture.backend(new OpenAiCompatibleAgentModel(provider), new AtomicInteger());
            return backend.start("accounting", fixture.spec("accounting"), null).result().get(5, TimeUnit.SECONDS);
        } finally {
            server.stop(0);
        }
    }

    private static String accountingResponse(String id, String usage, boolean toolCall) {
        JsonObject message = args("role", "assistant");
        if (toolCall) {
            JsonObject function = args("name", "read_file");
            function.addProperty("arguments", args("path", "LogicalProject/src/Module.bsl").toString());
            JsonObject call = args("id", "read");
            call.addProperty("type", "function");
            call.add("function", function);
            JsonArray calls = new JsonArray();
            calls.add(call);
            message.add("tool_calls", calls);
        } else {
            message.addProperty("content", "Verified source");
        }
        JsonObject choice = args("finish_reason", toolCall ? "tool_calls" : "stop");
        choice.add("message", message);
        JsonArray choices = new JsonArray();
        choices.add(choice);
        JsonObject response = args("id", id);
        response.addProperty("model", "provider-resolved-model");
        response.add("choices", choices);
        if (usage != null) response.add("usage", JsonParser.parseString(usage));
        return response.toString();
    }

    @Test public void cancellationDuringHostInitializationReachesItsSourceControl() throws Exception {
        Fixture fixture = new Fixture(temporary);
        var entered = new java.util.concurrent.CountDownLatch(1);
        EmbeddedWorkerBackend.Host host = new EmbeddedWorkerBackend.Host() {
            @Override public EmbeddedWorkerBackend.Session open(String id, JsonObject spec, PreparedWorkerTask task,
                    java.util.function.Consumer<JsonObject> questions) { throw new AssertionError("Controlled entry required"); }
            @Override public EmbeddedWorkerBackend.Session open(String id, JsonObject spec, PreparedWorkerTask task,
                    java.util.function.Consumer<JsonObject> questions, com.codepilot1c.core.edt.development.SourceReceipt.Control control)
                    throws java.io.IOException {
                entered.countDown();
                long testDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (!control.isCancelled() && System.nanoTime() < testDeadline) {
                    try { Thread.sleep(5); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
                }
                control.check();
                throw new AssertionError("Initialization cancellation was lost");
            }
        };
        WorkerBackend.Run run = new EmbeddedWorkerBackend(host).start("cancel-initialize", fixture.spec("cancel-initialize"), null);
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        assertEquals(WorkerBackend.Phase.PREPARING, run.activity().phase());
        run.cancel();
        assertEquals("CANCELLED", run.result().get(3, TimeUnit.SECONDS).get("status").getAsString());
    }

    @Test public void pendingModelResponseIsVisibleUntilTheModelSettles() throws Exception {
        Fixture fixture = new Fixture(temporary);
        var requested = new CountDownLatch(1);
        var response = new CompletableFuture<AgentMessage.Assistant>();
        AgentModel model = (request, token) -> {
            requested.countDown();
            return response;
        };
        WorkerBackend.Run run = fixture.backend(model, new AtomicInteger()).start(
                "model-progress", fixture.spec("model-progress"), null);
        assertTrue(requested.await(3, TimeUnit.SECONDS));
        assertEquals(WorkerBackend.Phase.WAITING_FOR_MODEL, run.activity().phase());
        assertTrue(run.activity().tools().isEmpty());
        response.complete(AgentMessage.Assistant.text("Done"));
        assertEquals("COMPLETED", run.result().get(3, TimeUnit.SECONDS).get("status").getAsString());
    }

    @Test public void ownerDeadlineAlreadyAppliesBeforeTheAgentRuntimeStarts() throws Exception {
        Fixture fixture = new Fixture(temporary);
        var spec = fixture.spec("initialize-deadline");
        spec.addProperty("timeout_ms", 100);
        EmbeddedWorkerBackend.Host host = new EmbeddedWorkerBackend.Host() {
            @Override public EmbeddedWorkerBackend.Session open(String id, JsonObject specification, PreparedWorkerTask task,
                    java.util.function.Consumer<JsonObject> questions) { throw new AssertionError("Controlled entry required"); }
            @Override public EmbeddedWorkerBackend.Session open(String id, JsonObject specification, PreparedWorkerTask task,
                    java.util.function.Consumer<JsonObject> questions, com.codepilot1c.core.edt.development.SourceReceipt.Control control)
                    throws java.io.IOException {
                try { Thread.sleep(150); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                control.check();
                throw new AssertionError("Initialization owner deadline was lost");
            }
        };
        var result = new EmbeddedWorkerBackend(host).start("initialize-deadline", spec, null).result().get(3, TimeUnit.SECONDS);
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals("SETUP_FAILED", result.get("error_code").getAsString());
    }

    @Test public void scopedNativeToolReceivesTheActiveRuntimeCancellationToken() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject specification = fixture.spec("native-cancellation");
        specification.add("allowed_tools", array("read_file", "ask_architect"));
        CompletableFuture<ToolResult> operation = new CompletableFuture<>();
        AtomicBoolean observed = new AtomicBoolean();
        com.codepilot1c.runtime.agent.CancellationSource cancellation =
                new com.codepilot1c.runtime.agent.CancellationSource();
        ITool nativeTool = new ITool() {
            @Override public String getName() { return "read_file"; }
            @Override public String getDescription() { return "Cancellation fixture"; }
            @Override public String getParameterSchema() { return "{\"type\":\"object\"}"; }
            @Override public CompletableFuture<ToolResult> execute(Map<String, Object> parameters) {
                throw new AssertionError("Native cancellation scope required");
            }
            @Override public CompletableFuture<ToolResult> execute(Map<String, Object> parameters,
                    ToolExecutionContext context, CancellationToken token) {
                assertSame(cancellation, token);
                token.onCancel(() -> {
                    observed.set(true);
                    operation.complete(ToolResult.failure("cancelled"));
                });
                return operation;
            }
        };
        fixture.available = Map.of("read_file", nativeTool);
        var result = fixture.tools(specification, ignored -> { }).execute("read_file",
                args("path", "src/Module.bsl"), cancellation).toCompletableFuture();
        assertFalse(result.isDone());
        cancellation.cancel();
        assertTrue(result.get(2, TimeUnit.SECONDS).error());
        assertTrue(observed.get());
    }

    @Test public void setupFailurePreservesBoundedTypesAndFramesWithoutExceptionMessages() throws Exception {
        Fixture fixture = new Fixture(temporary);
        EmbeddedWorkerBackend backend = new EmbeddedWorkerBackend((id, input, task, questions) -> {
            throw new java.io.IOException("Bearer synthetic-private-token",
                    new IllegalStateException("password=synthetic-private-password"));
        });
        JsonObject result = backend.start("setup-diagnostics", fixture.spec("setup-diagnostics"), null)
                .result().get(3, TimeUnit.SECONDS);
        assertEquals("SETUP_FAILED", result.get("error_code").getAsString());
        var diagnostics = result.getAsJsonObject("failure_diagnostics");
        assertEquals("setup", diagnostics.get("phase").getAsString());
        var causes = diagnostics.getAsJsonArray("causes");
        assertEquals(2, causes.size());
        assertEquals("java.io.IOException", causes.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("java.lang.IllegalStateException", causes.get(1).getAsJsonObject().get("type").getAsString());
        assertTrue(causes.get(0).getAsJsonObject().getAsJsonArray("frames").size() > 0);
        assertTrue(causes.get(0).getAsJsonObject().getAsJsonArray("frames").size() <= 12);
        assertFalse(result.toString().contains("synthetic-private-token"));
        assertFalse(result.toString().contains("synthetic-private-password"));
        assertEquals(0, result.getAsJsonObject("metrics").get("model_requests").getAsInt());
    }

    @Test public void architectSupportedEditPermissionIsBoundToAssignedWritableFiles() throws Exception {
        for (String tool : List.of("edit_file", "write_file")) {
            Fixture fixture = new Fixture(temporary);
            JsonObject spec = fixture.spec("supported-edit");
            spec.add("allowed_tools", array("read_file", tool, "ask_architect"));
            spec.getAsJsonObject("assignment").addProperty("allow_supported_object_edit", true);
            fixture.available = Map.of("read_file", fixture.tool("read_file", "{\"type\":\"object\"}"),
                    tool, fixture.tool(tool, "{\"type\":\"object\"}"));
            ScopedWorkerToolRuntime scoped = fixture.tools(spec, ignored -> { });
            assertFalse(scoped.execute(tool, args("path", "src/Module.bsl"), CancellationToken.none())
                    .toCompletableFuture().get().error());
            assertEquals(true, fixture.lastArguments.get("allow_supported_object_edit"));
            assertFalse(scoped.execute(tool, args("path", "src/Module.bsl", "allow_supported_object_edit", true),
                    CancellationToken.none()).toCompletableFuture().get().error());
            assertTrue(scoped.execute(tool, args("path", "src/Hidden.bsl", "allow_supported_object_edit", true),
                    CancellationToken.none()).toCompletableFuture().get().error());
            assertTrue(scoped.execute("read_file", args("path", "src/Module.bsl", "allow_supported_object_edit", true),
                    CancellationToken.none()).toCompletableFuture().get().error());
            assertTrue(scoped.execute(tool, args("path", "src/Module.bsl", "allow_metadata_descriptor_edit", true),
                    CancellationToken.none()).toCompletableFuture().get().error());
            assertEquals(2, fixture.dispatches.get());
            assertEquals("hidden", Files.readString(fixture.root.resolve("src/Hidden.bsl")));
        }
    }

    @Test public void supportedEditPermissionDefaultsToFalseAndRejectsNonBooleanValues() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject spec = fixture.spec("supported-edit-type");
        assertFalse(new PreparedWorkerTask(spec).allowsSupportedObjectEdit());
        for (JsonElement value : List.of(new com.google.gson.JsonPrimitive("true"),
                new com.google.gson.JsonPrimitive(1), com.google.gson.JsonNull.INSTANCE)) {
            spec.getAsJsonObject("assignment").add("allow_supported_object_edit", value);
            try {
                new PreparedWorkerTask(spec);
                fail("A boolean permission is required");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("must be a boolean"));
            }
        }
    }

    @Test public void missingArchitectContextFailsBeforeHostOrModelAccess() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject spec = fixture.spec("missing-context");
        spec.getAsJsonObject("assignment").remove("bsp");
        AtomicInteger hosts = new AtomicInteger();
        EmbeddedWorkerBackend backend = new EmbeddedWorkerBackend((id, input, task, questions) -> {
            hosts.incrementAndGet();
            throw new AssertionError("Host must not open");
        });
        JsonObject result = backend.start("job", spec, null).result().get(3, TimeUnit.SECONDS);
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals("SETUP_FAILED", result.get("error_code").getAsString());
        assertEquals(0, hosts.get());
        assertEquals(0, result.getAsJsonObject("metrics").get("model_requests").getAsInt());
    }

    @Test public void scopedToolsUseWorkspaceIdentityAndRejectUndeclaredFilesAndOverrides() throws Exception {
        Fixture fixture = new Fixture(temporary);
        ScopedWorkerToolRuntime tools = fixture.tools(fixture.spec("scope"), ignored -> { });
        for (String path : List.of("src/Hidden.bsl", "../outside.bsl", fixture.module.toString())) {
            assertEquals("WORKER_SCOPE_DENIED", tools.execute("read_file", args("path", path),
                    CancellationToken.none()).toCompletableFuture().get().code());
        }
        JsonObject edit = args("path", "LogicalProject/src/Module.bsl");
        edit.addProperty("allow_supported_object_edit", true);
        assertTrue(tools.execute("edit_file", edit, CancellationToken.none()).toCompletableFuture().get().error());
        edit.remove("allow_supported_object_edit");
        edit.addProperty("project_name", "DifferentProject");
        assertTrue(tools.execute("edit_file", edit, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(0, fixture.dispatches.get());
        edit.remove("project_name");
        assertFalse(tools.execute("edit_file", edit, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(1, fixture.dispatches.get());
        assertEquals("LogicalProject/src/Module.bsl", fixture.lastArguments.get("path"));
        assertEquals(fixture.root.toString(), fixture.lastContext.projectPath());
        assertEquals("edited", Files.readString(fixture.module));
        assertEquals("hidden", Files.readString(fixture.root.resolve("src/Hidden.bsl")));
    }

    @Test public void workspaceLinkedFilesAndClosedProjectsAreRejectedAtDispatch() throws Exception {
        Fixture fixture = new Fixture(temporary);
        ScopedWorkerToolRuntime tools = fixture.tools(fixture.spec("linked"), ignored -> { });
        fixture.linkOutside.set(true);
        assertTrue(tools.execute("edit_file", args("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().error());
        fixture.linkOutside.set(false);
        fixture.open.set(false);
        assertTrue(tools.execute("read_file", args("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(0, fixture.dispatches.get());
    }

    @Test public void exactTestsRejectWiderSelectionAndLegacyRunnerBeforeModelAccess() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject spec = fixture.spec("tests");
        spec.add("allowed_tools", array("run_yaxunit_tests", "ask_architect"));
        fixture.available = Map.of("run_yaxunit_tests", fixture.tool("run_yaxunit_tests", "{\"type\":\"object\",\"properties\":{}}"));
        assertThrows(IllegalArgumentException.class, () -> fixture.tools(spec, ignored -> { }));
        fixture.available = Map.of("run_yaxunit_tests", fixture.tool("run_yaxunit_tests",
                "{\"type\":\"object\",\"properties\":{\"tests\":{\"type\":\"array\"},\"allow_all_tests\":{\"type\":\"boolean\"}}}"));
        ScopedWorkerToolRuntime tools = fixture.tools(spec, ignored -> { });
        JsonObject arguments = args("project_name", "LogicalProject");
        arguments.add("tests", array("Suite.Unassigned"));
        assertTrue(tools.execute("run_yaxunit_tests", arguments, CancellationToken.none()).toCompletableFuture().get().error());
        arguments.add("tests", array("Suite.Happy"));
        arguments.addProperty("update_database", true);
        assertTrue(tools.execute("run_yaxunit_tests", arguments, CancellationToken.none()).toCompletableFuture().get().error());
        arguments.remove("update_database");
        assertFalse(tools.execute("run_yaxunit_tests", arguments, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(1, fixture.dispatches.get());
        assertEquals(Boolean.FALSE, fixture.lastArguments.get("allow_all_tests"));
        assertEquals(Boolean.FALSE, fixture.lastArguments.get("update_database"));
    }

    @Test public void failedNativeCleanupStopsTheModelAndSubsequentToolDispatch() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject spec = fixture.spec("unknown-native-state");
        spec.add("allowed_tools", array("edit_file", "run_yaxunit_tests", "ask_architect"));
        fixture.available = Map.of("edit_file", fixture.tool("edit_file", "{\"type\":\"object\"}"),
                "run_yaxunit_tests", fixture.tool("run_yaxunit_tests",
                        "{\"type\":\"object\",\"properties\":{\"tests\":{},\"allow_all_tests\":{}}}"));
        JsonObject failure = new JsonObject();
        failure.addProperty("error_code", "PROCESS_STOP_FAILED");
        failure.addProperty("op_id", "yaxunit-run-a1");
        failure.addProperty("requires_state_verification", true);
        fixture.action = parameters -> CompletableFuture.completedFuture(ToolResult.failure(failure.toString(), failure));
        ScopedWorkerToolRuntime scoped = fixture.tools(spec, ignored -> { });
        JsonObject arguments = args("project_name", "LogicalProject");
        arguments.add("tests", array("Suite.Happy"));
        AtomicInteger requests = new AtomicInteger();
        AgentModel model = (request, token) -> {
            requests.incrementAndGet();
            return CompletableFuture.completedFuture(AgentMessage.Assistant.tools(
                    List.of(new ToolCall("native", "run_yaxunit_tests", arguments.toString()))));
        };
        EmbeddedWorkerBackend backend = new EmbeddedWorkerBackend((id, input, task, questions) ->
                new EmbeddedWorkerBackend.Session(model, scoped, () -> { }, new JsonObject(), scoped::verification));
        JsonObject result = backend.start("cleanup-unknown", spec, null).result().get(4, TimeUnit.SECONDS);
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals(1, requests.get());
        assertTrue(scoped.verification().get("requires_state_verification").getAsBoolean());
        var denied = scoped.execute("edit_file", args("path", "src/Module.bsl"), CancellationToken.none())
                .toCompletableFuture().get();
        assertTrue(denied.error());
        assertTrue(denied.returnsControl());
        assertEquals(1, fixture.dispatches.get());
        assertEquals("original", Files.readString(fixture.module));
    }

    @Test public void hostPinsDeliveryAndCarriesPrimaryEvidenceIntoTheBackendResult() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject spec = fixture.spec("pinned-backend");
        spec.add("allowed_tools", array("edit_file", "run_yaxunit_tests", "ask_architect"));
        JsonObject pin = new JsonObject();
        pin.addProperty("target_binding", "b".repeat(64));
        pin.addProperty("generation_id", "generation-one");
        pin.addProperty("source_sha256", "a".repeat(64));
        spec.getAsJsonObject("assignment").add("expected_delivery", pin);
        fixture.available = Map.of("edit_file", fixture.tool("edit_file", "{\"type\":\"object\"}"),
                "run_yaxunit_tests", fixture.tool("run_yaxunit_tests",
                        "{\"type\":\"object\",\"properties\":{\"tests\":{},\"allow_all_tests\":{},\"expected_delivery\":{}}}"));
        fixture.action = parameters -> {
            if (!parameters.containsKey("tests")) return CompletableFuture.completedFuture(ToolResult.success("Done"));
            try {
                Path run = Files.createDirectory(fixture.root.resolve("primary-run"));
                Path junit = run.resolve("junit.xml");
                Files.writeString(junit, "<testsuite><testcase classname='Suite' name='Happy'/></testsuite>");
                JsonObject body = new JsonObject();
                body.addProperty("op_id", "primary-run");
                body.addProperty("project_name", "LogicalProject");
                body.addProperty("run_dir", run.toString());
                body.addProperty("junit_xml_path", junit.toString());
                body.addProperty("tests_verified", true);
                body.addProperty("delivery_verified", true);
                body.add("expected_delivery", pin.deepCopy());
                Files.writeString(run.resolve("result.json"), body.toString());
                return CompletableFuture.completedFuture(ToolResult.success(body.toString(), body));
            } catch (Exception failure) {
                return CompletableFuture.failedFuture(failure);
            }
        };
        ScopedWorkerToolRuntime scoped = fixture.tools(spec, ignored -> { });
        JsonObject arguments = args("project_name", "LogicalProject");
        arguments.add("tests", array("Suite.Happy"));
        JsonObject substituted = pin.deepCopy();
        substituted.addProperty("generation_id", "other-generation");
        arguments.add("expected_delivery", substituted);
        assertEquals("WORKER_SCOPE_DENIED", scoped.execute("run_yaxunit_tests", arguments,
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.dispatches.get());
        arguments.remove("expected_delivery");
        AtomicInteger requests = new AtomicInteger();
        AgentModel model = (request, token) -> CompletableFuture.completedFuture(requests.getAndIncrement() == 0
                ? AgentMessage.Assistant.tools(List.of(new ToolCall("run", "run_yaxunit_tests", arguments.toString())))
                : AgentMessage.Assistant.text("Assigned case verified"));
        EmbeddedWorkerBackend backend = new EmbeddedWorkerBackend((id, input, task, questions) ->
                new EmbeddedWorkerBackend.Session(model, scoped, () -> { }, new JsonObject(), scoped::verification));
        JsonObject result = backend.start("pinned", spec, null).result().get(4, TimeUnit.SECONDS);
        assertEquals("COMPLETED", result.get("status").getAsString());
        assertTrue(result.getAsJsonObject("verification").get("complete").getAsBoolean());
        assertEquals(pin, new com.google.gson.Gson().toJsonTree(fixture.lastArguments.get("expected_delivery")));
        WorkerTestEvidence.verify(spec, result);
        scoped.execute("edit_file", args("path", "src/Module.bsl"), CancellationToken.none()).toCompletableFuture().get();
        assertFalse(scoped.verification().get("complete").getAsBoolean());
    }

    @Test public void assignmentRejectsUnsnapshottedFilesAndExploreMutations() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject spec = fixture.spec("inputs");
        spec.getAsJsonObject("assignment").add("write_files", array("src/Hidden.bsl"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(spec));
        spec.getAsJsonObject("assignment").add("write_files", array("src/Module.bsl"));
        spec.addProperty("profile", "explore");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(spec));
        spec.addProperty("profile", "code");
        spec.add("allowed_tools", array("read_file", "edit_file"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(spec));
        spec.add("allowed_tools", array("read_file", "edit_file", "ask_architect"));
        spec.getAsJsonObject("assignment").add("read_files", array("../outside.bsl"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(spec));
    }

    @Test public void diagnosticsReceiveAnExplicitProjectScopeAndRejectWorkspaceScope() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("Diagnostics complete"));
        fixture.available = Map.of("get_diagnostics", fixture.tool("get_diagnostics", "{\"type\":\"object\"}"));
        JsonObject spec = fixture.spec("diagnostics");
        spec.add("allowed_tools", array("get_diagnostics", "ask_architect"));
        ScopedWorkerToolRuntime tools = fixture.tools(spec, ignored -> { });
        JsonObject arguments = args("project_name", "LogicalProject");
        assertFalse(tools.execute("get_diagnostics", arguments, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals("project", fixture.lastArguments.get("scope"));
        arguments.addProperty("scope", "workspace");
        assertTrue(tools.execute("get_diagnostics", arguments, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(1, fixture.dispatches.get());
    }

    @Test public void workerFileAndModuleDiagnosticsDefaultToAssignedProject() throws Exception {
        Fixture fixture = new Fixture(temporary);
        ScopedWorkerToolRuntime tools = workerDiagnostics(fixture);
        for (String scope : List.of("file", "module")) {
            for (String parameter : List.of("path", "file")) {
                JsonObject arguments = args("scope", scope);
                arguments.addProperty(parameter, "src/Module.bsl");
                JsonObject original = arguments.deepCopy();
                var result = tools.execute("get_diagnostics", arguments, CancellationToken.none())
                        .toCompletableFuture().get();
                assertFalse(result.error());
                assertEquals("LogicalProject", fixture.lastArguments.get("project_name"));
                assertEquals(scope, fixture.lastArguments.get("scope"));
                assertEquals("LogicalProject/src/Module.bsl", fixture.lastArguments.get("path"));
                assertFalse(fixture.lastArguments.containsKey("file"));
                assertEquals(original, arguments);
            }
        }
        JsonObject defaultRequest = new JsonObject();
        assertFalse(tools.execute("get_diagnostics", defaultRequest, CancellationToken.none())
                .toCompletableFuture().get().error());
        assertEquals("LogicalProject", fixture.lastArguments.get("project_name"));
        assertEquals("project", fixture.lastArguments.get("scope"));
        assertEquals(new JsonObject(), defaultRequest);
        assertEquals(5, fixture.dispatches.get());
    }

    @Test public void workerDiagnosticsCatalogMatchesItsAssignedProjectScopes() throws Exception {
        Fixture fixture = new Fixture(temporary);
        ScopedWorkerToolRuntime tools = workerDiagnostics(fixture);
        var definition = tools.tools().stream().filter(tool -> tool.name().equals("get_diagnostics"))
                .findFirst().orElseThrow();
        JsonObject properties = definition.inputSchema().getAsJsonObject("properties");
        assertEquals(array("project", "file", "module"), properties.getAsJsonObject("scope").getAsJsonArray("enum"));
        assertEquals("project", properties.getAsJsonObject("scope").get("default").getAsString());
        assertTrue(properties.getAsJsonObject("project_name").get("description").getAsString().contains("host"));
        assertTrue(properties.getAsJsonObject("path").get("description").getAsString()
                .contains("LogicalProject/src/Module.bsl"));
        assertTrue(properties.getAsJsonObject("file").get("description").getAsString().contains("Alias for path"));
        assertEquals(0, definition.inputSchema().getAsJsonArray("required").size());
        assertTrue(definition.description().contains("assigned worker project"));
        JsonObject originalSchema = JsonParser.parseString(fixture.available.get("get_diagnostics")
                .getParameterSchema()).getAsJsonObject();
        assertEquals(array("project", "file", "module", "active_editor", "all"),
                originalSchema.getAsJsonObject("properties").getAsJsonObject("scope").getAsJsonArray("enum"));
        assertEquals(0, fixture.dispatches.get());
    }

    @Test public void workerDiagnosticsRejectOtherProjectsAndUnadvertisedScopes() throws Exception {
        Fixture fixture = new Fixture(temporary);
        ScopedWorkerToolRuntime tools = workerDiagnostics(fixture);
        JsonObject wrongProject = args("scope", "file");
        wrongProject.addProperty("path", "src/Module.bsl");
        wrongProject.addProperty("project_name", "OtherProject");
        assertEquals("WORKER_SCOPE_DENIED", tools.execute("get_diagnostics", wrongProject,
                CancellationToken.none()).toCompletableFuture().get().code());
        JsonArray scopes = tools.tools().stream().filter(tool -> tool.name().equals("get_diagnostics"))
                .findFirst().orElseThrow().inputSchema().getAsJsonObject("properties")
                .getAsJsonObject("scope").getAsJsonArray("enum");
        for (String scope : List.of("active_editor", "all", "workspace")) {
            assertFalse(scopes.contains(array(scope).get(0)));
            JsonObject arguments = args("scope", scope);
            arguments.addProperty("project_name", "LogicalProject");
            assertEquals("WORKER_SCOPE_DENIED", tools.execute("get_diagnostics", arguments,
                    CancellationToken.none()).toCompletableFuture().get().code());
        }
        assertEquals(0, fixture.dispatches.get());
    }

    @Test public void workerDiagnosticsPreserveAssignedReadAndWorkspaceResourceGuards() throws Exception {
        Fixture fixture = new Fixture(temporary);
        ScopedWorkerToolRuntime tools = workerDiagnostics(fixture);
        for (String path : List.of("src/Hidden.bsl", "../outside.bsl", "OtherProject/src/Module.bsl",
                fixture.module.toString())) {
            JsonObject arguments = args("scope", "file");
            arguments.addProperty("project_name", "LogicalProject");
            arguments.addProperty("path", path);
            assertEquals("WORKER_SCOPE_DENIED", tools.execute("get_diagnostics", arguments,
                    CancellationToken.none()).toCompletableFuture().get().code());
        }
        for (String extraPath : List.of("file", "modulePath", "filePath")) {
            JsonObject conflicting = args("scope", "file");
            conflicting.addProperty("project_name", "LogicalProject");
            conflicting.addProperty("path", "src/Module.bsl");
            conflicting.addProperty(extraPath, "src/Hidden.bsl");
            assertEquals("WORKER_SCOPE_DENIED", tools.execute("get_diagnostics", conflicting,
                    CancellationToken.none()).toCompletableFuture().get().code());
        }
        fixture.linkOutside.set(true);
        JsonObject assigned = args("scope", "file");
        assigned.addProperty("project_name", "LogicalProject");
        assigned.addProperty("path", "src/Module.bsl");
        assertEquals("WORKER_SCOPE_DENIED", tools.execute("get_diagnostics", assigned,
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.dispatches.get());
        fixture.linkOutside.set(false);
        assigned.addProperty("path", "LogicalProject/src/Module.bsl");
        assertFalse(tools.execute("get_diagnostics", assigned, CancellationToken.none())
                .toCompletableFuture().get().error());
        assertEquals("LogicalProject", fixture.lastArguments.get("project_name"));
        assertEquals("LogicalProject/src/Module.bsl", fixture.lastArguments.get("path"));
        assertEquals(1, fixture.dispatches.get());
    }

    private ScopedWorkerToolRuntime workerDiagnostics(Fixture fixture) throws Exception {
        fixture.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("Diagnostics complete"));
        fixture.available = Map.of("get_diagnostics", fixture.tool("get_diagnostics", """
                {
                  "type": "object",
                  "properties": {
                    "scope": {
                      "type": "string",
                      "enum": [
                        "project",
                        "file",
                        "module",
                        "active_editor",
                        "all"
                      ],
                      "description": "Область live UI diagnostics: project/all, file/module, or active_editor."
                    },
                    "path": {
                      "type": "string",
                      "description": "Workspace-relative file path for scope=file."
                    },
                    "file": {
                      "type": "string",
                      "description": "Alias for path. Workspace-relative file path for scope=file/module."
                    },
                    "project_name": {
                      "type": "string",
                      "description": "EDT project name for scope=project. If omitted, default project or workspace diagnostics are used."
                    },
                    "object": {
                      "type": "string",
                      "description": "Optional object/module name or path to narrow scope=project diagnostics (e.g. 'аи_tools'). Avoids truncation burying one object in a large project."
                    },
                    "severity": {
                      "type": "string",
                      "enum": [
                        "error",
                        "warning",
                        "info"
                      ],
                      "description": "Минимальный уровень серьёзности: error (только ошибки), warning (ошибки и предупреждения), info (все). По умолчанию: info"
                    },
                    "max_items": {
                      "type": "integer",
                      "description": "Максимальное количество диагностик. 0 означает без ограничений. По умолчанию: 0"
                    },
                    "wait_ms": {
                      "type": "integer",
                      "description": "Время ожидания пересчёта диагностик в мс (0-2000). По умолчанию: 0"
                    },
                    "include_runtime_markers": {
                      "type": "boolean",
                      "description": "Включить дополнительные диагностики из EDT marker manager (для scope=project). По умолчанию: true"
                    }
                  },
                  "required": []
                }
                """));
        JsonObject specification = fixture.spec("diagnostics-contract");
        specification.add("allowed_tools", array("get_diagnostics", "ask_architect"));
        return fixture.tools(specification, ignored -> { });
    }

    @Test public void numericBoundsRejectFractionsAndPreserveIntegralMcpValues() throws Exception {
        Fixture fixture = new Fixture(temporary);
        AtomicInteger requests = new AtomicInteger();
        AgentModel model = (request, token) -> {
            requests.incrementAndGet();
            return CompletableFuture.completedFuture(AgentMessage.Assistant.text("Inspected"));
        };
        try (WorkerService service = new WorkerService(temporary.newFolder("bounds-store").toPath(),
                fixture.root, fixture.backend(model, new AtomicInteger()))) {
            JsonObject spec = fixture.spec("bounds");
            spec.addProperty("max_steps", 2.5);
            assertThrows(ArithmeticException.class, () -> service.submit(spec));
            spec.addProperty("max_steps", 4.0);
            spec.addProperty("timeout_ms", 5000.5);
            assertThrows(ArithmeticException.class, () -> service.submit(spec));
            spec.addProperty("timeout_ms", "5000");
            assertThrows(IllegalArgumentException.class, () -> service.submit(spec));
            assertEquals(0, requests.get());
            spec.addProperty("timeout_ms", 5000.0);
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            assertEquals(1, requests.get());
        }
    }

    @Test public void resourceCloseFailureRequiresStateVerificationEvenBeforeToolExecution() throws Exception {
        Fixture fixture = new Fixture(temporary);
        EmbeddedWorkerBackend backend = new EmbeddedWorkerBackend((id, spec, task, questions) ->
                new EmbeddedWorkerBackend.Session((request, token) ->
                        CompletableFuture.completedFuture(AgentMessage.Assistant.text("Inspected")),
                        fixture.tools(spec, questions), () -> { throw new java.io.IOException("Synthetic close failure"); }));
        JsonObject result = backend.start("close", fixture.spec("close"), null).result().get(3, TimeUnit.SECONDS);
        assertEquals("FAILED", result.get("status").getAsString());
        assertEquals("RESOURCE_CLOSE_FAILED", result.get("error_code").getAsString());
        assertTrue(result.get("requires_state_verification").getAsBoolean());
        assertEquals(0, result.getAsJsonObject("metrics").get("tool_calls").getAsInt());
    }

    @Test public void cancellationQuarantinesQueueUntilActualExecutionHasSettledAndStateIsAudited() throws Exception {
        Fixture fixture = new Fixture(temporary);
        CompletableFuture<ToolResult> actual = new CompletableFuture<>();
        CountDownLatch entered = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        fixture.action = arguments -> { entered.countDown(); return actual; };
        AgentModel model = (request, token) -> {
            requests.incrementAndGet();
            return CompletableFuture.completedFuture(AgentMessage.Assistant.tools(
                    List.of(new ToolCall("edit", "edit_file", "{\"path\":\"src/Module.bsl\"}"))));
        };
        Path store = temporary.newFolder("cancel-store").toPath();
        EmbeddedWorkerBackend backend = fixture.backend(model, new AtomicInteger());
        String id;
        try (WorkerService service = new WorkerService(store, fixture.root, backend, 30)) {
            id = service.submit(fixture.spec("active")).get("job_id").getAsString();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            JsonObject live = service.status(id, false);
            assertEquals("running_tool", live.getAsJsonObject("progress").get("phase").getAsString());
            JsonObject liveMetrics = live.getAsJsonObject("metrics");
            assertFalse(liveMetrics.get("durations_complete").getAsBoolean());
            assertEquals(1, liveMetrics.get("tool_calls").getAsInt());
            assertEquals(0, liveMetrics.get("tool_settled_calls").getAsInt());
            String queued = service.submit(fixture.spec("queued")).get("job_id").getAsString();
            service.cancel(id);
            await(() -> "CANCELLED".equals(service.status(id, false).get("status").getAsString()));
            assertTrue(service.status(id, false).get("worker_requires_verification").getAsBoolean());
            assertEquals("QUEUED", service.status(queued, false).get("status").getAsString());
            assertEquals(1, requests.get());
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "rejected");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 1);
            audit.addProperty("state_verified", true);
            assertThrows(IllegalStateException.class, () -> service.recordAudit(id, audit));
            actual.complete(ToolResult.success("Tool stopped"));
            await(() -> "INTERRUPTED".equals(service.status(queued, false).get("status").getAsString()));
            JsonObject settled = service.status(id, true);
            assertTrue("The actual backend settlement must survive recovery", settled.has("backend_settlement"));
            assertEquals("CANCELLED", settled.getAsJsonObject("backend_settlement").get("status").getAsString());
            assertEquals(1, settled.getAsJsonObject("metrics").get("tool_settled_calls").getAsInt());
            service.recordAudit(id, audit);
            assertFalse(service.status(id, false).get("worker_requires_verification").getAsBoolean());
            assertEquals(1, requests.get());
        }
        try (WorkerService restored = new WorkerService(store, fixture.root, backend)) {
            JsonObject settled = restored.status(id, true);
            assertEquals("CANCELLED", settled.get("status").getAsString());
            assertEquals("CANCELLED", settled.getAsJsonObject("backend_settlement").get("status").getAsString());
            assertEquals(1, settled.getAsJsonObject("metrics").get("tool_settled_calls").getAsInt());
            assertFalse(settled.get("worker_requires_verification").getAsBoolean());
            assertEquals(1, requests.get());
        }
    }

    @Test public void cancelWaitsForActualToolCompletionAndClosesOwnedSession() throws Exception {
        Fixture fixture = new Fixture(temporary);
        CompletableFuture<ToolResult> actual = new CompletableFuture<>();
        CountDownLatch entered = new CountDownLatch(1);
        fixture.action = arguments -> { entered.countDown(); return actual; };
        AtomicInteger closed = new AtomicInteger();
        AgentModel model = (request, token) -> CompletableFuture.completedFuture(AgentMessage.Assistant.tools(
                List.of(new ToolCall("edit", "edit_file", "{\"path\":\"src/Module.bsl\"}"))));
        EmbeddedWorkerBackend backend = fixture.backend(model, closed);
        WorkerBackend.Run run = backend.start("cancel", fixture.spec("cancel"), null);
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        assertEquals(WorkerBackend.Phase.RUNNING_TOOL, run.activity().phase());
        assertEquals(List.of("edit_file"), run.activity().tools());
        run.cancel();
        assertFalse(actual.isCancelled());
        assertFalse(run.result().isDone());
        assertEquals(0, closed.get());
        actual.complete(ToolResult.success("Stopped"));
        JsonObject result = run.result().get(3, TimeUnit.SECONDS);
        assertEquals("CANCELLED", result.get("status").getAsString());
        assertTrue(result.get("requires_state_verification").getAsBoolean());
        assertEquals(1, closed.get());
        assertEquals(1, result.getAsJsonObject("metrics").get("tool_settled_calls").getAsInt());
    }

    @Test public void timeoutWaitsForActualToolCompletion() throws Exception {
        Fixture fixture = new Fixture(temporary);
        CompletableFuture<ToolResult> actual = new CompletableFuture<>();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        fixture.action = arguments -> { started.countDown(); return actual; };
        AgentModel model = (request, token) -> {
            token.onCancel(cancelled::countDown);
            return CompletableFuture.completedFuture(AgentMessage.Assistant.tools(
                    List.of(new ToolCall("edit", "edit_file", "{\"path\":\"src/Module.bsl\"}"))));
        };
        JsonObject spec = fixture.spec("timeout");
        spec.addProperty("timeout_ms", 500);
        WorkerBackend.Run run = fixture.backend(model, new AtomicInteger()).start("timeout", spec, null);
        assertTrue(started.await(3, TimeUnit.SECONDS));
        assertTrue(cancelled.await(3, TimeUnit.SECONDS));
        assertFalse(run.result().isDone());
        assertFalse(actual.isCancelled());
        actual.complete(ToolResult.success("Stopped"));
        assertEquals("TIMED_OUT", run.result().get(3, TimeUnit.SECONDS).get("status").getAsString());
    }

    @Test public void durableQuestionAnswerAndContinuationPreventDependentWrite() throws Exception {
        Fixture fixture = new Fixture(temporary);
        AtomicInteger modelRequests = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        JsonObject question = new JsonObject();
        question.addProperty("reason", "architecture_conflict");
        question.addProperty("question", "Keep the existing public entry point?");
        question.addProperty("evidence", "The task source uses an exported method.");
        question.addProperty("impact", "Changing it would break callers.");
        question.addProperty("options", "Keep the current entry point.");
        question.addProperty("partial_work", "No file changes performed.");
        EmbeddedWorkerBackend backend = new EmbeddedWorkerBackend((id, spec, task, questions) -> {
            AtomicInteger step = new AtomicInteger();
            AgentModel model = (request, token) -> {
                modelRequests.incrementAndGet();
                if (!spec.has("architect_clarification")) {
                    return CompletableFuture.completedFuture(AgentMessage.Assistant.tools(List.of(
                            new ToolCall("question", "ask_architect", question.toString()),
                            new ToolCall("dependent", "edit_file", "{\"path\":\"src/Module.bsl\"}"))));
                }
                assertTrue(((AgentMessage.Text) request.messages().get(1)).content().contains("Keep the exported method"));
                assertTrue(((AgentMessage.Text) request.messages().get(0)).content().contains("Approved clarified architecture"));
                return CompletableFuture.completedFuture(step.getAndIncrement() == 0
                        ? AgentMessage.Assistant.tools(List.of(new ToolCall("edit", "edit_file", "{\"path\":\"src/Module.bsl\"}")))
                        : AgentMessage.Assistant.text("Completed within approved scope"));
            };
            return new EmbeddedWorkerBackend.Session(model, fixture.tools(spec, questions), closed::incrementAndGet);
        });
        try (WorkerService service = new WorkerService(temporary.newFolder("store").toPath(), fixture.root, backend)) {
            JsonObject spec = fixture.spec("question");
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> "WAITING_ARCHITECT".equals(service.status(id, false).get("status").getAsString()));
            JsonObject waiting = service.status(id, true);
            assertEquals("original", Files.readString(fixture.module));
            assertEquals(1, modelRequests.get());
            assertEquals(0, fixture.dispatches.get());
            JsonObject reply = new JsonObject();
            reply.addProperty("answer_id", "approved-1");
            reply.addProperty("question_id", waiting.getAsJsonObject("result").getAsJsonObject("question").get("question_id").getAsString());
            reply.addProperty("specification_sha256", waiting.get("specification_sha256").getAsString());
            reply.addProperty("message", "Keep the exported method");
            reply.addProperty("classification", "new_execution_fact");
            reply.addProperty("elapsed_ms", 1.0);
            reply.add("verified_inputs", waiting.get("inputs_after"));
            JsonObject revised = spec.getAsJsonObject("assignment").deepCopy();
            revised.addProperty("architecture", "Approved clarified architecture, keep the exported method");
            reply.add("revised_assignment", revised);
            service.recordAnswer(id, reply);
            JsonObject continuation = spec.deepCopy();
            continuation.addProperty("request_id", "continuation");
            continuation.addProperty("previous_job_id", id);
            continuation.addProperty("architect_answer_id", "approved-1");
            continuation.addProperty("attempt", 2);
            assertThrows(IllegalArgumentException.class, () -> service.submit(continuation));
            continuation.add("assignment", revised.deepCopy());
            JsonObject widened = continuation.deepCopy();
            widened.getAsJsonObject("assignment").addProperty("architecture", "Unapproved replacement");
            assertThrows(IllegalArgumentException.class, () -> service.submit(widened));
            String resumed = service.submitPrepared(continuation).get("job_id").getAsString();
            await(() -> "COMPLETED".equals(service.status(resumed, false).get("status").getAsString()));
            assertEquals("edited", Files.readString(fixture.module));
            assertEquals(1, fixture.dispatches.get());
            assertEquals(3, modelRequests.get());
            assertEquals(2, closed.get());
        }
    }

    static final class Fixture {
        final Path root;
        final Path module;
        final AtomicInteger dispatches = new AtomicInteger();
        final AtomicBoolean open = new AtomicBoolean(true);
        final AtomicBoolean linkOutside = new AtomicBoolean();
        final IProject project;
        Map<String, Object> lastArguments;
        ToolExecutionContext lastContext;
        Function<Map<String, Object>, CompletableFuture<ToolResult>> action;
        Map<String, ITool> available;

        Fixture(TemporaryFolder temporary) throws Exception {
            root = temporary.newFolder().toPath().toRealPath();
            module = root.resolve("src/Module.bsl");
            Files.createDirectories(module.getParent());
            Files.writeString(module, "original");
            Files.writeString(root.resolve("src/Hidden.bsl"), "hidden");
            project = (IProject) Proxy.newProxyInstance(IProject.class.getClassLoader(), new Class<?>[] { IProject.class },
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "exists" -> true;
                        case "isOpen" -> open.get();
                        case "getName" -> "LogicalProject";
                        case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(root.toString());
                        case "getFile" -> Proxy.newProxyInstance(IFile.class.getClassLoader(), new Class<?>[] { IFile.class },
                                (file, operation, values) -> switch (operation.getName()) {
                                    case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString((linkOutside.get()
                                            ? root.getParent().resolve("outside") : root.resolve(arguments[0].toString())).toString());
                                    case "exists" -> Files.exists(root.resolve(arguments[0].toString()));
                                    default -> null;
                                });
                        default -> null;
                    });
            action = arguments -> {
                try { Files.writeString(module, "edited"); }
                catch (Exception failure) { return CompletableFuture.failedFuture(failure); }
                return CompletableFuture.completedFuture(ToolResult.success("Done"));
            };
            available = Map.of("read_file", tool("read_file", "{\"type\":\"object\"}"),
                    "edit_file", tool("edit_file", "{\"type\":\"object\"}"));
        }

        JsonObject spec(String request) {
            JsonObject spec = new JsonObject();
            spec.addProperty("request_id", request);
            spec.addProperty("task", "Apply the approved isolated change");
            spec.addProperty("project_path", root.toString());
            spec.addProperty("profile", "code");
            spec.addProperty("provider_id", "fake-provider");
            spec.addProperty("model", "fake-model");
            spec.addProperty("max_steps", 4);
            spec.addProperty("timeout_ms", 5000);
            spec.addProperty("experiment_arm", "synthetic-contract");
            spec.add("allowed_tools", array("read_file", "edit_file", "ask_architect"));
            spec.add("input_files", array("src/Module.bsl"));
            JsonObject assignment = new JsonObject();
            assignment.addProperty("schema_version", 1);
            assignment.addProperty("architecture", "Keep the existing public interface");
            assignment.addProperty("configuration", "Synthetic acceptance configuration, version1");
            assignment.addProperty("bsp", "BSP is absent in this synthetic fixture");
            assignment.addProperty("rules", "Use the supplied public interface");
            assignment.addProperty("acceptance_criteria", "Only the assigned module may change");
            assignment.add("read_files", array("src/Module.bsl"));
            assignment.add("write_files", array("src/Module.bsl"));
            assignment.add("tests", array("Suite.Happy"));
            spec.add("assignment", assignment);
            return spec;
        }

        ITool tool(String name, String schema) {
            return new ITool() {
                @Override public String getName() { return name; }
                @Override public String getDescription() { return "Synthetic assigned tool"; }
                @Override public String getParameterSchema() { return schema; }
                @Override public CompletableFuture<ToolResult> execute(Map<String, Object> parameters) {
                    throw new AssertionError("Explicit project context required");
                }
                @Override public CompletableFuture<ToolResult> execute(Map<String, Object> parameters, ToolExecutionContext context) {
                    dispatches.incrementAndGet();
                    lastArguments = parameters;
                    lastContext = context;
                    return action.apply(parameters);
                }
            };
        }

        ScopedWorkerToolRuntime tools(JsonObject spec, java.util.function.Consumer<JsonObject> questions) throws java.io.IOException {
            return new ScopedWorkerToolRuntime(new PreparedWorkerTask(spec), project,
                    spec.get("profile").getAsString(), "synthetic-job", available, questions);
        }

        EmbeddedWorkerBackend backend(AgentModel model, AtomicInteger closed) {
            return new EmbeddedWorkerBackend((id, spec, task, questions) ->
                    new EmbeddedWorkerBackend.Session(model, tools(spec, questions), closed::incrementAndGet));
        }
    }

    private static JsonObject args(String key, String value) {
        JsonObject result = new JsonObject();
        result.addProperty(key, value);
        return result;
    }

    private static JsonObject args(String key, String value, String flag, boolean enabled) {
        JsonObject result = args(key, value);
        result.addProperty(flag, enabled);
        return result;
    }

    private static JsonArray array(String... values) {
        JsonArray result = new JsonArray();
        for (String value : values) result.add(value);
        return result;
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean());
    }
}

/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

public class CodexWorkerModelTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void installedPluginsAreDisabledInTheProductionCommand() throws Exception {
        var command = CodexWorkerModel.class.getDeclaredMethod("command", Path.class);
        command.setAccessible(true);
        assertTrue(((List<?>) command.invoke(null, Path.of("codex.exe"))).contains("features.plugins=false"));
    }

    @Test(timeout = 20000) public void toolResultsPassThroughTheOriginalWorkerTranscript() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexWorkerModel model = model(root, "normal")) {
            AgentModel.Request initial = request();
            AgentMessage.Assistant call = model.complete(initial, CancellationToken.none()).toCompletableFuture().get();
            assertEquals("read_file", call.toolCalls().get(0).name());
            List<AgentMessage> messages = new ArrayList<>(initial.messages());
            messages.add(call);
            messages.add(new AgentMessage.Tool("call-1", "read_file",
                    ToolExecutionResult.success(new JsonPrimitive("actual-source-result"))));
            AgentMessage.Assistant finalAnswer = model.complete(new AgentModel.Request(messages, initial.tools()),
                    CancellationToken.none()).toCompletableFuture().get();
            assertTrue(finalAnswer.text().orElseThrow().contains("actual-source-result"));
        }
        assertTrue(Files.isRegularFile(root.resolve("closed")));
    }

    @Test(timeout = 20000) public void architectToolHandoffClosesTheOwnedRemoteTurn() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexWorkerModel model = model(root, "architect")) {
            AgentModel.Request initial = request();
            AgentMessage.Assistant first = model.complete(initial, CancellationToken.none()).toCompletableFuture().get();
            List<AgentMessage> messages = new ArrayList<>(initial.messages());
            messages.add(first);
            messages.add(new AgentMessage.Tool("call-1", "read_file", ToolExecutionResult.success(new JsonObject())));
            AgentMessage.Assistant question = model.complete(new AgentModel.Request(messages, initial.tools()),
                    CancellationToken.none()).toCompletableFuture().get();
            assertEquals("ask_architect", question.toolCalls().get(0).name());
        }
        assertEquals("interrupted", Files.readString(root.resolve("terminal")));
        assertTrue(Files.isRegularFile(root.resolve("closed")));
    }

    @Test(timeout = 20000) public void completionCallbacksCanCloseTheModelOnItsOwnExecutor() throws Exception {
        Path root = temporary.newFolder().toPath();
        CodexWorkerModel model = model(root, "normal");
        try {
            model.complete(request(), CancellationToken.none()).thenAccept(answer -> {
                assertEquals("Codex-worker-model", Thread.currentThread().getName());
                try { model.close(); }
                catch (Exception failure) { throw new IllegalStateException(failure); }
            }).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals("interrupted", Files.readString(root.resolve("terminal")));
        } finally {
            model.close();
        }
    }

    @Test(timeout = 20000) public void inheritedMcpIsDisabledAtProcessStartupBeforeCreatingTheThread() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexWorkerModel model = model(root, "global-required")) {
            assertEquals("read_file", model.complete(request(), CancellationToken.none()).toCompletableFuture()
                    .get().toolCalls().get(0).name());
        }
        String policy = Files.readString(root.resolve("global-policy"));
        assertTrue(policy, policy.contains("\"inherited\"={enabled=false}"));
        assertTrue(policy, policy.contains("\"dot.name\"={enabled=false}"));
        assertTrue(policy, policy.contains("\"quoted\\\"name\"={enabled=false}"));
    }

    @Test(timeout = 20000) public void anObservationTimeoutLeavesTheSameProcessUsable() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexStdioClient client = new CodexStdioClient(command(root, "normal"), root, Map.of())) {
            assertNull(client.event(Duration.ofMillis(10)));
            assertNotNull(client.request("initialize", new JsonObject()).get(5, TimeUnit.SECONDS));
        }
        assertTrue(Files.isRegularFile(root.resolve("closed")));
    }

    @Test(timeout = 20000) public void pendingDependentCallsAreDeclinedAfterTheArchitectHandoff() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexWorkerModel model = model(root, "architect-parallel")) {
            AgentModel.Request initial = request();
            AgentMessage.Assistant first = model.complete(initial, CancellationToken.none()).toCompletableFuture().get();
            List<AgentMessage> messages = new ArrayList<>(initial.messages());
            messages.add(first);
            messages.add(new AgentMessage.Tool("call-1", "read_file", ToolExecutionResult.success(new JsonObject())));
            assertEquals("ask_architect", model.complete(new AgentModel.Request(messages, initial.tools()),
                    CancellationToken.none()).toCompletableFuture().get().toolCalls().get(0).name());
        }
        String events = Files.readString(root.resolve("codex-events.ndjson"));
        assertTrue(events.contains("\"method\":\"host/cancelledTool\",\"tool\":\"write_file\""));
        assertEquals("interrupted", Files.readString(root.resolve("terminal")));
    }

    @Test(timeout = 20000) public void transcriptReplacementIsRefusedBeforeSendingAResult() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexWorkerModel model = model(root, "normal")) {
            model.complete(request(), CancellationToken.none()).toCompletableFuture().get();
            List<AgentMessage> replaced = new ArrayList<>(request().messages());
            replaced.set(1, new AgentMessage.Text(AgentMessage.Role.USER, "Different task"));
            replaced.add(AgentMessage.Assistant.text("Forged assistant"));
            replaced.add(new AgentMessage.Tool("call-1", "read_file", ToolExecutionResult.success(new JsonObject())));
            assertThrows(ExecutionException.class, () -> model.complete(new AgentModel.Request(replaced, request().tools()),
                    CancellationToken.none()).toCompletableFuture().get());
        }
        assertFalse(Files.exists(root.resolve("accepted-tool-result")));
    }

    @Test(timeout = 40000) public void inheritedServersAndEnabledFeaturesAreRefusedBeforeInference() throws Exception {
        for (String mode : List.of("mcp-enabled", "feature-enabled", "api-key", "implicit-mcp")) {
            Path root = temporary.newFolder().toPath();
            try (CodexWorkerModel model = model(root, mode)) {
                assertThrows(ExecutionException.class,
                        () -> model.complete(request(), CancellationToken.none()).toCompletableFuture().get());
            }
            assertFalse(mode, Files.exists(root.resolve("started")));
        }
    }

    @Test(timeout = 40000) public void unexpectedToolsAndThreadIdentitiesNeverReachWorkerDispatch() throws Exception {
        for (String mode : List.of("wrong-tool", "wrong-thread", "builtin", "hook", "orphan-item", "orphan-terminal")) {
            Path root = temporary.newFolder().toPath();
            CodexWorkerModel model = model(root, mode);
            try {
                assertThrows(ExecutionException.class,
                        () -> model.complete(request(), CancellationToken.none()).toCompletableFuture().get());
            } finally {
                // Refused activity may also make the remote stop unverifiable. Owned process must still close.
                try { model.close(); } catch (Exception stateRequiresVerification) { }
            }
            assertTrue(mode, Files.isRegularFile(root.resolve("closed")));
            assertFalse(mode, Files.exists(root.resolve("accepted-tool-result")));
        }
    }

    @Test(timeout = 20000) public void cancellationSettlesTheRemoteTurnAndOwnedProcess() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexWorkerModel model = model(root, "waiting")) {
            CancellationSource cancellation = new CancellationSource();
            var result = model.complete(request(), cancellation).toCompletableFuture();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(root.resolve("started")) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(Files.exists(root.resolve("started")));
            cancellation.cancel();
            assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        }
        assertEquals("interrupted", Files.readString(root.resolve("terminal")));
        assertTrue(Files.isRegularFile(root.resolve("closed")));
    }

    @Test(timeout = 20000) public void cancellationDuringSetupDoesNotCreateAThread() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexWorkerModel model = model(root, "slow-config")) {
            CancellationSource cancellation = new CancellationSource();
            var result = model.complete(request(), cancellation).toCompletableFuture();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(root.resolve("config-started")) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(Files.exists(root.resolve("config-started")));
            cancellation.cancel();
            assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        }
        assertFalse(Files.exists(root.resolve("thread-created")));
    }

    @Test(timeout = 20000) public void cancellationBeforeTheTurnStartReplyStillInterruptsTheOwnedTurn() throws Exception {
        Path root = temporary.newFolder().toPath();
        CodexWorkerModel model = model(root, "delayed-turn-start");
        ProcessHandle peer = null;
        try {
            CancellationSource cancellation = new CancellationSource();
            var result = model.complete(request(), cancellation).toCompletableFuture();
            CodexStdioClient client = awaitUnansweredTurnStart(model, root);
            peer = ProcessHandle.of(client.pid()).orElseThrow();
            assertFalse(Files.exists(root.resolve("turn-start-reply-sent")));
            cancellation.cancel();
            try {
                result.get(1500, TimeUnit.MILLISECONDS);
                fail("A cancelled turn must not complete normally");
            } catch (ExecutionException | CancellationException | TimeoutException expected) {
                // The baseline exits its RPC wait here. An ownership-preserving implementation waits for the reply.
            }
            Files.writeString(root.resolve("release-turn-start"), "release");
            assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        } finally {
            Files.writeString(root.resolve("release-turn-start"), "release");
            model.close();
        }
        assertNotNull(peer);
        assertFalse("Owned peer must exit after cancellation cleanup", peer.isAlive());
        assertTrue("The turn created before its RPC reply was never interrupted",
                Files.isRegularFile(root.resolve("interrupt-identities")));
        List<String> interrupts = Files.readAllLines(root.resolve("interrupt-identities"));
        assertEquals("Exactly one owned turn must be interrupted", 1, interrupts.size());
        JsonObject identity = JsonParser.parseString(interrupts.get(0)).getAsJsonObject();
        assertEquals("thread-1", identity.get("threadId").getAsString());
        assertEquals("turn-1", identity.get("turnId").getAsString());
        assertEquals("interrupted", Files.readString(root.resolve("terminal")));
        assertEquals("interrupted", model.sessionReceipt().get("terminal_status").getAsString());
    }

    private CodexStdioClient awaitUnansweredTurnStart(CodexWorkerModel model, Path root) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(root.resolve("turn-start-before-reply")) && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue("Fake peer did not allocate the remote turn", Files.exists(root.resolve("turn-start-before-reply")));
        var clientField = CodexWorkerModel.class.getDeclaredField("client");
        clientField.setAccessible(true);
        CodexStdioClient client = (CodexStdioClient) clientField.get(model);
        var eventsField = CodexStdioClient.class.getDeclaredField("events");
        eventsField.setAccessible(true);
        java.util.Collection<?> events = (java.util.Collection<?>) eventsField.get(client);
        while (System.nanoTime() < deadline) {
            boolean observed = events.stream().map(JsonObject.class::cast)
                    .anyMatch(event -> "turn/started".equals(event.get("method").getAsString())
                            && "thread-1".equals(event.getAsJsonObject("params").get("threadId").getAsString())
                            && "turn-1".equals(event.getAsJsonObject("params").getAsJsonObject("turn").get("id").getAsString()));
            if (observed) return client;
            Thread.sleep(10);
        }
        throw new AssertionError("The stdio reader did not receive the allocated turn before cancellation");
    }

    @Test(timeout = 40000) public void cumulativeUsageIsRetainedOnceAndMalformedUsageIsMarked() throws Exception {
        for (String mode : List.of("usage", "invalid-usage")) {
            Path root = temporary.newFolder().toPath();
            CodexWorkerModel model = model(root, mode);
            try (model) {
                AgentModel.Request initial = request();
                AgentMessage.Assistant first = model.complete(initial, CancellationToken.none()).toCompletableFuture().get();
                List<AgentMessage> messages = new ArrayList<>(initial.messages());
                messages.add(first);
                messages.add(new AgentMessage.Tool("call-1", "read_file", ToolExecutionResult.success(new JsonObject())));
                model.complete(new AgentModel.Request(messages, initial.tools()), CancellationToken.none()).toCompletableFuture().get();
            }
            JsonObject receipt = model.sessionReceipt();
            assertEquals("completed", receipt.get("terminal_status").getAsString());
            assertEquals("unavailable", receipt.get("http_request_count_status").getAsString());
            if ("usage".equals(mode)) {
                assertEquals("reported_at_close", receipt.get("usage_status").getAsString());
                assertEquals(15, receipt.getAsJsonObject("reported_usage").get("totalTokens").getAsInt());
            } else assertEquals("invalid", receipt.get("usage_status").getAsString());
        }
    }

    private CodexWorkerModel model(Path root, String mode) throws Exception {
        return new CodexWorkerModel(command(root, mode), root, Map.of(), "fixture-model", "low");
    }

    private List<String> command(Path root, String mode) throws Exception {
        Path arguments = root.resolve("fake-java.args");
        String text = "-Xmx64m\n-XX:ActiveProcessorCount=2\n-classpath\n\""
                + System.getProperty("java.class.path").replace('\\', '/') + "\"\n"
                + FakeServer.class.getName() + "\n" + mode + "\n\"" + root.toString().replace('\\', '/') + "\"\n";
        Files.writeString(arguments, text);
        String executable = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        return List.of(executable, "@" + arguments);
    }

    private AgentModel.Request request() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        return new AgentModel.Request(List.of(new AgentMessage.Text(AgentMessage.Role.SYSTEM, "Assigned context"),
                new AgentMessage.Text(AgentMessage.Role.USER, "Assigned task")),
                List.of(new ToolDefinition("read_file", "Read assigned source", schema),
                        new ToolDefinition("ask_architect", "Ask architect", schema)));
    }

    public static final class FakeServer {
        public static void main(String[] args) throws Exception {
            String mode = args[0];
            Path root = Path.of(args[1]);
            String globalPolicy = java.util.Arrays.stream(args).filter(value -> value.startsWith("mcp_servers=")).findFirst().orElse("");
            boolean interrupted = false;
            try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = input.readLine()) != null) {
                    JsonObject message = JsonParser.parseString(line).getAsJsonObject();
                    if (!message.has("method")) {
                        if (interrupted) continue;
                        Files.writeString(root.resolve("accepted-tool-result"), line);
                        if ("architect".equals(mode) || "architect-parallel".equals(mode)) {
                            call(mode, "ask_architect", "call-2");
                            if ("architect-parallel".equals(mode)) call(mode, "write_file", "unassigned-dependent-call");
                        } else {
                            if ("usage".equals(mode) || "invalid-usage".equals(mode)) {
                                JsonObject total = new JsonObject();
                                total.addProperty("inputTokens", 10); total.addProperty("outputTokens", 5);
                                total.addProperty("totalTokens", "invalid-usage".equals(mode) ? 16 : 15);
                                JsonObject usage = new JsonObject(); usage.add("total", total);
                                JsonObject parameters = parameters(); parameters.add("tokenUsage", usage);
                                event("thread/tokenUsage/updated", parameters);
                                event("thread/tokenUsage/updated", parameters);
                            }
                            JsonObject item = object("type", "agentMessage", "text", message.get("result").toString());
                            JsonObject parameters = parameters();
                            parameters.add("item", item);
                            event("item/completed", parameters);
                            completed(root, "completed");
                        }
                        continue;
                    }
                    String method = message.get("method").getAsString();
                    if (!message.has("id")) continue;
                    JsonObject result = new JsonObject();
                    switch (method) {
                    case "account/read": result.add("account", object("type", "api-key".equals(mode) ? "apiKey" : "chatgpt")); break;
                    case "experimentalFeature/list":
                        JsonArray data = new JsonArray();
                        for (String name : CodexWorkerModel.DISABLED_FEATURES) {
                            JsonObject flag = object("name", name);
                            flag.addProperty("enabled", "feature-enabled".equals(mode) && "multi_agent".equals(name));
                            data.add(flag);
                        }
                        JsonObject host = object("name", "code_mode_host"); host.addProperty("enabled", true); data.add(host);
                        result.add("data", data); break;
                    case "config/read":
                        if ("slow-config".equals(mode)) {
                            Files.writeString(root.resolve("config-started"), "started");
                            Thread.sleep(1500);
                        }
                        JsonObject servers = new JsonObject(); servers.add("inherited", object("url", "http://invalid.invalid"));
                        servers.add("dot.name", object("url", "http://invalid.invalid"));
                        servers.add("quoted\"name", object("url", "http://invalid.invalid"));
                        for (String name : servers.keySet()) servers.getAsJsonObject(name).addProperty("enabled", globalPolicy.isEmpty());
                        JsonObject config = new JsonObject(); config.add("mcp_servers", servers);
                        JsonObject configuredFeatures = new JsonObject();
                        for (String name : CodexWorkerModel.DISABLED_CONFIG_FEATURES) configuredFeatures.addProperty(name, false);
                        config.add("features", configuredFeatures); result.add("config", config); break;
                    case "thread/start":
                        Files.writeString(root.resolve("thread-created"), "created");
                        Files.writeString(root.resolve("global-policy"), globalPolicy);
                        result.add("thread", object("id", "thread-1")); break;
                    case "mcpServerStatus/list":
                        JsonArray statuses = new JsonArray();
                        boolean enabled = "mcp-enabled".equals(mode) || "global-required".equals(mode) && globalPolicy.isEmpty();
                        JsonObject status = object("name", "inherited", "runtimeStatus", enabled ? "ready" : "disabled");
                        status.add("tools", new JsonObject()); statuses.add(status);
                        if ("implicit-mcp".equals(mode)) {
                            JsonObject implicit = object("name", "runtime-only", "runtimeStatus", "connected");
                            JsonObject tools = new JsonObject(); tools.add("unassigned", new JsonObject());
                            implicit.add("tools", tools); statuses.add(implicit);
                        }
                        result.add("data", statuses); break;
                    case "turn/start":
                        result.add("turn", object("id", "turn-1"));
                        if ("delayed-turn-start".equals(mode)) {
                            JsonObject started = object("threadId", "thread-1");
                            started.add("turn", object("id", "turn-1", "status", "inProgress"));
                            event("turn/started", started);
                            Files.writeString(root.resolve("turn-start-before-reply"), "started");
                            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                            while (!Files.exists(root.resolve("release-turn-start")) && System.nanoTime() < deadline) Thread.sleep(10);
                            if (!Files.exists(root.resolve("release-turn-start"))) throw new IllegalStateException("Turn-start reply latch expired");
                        }
                        break;
                    case "turn/interrupt":
                        if ("delayed-turn-start".equals(mode)) Files.writeString(root.resolve("interrupt-identities"),
                                message.get("params") + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                        interrupted = true;
                        break;
                    default: break;
                    }
                    JsonObject reply = new JsonObject(); reply.add("id", message.get("id")); reply.add("result", result); emit(reply);
                    if ("turn/start".equals(method)) {
                        if ("delayed-turn-start".equals(mode)) Files.writeString(root.resolve("turn-start-reply-sent"), "sent");
                        Files.writeString(root.resolve("started"), "started");
                        if ("hook".equals(mode)) event("hook/started", parameters());
                        else if ("builtin".equals(mode)) {
                            JsonObject parameters = parameters(); parameters.add("item", object("type", "commandExecution"));
                            event("item/started", parameters);
                        } else if ("orphan-item".equals(mode) || "orphan-terminal".equals(mode)) {
                            JsonObject parameters = "orphan-item".equals(mode) ? new JsonObject() : parameters();
                            parameters.add("item", object("type", "agentMessage", "text", "Orphan result"));
                            event("item/completed", parameters);
                            if ("orphan-terminal".equals(mode)) {
                                JsonObject terminal = new JsonObject(); terminal.add("turn", object("id", "turn-1", "status", "completed"));
                                event("turn/completed", terminal);
                            } else completed(root, "completed");
                        } else if (!"waiting".equals(mode) && !"delayed-turn-start".equals(mode)) call(mode, "read_file", "call-1");
                    }
                    if ("turn/interrupt".equals(method)) completed(root, "interrupted");
                }
            } finally { Files.writeString(root.resolve("closed"), "closed"); }
        }

        private static void call(String mode, String tool, String id) {
            JsonObject parameters = parameters();
            if ("wrong-thread".equals(mode)) parameters.addProperty("threadId", "different-thread");
            parameters.addProperty("tool", "wrong-tool".equals(mode) ? "unassigned_tool" : tool);
            parameters.addProperty("callId", id);
            parameters.add("arguments", new JsonObject());
            JsonObject message = object("method", "item/tool/call", "id", id);
            message.add("params", parameters); emit(message);
        }

        private static void completed(Path root, String status) throws Exception {
            Files.writeString(root.resolve("terminal"), status);
            JsonObject parameters = parameters(); parameters.add("turn", object("id", "turn-1", "status", status));
            event("turn/completed", parameters);
        }

        private static JsonObject parameters() { return object("threadId", "thread-1", "turnId", "turn-1"); }
        private static void event(String method, JsonObject parameters) {
            JsonObject message = object("method", method); message.add("params", parameters); emit(message);
        }
        private static void emit(JsonObject value) { System.out.println(value); System.out.flush(); }
        private static JsonObject object(String... values) {
            JsonObject object = new JsonObject();
            for (int index = 0; index < values.length; index += 2) object.addProperty(values[index], values[index + 1]);
            return object;
        }
    }
}

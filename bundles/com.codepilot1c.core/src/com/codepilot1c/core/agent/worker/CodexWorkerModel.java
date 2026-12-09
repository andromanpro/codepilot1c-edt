/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentModel;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolCall;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** App-server proposes calls. The existing agent runtime alone executes assigned tools. */
final class CodexWorkerModel implements AgentModel, AutoCloseable {
    static final List<String> DISABLED_FEATURES = List.of("shell_tool", "shell_snapshot", "multi_agent",
            "view_image", "sleep_tool", "apps", "memories", "hooks", "request_permissions_tool");
    static final List<String> DISABLED_CONFIG_FEATURES = List.of("remote_plugin", "auth_elicitation", "tool_suggest");
    private final List<String> command;
    private final Path cwd;
    private final Map<String, String> environment;
    private final String model;
    private final String effort;
    private volatile Thread executorThread;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(action -> {
        Thread thread = new Thread(action, "Codex-worker-model");
        thread.setDaemon(true);
        executorThread = thread;
        return thread;
    });
    private final AtomicBoolean completing = new AtomicBoolean();
    private volatile CodexStdioClient client;
    private volatile String threadId;
    private volatile String turnId;
    private JsonObject pendingCall;
    private List<AgentMessage> transcript;
    private List<ToolDefinition> catalog;
    private AgentMessage.Assistant offered;
    private volatile boolean terminal;
    private String terminalStatus = "not_started";
    private JsonObject reportedUsage;
    private boolean invalidUsage;
    private long retainedEventBytes;
    private String protocolPhase = "unstarted";

    CodexWorkerModel(Path executable, Path cwd, Path codexHome, String proxy, String model, String effort) {
        this(command(executable), cwd, Map.of("HTTP_PROXY", proxy, "HTTPS_PROXY", proxy, "ALL_PROXY", proxy,
                "http_proxy", proxy, "https_proxy", proxy, "all_proxy", proxy,
                "NO_PROXY", "127.0.0.1,localhost", "no_proxy", "127.0.0.1,localhost",
                "CODEX_HOME", codexHome.toString()), model, effort);
    }

    CodexWorkerModel(List<String> command, Path cwd, Map<String, String> environment, String model, String effort) {
        this.command = List.copyOf(command);
        this.cwd = cwd;
        this.environment = Map.copyOf(environment);
        this.model = model;
        this.effort = effort;
    }

    private static List<String> command(Path executable) {
        List<String> values = new ArrayList<>(List.of(executable.toString(), "app-server", "--stdio", "--strict-config"));
        for (String feature : DISABLED_FEATURES) values.addAll(List.of("-c", "features." + feature + "=false"));
        for (String feature : DISABLED_CONFIG_FEATURES) values.addAll(List.of("-c", "features." + feature + "=false"));
        values.addAll(List.of("-c", "features.code_mode_host=true", "-c", "features.plugins=false",
                "-c", "model_provider=\"openai\"", "-c", "web_search=\"disabled\"",
                "-c", "project_doc_max_bytes=0", "-c", "skills.include_instructions=false",
                "-c", "skills.bundled.enabled=false"));
        return values;
    }

    @Override public CompletionStage<AgentMessage.Assistant> complete(Request request, CancellationToken token) {
        if (!completing.compareAndSet(false, true)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Concurrent Codex model handoff"));
        }
        return CompletableFuture.supplyAsync(() -> {
            try (var registration = token.onCancel(this::interrupt)) {
                if (token.isCancelled()) throw new CancellationException();
                if (client == null) start(request, token);
                else resume(request);
                AgentMessage.Assistant answer = awaitAnswer(token);
                transcript = request.messages();
                offered = answer;
                return answer;
            } catch (IOException | InterruptedException | RuntimeException error) {
                JsonObject diagnostic = object("method", "host/transportFailure", "phase", protocolPhase,
                        "exception", error.getClass().getName());
                if (error instanceof IOException) diagnostic.addProperty("message", error.getMessage());
                try { retain(diagnostic); } catch (IOException unavailable) { /* Preserve the primary failure. */ }
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                if (token.isCancelled()) throw new CancellationException();
                throw new IllegalStateException("Codex worker transport failed", error);
            } finally {
                completing.set(false);
            }
        }, executor);
    }

    private void start(Request request, CancellationToken token) throws IOException, InterruptedException {
        if (request.messages().size() != 2 || !(request.messages().get(0) instanceof AgentMessage.Text system)
                || system.role() != AgentMessage.Role.SYSTEM || !(request.messages().get(1) instanceof AgentMessage.Text user)
                || user.role() != AgentMessage.Role.USER) {
            throw new IOException("Invalid initial Codex worker transcript");
        }
        Files.createDirectories(cwd);
        Path probe = cwd.resolve("configuration-probe");
        Files.createDirectories(probe);
        initialize(command, probe, token);
        JsonObject readConfig = object("cwd", cwd.toString());
        readConfig.addProperty("includeLayers", false);
        JsonObject inherited = rpc("config/read", readConfig, token).getAsJsonObject("config").getAsJsonObject("mcp_servers");
        StringBuilder disabledTable = new StringBuilder("{");
        if (inherited != null) {
            for (String name : new java.util.TreeSet<>(inherited.keySet())) {
                if (disabledTable.length() > 1) disabledTable.append(',');
                disabledTable.append(new JsonPrimitive(name)).append("={enabled=false}");
            }
        }
        disabledTable.append('}');
        if (disabledTable.length() > 24000) throw new IOException("Codex MCP policy exceeds the command limit");
        client.close();
        List<String> isolatedCommand = new ArrayList<>(command);
        String override = "mcp_servers=" + disabledTable;
        // ProcessBuilder otherwise loses embedded TOML key quotes on Windows.
        if (System.getProperty("os.name", "").startsWith("Windows")) override = windowsArgument(override);
        isolatedCommand.addAll(List.of("-c", override));
        initialize(isolatedCommand, cwd, token);
        JsonObject account = rpc("account/read", bool("refreshToken", false), token).getAsJsonObject("account");
        if (account == null || !"chatgpt".equals(text(account, "type"))) {
            throw new IOException("Existing ChatGPT subscription authentication required");
        }
        JsonObject features = rpc("experimentalFeature/list", number("limit", 100), token);
        JsonObject flags = new JsonObject();
        for (JsonElement item : features.getAsJsonArray("data")) {
            JsonObject feature = item.getAsJsonObject();
            flags.add(text(feature, "name"), feature.get("enabled"));
        }
        for (String feature : DISABLED_FEATURES) {
            if (!flags.has(feature) || flags.get(feature).getAsBoolean()) throw new IOException("Codex feature policy unavailable for " + feature);
        }
        if (!flags.has("code_mode_host") || !flags.get("code_mode_host").getAsBoolean()) {
            throw new IOException("Codex dynamic-tool transport unavailable");
        }
        JsonObject effective = rpc("config/read", readConfig, token).getAsJsonObject("config");
        JsonObject configuredFeatures = effective.getAsJsonObject("features");
        for (String feature : DISABLED_CONFIG_FEATURES) {
            if (configuredFeatures == null || !configuredFeatures.has(feature) || configuredFeatures.get(feature).getAsBoolean()) {
                throw new IOException("Codex plugin and elicitation policy unavailable for " + feature);
            }
        }
        JsonObject configuredServers = effective.getAsJsonObject("mcp_servers");
        if (configuredServers != null) {
            for (String name : configuredServers.keySet()) {
                JsonObject server = configuredServers.getAsJsonObject(name);
                if (!server.has("enabled") || !server.get("enabled").isJsonPrimitive()
                        || !server.get("enabled").getAsJsonPrimitive().isBoolean() || server.get("enabled").getAsBoolean()) {
                    throw new IOException("Codex process-level MCP override unavailable for " + name);
                }
            }
        }
        retain(object("method", "host/mcpConfiguration", "disabled_servers",
                Integer.toString(configuredServers == null ? 0 : configuredServers.size())));
        JsonObject thread = object("model", model, "cwd", cwd.toString(), "approvalPolicy", "never", "sandbox", "read-only",
                "baseInstructions", system.content(), "developerInstructions", "Use only assigned dynamic tools. Ask the architect on contradictions.");
        thread.addProperty("ephemeral", true);
        thread.addProperty("allowProviderModelFallback", false);
        JsonArray definitions = new JsonArray();
        catalog = request.tools();
        for (ToolDefinition tool : catalog) {
            JsonObject definition = object("type", "function", "name", tool.name(), "description", tool.description());
            definition.add("inputSchema", tool.inputSchema());
            definitions.add(definition);
        }
        thread.add("dynamicTools", definitions);
        threadId = text(rpc("thread/start", thread, token).getAsJsonObject("thread"), "id");
        JsonObject servers = rpc("mcpServerStatus/list", object("threadId", threadId, "detail", "toolsAndAuthOnly"), token);
        if (servers.has("nextCursor") && !servers.get("nextCursor").isJsonNull()) throw new IOException("Uninspected Codex MCP page");
        for (JsonElement value : servers.getAsJsonArray("data")) {
            JsonObject server = value.getAsJsonObject();
            JsonObject tools = server.getAsJsonObject("tools");
            retain(object("method", "host/mcpRuntime", "name", text(server, "name"),
                    "status", text(server, "runtimeStatus"), "tools", Integer.toString(tools == null ? -1 : tools.size())));
            if (!"disabled".equals(text(server, "runtimeStatus")) || tools == null || !tools.isEmpty()) {
                throw new IOException("An inherited Codex MCP server remains enabled");
            }
        }
        if (token.isCancelled()) throw new CancellationException();
        JsonObject turn = object("threadId", threadId, "model", model, "effort", effort);
        JsonArray input = new JsonArray();
        input.add(object("type", "text", "text", user.content()));
        turn.add("input", input);
        // Acquire the submitted turn's identity before cancellation can abandon its response.
        turnId = text(rpc("turn/start", turn, CancellationToken.none()).getAsJsonObject("turn"), "id");
        terminalStatus = "running";
        if (token.isCancelled()) interrupt();
    }

    private void initialize(List<String> command, Path workingDirectory, CancellationToken token) throws IOException, InterruptedException {
        if (token.isCancelled()) throw new CancellationException();
        client = new CodexStdioClient(command, workingDirectory, environment);
        JsonObject identity = new JsonObject();
        identity.addProperty("pid", client.pid());
        identity.addProperty("started_utc", ProcessHandle.of(client.pid()).flatMap(handle -> handle.info().startInstant())
                .map(java.time.Instant::toString).orElse(""));
        Files.writeString(workingDirectory.resolve("codex-process.json"), identity.toString(), StandardCharsets.UTF_8);
        JsonObject initialization = new JsonObject();
        initialization.add("clientInfo", object("name", "edt_confined_worker", "version", "1"));
        JsonObject capabilities = new JsonObject();
        capabilities.addProperty("experimentalApi", true);
        initialization.add("capabilities", capabilities);
        rpc("initialize", initialization, token);
        client.notify("initialized", new JsonObject());
    }

    private static String windowsArgument(String argument) {
        StringBuilder quoted = new StringBuilder("\"");
        int backslashes = 0;
        for (int index = 0; index < argument.length(); index++) {
            char character = argument.charAt(index);
            if (character == '\\') {
                backslashes++;
            } else {
                int escaped = character == '"' ? backslashes * 2 + 1 : backslashes;
                quoted.append("\\".repeat(escaped)).append(character);
                backslashes = 0;
            }
        }
        return quoted.append("\\".repeat(backslashes * 2)).append('"').toString();
    }

    private void resume(Request request) throws IOException {
        if (terminal || pendingCall == null || !catalog.equals(request.tools())
                || request.messages().size() != transcript.size() + 2
                || !transcript.equals(request.messages().subList(0, transcript.size()))
                || !offered.equals(request.messages().get(transcript.size()))
                || !(request.messages().get(transcript.size() + 1) instanceof AgentMessage.Tool tool)
                || !tool.callId().equals(text(pendingCall.getAsJsonObject("params"), "callId"))
                || !tool.toolName().equals(text(pendingCall.getAsJsonObject("params"), "tool"))) {
            throw new IOException("Codex tool result differs from the assigned transcript");
        }
        JsonObject response = bool("success", !tool.result().error());
        JsonArray items = new JsonArray();
        items.add(object("type", "inputText", "text", tool.result().toJson().toString()));
        response.add("contentItems", items);
        JsonObject receipt = object("method", "host/toolResult");
        receipt.add("callId", pendingCall.getAsJsonObject("params").get("callId"));
        receipt.add("result", tool.result().toJson());
        retain(receipt);
        client.respond(pendingCall.get("id"), response);
        JsonObject sent = object("method", "host/toolResultQueued", "threadId", threadId, "turnId", turnId);
        sent.add("callId", pendingCall.getAsJsonObject("params").get("callId"));
        retain(sent);
        pendingCall = null;
    }

    private AgentMessage.Assistant awaitAnswer(CancellationToken token) throws IOException, InterruptedException {
        StringBuilder response = new StringBuilder();
        long cancellationDeadline = Long.MAX_VALUE;
        while (true) {
            if (token.isCancelled() && cancellationDeadline == Long.MAX_VALUE) {
                cancellationDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            }
            if (System.nanoTime() > cancellationDeadline) throw new IOException("Codex cancellation did not settle");
            JsonObject message = client.event(Duration.ofSeconds(1));
            if (message == null) continue;
            String method = text(message, "method");
            JsonObject parameters = message.getAsJsonObject("params");
            if ("hook/started".equals(method) || "mcpServer/startupStatus/updated".equals(method)
                    && "starting".equals(text(parameters, "status"))) {
                throw new IOException("Inherited Codex activity refused");
            }
            if (parameters.has("threadId") && !threadId.equals(text(parameters, "threadId"))) {
                throw new IOException("Codex event thread identity mismatch");
            }
            if (parameters.has("turnId") && !turnId.equals(text(parameters, "turnId"))) {
                throw new IOException("Codex event turn identity mismatch");
            }
            if ((method.startsWith("item/") || "thread/tokenUsage/updated".equals(method))
                    && (!threadId.equals(text(parameters, "threadId")) || !turnId.equals(text(parameters, "turnId")))) {
                throw new IOException("Codex item event identity unavailable");
            }
            if (threadId.equals(text(parameters, "threadId"))) retain(message);
            if ("thread/tokenUsage/updated".equals(method)) observeUsage(parameters);
            if ("item/tool/call".equals(method)) {
                String name = text(parameters, "tool");
                if (!message.has("id") || !threadId.equals(text(parameters, "threadId"))
                        || !turnId.equals(text(parameters, "turnId"))) {
                    throw new IOException("Codex tool call identity mismatch");
                }
                if (token.isCancelled()) {
                    respondCancelled(message);
                    continue;
                }
                if (parameters.has("namespace") && !parameters.get("namespace").isJsonNull()
                        || catalog.stream().noneMatch(tool -> tool.name().equals(name))
                        || !parameters.get("arguments").isJsonObject()) {
                    throw new IOException("Unassigned Codex tool call refused");
                }
                pendingCall = message;
                return AgentMessage.Assistant.tools(List.of(new ToolCall(text(parameters, "callId"), name,
                        parameters.getAsJsonObject("arguments").toString())));
            }
            if (message.has("id")) throw new IOException("Unexpected Codex server request");
            if ("item/started".equals(method)) {
                String type = text(parameters.getAsJsonObject("item"), "type");
                if (!Set.of("userMessage", "agentMessage", "reasoning", "dynamicToolCall", "plan").contains(type)) {
                    throw new IOException("Unassigned Codex operation refused");
                }
            }
            if ("item/completed".equals(method) && "agentMessage".equals(text(parameters.getAsJsonObject("item"), "type"))) {
                response.append(text(parameters.getAsJsonObject("item"), "text"));
            }
            if ("turn/completed".equals(method)) {
                JsonObject turn = parameters.getAsJsonObject("turn");
                String status = text(turn, "status");
                if (!threadId.equals(text(parameters, "threadId")) || !turnId.equals(text(turn, "id"))
                        || !Set.of("completed", "interrupted", "failed").contains(status)) {
                    throw new IOException("Codex completed turn identity mismatch");
                }
                terminal = true;
                terminalStatus = status;
                if (token.isCancelled() || "interrupted".equals(status)) throw new CancellationException();
                if (!"completed".equals(status) || response.isEmpty()
                        || turn.has("error") && !turn.get("error").isJsonNull()) throw new IOException("Incomplete Codex turn");
                return AgentMessage.Assistant.text(response.toString());
            }
        }
    }

    private JsonObject rpc(String method, JsonObject parameters, CancellationToken token) throws IOException, InterruptedException {
        if (token.isCancelled()) throw new CancellationException();
        protocolPhase = method;
        retain(object("method", "host/protocolPhase", "phase", method));
        CompletableFuture<JsonObject> response = client.request(method, parameters);
        while (!token.isCancelled()) {
            try { return response.get(1, TimeUnit.SECONDS); }
            catch (java.util.concurrent.TimeoutException observing) { /* Keep observing the same bounded request. */ }
            catch (java.util.concurrent.ExecutionException error) { throw new IOException("Codex protocol request failed", error); }
        }
        throw new CancellationException();
    }

    private void retain(JsonObject event) throws IOException {
        JsonObject saved = event.deepCopy();
        saved.addProperty("host_observed_utc", java.time.Instant.now().toString());
        saved.addProperty("host_observed_monotonic_ns", System.nanoTime());
        byte[] line = (saved.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        retainedEventBytes += line.length;
        if (retainedEventBytes > 16 * 1024 * 1024) throw new IOException("Codex event receipt exceeds its limit");
        Files.write(cwd.resolve("codex-events.ndjson"), line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private void interrupt() {
        if (client != null && threadId != null && turnId != null && !terminal) {
            client.request("turn/interrupt", object("threadId", threadId, "turnId", turnId));
        }
    }

    @Override public void close() throws Exception {
        executor.shutdown();
        try {
            if (client != null && turnId != null && !terminal) {
                interrupt();
                if (pendingCall != null) {
                    respondCancelled(pendingCall);
                    pendingCall = null;
                }
                try { awaitAnswer(new CancellationToken() {
                    @Override public boolean isCancelled() { return true; }
                    @Override public Registration onCancel(Runnable action) { return () -> { }; }
                }); }
                catch (CancellationException expected) { /* Remote turn reached its terminal state. */ }
            }
        } finally {
            try { if (client != null) client.close(); }
            finally {
                if (Files.isDirectory(cwd)) Files.writeString(cwd.resolve("codex-session.json"), sessionReceipt().toString(), StandardCharsets.UTF_8);
                if (Thread.currentThread() != executorThread && !executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    throw new IOException("Codex executor remains active");
                }
            }
        }
    }

    private void observeUsage(JsonObject parameters) {
        try {
            JsonObject total = parameters.getAsJsonObject("tokenUsage").getAsJsonObject("total");
            long input = total.get("inputTokens").getAsBigDecimal().longValueExact();
            long output = total.get("outputTokens").getAsBigDecimal().longValueExact();
            long sum = total.get("totalTokens").getAsBigDecimal().longValueExact();
            if (input < 0 || output < 0 || Math.addExact(input, output) != sum) throw new IllegalArgumentException();
            reportedUsage = total.deepCopy();
        } catch (RuntimeException malformed) {
            invalidUsage = true;
        }
    }

    JsonObject sessionReceipt() {
        JsonObject receipt = object("requested_model", model, "terminal_status", terminalStatus,
                "usage_status", invalidUsage ? "invalid" : reportedUsage == null ? "unavailable" : "reported_at_close",
                "http_request_count_status", "unavailable");
        receipt.addProperty("thread_id", threadId);
        receipt.addProperty("turn_id", turnId);
        if (reportedUsage != null) receipt.add("reported_usage", reportedUsage.deepCopy());
        return receipt;
    }

    private void respondCancelled(JsonObject call) throws IOException {
        JsonObject result = bool("success", false);
        JsonArray items = new JsonArray();
        items.add(object("type", "inputText", "text", "Worker stopped by its owner"));
        result.add("contentItems", items);
        retain(object("method", "host/cancelledTool", "tool", text(call.getAsJsonObject("params"), "tool")));
        client.respond(call.get("id"), result);
    }

    private static JsonObject object(String... values) {
        JsonObject object = new JsonObject();
        for (int index = 0; index < values.length; index += 2) object.addProperty(values[index], values[index + 1]);
        return object;
    }

    private static JsonObject bool(String key, boolean value) {
        JsonObject object = new JsonObject();
        object.addProperty(key, value);
        return object;
    }

    private static JsonObject number(String key, int value) {
        JsonObject object = new JsonObject();
        object.addProperty(key, value);
        return object;
    }

    private static String text(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }
}

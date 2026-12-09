package com.codepilot1c.core.mcp.host;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.agent.profiles.DynamicToolCapability;
import com.codepilot1c.core.edt.development.AgentMetrics;
import com.codepilot1c.core.evaluation.trace.TraceEventType;
import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.mcp.host.prompt.IMcpPromptProvider;
import com.codepilot1c.core.mcp.host.resource.IMcpResourceProvider;
import com.codepilot1c.core.mcp.host.session.McpHostSession;
import com.codepilot1c.core.mcp.model.McpContent;
import com.codepilot1c.core.mcp.model.McpError;
import com.codepilot1c.core.mcp.model.McpMessage;
import com.codepilot1c.core.mcp.model.McpPromptResult;
import com.codepilot1c.core.mcp.model.McpResource;
import com.codepilot1c.core.mcp.model.McpResourceContent;
import com.codepilot1c.core.model.ToolCall;
import com.codepilot1c.core.permissions.PermissionDecision;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolExecutionService;
import com.codepilot1c.core.tools.ToolRegistry;
import com.codepilot1c.core.tools.ToolRegistry.ToolResolution;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.surface.ToolSurfaceContext;
import com.codepilot1c.runtime.agent.CancellationSource;

/**
 * JSON-RPC method router for inbound MCP host requests.
 */
public class McpHostRequestRouter {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(McpHostRequestRouter.class);
    private static final String SERVER_NAME = "CodePilot1C MCP Host"; //$NON-NLS-1$
    private static final String SERVER_VERSION = "1.3.0"; //$NON-NLS-1$
    private static final ToolExecutionContext MCP_CONTEXT =
            ToolExecutionContext.directMcpHost();
    private static final List<String> SUPPORTED_PROTOCOLS = List.of(
        "2025-11-25", //$NON-NLS-1$
        "2025-06-18", //$NON-NLS-1$
        "2024-11-05" //$NON-NLS-1$
    );

    private final Gson gson = new com.google.gson.GsonBuilder().setObjectToNumberStrategy(com.google.gson.ToNumberPolicy.BIG_DECIMAL).create();
    private final McpToolExposurePolicy exposurePolicy;
    private final List<IMcpResourceProvider> resourceProviders;
    private final IMcpPromptProvider promptProvider;
    private final McpHostConfig.MutationPolicy defaultMutationPolicy;
    private final McpContractMetadataService contractMetadataService;

    public McpHostRequestRouter(
            McpToolExposurePolicy exposurePolicy,
            List<IMcpResourceProvider> resourceProviders,
            IMcpPromptProvider promptProvider,
            McpHostConfig.MutationPolicy defaultMutationPolicy) {
        this(exposurePolicy, resourceProviders, promptProvider, defaultMutationPolicy, "", //$NON-NLS-1$
                new McpContractMetadataService());
    }

    public McpHostRequestRouter(
            McpToolExposurePolicy exposurePolicy,
            List<IMcpResourceProvider> resourceProviders,
            IMcpPromptProvider promptProvider,
            McpHostConfig.MutationPolicy defaultMutationPolicy,
            String sessionProfileId) {
        this(exposurePolicy, resourceProviders, promptProvider, defaultMutationPolicy,
                sessionProfileId, new McpContractMetadataService());
    }

    public McpHostRequestRouter(
            McpToolExposurePolicy exposurePolicy,
            List<IMcpResourceProvider> resourceProviders,
            IMcpPromptProvider promptProvider,
            McpHostConfig.MutationPolicy defaultMutationPolicy,
            McpContractMetadataService contractMetadataService) {
        this(exposurePolicy, resourceProviders, promptProvider, defaultMutationPolicy, "", //$NON-NLS-1$
                contractMetadataService);
    }

    public McpHostRequestRouter(
            McpToolExposurePolicy exposurePolicy,
            List<IMcpResourceProvider> resourceProviders,
            IMcpPromptProvider promptProvider,
            McpHostConfig.MutationPolicy defaultMutationPolicy,
            String sessionProfileId,
            McpContractMetadataService contractMetadataService) {
        this.exposurePolicy = exposurePolicy;
        this.resourceProviders = resourceProviders;
        this.promptProvider = promptProvider;
        this.defaultMutationPolicy = defaultMutationPolicy != null
            ? defaultMutationPolicy
            : McpHostConfig.MutationPolicy.ALLOW;
        // Retain the constructor parameter for persisted configurations and
        // callers compiled against the older API. MCP authorization is always
        // independent of agent profiles, including unknown profile IDs.
        this.contractMetadataService = contractMetadataService != null
            ? contractMetadataService
            : new McpContractMetadataService();
    }

    public McpMessage route(McpMessage request, McpHostSession session) {
        if (request == null || request.getMethod() == null) {
            return error(request, -32600, "Invalid request"); //$NON-NLS-1$
        }

        Instant startedAt = Instant.now();
        String requestTraceId = writeMcpRequestTrace(request, session);
        ToolCallMetric toolMetric = new ToolCallMetric();
        try {
            McpMessage response = switch (request.getMethod()) {
                case "initialize" -> handleInitialize(request, session); //$NON-NLS-1$
                case "notifications/initialized" -> handleInitialized(request, session); //$NON-NLS-1$
                case "tools/list" -> ok(request, Map.of("tools", "legacy".equals(asMap(request.getParams()).get("profile"))?listLegacyTools():listTools())); //$NON-NLS-1$ //$NON-NLS-2$
                case "tools/call" -> handleToolCall(request, session, toolMetric); //$NON-NLS-1$
                case "resources/list" -> ok(request, Map.of("resources", listResources(session))); //$NON-NLS-1$ //$NON-NLS-2$
                case "resources/templates/list" -> ok(request, Map.of("resourceTemplates", List.of())); //$NON-NLS-1$ //$NON-NLS-2$
                case "resources/read" -> handleResourceRead(request, session); //$NON-NLS-1$
                case "prompts/list" -> ok(request, Map.of("prompts", promptProvider.listPrompts())); //$NON-NLS-1$ //$NON-NLS-2$
                case "prompts/get" -> handlePromptGet(request); //$NON-NLS-1$
                case "ping" -> ok(request, Map.of("ok", true)); //$NON-NLS-1$ //$NON-NLS-2$
                case "shutdown" -> ok(request, Map.of()); //$NON-NLS-1$
                default -> error(request, -32601, "Method not found: " + request.getMethod()); //$NON-NLS-1$
            };
            if ("tools/call".equals(request.getMethod())) {
                var params = asMap(request.getParams());
                var payload = asMap(response.getResult());
                AgentMetrics.record(toolMetric.operation, toolMetric.entry,
                        gson.toJson(params).getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                        gson.toJson(response.getResult()).getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                        Duration.between(startedAt, Instant.now()).toMillis(),
                        response.getError() != null || Boolean.TRUE.equals(payload.get("isError")));
            }
            writeMcpResponseTrace(request, response, session, requestTraceId,
                    Duration.between(startedAt, Instant.now()),
                    "tools/call".equals(request.getMethod()) ? toolMetric.traceFields() : null, null);
            return response;
        } catch (Exception e) {
            String reference = java.util.UUID.randomUUID().toString();
            String logMessage = "MCP host request handling error, reference " + reference; //$NON-NLS-1$
            if (isSensitiveTraceRequest(request)) {
                LOG.error(logMessage + " [details omitted for sensitive tool]"); //$NON-NLS-1$
            } else {
                LOG.error(logMessage, e);
            }
            McpMessage errorResponse = error(request, -32603, "Internal error (reference " + reference + ")"); //$NON-NLS-1$
            writeMcpResponseTrace(request, errorResponse, session, requestTraceId,
                    Duration.between(startedAt, Instant.now()), null, e);
            return errorResponse;
        }
    }

    private McpMessage handleInitialize(McpMessage request, McpHostSession session) {
        Map<String, Object> params = asMap(request.getParams());
        String requestedProtocol = string(params.get("protocolVersion")); //$NON-NLS-1$
        String negotiated = negotiateProtocol(requestedProtocol);

        Map<String, Object> clientInfo = asMap(params.get("clientInfo")); //$NON-NLS-1$
        session.setClientName(string(clientInfo.get("name"))); //$NON-NLS-1$
        session.setClientVersion(string(clientInfo.get("version"))); //$NON-NLS-1$
        session.setProtocolVersion(negotiated);

        Map<String, Object> result = new HashMap<>();
        result.put("protocolVersion", negotiated); //$NON-NLS-1$
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("tools", Map.of("listChanged", true)); //$NON-NLS-1$ //$NON-NLS-2$
        capabilities.put("resources", Map.of("listChanged", true)); //$NON-NLS-1$ //$NON-NLS-2$
        capabilities.put("prompts", Map.of("listChanged", true)); //$NON-NLS-1$ //$NON-NLS-2$
        capabilities.put("logging", Map.of()); //$NON-NLS-1$
        capabilities.put("experimental", contractMetadataService.experimentalMetadata()); //$NON-NLS-1$
        result.put("capabilities", capabilities); //$NON-NLS-1$
        result.put("serverInfo", Map.of("name", SERVER_NAME, "version", SERVER_VERSION)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return ok(request, result);
    }

    /**
     * Returns the current readiness snapshot for the HTTP health handler.
     */
    public McpReadiness readiness() {
        return contractMetadataService.readiness();
    }

    private McpMessage handleInitialized(McpMessage request, McpHostSession session) {
        session.setInitialized(true);
        return notificationAck(request);
    }

    private McpMessage handleToolCall(McpMessage request, McpHostSession session, ToolCallMetric metric) {
        Map<String, Object> params = asMap(request.getParams());
        String toolName = string(params.get("name")); //$NON-NLS-1$
        @SuppressWarnings("unchecked")
        Map<String, Object> arguments = params.get("arguments") instanceof Map<?, ?> m //$NON-NLS-1$
            ? (Map<String, Object>) m
            : Map.of();

        if (toolName == null || toolName.isBlank()) {
            return error(request, -32602, "Missing required parameter: name"); //$NON-NLS-1$
        }

        ToolRegistry registry = ToolRegistry.getInstance();
        if(McpCompactSurface.isFacade(toolName)){
            metric.entry = toolName;
            try{
                if(resolvePermissionDecision()!=PermissionDecision.ALLOW)return ok(request,toolError("Tool execution denied by permission policy"));
                if(!exposurePolicy.isFacadeAllowed(toolName))return ok(request,toolError("Compact entry is not exposed"));
                var legacy=compactCatalog();var invocation=McpCompactSurface.decode(toolName,arguments,legacy);
                if (invocation.operation().equals("@help")) {
                    metric.operation = "edt.help";
                    return ok(request, toMcpToolResult(ToolResult.success(
                            new Gson().toJson(McpCompactSurface.help(invocation.arguments(), legacy)))));
                }
                if(invocation.operation().equals("@route")){
                    metric.operation = "route";
                    // Every probe is backed by a currently exposed read-only operation.
                    if(!exposurePolicy.isExposed("edt_infobase_state")||(McpRuntimeRouting.usesPythonProbe(invocation.arguments())&&!exposurePolicy.isExposed("edt_test_client")))return ok(request,toolError("Routing probes are not exposed"));
                    var plan=McpRuntimeRouting.plan(invocation.arguments());
                    if(plan.get("next_call") instanceof Map<?,?> next){
                        @SuppressWarnings("unchecked") var nextArgs=(Map<String,Object>)next.get("arguments");
                        var routed=McpCompactSurface.decode((String)next.get("tool"),nextArgs,legacy);
                        if(routed.operation().equals("@help"))McpCompactSurface.help(routed.arguments(),legacy);
                        if(!exposurePolicy.isFacadeAllowed((String)next.get("tool")))return ok(request,toolError("Required compact entry is not exposed"));
                    }
                    return ok(request,toMcpToolResult(ToolResult.success(new Gson().toJson(plan))));
                }
                toolName=invocation.operation();arguments=invocation.arguments();
                metric.operation = toolName;
            } catch (McpCompactSurface.HelpCorrection correction) {
                var data = Map.of("message", correction.getMessage(), "next_call", correction.nextCall());
                var payload = toolError("Compact request: " + new Gson().toJson(data));
                payload.put("structuredContent", data);
                return ok(request, payload);
            } catch (Exception e) {
                return ok(request, toolError("Compact request: " + e.getMessage()));
            }
        }
        if (!registry.isToolModelFacing(toolName)) {
            return ok(request, toMcpToolResult(
                    ToolExecutionService.gsdDisabledResult(toolName)));
        }
        if (!exposurePolicy.isExposed(toolName)) {
            return ok(request, toolError("Tool is not exposed: " + toolName)); //$NON-NLS-1$
        }

        ToolResolution resolution = registry.resolveTool(toolName);
        ITool tool = resolution.tool();
        if (tool == null) {
            return ok(request, toolError("Unknown tool: " + toolName)); //$NON-NLS-1$
        }
        metric.operation = resolution.name();

        Instant startedAt = Instant.now();
        PermissionDecision decision = resolvePermissionDecision();

        if (decision == PermissionDecision.DENY || decision == PermissionDecision.ASK) {
            writeMcpToolTrace(session, toolName, arguments, decision, ToolResult.failure(
                    "Tool execution denied by permission policy: " + decision), Duration.ZERO, null); //$NON-NLS-1$
            return ok(request, toolError("Tool execution denied by permission policy: " + decision)); //$NON-NLS-1$
        }

        if("edt_runtime_prepare".equals(toolName)){
            try{for(String dependency:com.codepilot1c.core.edt.development.RuntimePreparationService.workspace().operations(arguments))
                if(!exposurePolicy.isExposed(dependency))return ok(request,toolError("Preparation dependency is not exposed: "+dependency));
            }catch(Exception e){return ok(request,toolError("Preparation request: "+e.getMessage()));}
        }

        ToolResult toolResult;
        try {
            long timeoutSeconds = toolTimeoutSeconds(toolName, arguments);
            CancellationSource cancellation = new CancellationSource();
            ToolCall call = new ToolCall(String.valueOf(request.getRawId()), toolName, null);
            ToolExecutionContext executionContext = MCP_CONTEXT;
            if (com.codepilot1c.core.gsd.GsdFeatureGate.isGsdTool(toolName)) {
                if (!(arguments.get("project_path") instanceof String requestedProject)
                        || session.getSessionId() == null || session.getSessionId().isBlank()) {
                    throw new IllegalArgumentException("GSD requires an explicit open project and initialized MCP session");
                }
                String capturedProject = com.codepilot1c.core.tools.gsd.GsdProjectIdentityResolver.captureMcpProject(requestedProject);
                executionContext = new ToolExecutionContext("mcp-host", AgentCapability.MUTATING, 0,
                        capturedProject, "mcp:" + session.getSessionId());
            }
            var dispatched = registry.getExecutionService().executeIfCurrent(
                    call, arguments, null, null, executionContext, resolution, cancellation);
            if (dispatched.isEmpty()) {
                ToolResult stale = ToolExecutionService.staleResolutionResult(toolName);
                writeMcpToolTrace(session, toolName, arguments, PermissionDecision.DENY,
                        stale, Duration.between(startedAt, Instant.now()), null);
                return ok(request, toMcpToolResult(stale));
            }
            toolResult = awaitTool(dispatched.get(), cancellation, timeoutSeconds);
        } catch (Exception e) {
            writeMcpToolTrace(session, toolName, arguments, decision, null,
                    Duration.between(startedAt, Instant.now()), e);
            String message = e.getMessage();
            if (e instanceof TimeoutException || e.getCause() instanceof TimeoutException) {
                message = "[TOOL_TIMEOUT] " + toolName
                        + " did not return a confirmed result before the deadline. Inspect the original operation before retrying.";
            } else if (message == null || message.isBlank()) {
                message = e.getClass().getSimpleName();
            }
            return ok(request, toolError("Tool execution failed: " + message)); //$NON-NLS-1$
        }

        Duration duration = Duration.between(startedAt, Instant.now());
        LOG.info("MCP host tool call client=%s tool=%s decision=%s success=%s durationMs=%d", //$NON-NLS-1$
            session.getClientName(), toolName, decision, Boolean.valueOf(toolResult.isSuccess()), Long.valueOf(duration.toMillis()));
        writeMcpToolTrace(session, toolName, arguments, decision, toolResult, duration, null);

        return ok(request, toMcpToolResult(toolResult));
    }

    static long toolTimeoutSeconds(String tool, Map<String, Object> arguments) {
        if ("edt_infobase_state".equals(tool) && Boolean.TRUE.equals(arguments.get("delivery_identity"))
                && Boolean.TRUE.equals(arguments.get("source_receipt"))) {
            long captureMillis = com.codepilot1c.core.edt.development.SourceReceipt.budget().captureTimeoutMs();
            return Math.max(120L, (captureMillis + 999L) / 1000L + 30L);
        }
        if ("run_yaxunit_tests".equals(tool) || "run_bsl_snippet".equals(tool)) {
            try {
                long nativeSeconds = com.codepilot1c.core.tools.workspace.RunYaxunitTestsTool.executionTimeoutSeconds(arguments);
                long timeout = Math.max(120L, nativeSeconds * 2L + 30L);
                if (arguments.containsKey("expected_delivery")) {
                    long captureMillis = com.codepilot1c.core.edt.development.SourceReceipt.budget().captureTimeoutMs();
                    long captureSeconds = (captureMillis + 999L) / 1000L;
                    timeout = Math.max(timeout, nativeSeconds + captureSeconds * 2L + 30L);
                }
                return timeout;
            } catch (com.codepilot1c.core.edt.runtime.EdtToolException invalidArgument) {
                // The tool returns its existing structured validation error.
                return 120L;
            }
        }
        if ("qa_run".equals(tool)) return 3600L;
        if ("edt_form_state".equals(tool) && "testclient".equals(arguments.get("transport"))) {
            return Math.max(120L, (long) com.codepilot1c.core.edt.development.DirectClientTiming.replySeconds(arguments) + 5L);
        }
        return 120L;
    }

    static ToolResult awaitTool(CompletableFuture<ToolResult> operation, CancellationSource cancellation, long timeoutSeconds)
            throws InterruptedException, ExecutionException, TimeoutException {
        try {
            return operation.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException deadline) {
            cancellation.cancel();
            // Keep the original future available while the native tool confirms cleanup.
            try {
                return operation.get(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            }
        } catch (InterruptedException interrupted) {
            cancellation.cancel();
            Thread.currentThread().interrupt();
            throw interrupted;
        }
    }

    private PermissionDecision resolvePermissionDecision() {
        return switch (defaultMutationPolicy) {
            case ALLOW -> PermissionDecision.ALLOW;
            case DENY -> PermissionDecision.DENY;
            // MCP has no interactive approval sink. An ASK host cannot grant
            // approval through the in-app agent's global permission manager.
            case ASK -> PermissionDecision.ASK;
        };
    }

    private McpMessage handleResourceRead(McpMessage request, McpHostSession session) {
        Map<String, Object> params = asMap(request.getParams());
        String uri = string(params.get("uri")); //$NON-NLS-1$
        if (uri == null || uri.isBlank()) {
            return error(request, -32602, "Missing required parameter: uri"); //$NON-NLS-1$
        }
        for (IMcpResourceProvider provider : resourceProviders) {
            Optional<McpResourceContent> content = provider.readResource(uri, session);
            if (content.isPresent()) {
                return ok(request, content.get());
            }
        }
        return error(request, -32602, "Unknown resource URI: " + uri); //$NON-NLS-1$
    }

    private McpMessage handlePromptGet(McpMessage request) {
        Map<String, Object> params = asMap(request.getParams());
        String name = string(params.get("name")); //$NON-NLS-1$
        @SuppressWarnings("unchecked")
        Map<String, Object> arguments = params.get("arguments") instanceof Map<?, ?> m //$NON-NLS-1$
            ? (Map<String, Object>) m
            : Map.of();
        if (name == null || name.isBlank()) {
            return error(request, -32602, "Missing required parameter: name"); //$NON-NLS-1$
        }
        Optional<McpPromptResult> result = promptProvider.getPrompt(name, arguments);
        return result.map(r -> ok(request, r))
            .orElseGet(() -> error(request, -32602, "Unknown prompt: " + name)); //$NON-NLS-1$
    }

    public Map<String, Object> capabilitiesSnapshot() {
        return Map.of(
            "tools", Map.of("listChanged", true), //$NON-NLS-1$ //$NON-NLS-2$
            "resources", Map.of("listChanged", true), //$NON-NLS-1$ //$NON-NLS-2$
            "prompts", Map.of("listChanged", true) //$NON-NLS-1$ //$NON-NLS-2$
        );
    }

    private List<Map<String,Object>> compactCatalog(){return listLegacyTools(true).stream().filter(d->exposurePolicy.isFacadeAllowed("edt."+McpCompactSurface.group(d))).toList();}
    private List<Map<String,Object>> listTools(){return McpCompactSurface.definitions(compactCatalog()).stream().filter(d->exposurePolicy.isFacadeAllowed((String)d.get("name"))).toList();}

    private List<Map<String,Object>> listLegacyTools(){return listLegacyTools(false);}
    private List<Map<String, Object>> listLegacyTools(boolean compact) {
        List<Map<String, Object>> out = new ArrayList<>();
        ToolRegistry registry = ToolRegistry.getInstance();
        ToolSurfaceContext surfaceContext = registry.createRuntimeSurfaceContext(
                ToolSurfaceContext.defaultProfile());
        for (ToolResolution resolution : registry.getModelFacingToolResolutions()) {
            ITool tool = resolution.tool();
            if (!exposurePolicy.isExposed(tool.getName())) {
                continue;
            }
            var effectiveTool = registry.getToolDefinition(tool, surfaceContext);
            Map<String, Object> item = new HashMap<>();
            item.put("name", tool.getName()); //$NON-NLS-1$
            item.put("description", effectiveTool.getDescription()); //$NON-NLS-1$
            item.put("inputSchema", parseSchema(effectiveTool.getParametersSchema())); //$NON-NLS-1$
            var policy=effectiveToolPolicy(resolution);
            addToolContractMetadata(item, tool,policy);
            if (compact) {
                @SuppressWarnings("unchecked")
                Map<String, Object> annotations = (Map<String, Object>) item.getOrDefault("annotations", Map.of());
                item.put("_compact_read_only", Boolean.TRUE.equals(annotations.get("readOnlyHint")));
            }
            out.add(item);
        }
        return out;
    }

    private void addToolContractMetadata(
            Map<String, Object> item, ITool tool, EffectiveToolPolicy effectivePolicy) {
        Map<String, Object> annotations = new LinkedHashMap<>();
        boolean destructive = effectivePolicy.destructive();
        if (destructive) {
            annotations.put("destructiveHint", Boolean.TRUE); //$NON-NLS-1$
        }
        Set<String> tags = tool.getTags();
        boolean trustedReadOnly = effectivePolicy.dynamicCapability()
                == DynamicToolCapability.READ_ONLY;
        if (!destructive && (trustedReadOnly || (!tool.isMutating()
                && tags != null && tags.contains("read-only")))) { //$NON-NLS-1$
            annotations.put("readOnlyHint", Boolean.TRUE); //$NON-NLS-1$
        }
        if (!annotations.isEmpty()) {
            item.put("annotations", annotations); //$NON-NLS-1$
        }
    }

    private EffectiveToolPolicy effectiveToolPolicy(ToolResolution resolution) {
        ITool tool = resolution.tool();
        DynamicToolCapability dynamicCapability = resolution.dynamicCapability();
        boolean destructive = dynamicCapability == DynamicToolCapability.MUTATING;
        try {
            destructive |= tool.isDestructive();
        } catch (RuntimeException e) {
            destructive = true;
            LOG.warn("MCP tool destructive classification failed closed: %s", tool.getName()); //$NON-NLS-1$
        }
        try {
            destructive |= exposurePolicy.isDestructive(tool.getName());
        } catch (RuntimeException e) {
            destructive = true;
            LOG.warn("MCP exposure destructive classification failed closed: %s", tool.getName()); //$NON-NLS-1$
        }
        return new EffectiveToolPolicy(dynamicCapability, destructive);
    }

    private List<McpResource> listResources(McpHostSession session) {
        List<McpResource> out = new ArrayList<>();
        for (IMcpResourceProvider provider : resourceProviders) {
            out.addAll(provider.listResources(session));
        }
        return out;
    }

    private Map<String, Object> toMcpToolResult(ToolResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("isError", Boolean.valueOf(!result.isSuccess())); //$NON-NLS-1$
        payload.put("content", List.of(McpContent.text(result.getContentForLlm()))); //$NON-NLS-1$
        if (result.hasStructuredData()) {
            payload.put("structuredContent", result.getStructuredData().deepCopy()); //$NON-NLS-1$
        }
        return payload;
    }

    private Map<String, Object> toolError(String message) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("isError", Boolean.TRUE); //$NON-NLS-1$
        payload.put("content", List.of(McpContent.text(message))); //$NON-NLS-1$
        return payload;
    }

    private String negotiateProtocol(String requested) {
        if (isSupportedProtocolVersion(requested)) {
            return requested;
        }
        return SUPPORTED_PROTOCOLS.get(0);
    }

    /**
     * Returns whether an MCP protocol version can be negotiated by this host.
     */
    public static boolean isSupportedProtocolVersion(String protocolVersion) {
        return protocolVersion != null && SUPPORTED_PROTOCOLS.contains(protocolVersion);
    }

    /**
     * Returns the versions accepted by the streamable HTTP transport.
     */
    public static List<String> supportedProtocolVersions() {
        return SUPPORTED_PROTOCOLS;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }

    private String string(Object value) {
        return value != null ? String.valueOf(value) : null;
    }

    private Object parseSchema(String schema) {
        if (schema == null || schema.isBlank()) {
            return Map.of("type", "object", "properties", Map.of()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        try {
            JsonElement parsed = JsonParser.parseString(schema);
            return gson.fromJson(parsed, Object.class);
        } catch (Exception e) {
            JsonObject fallback = new JsonObject();
            fallback.addProperty("type", "object"); //$NON-NLS-1$ //$NON-NLS-2$
            fallback.addProperty("description", "Schema parse error: " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            return gson.fromJson(fallback, Object.class);
        }
    }

    private McpMessage ok(McpMessage request, Object result) {
        McpMessage response = new McpMessage();
        response.setRawId(request.getRawId());
        response.setResult(result);
        return response;
    }

    private McpMessage notificationAck(McpMessage request) {
        if (request.getRawId() == null) {
            return new McpMessage();
        }
        return ok(request, Map.of());
    }

    private McpMessage error(McpMessage request, int code, String message) {
        McpMessage response = new McpMessage();
        if (request != null) {
            response.setRawId(request.getRawId());
        }
        response.setError(new McpError(code, message, null));
        return response;
    }

    private boolean isSensitiveTraceRequest(McpMessage request) {
        return request!=null && "tools/call".equals(request.getMethod()) && isSensitiveTraceTool(string(asMap(request.getParams()).get("name")));
    }
    private boolean isSensitiveTraceTool(String name) {
        try {ITool tool=ToolRegistry.getInstance().resolveTool(name).tool();return tool==null || tool.getTags().contains("sensitive");}
        catch(Exception | LinkageError e){return true;}
    }
    private static void redactSensitiveTrace(Map<String,Object> payload) {
        for(String key:List.of("params","arguments","result","error","content","error_message","exception_type","exception_message"))payload.remove(key);
        payload.put("content_omitted",true);
    }

    private String writeMcpRequestTrace(McpMessage request, McpHostSession session) {
        if (session == null || session.getTraceSession() == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("method", request.getMethod()); //$NON-NLS-1$
        payload.put("raw_id", request.getRawId()); //$NON-NLS-1$
        payload.put("params", request.getParams()); //$NON-NLS-1$
        payload.put("client_name", session.getClientName()); //$NON-NLS-1$
        payload.put("client_version", session.getClientVersion()); //$NON-NLS-1$
        payload.put("protocol_version", session.getProtocolVersion()); //$NON-NLS-1$
        payload.put("transport", session.getTransport()); //$NON-NLS-1$
        payload.put("remote_address", session.getRemoteAddress()); //$NON-NLS-1$
        payload.put("request_path", session.getLastRequestPath()); //$NON-NLS-1$
        payload.put("request_count", Long.valueOf(session.getRequestCount())); //$NON-NLS-1$
        if(isSensitiveTraceRequest(request))redactSensitiveTrace(payload);
        return session.getTraceSession().writeMcpEvent(TraceEventType.MCP_REQUEST, null, payload);
    }

    private void writeMcpResponseTrace(McpMessage request, McpMessage response, McpHostSession session,
            String parentEventId, Duration duration, Map<String, Object> extra, Throwable error) {
        if (session == null || session.getTraceSession() == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("method", request != null ? request.getMethod() : null); //$NON-NLS-1$
        payload.put("raw_id", request != null ? request.getRawId() : null); //$NON-NLS-1$
        payload.put("duration_ms", Long.valueOf(duration != null ? duration.toMillis() : 0L)); //$NON-NLS-1$
        payload.put("result", response != null ? response.getResult() : null); //$NON-NLS-1$
        payload.put("error", response != null ? response.getError() : null); //$NON-NLS-1$
        if (extra != null && !extra.isEmpty()) {
            payload.putAll(extra);
        }
        if (error != null) {
            payload.put("exception_type", error.getClass().getSimpleName()); //$NON-NLS-1$
            payload.put("exception_message", error.getMessage()); //$NON-NLS-1$
        }
        if(isSensitiveTraceRequest(request))redactSensitiveTrace(payload);
        session.getTraceSession().writeMcpEvent(TraceEventType.MCP_RESPONSE, parentEventId, payload);
    }

    private void writeMcpToolTrace(McpHostSession session, String toolName, Map<String, Object> arguments,
            PermissionDecision decision, ToolResult toolResult, Duration duration, Throwable error) {
        if (session == null || session.getTraceSession() == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("method", "tools/call"); //$NON-NLS-1$ //$NON-NLS-2$
        payload.put("tool_name", toolName); //$NON-NLS-1$
        payload.put("arguments", arguments); //$NON-NLS-1$
        payload.put("permission_decision", decision != null ? decision.name() : null); //$NON-NLS-1$
        payload.put("duration_ms", Long.valueOf(duration != null ? duration.toMillis() : 0L)); //$NON-NLS-1$
        if (toolResult != null) {
            payload.put("success", Boolean.valueOf(toolResult.isSuccess())); //$NON-NLS-1$
            payload.put("result_type", toolResult.getType().name()); //$NON-NLS-1$
            payload.put("content", toolResult.getContent()); //$NON-NLS-1$
            payload.put("error_message", toolResult.getErrorMessage()); //$NON-NLS-1$
        }
        if (error != null) {
            payload.put("exception_type", error.getClass().getSimpleName()); //$NON-NLS-1$
            payload.put("exception_message", error.getMessage()); //$NON-NLS-1$
        }
        if(isSensitiveTraceTool(toolName))redactSensitiveTrace(payload);
        session.getTraceSession().writeMcpEvent(TraceEventType.MCP_RESPONSE, null, payload);
    }

    private static final class ToolCallMetric {
        private String operation = "unresolved";
        private String entry;

        Map<String, Object> traceFields() {
            return entry == null ? Map.of("canonical_operation", operation)
                    : Map.of("canonical_operation", operation, "mcp_entry", entry);
        }
    }

    private record EffectiveToolPolicy(
            DynamicToolCapability dynamicCapability,
            boolean destructive) {
    }
}

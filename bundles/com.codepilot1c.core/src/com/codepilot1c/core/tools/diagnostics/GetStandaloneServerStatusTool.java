package com.codepilot1c.core.tools.diagnostics;

import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.edt.observability.InfobaseLockService;
import com.codepilot1c.core.edt.observability.OneCProcessInspectionService;
import com.codepilot1c.core.edt.observability.StandaloneServerObservabilityService;
import com.codepilot1c.core.edt.observability.StandaloneServerStatus;
import com.codepilot1c.core.edt.runtime.EdtRuntimeGateway;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

@ToolMeta(name = "get_standalone_server_status", category = "diagnostics",
        tags = {"read-only", "edt", "diagnostics"})
public class GetStandaloneServerStatusTool extends AbstractTool {

    private static final String TOOL_NAME = "get_standalone_server_status"; //$NON-NLS-1$
    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "project": {"type":"string","minLength":1,"description":"Open EDT project for exact standalone application status"},
                "application_id": {"type":"string","minLength":1,"description":"WST application ID in the project; omit to discover its current default"}
              },
              "required": [],
              "additionalProperties": false
            }
            """; //$NON-NLS-1$

    private final StandaloneServerObservabilityService service;

    public GetStandaloneServerStatusTool() {
        this(new StandaloneServerObservabilityService());
    }

    public GetStandaloneServerStatusTool(StandaloneServerObservabilityService service) {
        this.service = service == null ? new StandaloneServerObservabilityService() : service;
    }

    public GetStandaloneServerStatusTool(EdtRuntimeGateway gateway,
            OneCProcessInspectionService processInspectionService, InfobaseLockService lockService) {
        this(new StandaloneServerObservabilityService(gateway, processInspectionService, lockService));
    }

    @Override
    public String getDescription() {
        return "Reports EDT standalone server state. With project, resolves the exact wst-server application, "
                + "infobase binding and EDT launch identity. Without arguments, lists workspace servers, related "
                + "processes, ports, locks and recent errors."; //$NON-NLS-1$
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
    }

    private static String optionalName(ToolParameters params, String key) {
        Object value = params.getRaw().get(key);
        if (value == null) return null;
        if (value instanceof String name && !name.isBlank()) return name;
        throw new IllegalArgumentException(key + " must be a nonempty string");
    }

    private static JsonObject withTarget(JsonObject payload, JsonObject data,
            StandaloneServerObservabilityService.ScopedResult result) {
        var target = result.target();
        var launch = result.launch();
        JsonObject observation = ObservabilityToolSupport.standaloneStatusJson(result.observation());
        data.addProperty("project", target.project().getName());
        data.addProperty("application_id", target.applicationId());
        data.addProperty("server_id", target.server().getId());
        data.addProperty("base_uuid", target.base().getUuid().toString());
        data.addProperty("target_binding_sha256", target.binding());
        data.addProperty("launch_identity", launch.status());
        data.addProperty("launch_process_count", launch.liveProcessCount());
        data.addProperty("launch_debug_target_count", launch.debugTargetCount());
        if (launch.process() != null) {
            data.addProperty("process_started_at", launch.process().startedAt().toString());
        }
        data.add("server", observation);
        return payload;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return CompletableFuture.supplyAsync(() -> {
            String opId = LogSanitizer.newId("standalone-status"); //$NON-NLS-1$
            try {
                JsonObject payload = ObservabilityToolSupport.successEnvelope(opId, TOOL_NAME);
                JsonObject data = payload.getAsJsonObject("data"); //$NON-NLS-1$
                String project = optionalName(params, "project");
                String application = optionalName(params, "application_id");
                if (project != null) {
                    return ObservabilityToolSupport.success(withTarget(payload, data, service.inspect(project, application)));
                }
                if (application != null) {
                    throw new IllegalArgumentException("application_id requires project");
                }
                StandaloneServerObservabilityService.Result result = service.inspect();
                JsonArray servers = new JsonArray();
                for (StandaloneServerStatus status : result.servers()) {
                    servers.add(ObservabilityToolSupport.standaloneStatusJson(status));
                }
                data.add("servers", servers); //$NON-NLS-1$
                data.add("last_errors", ObservabilityToolSupport.strings(result.lastErrors())); //$NON-NLS-1$
                return ObservabilityToolSupport.success(payload);
            } catch (Exception e) {
                return ObservabilityToolSupport.failure(opId, TOOL_NAME, "STANDALONE_STATUS_FAILED", //$NON-NLS-1$
                        e.getMessage(), true);
            }
        });
    }
}

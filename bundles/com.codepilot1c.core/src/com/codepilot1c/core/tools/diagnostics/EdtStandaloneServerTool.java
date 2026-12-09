package com.codepilot1c.core.tools.diagnostics;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.edt.observability.StandaloneServerControl;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry;
import com.google.gson.Gson;

@ToolMeta(name = "edt_standalone_server", category = "diagnostics", mutating = true, tags = {"edt", "workspace"})
public final class EdtStandaloneServerTool extends AbstractTool {
    private static final Gson JSON = new Gson();
    private final StandaloneServerControl control = new StandaloneServerControl();

    @Override public boolean requiresConfirmation() { return true; }
    @Override public boolean isDestructive() { return true; }

    @Override
    public String getDescription() {
        return "Preview start, stop or restart for an exact EDT wst-server application. Stop and restart "
                + "may end sessions. Review the impact and submit the same request with expected_preview_sha256 "
                + "to dispatch the operation. An explicit stop holds the infobase until a verified start. "
                + "Poll edt_operation_status for the owned job.";
    }

    @Override
    public String getParameterSchema() {
        return """
                {
                  "type":"object","additionalProperties":false,
                  "required":["action","project","application_id"],
                  "properties":{
                    "action":{"type":"string","enum":["start","stop","restart"]},
                    "project":{"type":"string","minLength":1},
                    "application_id":{"type":"string","minLength":1},
                    "expected_preview_sha256":{"type":"string","pattern":"^[0-9a-f]{64}$"}
                  }
                }
                """;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var action = StandaloneServerControl.Action.valueOf(parameters.requireString("action"));
                String project = parameters.requireString("project");
                String application = parameters.requireString("application_id");
                Object token = parameters.getRaw().get("expected_preview_sha256");
                if (token == null) return ToolResult.success(JSON.toJson(control.preview(action, project, application)));
                if (!(token instanceof String approval) || !approval.matches("[0-9a-f]{64}")) {
                    return ToolResult.failure("expected_preview_sha256 must match the approved preview");
                }
                String job = BackgroundJobRegistry.getInstance().startJob("infobase-standalone-server", progress ->
                        JSON.toJson(control.execute(action, project, application, approval, progress)));
                return ToolResult.success(JSON.toJson(Map.of("job_id", job, "next_tool", "edt_operation_status")));
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                return ToolResult.failure(failure.getMessage());
            }
        });
    }
}

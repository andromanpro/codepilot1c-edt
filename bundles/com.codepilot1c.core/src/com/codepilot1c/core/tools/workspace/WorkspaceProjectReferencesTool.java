package com.codepilot1c.core.tools.workspace;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.workspace.WorkspaceProjectReferencesService;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

@ToolMeta(name = "workspace_project_references", category = "workspace", mutating = true,
        tags = {"workspace", "edt"})
public class WorkspaceProjectReferencesTool extends AbstractTool {
    private final WorkspaceProjectReferencesService service;
    private final Gson gson = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

    public WorkspaceProjectReferencesTool() {
        this(new WorkspaceProjectReferencesService());
    }

    public WorkspaceProjectReferencesTool(WorkspaceProjectReferencesService service) {
        this.service = service;
    }

    @Override
    public String getDescription() {
        return "Inspect static, dynamic and effective Eclipse project references or add one static reference. "
                + "Use exact existing open workspace project names. add defaults to dry_run=true. "
                + "Apply requires expected_state_sha256 from inspect or dry-run and rechecks state and cycles "
                + "under the workspace scheduling rule. Existing references return already_present without a write. "
                + "Preserves existing references and EDT PMF parent. Re-read references and wait for diagnostics "
                + "after applying to verify semantic visibility.";
    }

    @Override
    public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                  "action":{"type":"string","enum":["inspect","add"]},
                  "project_name":{"type":"string"},
                  "referenced_project":{"type":"string"},
                  "dry_run":{"type":"boolean","default":true},
                  "expected_state_sha256":{"type":"string"}
                },"required":["action","project_name"],
                "allOf":[{"if":{"properties":{"action":{"const":"add"}}},
                  "then":{"required":["referenced_project"]}}]}
                """;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                Map<String, Object> raw = params.getRaw();
                if (!Set.of("action", "project_name", "referenced_project", "dry_run", "expected_state_sha256")
                        .containsAll(raw.keySet())) {
                    throw new IllegalArgumentException("Unsupported project references argument");
                }
                if (raw.containsKey("dry_run") && !(raw.get("dry_run") instanceof Boolean)) {
                    throw new IllegalArgumentException("dry_run must be a boolean");
                }
                String project = params.requireString("project_name");
                String action = params.requireString("action");
                if ("inspect".equals(action)) {
                    return ToolResult.success(gson.toJson(service.inspect(project)));
                }
                if (!"add".equals(action)) {
                    throw new IllegalArgumentException("action must be inspect or add");
                }
                String dependency = params.requireString("referenced_project");
                boolean dryRun = !Boolean.FALSE.equals(raw.get("dry_run"));
                String expected = raw.containsKey("expected_state_sha256")
                        ? params.requireString("expected_state_sha256") : null;
                var result = service.add(project, dependency, dryRun, expected);
                JsonObject output = gson.toJsonTree(result).getAsJsonObject();
                output.addProperty("project_name", result.after().projectName());
                output.addProperty("state_sha256", result.after().stateSha256());
                return ToolResult.success(gson.toJson(output));
            } catch (Exception error) {
                return ToolResult.failure(gson.toJson(Map.of("error_code", "PROJECT_REFERENCES_REFUSED",
                        "message", String.valueOf(error.getMessage()))));
            }
        });
    }
}

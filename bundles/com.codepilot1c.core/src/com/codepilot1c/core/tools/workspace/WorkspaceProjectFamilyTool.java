// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.workspace.WorkspaceProjectFamilyService;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

@ToolMeta(name = "workspace_switch_project_family", category = "workspace", mutating = true,
        tags = {"workspace", "edt"})
public final class WorkspaceProjectFamilyTool extends AbstractTool {
    private static final Gson JSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
    private final WorkspaceProjectFamilyService service = new WorkspaceProjectFamilyService();

    @Override
    public String getDescription() {
        return "Preview or switch to registered EDT projects and all their dependencies. "
                + "Provide the names of the projects you want to work with. Preserves registration and source files. "
                + "Preview shows open/close order and blockers. Apply with dry_run=false and the preview's plan_sha256.";
    }

    @Override
    public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                  "projects":{"type":"array","minItems":1,"maxItems":64,"uniqueItems":true,
                              "items":{"type":"string","minLength":1}},
                  "dry_run":{"type":"boolean","default":true},
                  "expected_plan_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"}
                },"required":["projects"]}
                """;
    }

    @Override
    public boolean requiresConfirmation() {
        return true;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var raw = params.getRaw();
                if (!Set.of("projects", "dry_run", "expected_plan_sha256").containsAll(raw.keySet())
                        || (raw.containsKey("dry_run") && !(raw.get("dry_run") instanceof Boolean))) {
                    throw new IllegalArgumentException("Invalid project family arguments");
                }
                if (!(raw.get("projects") instanceof List<?> values) || values.isEmpty() || values.size() > 64
                        || values.stream().anyMatch(item -> !(item instanceof String name) || name.isBlank())) {
                    throw new IllegalArgumentException("projects must contain 1 to 64 exact project names");
                }
                var projects = values.stream().map(String.class::cast).toList();
                if (Set.copyOf(projects).size() != projects.size()) {
                    throw new IllegalArgumentException("Duplicate project name");
                }
                boolean preview = !Boolean.FALSE.equals(raw.get("dry_run"));
                String hash = preview ? null : params.requireString("expected_plan_sha256");
                return ToolResult.success(JSON.toJson(service.switchFamily(projects, preview, hash)));
            } catch (Exception error) {
                return ToolResult.failure(JSON.toJson(Map.of("error_code", "PROJECT_FAMILY_REFUSED",
                        "message", String.valueOf(error.getMessage()))));
            }
        });
    }
}

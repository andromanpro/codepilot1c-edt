// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.development;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.edt.infobase.NativeUpdateInteraction;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.Gson;

@ToolMeta(name = "edt_update_control", category = "qa", mutating = true, tags = {"workspace", "edt", "sensitive"})
public final class EdtUpdateControlTool extends AbstractTool {
    private static final Gson JSON = new Gson();
    private static final String SCHEMA = """
            {"type":"object","additionalProperties":false,"required":["action"],"properties":{
              "action":{"type":"string","enum":["list","status","cancel"]},
              "project":{"type":"string"},"update_id":{"type":"string"},
              "expected_question_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"}
            }}
            """;

    @Override
    public String getDescription() {
        return "Inspect a direct background EDT update by job and base. list requires project; status requires update_id. "
                + "Cancel requires update_id and expected_question_sha256 from the active exclusive-access question. "
                + "Read the original job and the assigned infobase state after cancel_requested.";
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return doExecute(parameters, ToolExecutionContext.unscoped(), CancellationToken.none());
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters, ToolExecutionContext context,
            CancellationToken cancellation) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String action = parameters.requireString("action");
                Map<String, Object> result = switch (action) {
                    case "list" -> {
                        requireFields(parameters, Set.of("action", "project"));
                        String project = parameters.requireString("project");
                        yield Map.of("project", project, "updates", NativeUpdateInteraction.list(project));
                    }
                    case "status" -> {
                        requireFields(parameters, Set.of("action", "update_id"));
                        yield NativeUpdateInteraction.status(parameters.requireString("update_id"));
                    }
                    case "cancel" -> {
                        requireFields(parameters, Set.of("action", "update_id", "expected_question_sha256"));
                        String hash = parameters.requireString("expected_question_sha256");
                        if (!hash.matches("[a-f0-9]{64}")) {
                            throw new IllegalArgumentException("Expected the exact question fingerprint");
                        }
                        yield NativeUpdateInteraction.cancel(parameters.requireString("update_id"), hash,
                                cancellation == null ? CancellationToken.none() : cancellation);
                    }
                    default -> throw new IllegalArgumentException("Unknown update control action");
                };
                return ToolResult.success(JSON.toJson(result), JSON.toJsonTree(result).getAsJsonObject());
            } catch (RuntimeException failure) {
                return ToolResult.failure("EDT_UPDATE_CONTROL: " + failure.getMessage());
            }
        });
    }

    private static void requireFields(ToolParameters parameters, Set<String> fields) {
        if (!parameters.getRaw().keySet().equals(fields)) {
            throw new IllegalArgumentException("Unexpected or missing fields for this update control action");
        }
    }
}

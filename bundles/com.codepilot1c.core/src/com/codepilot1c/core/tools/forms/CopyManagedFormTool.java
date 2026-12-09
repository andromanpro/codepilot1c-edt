// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.forms;

import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.edt.forms.EdtFormService;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.metadata.SupportLockGuard;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.Gson;

@ToolMeta(name = "copy_managed_form", category = "forms", mutating = true, tags = {"workspace", "edt"})
public final class CopyManagedFormTool extends AbstractTool {
    private static final Gson JSON = new Gson();
    private final EdtFormService forms = new EdtFormService();

    @Override public String getDescription() {
        return "Preview or copy an owned managed form within one EDT configuration or extension project. "
                + "Copies layout, internal bindings and the saved module; checks target references and name conflicts. "
                + "Use action=apply with the exact plan_sha256 and the same inputs. A committed form with unverified "
                + "artifacts is reported separately for inspection.";
    }

    @Override public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,
                 "required":["project","source_form_fqn","target_owner_fqn","name"],"properties":{
                   "project":{"type":"string"},"source_form_fqn":{"type":"string"},
                   "target_owner_fqn":{"type":"string"},"name":{"type":"string"},
                   "action":{"enum":["preview","apply"],"default":"preview"},
                   "allow_supported_object_edit":{"type":"boolean","default":false},
                   "plan_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"}},
                 "if":{"required":["action"],"properties":{"action":{"const":"apply"}}},
                 "then":{"required":["plan_sha256"]},"else":{"not":{"required":["plan_sha256"]}}}
                """;
    }

    @Override public boolean requiresConfirmation() { return true; }

    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String action = params.optString("action", "preview");
                String plan = null;
                switch (action) {
                    case "preview" -> {
                        if (params.getRaw().containsKey("plan_sha256")) {
                            throw new IllegalArgumentException("plan_sha256 is only accepted for apply");
                        }
                    }
                    case "apply" -> {
                        plan = params.requireString("plan_sha256");
                        if (!plan.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Use the exact preview plan_sha256");
                    }
                    default -> throw new IllegalArgumentException("Use action=preview or apply");
                }
                var result = forms.copyManagedForm(params.requireString("project"), params.requireString("source_form_fqn"),
                        params.requireString("target_owner_fqn"), params.requireString("name"), plan,
                        SupportLockGuard.isAllowed(params.getRaw()));
                var structured = JSON.toJsonTree(result).getAsJsonObject();
                return "preview".equals(action) || "copied".equals(result.get("status"))
                        ? ToolResult.success(JSON.toJson(structured), structured)
                        : ToolResult.failure(JSON.toJson(structured), structured);
            } catch (MetadataOperationException failure) {
                return ToolResult.failure("[" + failure.getCode() + "] " + failure.getMessage());
            } catch (IllegalArgumentException failure) {
                return ToolResult.failure("[INVALID_ARGUMENT] " + LogSanitizer.redactSecrets(failure.getMessage()));
            }
        });
    }
}

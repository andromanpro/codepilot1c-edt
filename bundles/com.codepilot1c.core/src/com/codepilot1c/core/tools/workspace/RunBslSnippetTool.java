// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.edt.development.SourceIdentity;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.CancellationToken;

@ToolMeta(name = "run_bsl_snippet", category = "diagnostics", surfaceCategory = "testing", mutating = true,
        tags = {"workspace", "testing", "yaxunit", "sensitive"})
public final class RunBslSnippetTool extends AbstractTool {
    static final String RECEIVER_CASE = "Тесты_КодепилотСниппет.ВыполнитьФрагмент";
    private static final Set<String> KEYS = Set.of("project_name", "snippet", "owned_base_id", "expected_delivery",
            "timeout_s", "startup_timeout_s");
    private final RunYaxunitTestsTool runner = new RunYaxunitTestsTool();

    @Override
    public String getDescription() {
        return "Run an explicitly supplied BSL diagnostic in an owned disposable file infobase with a deployed "
                + "YAxUnit snippet receiver. Requires the owned base ID and a current delivery receipt.";
    }

    @Override
    public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                    "project_name":{"type":"string","minLength":1},
                    "snippet":{"type":"string","minLength":1,"maxLength":65536,
                        "description":"BSL source. Assign the result to Результат. Limits are measured in UTF-8 bytes."},
                    "owned_base_id":{"type":"string","format":"uuid"},
                    "expected_delivery":{"type":"object","additionalProperties":false,"properties":{
                        "target_binding":{"type":"string","pattern":"^[a-f0-9]{64}$"},
                        "generation_id":{"type":"string","minLength":1,"maxLength":4096},
                        "source_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"},
                        "source_identity":SOURCE_IDENTITY_SCHEMA
                    },"required":["target_binding","generation_id"],
                      "oneOf":[{"required":["source_sha256"]},{"required":["source_identity"]}]},
                    "timeout_s":{"type":"integer","minimum":1,"maximum":2147483647},
                    "startup_timeout_s":{"type":"integer","minimum":1,"maximum":2147483647}
                },"required":["project_name","snippet","owned_base_id","expected_delivery"]}
                """.replace("SOURCE_IDENTITY_SCHEMA", SourceIdentity.fullSchema());
    }

    @Override
    public boolean requiresConfirmation() {
        return true;
    }

    @Override
    public boolean isDestructive() {
        return true;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return doExecute(params, ToolExecutionContext.unscoped(), null);
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params, ToolExecutionContext context,
            CancellationToken cancellation) {
        if (context.isScoped() && !context.isDirectMcpHost()) {
            return CompletableFuture.completedFuture(ToolResult.failure(
                    "Explicit snippet execution is unavailable in scoped worker tasks"));
        }
        Map<String, Object> input = params.getRaw();
        if (!KEYS.containsAll(input.keySet())) {
            return CompletableFuture.completedFuture(ToolResult.failure("Unsupported snippet parameter"));
        }
        try {
            YaxunitRunContract.delivery(input.get("expected_delivery"));
            var exchange = new BslSnippetExchange(params.requireString("owned_base_id"), params.requireString("snippet"));
            var run = new LinkedHashMap<String, Object>();
            run.put("project_name", params.requireString("project_name"));
            run.put("expected_delivery", input.get("expected_delivery"));
            run.put("tests", List.of(RECEIVER_CASE));
            run.put("expected_contexts", Map.of(RECEIVER_CASE, "Сервер"));
            for (String option : List.of("timeout_s", "startup_timeout_s")) {
                if (input.containsKey(option)) {
                    run.put(option, input.get(option));
                }
            }
            return runner.runTests(new ToolParameters(run), cancellation, exchange);
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.completedFuture(ToolResult.failure(invalid.getMessage()));
        }
    }
}

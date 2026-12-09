package com.codepilot1c.core.tools.diagnostics;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.core.tools.workspace.EdtLaunchAppTool;
import com.codepilot1c.core.tools.workspace.EdtUpdateInfobaseTool;

/**
 * Composite diagnostics/smoke tool that dispatches to domain-specific
 * smoke and recovery tools.
 *
 * <p>Commands:</p>
 * <ul>
 *   <li>{@code metadata_smoke} — smoke regression for metadata creation</li>
 *   <li>{@code trace_export} — trace EDT export pipeline</li>
 *   <li>{@code analyze_error} — analyze structured tool errors</li>
 *   <li>{@code update_infobase} — update EDT project infobase</li>
 *   <li>{@code launch_app} — launch EDT project application</li>
 * </ul>
 *
 * <p>Note: edt_extension_smoke and edt_external_smoke remain as separate
 * tools because they are gated independently by ToolContextGate.</p>
 */
@ToolMeta(name = "edt_diagnostics", category = "diagnostics",
        surfaceCategory = "smoke_runtime_recovery",
        mutating = true, tags = {"workspace", "edt"})
public class EdtDiagnosticsTool extends AbstractTool {

    private static final Set<String> ALL_COMMANDS = Set.of(
            "metadata_smoke", "trace_export", "analyze_error", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "update_infobase", "launch_app"); //$NON-NLS-1$ //$NON-NLS-2$

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "command": {
                  "type": "string",
                  "description": "Diagnostics command. Use metadata_smoke for headless verification, trace_export for export issues, analyze_error for a concrete error payload, update_infobase or launch_app for runtime workflow.",
                  "enum": ["metadata_smoke", "trace_export", "analyze_error", "update_infobase", "launch_app"]
                },
                "project": {
                  "type": "string",
                  "description": "EDT project name. REQUIRED for command=metadata_smoke or trace_export. Also accepted as an alias for project_name in update_infobase / launch_app."
                },
                "project_name": {
                  "type": "string",
                  "description": "EDT project name. REQUIRED for command=update_infobase or launch_app. Also accepted as an alias for project in metadata_smoke / trace_export."
                },
                "full_reload": {"type":"boolean","description":"update_infobase: legacy full reload, default false. Guarded main-only delivery requires explicit false and a prepared base."},
                "async": {"type":"boolean","description":"update_infobase: return job_id and poll edt_operation_status"},
                "keep_connected": {"type":"boolean","description":"update_infobase: keep project/application connected (default true)"},
                "expected_target_binding": {"type":"string","pattern":"^[a-f0-9]{64}$","description":"update_infobase: require the approved native target and guarded synchronous main-only incremental delivery"},
                "expected_generation_id": {"type":"string","minLength":1,"maxLength":4096,"description":"update_infobase: approved database generation checkpoint for guarded main-only delivery"},
                "allow_conflict_override": {"type":"boolean","description":"update_infobase: must be false with expected_target_binding; legacy calls retain their existing conflict policy"},
                "expected_metadata": {
                  "type": "object",
                  "description": "Optional 1–32 distinct top-level FQNs to verify in the stored database configuration after update_infobase.",
                  "properties": {
                    "present": {"type":"array","maxItems":32,"uniqueItems":true,"items":{"type":"string"}},
                    "absent": {"type":"array","maxItems":32,"uniqueItems":true,"items":{"type":"string"}}
                  },
                  "minProperties": 1,
                  "additionalProperties": false
                },
                "tool_result": {
                  "type": "object",
                  "description": "Structured tool result/error payload. REQUIRED for command=analyze_error."
                }
              },
              "required": ["command"],
              "additionalProperties": true
            }
            """; //$NON-NLS-1$

    private final ITool metadataSmoke;
    private final ITool traceExport;
    private final ITool analyzeError;
    private final ITool updateInfobase;
    private final ITool launchApp;

    public EdtDiagnosticsTool() {
        this(new EdtMetadataSmokeTool(),
             new EdtTraceExportTool(),
             new AnalyzeToolErrorTool(),
             new EdtUpdateInfobaseTool(),
             new EdtLaunchAppTool());
    }

    EdtDiagnosticsTool(ITool metadataSmoke, ITool traceExport,
                       ITool analyzeError, ITool updateInfobase, ITool launchApp) {
        this.metadataSmoke = metadataSmoke;
        this.traceExport = traceExport;
        this.analyzeError = analyzeError;
        this.updateInfobase = updateInfobase;
        this.launchApp = launchApp;
    }

    @Override
    public String getDescription() {
        return "Запускает EDT диагностику и runtime-команды: smoke, trace export, разбор ошибок, обновление инфобазы и запуск приложения. " //$NON-NLS-1$
                + "Per-command required fields: " //$NON-NLS-1$
                + EdtDiagnosticsCommandContract.describeRequirements()
                + ". project and project_name are interchangeable aliases."; //$NON-NLS-1$
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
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
        return doExecute(params, ToolExecutionContext.unscoped(), CancellationToken.none());
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params, ToolExecutionContext context,
            CancellationToken cancellation) {
        Map<String, Object> p = params.getRaw();
        String command = p.get("command") != null ? String.valueOf(p.get("command")) : null; //$NON-NLS-1$
        if (command == null || !ALL_COMMANDS.contains(command)) {
            return CompletableFuture.completedFuture(
                    ToolResult.failure("Unknown command: " + command + //$NON-NLS-1$
                            ". Use one of: " + String.join(", ", ALL_COMMANDS))); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // Apply project/project_name aliasing so each delegate sees the field-name it
        // expects, regardless of which one the caller supplied.
        Map<String, Object> aliased = EdtDiagnosticsCommandContract.applyProjectFieldAliases(p);

        // Pre-flight per-command required-field check.  This used to fail inside
        // the delegate with a confusing "[INVALID_ARGUMENT] project is required"
        // because the parent schema never advertised the field; now we surface it
        // up-front with a message that names the right field for the chosen command.
        String missing = EdtDiagnosticsCommandContract.findFirstMissingRequired(command, aliased);
        if (missing != null) {
            return CompletableFuture.completedFuture(
                    ToolResult.failure(EdtDiagnosticsCommandContract.missingRequiredFieldMessage(command, missing)));
        }

        ITool delegate = switch (command) {
            case "metadata_smoke" -> metadataSmoke; //$NON-NLS-1$
            case "trace_export" -> traceExport; //$NON-NLS-1$
            case "analyze_error" -> analyzeError; //$NON-NLS-1$
            case "update_infobase" -> updateInfobase; //$NON-NLS-1$
            case "launch_app" -> launchApp; //$NON-NLS-1$
            default -> null;
        };

        if (delegate == null) {
            return CompletableFuture.completedFuture(
                    ToolResult.failure("Unknown command: " + command)); //$NON-NLS-1$
        }

        // Forward parameters (with project alias applied) to the delegate tool
        if ("update_infobase".equals(command) && aliased.containsKey("expected_target_binding")) {
            return delegate.execute(aliased, context, cancellation);
        }
        return delegate.execute(aliased);
    }
}

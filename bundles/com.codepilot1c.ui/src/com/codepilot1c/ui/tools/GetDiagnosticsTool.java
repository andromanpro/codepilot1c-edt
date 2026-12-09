/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.ui.tools;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.ui.diagnostics.EdtDiagnostic.Severity;
import com.codepilot1c.ui.diagnostics.EdtDiagnosticsCollector;
import com.codepilot1c.ui.diagnostics.EdtDiagnosticsCollector.DiagnosticsQuery;
import com.codepilot1c.ui.diagnostics.EdtDiagnosticsCollector.DiagnosticsResult;
import com.codepilot1c.ui.diagnostics.DiagnosticsSummary;

/**
 * Tool for getting EDT diagnostics (errors, warnings) for project, file or active editor.
 *
 * <p>This tool allows the LLM to retrieve compiler/checker diagnostics from 1C EDT,
 * enabling intelligent auto-fix workflows.</p>
 *
 * <p>Example usage by LLM:</p>
 * <ul>
 * <li>"get_diagnostics" → get errors from project</li>
 * <li>"get_diagnostics(severity='warning')" → get errors and warnings</li>
 * <li>"get_diagnostics(path='/Project/Module.bsl')" → get diagnostics for specific file</li>
 * </ul>
 */
@ToolMeta(name = "get_diagnostics", category = "diagnostics", mutating = false,
        tags = {"read-only", "workspace", "edt"})
public class GetDiagnosticsTool implements ITool {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(GetDiagnosticsTool.class);

    private static final String SCHEMA = """
            {
                "type": "object",
                "properties": {
                    "scope": {
                        "type": "string",
                        "enum": ["project", "file", "module", "active_editor", "all"],
                        "description": "Область live UI diagnostics: project/all, file/module, or active_editor."
                    },
                    "path": {
                        "type": "string",
                        "description": "Workspace-relative file path for scope=file."
                    },
                    "file": {
                        "type": "string",
                        "description": "Alias for path. Workspace-relative file path for scope=file/module."
                    },
                    "project_name": {
                        "type": "string",
                        "description": "EDT project name. For file/module with a path, restricts resolution to this project. If omitted, the usual workspace path or default project is used."
                    },
                    "object": {
                        "type": "string",
                        "description": "Optional object/module name or path to narrow scope=project diagnostics (e.g. 'аи_tools'). Avoids truncation burying one object in a large project."
                    },
                    "severity": {
                        "type": "string",
                        "enum": ["error", "warning", "info"],
                        "description": "Минимальный уровень серьёзности: error (только ошибки), warning (ошибки и предупреждения), info (все). По умолчанию: info"
                    },
                    "max_items": {
                        "type": "integer",
                        "description": "Максимум подробных диагностик, а в summary максимум примеров среди групп. Полные счётчики summary вычисляются до ограничения. 0 означает без ограничений. По умолчанию 0."
                    },
                    "wait_ms": {
                        "type": "integer",
                        "description": "Время ожидания пересчёта диагностик в мс (0-2000). По умолчанию: 0"
                    },
                    "format": {"type": "string", "enum": ["detailed", "summary"], "description": "summary returns grouped JSON with counts computed before output limits. Default detailed."},
                    "group_by": {"type": "string", "enum": ["check", "module", "object"], "description": "Summary grouping. Supplying summary options selects summary format. Default check."},
                    "max_groups": {"type": "integer", "minimum": 0, "description": "Maximum summary groups. Zero means all groups."},
                    "check_ids": {"type": "array", "items": {"type": "string"}, "description": "Exact check IDs, falling back to marker type when no check ID is known. Filtered before aggregation."},
                    "module_paths": {"type": "array", "items": {"type": "string"}, "description": "Exact workspace-relative module paths. Filtered before aggregation."},
                    "include_runtime_markers": {
                        "type": "boolean",
                        "description": "Включить дополнительные диагностики из EDT marker manager (для scope=project). По умолчанию: true"
                    }
                },
                "required": []
            }
            """; //$NON-NLS-1$

    @Override
    public String getName() {
        return "get_diagnostics"; //$NON-NLS-1$
    }

    @Override
    public String getDescription() {
        return "Возвращает живые EDT diagnostics из UI workbench для проекта, файла или активного редактора."; //$NON-NLS-1$
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
    }

    @Override
    public CompletableFuture<ToolResult> execute(Map<String, Object> parameters) {
        String format = String.valueOf(parameters.getOrDefault("format", "detailed"));
        boolean options = parameters.keySet().stream().anyMatch(java.util.Set.of("group_by", "max_groups", "check_ids", "module_paths")::contains);
        if (!java.util.Set.of("detailed", "summary").contains(format)
                || options && parameters.containsKey("format") && "detailed".equals(format)) {
            return CompletableFuture.completedFuture(ToolResult.failure("Invalid diagnostics format or conflicting summary options"));
        }
        DiagnosticsSummary.Request summary;
        try { summary = options || "summary".equals(format) ? DiagnosticsSummary.Request.from(parameters) : null; }
        catch (IllegalArgumentException invalid) { return CompletableFuture.completedFuture(ToolResult.failure(invalid.getMessage())); }
        // Parse parameters
        String scope = (String) parameters.getOrDefault("scope", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String path = firstString(parameters.get("path"), parameters.get("file")); //$NON-NLS-1$ //$NON-NLS-2$
        String projectName = asNonBlankString(parameters.get("project_name")); //$NON-NLS-1$
        String objectFilter = asNonBlankString(parameters.get("object")); //$NON-NLS-1$
        String severityStr = (String) parameters.getOrDefault("severity", "info"); //$NON-NLS-1$ //$NON-NLS-2$
        int maxItems = getIntParam(parameters, "max_items", 0); //$NON-NLS-1$
        long waitMs = getIntParam(parameters, "wait_ms", 0); //$NON-NLS-1$
        // For scope=file/active_editor, runtime markers default to false to avoid cross-module noise (issue #24)
        boolean includeRuntimeMarkersDefault = !"file".equals(scope) && !"active_editor".equals(scope); //$NON-NLS-1$ //$NON-NLS-2$
        boolean includeRuntimeMarkers = getBooleanParam(parameters, "include_runtime_markers", includeRuntimeMarkersDefault); //$NON-NLS-1$

        // Validate parameters
        if (maxItems < 0) maxItems = 0;
        if (waitMs < 0) waitMs = 0;
        if (waitMs > 2000) waitMs = 2000;

        // Parse severity
        Severity minSeverity = parseSeverity(severityStr);

        DiagnosticsQuery query = new DiagnosticsQuery(
                minSeverity, summary == null ? maxItems : 0, summary == null, waitMs, includeRuntimeMarkers, objectFilter);
        EdtDiagnosticsCollector collector = EdtDiagnosticsCollector.getInstance();

        String normalizedScope = normalizeScope(scope, path, projectName);
        boolean collectWorkspaceDiagnostics = false;
        if ("project".equals(normalizedScope) && (projectName == null || projectName.isBlank())) { //$NON-NLS-1$
            projectName = collector.resolveDefaultProjectName();
            if (projectName == null || projectName.isBlank()) {
                collectWorkspaceDiagnostics = true;
            }
        }
        LOG.debug("get_diagnostics: scope=%s, project=%s, path=%s, object=%s, severity=%s, max=%d, wait=%d, runtime=%s", //$NON-NLS-1$
                normalizedScope, projectName, path, objectFilter, minSeverity, maxItems, waitMs, includeRuntimeMarkers);

        CompletableFuture<DiagnosticsResult> resultFuture;

        resultFuture = switch (normalizedScope) {
            case "project" -> collectWorkspaceDiagnostics
                    ? collector.collectFromWorkspace(query)
                    : collector.collectFromProject(projectName, query); //$NON-NLS-1$
            case "file" -> collector.collectFromFile(path, projectName, query); //$NON-NLS-1$
            case "active_editor", "active_file" -> collector.collectFromActiveEditor(query); //$NON-NLS-1$ //$NON-NLS-2$
            default -> collector.collectFromActiveEditor(query);
        };

        return resultFuture.thenApply(result -> {
            if (summary != null) {
                var grouped = DiagnosticsSummary.format(result, summary);
                return ToolResult.success(grouped.toString(), ToolResult.ToolResultType.SEARCH_RESULTS, grouped);
            }
            String formatted = result.formatForLlm();
            LOG.debug("get_diagnostics result: %d errors, %d warnings", //$NON-NLS-1$
                    result.errorCount(), result.warningCount());
            if (result.fileStatus() != null) {
                return ToolResult.success(formatted, result.fileDetails());
            }
            return ToolResult.success(formatted);
        }).exceptionally(e -> {
            LOG.error("get_diagnostics failed: %s", e.getMessage()); //$NON-NLS-1$
            return ToolResult.failure("Ошибка получения диагностик: " + e.getMessage()); //$NON-NLS-1$
        });
    }

    private Severity parseSeverity(String str) {
        if (str == null) return Severity.INFO;
        return switch (str.toLowerCase()) {
            case "error", "err" -> Severity.ERROR; //$NON-NLS-1$ //$NON-NLS-2$
            case "warning", "warn" -> Severity.WARNING; //$NON-NLS-1$ //$NON-NLS-2$
            case "info", "all" -> Severity.INFO; //$NON-NLS-1$ //$NON-NLS-2$
            default -> Severity.INFO;
        };
    }

    private int getIntParam(Map<String, Object> params, String key, int defaultValue) {
        Object value = params.get(key);
        if (value == null) return defaultValue;
        if (value instanceof Number num) {
            return num.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private boolean getBooleanParam(Map<String, Object> params, String key, boolean defaultValue) {
        Object value = params.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String str = String.valueOf(value).trim();
        if (str.isEmpty()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(str);
    }

    private String firstString(Object primary, Object fallback) {
        String value = asNonBlankString(primary);
        return value != null ? value : asNonBlankString(fallback);
    }

    private String asNonBlankString(Object value) {
        if (value == null) {
            return null;
        }
        String str = String.valueOf(value).trim();
        return str.isEmpty() ? null : str;
    }

    private String normalizeScope(String scope, String path, String projectName) {
        if (scope != null && !scope.isBlank()) {
            String normalized = scope.trim().toLowerCase();
            if ("all".equals(normalized) || "workspace".equals(normalized)) { //$NON-NLS-1$ //$NON-NLS-2$
                return "project"; //$NON-NLS-1$
            }
            if ("module".equals(normalized)) { //$NON-NLS-1$
                return path == null || path.isBlank() ? "active_file" : "file"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            if ("file".equals(normalized)) { //$NON-NLS-1$
                return path == null || path.isBlank() ? "active_file" : "file"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            if ("project".equals(normalized) || "active_editor".equals(normalized)) { //$NON-NLS-1$ //$NON-NLS-2$
                return normalized;
            }
        }
        if (path != null && !path.isBlank()) {
            return "file"; //$NON-NLS-1$
        }
        return "project"; //$NON-NLS-1$
    }
}

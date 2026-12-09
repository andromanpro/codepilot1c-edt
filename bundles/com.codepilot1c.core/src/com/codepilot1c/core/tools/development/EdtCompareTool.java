// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.development;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.eclipse.emf.common.util.URI;

import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.codepilot1c.core.edt.compare.EdtComparisonService;
import com.codepilot1c.core.edt.compare.SpreadsheetMergeCodec;
import com.codepilot1c.core.edt.compare.SpreadsheetSemanticMerge;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.git.GitService;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.GsonBuilder;

@ToolMeta(name = "edt_compare", category = "workspace", mutating = false, tags = {"workspace", "edt", "compare"})
public final class EdtCompareTool extends AbstractTool {
    @Override
    public String getDescription() {
        return "Start a native EDT comparison or attach to existing workspace sessions. MAIN is the destination/left, "
                + "OTHER the source/right. New MCP sessions start with nothing selected. Borrowed UI sessions preserve "
                + "choices and cannot be closed by MCP. Structured BSL comparison defaults to true. Use status until "
                + "ready, then paged tree/details. handoff/open_ui opens the same prepared session for user review. "
                + "removal_impact lists metadata present in MAIN (deployed baseline) and absent in OTHER (candidate), "
                + "using the comparison scope and matching strategy. It does not update the database. "
                + "Use spreadsheet_git_diff for a read-only cell comparison of one Template.mxlx at two full "
                + "Git commit IDs. No checkout or source writes.";
    }

    @Override
    public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                  "action":{"type":"string","enum":["start","sessions","status","tree","details","removal_impact","close","open_ui","handoff","spreadsheet_git_diff"],"default":"sessions"},
                  "reason":{"type":"string"},"main_project":{"type":"string"},"other_project":{"type":"string"},
                  "ancestor_project":{"type":"string"},"scope":{"type":"array","items":{"type":"string"}},
                  "matching":{"type":"string","enum":["UUID","NAME","UUID_THEN_NAME"],"default":"UUID_THEN_NAME"},
                  "parse_bsl_structure":{"type":"boolean","default":true},"allow_deletions":{"type":"boolean","default":false},
                  "session_id":{"type":"string"},"node_id":{"type":"string"},"offset":{"type":"integer","minimum":0},
                  "limit":{"type":"integer","minimum":1,"maximum":500},"changes_only":{"type":"boolean","default":true},
                  "name_contains":{"type":"string"},
                  "project":{"type":"string","description":"EDT project for spreadsheet_git_diff"},
                  "template_path":{"type":"string","description":"Project-relative source path to the same Template.mxlx at both commits"},
                  "base_commit":{"type":"string","pattern":"^([0-9a-fA-F]{40}|[0-9a-fA-F]{64})$"},
                  "head_commit":{"type":"string","pattern":"^([0-9a-fA-F]{40}|[0-9a-fA-F]{64})$"}
                },"required":[]}
                """;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                Map<String, Object> args = parameters.getRaw();
                Object value = "spreadsheet_git_diff".equals(args.get("action"))
                        ? spreadsheetDiff(args) : EdtComparisonService.getInstance().execute("compare", args);
                return ToolResult.success(new GsonBuilder().serializeNulls().create().toJson(value));
            } catch (Exception e) {
                return ToolResult.failure("EDT_COMPARE: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        });
    }

    private static Map<String, ?> spreadsheetDiff(Map<String, Object> args) {
        String projectName = required(args, "project");
        String path = required(args, "template_path");
        if (!path.startsWith("src/") || !path.endsWith("/Template.mxlx")
                || !(path.contains("/Templates/") || path.startsWith("src/CommonTemplates/"))) {
            throw new IllegalArgumentException("Pass the exact source path of an EDT Template.mxlx");
        }
        int offset = integer(args, "offset", 0);
        int limit = integer(args, "limit", 100);
        if (offset < 0 || limit < 1 || limit > 500) {
            throw new IllegalArgumentException("offset must be nonnegative and limit must be between 1 and 500");
        }
        String baseCommit = required(args, "base_commit");
        String headCommit = required(args, "head_commit");
        var gateway = new EdtMetadataGateway();
        var project = gateway.resolveProject(projectName);
        if (project == null || !project.isAccessible()) {
            throw new IllegalArgumentException("EDT project is unavailable: " + projectName);
        }
        var model = gateway.getDtProjectManager().getDtProject(project);
        if (model == null) {
            throw new IllegalStateException("EDT project model is not ready");
        }
        var blobs = new GitService().readCommittedProjectFile(project.getName(), path, baseCommit, headCommit,
                SpreadsheetMergeCodec.MAX_BYTES);
        var base = SpreadsheetMergeCodec.load(blobs.get(0), model, URI.createURI("memory:/git-base.mxlx"));
        try {
            var head = SpreadsheetMergeCodec.load(blobs.get(1), model, URI.createURI("memory:/git-head.mxlx"));
            try {
                var changes = SpreadsheetSemanticMerge.compareCells(
                        (SpreadsheetDocument) base.getContents().get(0), (SpreadsheetDocument) head.getContents().get(0),
                        offset, limit);
                return Map.of("project", project.getName(), "template_path", path, "base_commit", baseCommit,
                        "head_commit", headCommit, "comparison", changes);
            } finally {
                head.unload();
            }
        } finally {
            base.unload();
        }
    }

    private static String required(Map<String, Object> args, String name) {
        if (args.get(name) instanceof String text && !text.isBlank()) {
            return text;
        }
        throw new IllegalArgumentException(name + " is required for spreadsheet_git_diff");
    }

    private static int integer(Map<String, Object> args, String name, int defaultValue) {
        Object value = args.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
        try {
            return new java.math.BigDecimal(number.toString()).intValueExact();
        } catch (IllegalArgumentException | ArithmeticException error) {
            throw new IllegalArgumentException(name + " must be an integer", error);
        }
    }
}

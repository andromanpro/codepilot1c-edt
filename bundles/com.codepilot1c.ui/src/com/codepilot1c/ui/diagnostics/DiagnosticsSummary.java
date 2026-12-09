/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.ui.diagnostics;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codepilot1c.ui.diagnostics.EdtDiagnostic.Severity;
import com.codepilot1c.ui.diagnostics.EdtDiagnosticsCollector.DiagnosticsResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Aggregates the complete collected set before applying output limits. */
public final class DiagnosticsSummary {
    private DiagnosticsSummary() { }

    public record Request(String groupBy, int maxGroups, int maxSamples,
                          Set<String> checkIds, Set<String> modulePaths) {
        public static Request from(Map<String,Object> arguments) {
            String group = String.valueOf(arguments.getOrDefault("group_by", "check"));
            if (!Set.of("check", "module", "object").contains(group)) {
                throw new IllegalArgumentException("group_by must be check, module or object");
            }
            return new Request(group, nonnegative(arguments.getOrDefault("max_groups", 0)),
                    nonnegative(arguments.getOrDefault("max_items", 0)),
                    strings(arguments.get("check_ids")), strings(arguments.get("module_paths")));
        }

        private static int nonnegative(Object value) {
            try {
                int number = new BigDecimal(String.valueOf(value)).intValueExact();
                if (number >= 0) return number;
            } catch (ArithmeticException | NumberFormatException invalid) {
                // Use one public argument error for malformed limits.
            }
            throw new IllegalArgumentException("Summary limits must be nonnegative integers");
        }

        private static Set<String> strings(Object value) {
            if (value == null) return Set.of();
            if (!(value instanceof List<?> values)) throw new IllegalArgumentException("Expected a list of exact filters");
            Set<String> result = new LinkedHashSet<>();
            for (Object item : values) {
                if (!(item instanceof String text) || text.isBlank()) throw new IllegalArgumentException("Empty filter");
                result.add(normalize(text));
            }
            return Set.copyOf(result);
        }
    }

    public static JsonObject format(DiagnosticsResult collected, Request request) {
        Map<String,Group> groups = new LinkedHashMap<>();
        int errors = 0;
        int warnings = 0;
        int infos = 0;
        for (EdtDiagnostic diagnostic : collected.diagnostics()) {
            if (!request.checkIds().isEmpty() && !request.checkIds().contains(check(diagnostic))) continue;
            if (!request.modulePaths().isEmpty() && !request.modulePaths().contains(module(diagnostic))) continue;
            String key = switch (request.groupBy()) {
                case "check" -> check(diagnostic);
                case "module" -> module(diagnostic);
                default -> object(diagnostic);
            };
            groups.computeIfAbsent(key, Group::new).add(diagnostic);
            switch (diagnostic.severity()) {
                case ERROR -> errors++;
                case WARNING -> warnings++;
                case INFO -> infos++;
            }
        }
        List<Group> ordered = new ArrayList<>(groups.values());
        ordered.sort(Comparator.comparingInt((Group group) -> group.count).reversed().thenComparing(group -> group.key));
        int limit = request.maxGroups() == 0 ? ordered.size() : Math.min(request.maxGroups(), ordered.size());
        JsonArray rows = new JsonArray();
        int samples = 0;
        boolean omittedDetails = false;
        for (Group group : ordered.subList(0, limit)) {
            JsonObject row = new JsonObject();
            row.addProperty("key", group.key);
            row.addProperty("count", group.count);
            row.addProperty("errors", group.errors);
            row.addProperty("warnings", group.warnings);
            row.addProperty("infos", group.count - group.errors - group.warnings);
            JsonArray examples = new JsonArray();
            if (request.maxSamples() == 0 || samples < request.maxSamples()) {
                EdtDiagnostic diagnostic = group.first;
                JsonObject example = new JsonObject();
                example.addProperty("file_path", diagnostic.filePath());
                example.addProperty("line", diagnostic.lineNumber());
                example.addProperty("message", diagnostic.message());
                example.addProperty("check_id", check(diagnostic));
                example.addProperty("source", diagnostic.source());
                example.addProperty("object", diagnostic.objectPresentation());
                example.addProperty("location", diagnostic.locationText());
                examples.add(example);
                samples++;
            }
            boolean detailsLimited = examples.size() < group.count;
            omittedDetails |= detailsLimited;
            row.add("examples", examples);
            row.addProperty("examples_truncated", detailsLimited);
            rows.add(row);
        }
        JsonObject result = new JsonObject();
        result.addProperty("format", "summary");
        result.addProperty("scope", collected.filePath());
        result.addProperty("editor_dirty", collected.editorDirty());
        result.addProperty("group_by", request.groupBy());
        result.addProperty("collected_total", collected.diagnostics().size());
        result.addProperty("filtered_total", errors + warnings + infos);
        result.addProperty("errors", errors);
        result.addProperty("warnings", warnings);
        result.addProperty("infos", infos);
        result.addProperty("total_groups", ordered.size());
        result.addProperty("returned_groups", rows.size());
        result.addProperty("groups_truncated", limit < ordered.size());
        result.addProperty("examples_truncated", omittedDetails);
        result.addProperty("truncated", limit < ordered.size() || omittedDetails);
        result.addProperty("counts_scope", "complete_collected_set_after_filters_before_output_limits");
        if (collected.fileStatus() != null) {
            result.add("file_status", collected.fileStatus().toJson());
        }
        result.add("groups", rows);
        return result;
    }

    private static String check(EdtDiagnostic diagnostic) {
        if (diagnostic.checkId() != null && !diagnostic.checkId().isBlank()) return diagnostic.checkId();
        return diagnostic.markerType() == null || diagnostic.markerType().isBlank()
                ? "<unclassified_check>" : diagnostic.markerType();
    }

    private static String module(EdtDiagnostic diagnostic) {
        String file = normalize(diagnostic.filePath());
        return file.matches("(?i).*\\.(bsl|query|sdbl|dcs|mdo)$") ? file : "<unknown_module>";
    }

    private static String object(EdtDiagnostic diagnostic) {
        if (diagnostic.objectPresentation() != null && !diagnostic.objectPresentation().isBlank()) {
            return diagnostic.objectPresentation();
        }
        String path = normalize(diagnostic.filePath());
        int src = path.indexOf("/src/");
        if (src < 0) return "<unknown_object>";
        String[] elements = path.substring(src + 5).split("/");
        return elements.length < 2 ? "<unknown_object>" : path.substring(0, src + 5) + elements[0] + "/" + elements[1];
    }

    private static String normalize(String text) {
        return text == null ? "" : text.replace('\\', '/').replaceFirst("^/+", "");
    }

    private static final class Group {
        final String key;
        int count;
        int errors;
        int warnings;
        EdtDiagnostic first;
        Group(String key) { this.key = key; }
        void add(EdtDiagnostic diagnostic) {
            count++;
            if (diagnostic.severity() == Severity.ERROR) errors++;
            if (diagnostic.severity() == Severity.WARNING) warnings++;
            if (first == null) first = diagnostic;
        }
    }
}

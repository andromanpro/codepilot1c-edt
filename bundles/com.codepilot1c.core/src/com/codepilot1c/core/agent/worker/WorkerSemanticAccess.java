// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.nio.file.Path;
import java.io.IOException;
import com.codepilot1c.core.edt.metadata.EdtMetadataService;
import com.codepilot1c.core.edt.metadata.MetadataKind;
import com.codepilot1c.core.edt.metadata.TemplateArtifact;
import com.google.gson.JsonObject;

/** Architect-assigned project discovery and ownership of semantic mutation targets. */
final class WorkerSemanticAccess {
    static final Set<String> READ_TOOLS = Set.of("edt_search_in_code", "scan_metadata_index", "edt_metadata_details",
            "bsl_module_exports", "edt_find_references", "validate_query", "inspect_form_layout");
    static final Set<String> MUTATION_TOOLS = Set.of("create_metadata", "add_metadata_child", "update_metadata",
            "create_form", "mutate_form_model", "ensure_module_artifact", "extension_manage", "dcs_manage", "edt_spreadsheet");
    private static final Set<String> DCS_READ_COMMANDS = Set.of("get_summary", "list_nodes", "list_border_appearance");
    private static final Set<String> DCS_WRITE_COMMANDS = Set.of("create_schema", "upsert_dataset", "upsert_param", "upsert_field", "upsert_border_appearance");
    private final Set<String> readProjects;
    private final Set<String> objects;
    private final Set<String> assignedTools;
    private final String externalArtifactFqn;
    private final Map<String, Set<Path>> outputs = new LinkedHashMap<>();
    private final Map<String, Path> spreadsheetTargets;

    WorkerSemanticAccess(JsonObject assignment, Path project, boolean hasParent, Set<String> assignedTools,
            Set<Path> writable, Set<Path> initiallyAbsent) throws IOException {
        this.assignedTools = Set.copyOf(assignedTools);
        externalArtifactFqn = assignment.has("external_artifact_fqn")
                ? PreparedWorkerTask.text(assignment, "external_artifact_fqn") : null;
        if (externalArtifactFqn != null && (!hasParent
                || !externalArtifactFqn.matches("(?:ExternalReport|ExternalDataProcessor)\\.[\\p{L}_][\\p{L}\\p{N}_]*"))) {
            throw new IllegalArgumentException("External build requires an assigned parent and canonical external object FQN");
        }
        if (assignedTools.contains("edt_external_build") && externalArtifactFqn == null) {
            throw new IllegalArgumentException("External build requires assignment.external_artifact_fqn");
        }
        if (assignedTools.contains("extension_manage") && !hasParent) {
            throw new IllegalArgumentException("Extension operations require the assigned parent project");
        }
        readProjects = assignment.has("semantic_read_projects")
                ? PreparedWorkerTask.strings(assignment, "semantic_read_projects", 2) : Set.of();
        if (!Set.of("task", "parent").containsAll(readProjects) || !hasParent && readProjects.contains("parent")) {
            throw new IllegalArgumentException("Semantic read project is outside the assignment");
        }
        objects = assignment.has("metadata_objects") ? PreparedWorkerTask.strings(assignment, "metadata_objects", 100) : Set.of();
        for (String object : objects) {
            String[] parts = object.split("\\.", -1);
            if (parts.length != 2 || !parts[1].matches("[\\p{L}_][\\p{L}\\p{N}_]*")
                    || !object.equals(externalArtifactFqn) && !MetadataKind.fromString(parts[0]).getFqnPrefix().equals(parts[0])) {
                throw new IllegalArgumentException("Canonical top-level metadata ownership required");
            }
        }
        if (objects.isEmpty() && assignedTools.stream().anyMatch(MUTATION_TOOLS::contains)) {
            throw new IllegalArgumentException("Semantic mutation tools require explicit metadata_objects");
        }
        if (readProjects.isEmpty() && assignedTools.stream().anyMatch(Set.of("edt_search_in_code", "scan_metadata_index", "edt_find_references", "validate_query")::contains)) {
            throw new IllegalArgumentException("Project discovery tools require semantic_read_projects");
        }
        if (readProjects.isEmpty() && objects.isEmpty()
                && assignedTools.stream().anyMatch(Set.of("edt_metadata_details", "inspect_form_layout")::contains)) {
            throw new IllegalArgumentException("Metadata inspection requires assigned project discovery or owned objects");
        }
        if (assignedTools.contains("edt_validate_request") && assignedTools.stream().noneMatch(WorkerSemanticAccess::usesRequestValidation)) {
            throw new IllegalArgumentException("Validation requires an assigned semantic mutation tool");
        }
        if (assignment.has("metadata_outputs")) {
            if (!assignment.get("metadata_outputs").isJsonObject()) throw new IllegalArgumentException("Metadata output map required");
            for (var entry : assignment.getAsJsonObject("metadata_outputs").entrySet()) {
                if (!objects.contains(entry.getKey())) throw new IllegalArgumentException("Metadata outputs require an owned object");
                JsonObject paths = new JsonObject();
                paths.add("files", entry.getValue());
                Set<Path> permitted = new LinkedHashSet<>();
                for (String file : PreparedWorkerTask.strings(paths, "files", 500)) {
                    Path path = PreparedWorkerTask.resolveFile(project, file, false);
                    if (!writable.contains(path)) throw new IllegalArgumentException("Metadata output is outside writable files");
                    permitted.add(path);
                }
                outputs.put(entry.getKey(), Set.copyOf(permitted));
            }
        }
        if (assignedTools.stream().anyMatch(MUTATION_TOOLS::contains)) {
            Set<Path> declared = new LinkedHashSet<>();
            outputs.values().forEach(declared::addAll);
            if (initiallyAbsent.stream().anyMatch(path -> path.startsWith(project.resolve("src")) && !declared.contains(path))) {
                throw new IllegalArgumentException("New writable source artifacts require metadata_outputs ownership");
            }
        }
        spreadsheetTargets = assignedTools.contains("edt_spreadsheet") ? spreadsheetTargets(project) : Map.of();
        if (assignedTools.contains("edt_spreadsheet") && spreadsheetTargets.isEmpty()) {
            throw new IllegalArgumentException("Spreadsheet operations require an assigned Template.mxlx in metadata_outputs");
        }
    }

    private Map<String, Path> spreadsheetTargets(Path project) {
        Map<String, Path> result = new LinkedHashMap<>();
        outputs.forEach((owner, artifacts) -> artifacts.forEach(file -> {
            if (!TemplateArtifact.SPREADSHEET.fileName().equals(file.getFileName().toString())) return;
            String template = owner.startsWith("CommonTemplate.") ? owner : owner + ".Template." + file.getParent().getFileName();
            String canonical = EdtMetadataService.nativeSpreadsheetSourcePath(template);
            if (canonical != null && file.equals(project.resolve(canonical))) result.put(template, file);
        }));
        return Map.copyOf(result);
    }

    Set<String> objects() { return objects; }
    String externalArtifactFqn() { return externalArtifactFqn; }
    Set<String> readProjects() { return readProjects; }
    Set<String> spreadsheetTemplates() { return spreadsheetTargets.keySet(); }
    Path spreadsheetFile(String template) { return spreadsheetTargets.get(template); }

    Set<Path> outputs(String operation, Map<String, Object> arguments) {
        if (!isMutation(operation, arguments)) return Set.of();
        if ("edt_spreadsheet".equals(operation)) return Set.of(spreadsheetFile(text(arguments, "template_fqn")));
        String target = target(operation, arguments);
        return outputs.entrySet().stream().filter(entry -> target.equals(entry.getKey()) || target.startsWith(entry.getKey() + "."))
                .map(Map.Entry::getValue).findFirst().orElse(Set.of());
    }

    static boolean supports(String name) {
        return READ_TOOLS.contains(name) || MUTATION_TOOLS.contains(name) || "edt_validate_request".equals(name);
    }

    static boolean usesRequestValidation(String name) {
        return MUTATION_TOOLS.contains(name) && !"edt_spreadsheet".equals(name);
    }

    static boolean isMutation(String name, Map<String, Object> arguments) {
        if ("edt_spreadsheet".equals(name)) return Boolean.TRUE.equals(arguments.get("apply"));
        return MUTATION_TOOLS.contains(name)
                && !("dcs_manage".equals(name) && DCS_READ_COMMANDS.contains(String.valueOf(arguments.get("command"))));
    }

    boolean allowsModuleDiscovery(boolean parent) {
        return readProjects.contains(parent ? "parent" : "task");
    }

    void check(String name, Map<String, Object> arguments, boolean parent) {
        if ("edt_validate_request".equals(name)) {
            String operation = text(arguments, "operation");
            if (!usesRequestValidation(operation) || !assignedTools.contains(operation)
                    || !(arguments.get("payload") instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("Validation operation is outside semantic ownership");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = (Map<String, Object>) arguments.get("payload");
            if (!isMutation(operation, payload)) throw new IllegalArgumentException("Validation requires a mutating command");
            if (!arguments.get("project").equals(payload.get("project"))) {
                throw new IllegalArgumentException("Validation payload targets a different project");
            }
            check(operation, payload, parent);
            return;
        }
        if (MUTATION_TOOLS.contains(name)) {
            if (parent) throw new IllegalArgumentException("Parent metadata is read-only");
            if ("edt_spreadsheet".equals(name)) {
                if (!spreadsheetTargets.containsKey(text(arguments, "template_fqn"))) {
                    throw new IllegalArgumentException("Spreadsheet template is outside assigned files");
                }
                if (isMutation(name, arguments) && (!(arguments.get("patch") instanceof Map<?, ?>)
                        || !text(arguments, "expected_preview_sha256").matches("[a-f0-9]{64}"))) {
                    throw new IllegalArgumentException("Spreadsheet write requires a patch and a fresh preview SHA-256");
                }
                return;
            }
            if ("extension_manage".equals(name)
                    && !Set.of("adopt", "set_state").contains(text(arguments, "command"))) {
                throw new IllegalArgumentException("Only assigned adoption and property state changes are available");
            }
            if ("dcs_manage".equals(name) && !DCS_READ_COMMANDS.contains(text(arguments, "command"))
                    && !DCS_WRITE_COMMANDS.contains(text(arguments, "command"))) {
                throw new IllegalArgumentException("Unsupported assigned DCS command");
            }
            String target = target(name, arguments);
            if (!owns(target)) throw new IllegalArgumentException("Metadata mutation is outside assigned objects");
            if ("create_metadata".equals(name) && !objects.contains(target)) {
                throw new IllegalArgumentException("Top-level creation must match an assigned object exactly");
            }
            if ("update_metadata".equals(name)) {
                if (!(arguments.get("changes") instanceof Map<?, ?> changes)) throw new IllegalArgumentException("Changes required");
                if (changes.get("set") instanceof Map<?, ?> set
                        && set.keySet().stream().map(String::valueOf).map(key -> key.replaceAll("[_\\s-]", "").toLowerCase(java.util.Locale.ROOT))
                                .anyMatch(Set.of("name", "uuid", "имя")::contains)) {
                    throw new IllegalArgumentException("Assigned object identity must remain stable");
                }
            }
            return;
        }
        if (allowsModuleDiscovery(parent)) return;
        // Exact owned object reads remain available without whole-project discovery.
        if (!parent && "inspect_form_layout".equals(name) && owns(text(arguments, "form_fqn"))) return;
        if (!parent && "edt_metadata_details".equals(name)
                && arguments.get("objectFqns") instanceof java.util.List<?> fqns && !fqns.isEmpty()
                && fqns.stream().allMatch(value -> value instanceof String fqn && owns(fqn))) return;
        throw new IllegalArgumentException("Semantic project discovery was not assigned");
    }

    private boolean owns(String fqn) {
        return objects.stream().anyMatch(root -> fqn.equals(root) || fqn.startsWith(root + "."));
    }

    private static String target(String name, Map<String, Object> arguments) {
        return switch (name) {
            case "create_metadata" -> MetadataKind.fromString(text(arguments, "kind")).getFqnPrefix()
                    + "." + text(arguments, "name");
            case "add_metadata_child" -> text(arguments, "parent_fqn");
            case "update_metadata" -> text(arguments, "target_fqn");
            case "create_form" -> text(arguments, "owner_fqn");
            case "mutate_form_model" -> text(arguments, "form_fqn");
            case "ensure_module_artifact" -> text(arguments, "object_fqn");
            case "extension_manage" -> text(arguments, "source_object_fqn");
            case "dcs_manage" -> text(arguments, "owner_fqn");
            default -> throw new IllegalArgumentException("Unsupported semantic mutation");
        };
    }

    private static String text(Map<String, Object> arguments, String key) {
        Object value = arguments.get(key);
        if (!(value instanceof String text) || text.isBlank()) throw new IllegalArgumentException("Missing semantic argument " + key);
        return text;
    }
}

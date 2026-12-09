/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Versioned references supporting an architect's context, kept separate from editable inputs. */
final class WorkerContextEvidence {
    private static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 64L * 1024 * 1024;
    record Source(String id, Path root, String path, Path file, String version, String sha256) { }

    private final String revision;
    private final Path parent;
    private final List<Source> sources;

    private WorkerContextEvidence(String revision, Path parent, List<Source> sources) {
        this.revision = revision;
        this.parent = parent;
        this.sources = List.copyOf(sources);
    }

    static boolean enabled(JsonObject specification) {
        JsonObject assignment = specification.getAsJsonObject("assignment");
        return assignment != null && assignment.has("schema_version")
                && assignment.get("schema_version").getAsBigDecimal().intValueExact() == 2;
    }

    static WorkerContextEvidence parse(JsonObject specification) throws IOException {
        JsonObject assignment = specification.getAsJsonObject("assignment");
        if (!enabled(specification)) {
            if (assignment != null && (assignment.has("parent_project") || assignment.has("context_sources")
                    || assignment.has("context_evidence") || assignment.has("context_revision"))) {
                throw new IllegalArgumentException("Versioned context requires assignment schema 2");
            }
            return new WorkerContextEvidence(null, null, List.of());
        }
        String revision = PreparedWorkerTask.text(assignment, "context_revision");
        if (revision.length() > 1000) throw new IllegalArgumentException("Context revision is too long");
        Path project = Path.of(PreparedWorkerTask.text(specification, "project_path")).toRealPath();
        Path parent = null;
        if (assignment.has("parent_project")) {
            JsonObject declared = assignment.getAsJsonObject("parent_project");
            if (!declared.keySet().equals(Set.of("project_path", "read_files"))) {
                throw new IllegalArgumentException("Invalid parent read declaration");
            }
            parent = Path.of(PreparedWorkerTask.text(declared, "project_path")).toRealPath();
            if (!Files.isDirectory(parent) || parent.equals(project)) {
                throw new IllegalArgumentException("Distinct parent project required");
            }
        }
        JsonElement entries = assignment.get("context_sources");
        if (entries == null || !entries.isJsonArray() || entries.getAsJsonArray().isEmpty()
                || entries.getAsJsonArray().size() > 100) {
            throw new IllegalArgumentException("Bounded context sources required");
        }
        List<Source> sources = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<Path> files = new HashSet<>();
        for (JsonElement entry : entries.getAsJsonArray()) {
            JsonObject source = entry.getAsJsonObject();
            if (!source.keySet().equals(Set.of("id", "project", "path", "version", "sha256"))) {
                throw new IllegalArgumentException("Invalid context source fields");
            }
            String id = PreparedWorkerTask.text(source, "id");
            String version = PreparedWorkerTask.text(source, "version");
            String digest = PreparedWorkerTask.text(source, "sha256");
            String path = PreparedWorkerTask.text(source, "path");
            if (!id.matches("[A-Za-z][A-Za-z0-9_.-]{0,79}") || !ids.add(id)
                    || !digest.matches("[a-f0-9]{64}") || version.length() > 1000 || path.length() > 4096) {
                throw new IllegalArgumentException("Invalid context source identity");
            }
            Path root = switch (PreparedWorkerTask.text(source, "project")) {
                case "task" -> project;
                case "parent" -> parent;
                default -> throw new IllegalArgumentException("Unknown context source project");
            };
            if (root == null) throw new IllegalArgumentException("Parent source requires a parent declaration");
            Path file = PreparedWorkerTask.resolveFile(root, path, false);
            if (!files.add(file)) throw new IllegalArgumentException("Duplicate context source file");
            sources.add(new Source(id, root, path, file, version, digest));
        }
        JsonObject evidence = assignment.getAsJsonObject("context_evidence");
        if (evidence == null || !evidence.keySet().equals(Set.of("configuration", "platform", "bsp", "rules"))) {
            throw new IllegalArgumentException("Configuration, platform, BSP and rules evidence required");
        }
        Set<String> referenced = new HashSet<>();
        for (String category : evidence.keySet()) {
            JsonObject item = evidence.getAsJsonObject(category);
            Set<String> references = PreparedWorkerTask.strings(item, "source_ids", 100);
            String status = PreparedWorkerTask.text(item, "status");
            if ("applicable".equals(status)) {
                if (!item.keySet().equals(Set.of("status", "source_ids")) || references.isEmpty()
                        || !ids.containsAll(references)) {
                    throw new IllegalArgumentException("Applicable context requires known source references");
                }
            } else if ("not_applicable".equals(status) && "bsp".equals(category)) {
                if (!item.keySet().equals(Set.of("status", "source_ids", "reason")) || !references.isEmpty()) {
                    throw new IllegalArgumentException("BSP non-applicability requires a reason and no sources");
                }
                PreparedWorkerTask.text(item, "reason");
            } else throw new IllegalArgumentException("Invalid context applicability");
            referenced.addAll(references);
        }
        if (!referenced.equals(ids)) throw new IllegalArgumentException("Every context source must support declared context");
        return new WorkerContextEvidence(revision, parent, sources);
    }

    Path parent() { return parent; }
    List<Source> sources() { return sources; }

    boolean matchesCurrent() throws IOException {
        JsonObject current;
        try {
            current = snapshot(false);
        } catch (IllegalArgumentException changed) {
            return false;
        }
        for (Source source : sources) {
            if (!source.sha256().equals(current.getAsJsonObject("sources")
                    .getAsJsonObject(source.id()).get("sha256").getAsString())) return false;
        }
        return true;
    }

    JsonObject snapshot(boolean requireExisting) throws IOException {
        JsonObject result = new JsonObject();
        if (revision == null) return result;
        result.addProperty("context_revision", revision);
        JsonObject values = new JsonObject();
        long total = 0;
        for (Source source : sources) {
            Path file = PreparedWorkerTask.resolveFile(source.root(), source.path(), requireExisting);
            JsonObject value = new JsonObject();
            value.addProperty("project_path", source.root().toString());
            value.addProperty("path", source.path());
            value.addProperty("version", source.version());
            String digest = "missing";
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] content;
                try (var stream = Files.newInputStream(file)) { content = stream.readNBytes(MAX_FILE_BYTES + 1); }
                total += content.length;
                if (content.length > MAX_FILE_BYTES || total > MAX_TOTAL_BYTES) {
                    throw new IllegalArgumentException("Context source size limit exceeded");
                }
                try { digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)); }
                catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
            }
            value.addProperty("sha256", digest);
            values.add(source.id(), value);
        }
        result.add("sources", values);
        return result;
    }
}

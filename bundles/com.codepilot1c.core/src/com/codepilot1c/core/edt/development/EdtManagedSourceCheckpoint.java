// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;

/** Checkpoints the EDT-known resource state and the small project settings area. */
final class EdtManagedSourceCheckpoint {
    private static final byte[] DOMAIN = "codepilot-source-edt-sha256-v1\0".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern SIGNATURE = Pattern.compile("[a-f0-9]{64}");

    private record EncodedPath(String name, byte[] bytes) { }

    @FunctionalInterface
    interface Observer {
        Map<String, String> read(Path root, SourceReceipt.Control control, Map<String, Object> metrics) throws Exception;
    }

    private EdtManagedSourceCheckpoint() { }

    static SourceReceipt.Pair capture(String projectName, Set<Path> excluded, SourceReceipt.Control control,
            SourceReceipt.Checkpoint checkpoint) throws Exception {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        return SourceReceipt.workspacePair(projectName, excluded, control, checkpoint,
                (root, paths, owner, callback) -> capture(root, paths, owner, callback,
                        (location, active, metrics) -> observe(project, location, active, metrics)));
    }

    static SourceReceipt.Pair capture(Path location, Set<Path> excluded, SourceReceipt.Control owner,
            SourceReceipt.Checkpoint checkpoint, Observer observer) throws Exception {
        SourceReceipt.Control control = owner.withFormat(SourceIdentity.EDT).bounded(SourceReceipt.budget().captureTimeoutMs());
        Path root = location.toRealPath();
        long began = System.nanoTime();
        var timing = SourceReceiptMetricsSink.begin(control.observer());
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("operation_id", UUID.randomUUID().toString());
        metrics.put("purpose", control.purpose());
        metrics.put("format", SourceIdentity.EDT);
        metrics.put("strategy", "edt_managed");
        metrics.put("full_tree_scans", 0L);
        metrics.put("metadata_files_checked", 0L);
        metrics.put("read_bytes", 0L);
        metrics.put("read_calls", 0L);
        metrics.put("files_opened", 0L);
        metrics.put("status", "failed");
        try {
            control.check();
            Map<String, String> before = Map.copyOf(observer.read(root, control, metrics));
            List<EncodedPath> orderedPaths = validatePaths(before, control);
            checkpoint.verify();
            control.check();
            Map<String, String> after = Map.copyOf(observer.read(root, control, metrics));
            control.check();
            metrics.put("native_observations", 2L);
            metrics.put("scope_files", after.size());
            if (!before.equals(after)) {
                validatePaths(after, control);
                metrics.put("status", "incomplete");
                Map<String, Object> incomplete = Map.of("complete", false, "reason", "edt_resources_changed_during_checkpoint",
                        "verification_mode", "edt_managed");
                completeMetrics(metrics, began);
                return new SourceReceipt.Pair(incomplete, incomplete, metrics);
            }
            List<String> exclusions = excluded.stream().map(path -> {
                Path absolute = (path.isAbsolute() ? path : root.resolve(path)).toAbsolutePath().normalize();
                if (!absolute.startsWith(root)) throw new IllegalArgumentException("Excluded source escaped its project");
                return root.relativize(absolute).toString().replace('\\', '/');
            }).sorted(SourceManifest.PATH_ORDER).toList();
            orderedPaths.sort((left, right) -> Arrays.compareUnsigned(left.bytes(), right.bytes()));
            Map<String, Object> full = receipt(root, after, orderedPaths, List.of(), control);
            Map<String, Object> protectedReceipt = exclusions.isEmpty() ? full
                    : receipt(root, after, orderedPaths, exclusions, control);
            control.check();
            metrics.put("status", "complete");
            completeMetrics(metrics, began);
            return new SourceReceipt.Pair(full, protectedReceipt, metrics);
        } finally {
            completeMetrics(metrics, began);
            metrics.put("read_scope", "project settings content; source signatures are obtained from EDT");
            SourceReceiptMetricsSink.publish(control.observer(), Map.copyOf(metrics), timing);
        }
    }

    private static void completeMetrics(Map<String, Object> metrics, long began) {
        double elapsed = (System.nanoTime() - began) / 1_000_000.0;
        metrics.put("wall_ms", elapsed);
        metrics.put("checkpoint_wall_ms", elapsed);
    }

    private static Map<String, String> observe(IProject project, Path root, SourceReceipt.Control control,
            Map<String, Object> metrics) throws Exception {
        Map<String, String> signatures = new LinkedHashMap<>();
        for (var item : NativeSourceSignatures.read(project).entrySet()) {
            control.check();
            SourceManifest.pathBytes(item.getKey());
            if (inScope(item.getKey())) signatures.put(item.getKey(), item.getValue());
        }
        byte[] buffer = new byte[65536];
        for (String name : List.of("DT-INF", ".settings", ".project")) {
            IResource resource = project.findMember(name);
            if (resource != null && resource.exists()) readSettings(resource, root, signatures, control, metrics, buffer);
        }
        return Map.copyOf(signatures);
    }

    private static void readSettings(IResource resource, Path root, Map<String, String> signatures,
            SourceReceipt.Control control, Map<String, Object> metrics, byte[] buffer) throws Exception {
        control.check();
        if (resource.isLinked() || resource.getLocation() == null
                || !resource.getLocation().toFile().toPath().toRealPath().startsWith(root))
            throw new IllegalArgumentException("Local project settings required");
        if (resource instanceof IContainer container) {
            for (IResource child : container.members()) readSettings(child, root, signatures, control, metrics, buffer);
        } else if (resource instanceof IFile file) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long bytes = 0;
            try (var stream = file.getContents()) {
                metrics.put("files_opened", ((Number) metrics.get("files_opened")).longValue() + 1);
                int count;
                while ((count = stream.read(buffer)) >= 0) {
                    control.check();
                    bytes = Math.addExact(bytes, count);
                    long total = Math.addExact(((Number) metrics.get("read_bytes")).longValue(), count);
                    if (bytes > SourceReceipt.budget().maxFileBytes() || total > SourceReceipt.budget().maxBytes())
                        throw new IllegalArgumentException("Project settings size limit exceeded");
                    metrics.put("read_bytes", total);
                    metrics.put("read_calls", ((Number) metrics.get("read_calls")).longValue() + 1);
                    digest.update(buffer, 0, count);
                }
            }
            signatures.put(file.getProjectRelativePath().toPortableString(), HexFormat.of().formatHex(digest.digest()));
        }
    }

    private static boolean inScope(String path) {
        return SourceIdentity.ROOTS.stream().anyMatch(root -> path.equals(root) || path.startsWith(root + "/"));
    }

    private static List<EncodedPath> validatePaths(Map<String, String> signatures, SourceReceipt.Control control)
            throws Exception {
        if (signatures.keySet().stream().noneMatch(path -> path.startsWith("src/")))
            throw new IllegalStateException("EDT source signatures are unavailable");
        var paths = new ArrayList<EncodedPath>(signatures.size());
        for (var item : signatures.entrySet()) {
            control.check();
            String path = item.getKey();
            String signature = item.getValue();
            if (!inScope(path) || signature == null || !SIGNATURE.matcher(signature).matches())
                throw new IllegalArgumentException("Invalid EDT resource signature");
            paths.add(new EncodedPath(path, SourceManifest.pathBytes(path)));
        }
        return paths;
    }

    private static Map<String, Object> receipt(Path root, Map<String, String> signatures,
            List<EncodedPath> orderedPaths, List<String> exclusions, SourceReceipt.Control control) throws Exception {
        Map<String, Object> scope = SourceIdentity.scope(exclusions);
        Set<String> omitted = Set.copyOf(exclusions);
        List<EncodedPath> paths = omitted.isEmpty() ? orderedPaths : orderedPaths.stream()
                .filter(path -> !omitted.contains(path.name())).toList();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(DOMAIN);
        for (String key : List.of("roots", "excluded_paths")) {
            List<?> names = (List<?>) scope.get(key);
            digest.update(ByteBuffer.allocate(4).putInt(names.size()).array());
            for (Object name : names) field(digest, SourceManifest.pathBytes((String) name));
        }
        digest.update(ByteBuffer.allocate(8).putLong(paths.size()).array());
        for (EncodedPath path : paths) {
            control.check();
            field(digest, path.bytes());
            digest.update(HexFormat.of().parseHex(signatures.get(path.name())));
        }
        return Map.of("complete", true, "source_identity", new SourceIdentity(SourceIdentity.EDT,
                HexFormat.of().formatHex(digest.digest()), scope).value(), "files", paths.size(),
                "scope", scope, "project_location", root.toString(), "atomic", false,
                "verification_mode", "edt_managed", "coverage", "edt_known_resources_and_project_settings",
                "content_size_status", "not_measured");
    }

    private static void field(MessageDigest digest, byte[] value) {
        digest.update(ByteBuffer.allocate(4).putInt(value.length).array());
        digest.update(value);
    }
}

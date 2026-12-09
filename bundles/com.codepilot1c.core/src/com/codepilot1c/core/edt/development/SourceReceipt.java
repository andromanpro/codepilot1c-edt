// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.eclipse.core.resources.ResourcesPlugin;

/** Content checkpoints of the complete EDT source, with host-owned resource bounds. */
public final class SourceReceipt {
    private static final String PREFIX = "codepilot.sourceReceipt.";
    private static final Budget CONFIGURED = parseBudget(System.getProperties());
    private SourceReceipt() { }

    public record Budget(String profile, int maxFiles, long maxBytes, long maxFileBytes, long captureTimeoutMs) {
        public Budget {
            if (profile == null || profile.isBlank() || maxFiles <= 0 || maxBytes <= 0 || maxFileBytes <= 0
                    || maxFileBytes > maxBytes || captureTimeoutMs <= 0 || captureTimeoutMs > Long.MAX_VALUE / 1_000_000) {
                throw new IllegalArgumentException("Invalid source receipt budget");
            }
        }
        Map<String, Object> identity() {
            return Map.of("profile", profile, "max_files", maxFiles, "max_bytes", maxBytes,
                    "max_file_bytes", maxFileBytes, "capture_timeout_ms", captureTimeoutMs);
        }
    }

    /** Deadline is absolute monotonic time. Capture also applies the configured per-capture limit. */
    public record Control(BooleanSupplier cancelled, long deadlineNanos, String purpose,
            Consumer<Map<String, Object>> observer,
            java.util.function.Function<Runnable, com.codepilot1c.runtime.agent.CancellationToken.Registration> registration,
            String format)
            implements com.codepilot1c.runtime.agent.CancellationToken {
        public Control(BooleanSupplier cancelled, long deadlineNanos, String purpose) {
            this(cancelled, deadlineNanos, purpose, SourceReceiptMetricsSink.defaultObserver(), ignored -> () -> { });
        }
        public Control(BooleanSupplier cancelled, long deadlineNanos, String purpose, Consumer<Map<String, Object>> observer) {
            this(cancelled, deadlineNanos, purpose, observer, ignored -> () -> { });
        }
        public Control(BooleanSupplier cancelled, long deadlineNanos, String purpose, Consumer<Map<String, Object>> observer,
                java.util.function.Function<Runnable, com.codepilot1c.runtime.agent.CancellationToken.Registration> registration) {
            this(cancelled, deadlineNanos, purpose, observer, registration, SourceIdentity.STREAM);
        }
        public Control {
            Objects.requireNonNull(cancelled);
            Objects.requireNonNull(purpose);
            Objects.requireNonNull(observer);
            Objects.requireNonNull(registration);
            if (format == null || !Set.of(SourceIdentity.STREAM, SourceIdentity.MANIFEST, SourceIdentity.EDT).contains(format))
                throw new IllegalArgumentException("Unknown source identity format");
        }
        public static Control none(String purpose) { return new Control(() -> false, Long.MAX_VALUE, purpose); }
        public static Control forOwner(BooleanSupplier cancelled, long timeoutMs, String purpose) {
            if (timeoutMs <= 0 || timeoutMs > Long.MAX_VALUE / 1_000_000) throw new IllegalArgumentException("Invalid owner deadline");
            return new Control(cancelled, System.nanoTime() + timeoutMs * 1_000_000, purpose);
        }
        public static Control forToken(com.codepilot1c.runtime.agent.CancellationToken token, String purpose) {
            if (token instanceof Control control) return control.withPurpose(purpose);
            return new Control(token::isCancelled, Long.MAX_VALUE, purpose, SourceReceiptMetricsSink.defaultObserver(), token::onCancel);
        }
        public Control withPurpose(String value) { return new Control(cancelled, deadlineNanos, value, observer, registration, format); }
        public Control withFormat(String value) { return new Control(cancelled, deadlineNanos, purpose, observer, registration, value); }
        public Control withObserver(Consumer<Map<String, Object>> value) {
            return new Control(cancelled, deadlineNanos, purpose, value, registration, format);
        }
        public Control withCancellation(BooleanSupplier value) {
            return new Control(() -> cancelled.getAsBoolean() || value.getAsBoolean(), deadlineNanos, purpose, observer, registration, format);
        }
        public Control withToken(com.codepilot1c.runtime.agent.CancellationToken token) {
            return new Control(() -> cancelled.getAsBoolean() || token.isCancelled(), deadlineNanos, purpose, observer, action -> {
                var first = onCancel(action);
                var second = token.onCancel(action);
                return () -> { try { first.close(); } finally { second.close(); } };
            }, format);
        }
        public Control bounded(long timeoutMs) {
            if (timeoutMs <= 0 || timeoutMs > Long.MAX_VALUE / 1_000_000) throw new IllegalArgumentException("Invalid capture deadline");
            long now = System.nanoTime();
            long limit = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            long deadline = deadlineNanos == Long.MAX_VALUE || deadlineNanos - now > limit ? now + limit : deadlineNanos;
            return new Control(cancelled, deadline, purpose, observer, registration, format);
        }
        @Override public boolean isCancelled() {
            return cancelled.getAsBoolean() || deadlineNanos != Long.MAX_VALUE && deadlineNanos - System.nanoTime() <= 0;
        }
        @Override public Registration onCancel(Runnable action) {
            Objects.requireNonNull(action);
            if (isCancelled()) { action.run(); return () -> { }; }
            return registration.apply(action);
        }
        public void check() throws IOException {
            if (deadlineNanos != Long.MAX_VALUE && deadlineNanos - System.nanoTime() <= 0) throw new IOException("source_capture_deadline_exceeded");
            if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new java.io.InterruptedIOException("source_capture_cancelled");
        }
    }

    public record Pair(Map<String, Object> full, Map<String, Object> protectedReceipt, Map<String, Object> metrics) {
        public Pair { full = Map.copyOf(full); protectedReceipt = Map.copyOf(protectedReceipt); metrics = Map.copyOf(metrics); }
    }

    @FunctionalInterface
    public interface Checkpoint {
        void verify() throws Exception;
    }

    public static Budget budget() { return CONFIGURED; }

    static Budget parseBudget(Properties properties) {
        List<String> sizes = List.of("maxFiles", "maxBytes", "maxFileBytes");
        long configured = sizes.stream().filter(key -> properties.containsKey(PREFIX + key)).count();
        if (configured != 0 && configured != sizes.size()) throw new IllegalArgumentException("Incomplete source receipt size policy");
        try {
            return new Budget(properties.getProperty(PREFIX + "profile", configured == 0 ? "default" : "host-jvm"),
                    Integer.parseInt(properties.getProperty(PREFIX + "maxFiles", "20000")),
                    Long.parseLong(properties.getProperty(PREFIX + "maxBytes", "268435456")),
                    Long.parseLong(properties.getProperty(PREFIX + "maxFileBytes", "16777216")),
                    Long.parseLong(properties.getProperty(PREFIX + "captureTimeoutMs", "120000")));
        } catch (NumberFormatException invalid) { throw new IllegalArgumentException("Invalid source receipt numeric policy", invalid); }
    }

    public static Map<String, Object> workspace(String project) throws Exception { return workspace(project, Set.of()); }
    public static Map<String, Object> workspace(String project, Set<Path> excluded) throws Exception {
        return workspaceCapture(project, excluded, Control.none("legacy-workspace"), false).full();
    }
    public static Pair workspacePair(String project, Set<Path> excluded, Control control) throws Exception {
        return workspaceCapture(project, excluded, control, true);
    }
    public static Pair workspacePair(String project, Set<Path> excluded, Control owner, Checkpoint checkpoint) throws Exception {
        return workspacePair(project, excluded, owner, checkpoint, SourceReceipt::capturePair);
    }

    @FunctionalInterface
    interface ContentCapture {
        Pair capture(Path location, Set<Path> excluded, Control control, Checkpoint checkpoint) throws Exception;
    }

    static Pair workspacePair(String project, Set<Path> excluded, Control owner, Checkpoint checkpoint,
            ContentCapture capture) throws Exception {
        Control control = owner.bounded(CONFIGURED.captureTimeoutMs());
        control.check();
        var selected = ResourcesPlugin.getWorkspace().getRoot().getProject(project);
        if (!selected.exists() || !selected.isOpen() || selected.getLocation() == null)
            throw new IllegalArgumentException("Open local project required");
        return workspaceCheckpointCapture(selected.getLocation().toFile().toPath(), excluded, control, checkpoint,
                () -> hasUnsavedEditor(selected), () -> {
                    var location = selected.getLocation();
                    return selected.exists() && selected.isOpen() && location != null ? location.toFile().toPath() : null;
                }, capture);
    }
    private static Pair workspaceCapture(String project, Set<Path> excluded, Control owner, boolean paired) throws Exception {
        Control control = owner.bounded(CONFIGURED.captureTimeoutMs());
        control.check();
        var selected = ResourcesPlugin.getWorkspace().getRoot().getProject(project);
        if (!selected.isOpen() || selected.getLocation() == null) throw new IllegalArgumentException("Open local project required");
        long began = System.nanoTime();
        boolean dirty = hasUnsavedEditor(selected);
        control.check();
        double editorMs = (System.nanoTime() - began) / 1_000_000.0;
        Pair result = dirty ? incomplete("unsaved_editor")
                : capture(selected.getLocation().toFile().toPath(), excluded, CONFIGURED, control, paired, () -> { });
        Map<String, Object> metrics = new LinkedHashMap<>(result.metrics());
        metrics.put("editor_check_ms", editorMs);
        Pair completed = new Pair(result.full(), result.protectedReceipt(), metrics);
        control.check();
        return completed;
    }

    private static boolean hasUnsavedEditor(org.eclipse.core.resources.IProject selected) {
        boolean[] dirty = {false};
        if (org.eclipse.ui.PlatformUI.isWorkbenchRunning()) {
            var display = org.eclipse.ui.PlatformUI.getWorkbench().getDisplay();
            display.syncExec(() -> {
                for (var window : org.eclipse.ui.PlatformUI.getWorkbench().getWorkbenchWindows())
                    for (var page : window.getPages()) for (var reference : page.getEditorReferences()) {
                        var part = reference.getEditor(false);
                        if (part != null && part.isDirty() && part.getEditorInput() instanceof org.eclipse.ui.IFileEditorInput input
                                && input.getFile().getProject().equals(selected)) dirty[0] = true;
                    }
            });
        }
        return dirty[0];
    }

    /** Shared workspace route with injectable editor and project queries for headless regression coverage. */
    static Pair workspaceCheckpointCapture(Path location, Set<Path> excluded, Control owner, Checkpoint checkpoint,
            BooleanSupplier unsavedEditor, Supplier<Path> projectLocation) throws Exception {
        return workspaceCheckpointCapture(location, excluded, owner, checkpoint, unsavedEditor, projectLocation,
                SourceReceipt::capturePair);
    }

    static Pair workspaceCheckpointCapture(Path location, Set<Path> excluded, Control owner, Checkpoint checkpoint,
            BooleanSupplier unsavedEditor, Supplier<Path> projectLocation, ContentCapture capture) throws Exception {
        Objects.requireNonNull(checkpoint);
        Control control = owner.bounded(CONFIGURED.captureTimeoutMs());
        control.check();
        Path root = location.toRealPath();
        long began = System.nanoTime();
        String problem = editorProblem(unsavedEditor);
        double beforeMs = (System.nanoTime() - began) / 1_000_000.0;
        control.check();
        String[] afterProblem = {null};
        double[] afterMs = {0};
        var timing = SourceReceiptMetricsSink.begin(control.observer());
        Control observed = control.withObserver(sample -> {
            Map<String, Object> finalized = new LinkedHashMap<>(sample);
            if (afterProblem[0] != null && "complete".equals(sample.get("status"))) finalized.put("status", "incomplete");
            SourceReceiptMetricsSink.publish(control.observer(), Map.copyOf(finalized), timing);
        });
        Pair result = problem == null ? capture.capture(location, excluded, observed, () -> {
            checkpoint.verify();
            control.check();
            long editorBegan = System.nanoTime();
            afterProblem[0] = editorProblem(unsavedEditor);
            afterMs[0] = (System.nanoTime() - editorBegan) / 1_000_000.0;
            String currentProjectProblem = projectProblem(root, projectLocation);
            if (afterProblem[0] == null) afterProblem[0] = currentProjectProblem;
        }) : incomplete(problem);
        if (afterProblem[0] != null) {
            Pair failed = incomplete(afterProblem[0]);
            result = new Pair(failed.full(), failed.protectedReceipt(), result.metrics());
        }
        Map<String, Object> metrics = new LinkedHashMap<>(result.metrics());
        metrics.put("editor_check_before_ms", beforeMs);
        metrics.put("editor_check_after_ms", afterMs[0]);
        metrics.put("editor_check_ms", beforeMs + afterMs[0]);
        metrics.put("status", Boolean.TRUE.equals(result.full().get("complete")) ? "complete" : "incomplete");
        Pair completed = new Pair(result.full(), result.protectedReceipt(), metrics);
        control.check();
        return completed;
    }

    private static String editorProblem(BooleanSupplier unsavedEditor) {
        try {
            return unsavedEditor.getAsBoolean() ? "unsaved_editor" : null;
        } catch (RuntimeException unavailable) {
            return "editor_check_unavailable";
        }
    }

    private static String projectProblem(Path root, Supplier<Path> projectLocation) {
        try {
            Path current = projectLocation.get();
            if (current == null) return "source_project_unavailable";
            return root.equals(current.toRealPath()) ? null : "source_project_location_changed";
        } catch (IOException | RuntimeException unavailable) {
            return "source_project_unavailable";
        }
    }

    public static Map<String, Object> capture(Path location) throws Exception { return capture(location, Set.of()); }
    public static Map<String, Object> capture(Path location, Set<Path> excluded) throws Exception {
        return capture(location, excluded, CONFIGURED, Control.none("legacy-capture"), false, () -> { }).full();
    }
    public static Pair capturePair(Path location, Set<Path> excluded, Control control) throws Exception {
        return capturePair(location, excluded, CONFIGURED, control);
    }
    public static Pair capturePair(Path location, Set<Path> excluded, Control control, Checkpoint checkpoint) throws Exception {
        return capture(location, excluded, CONFIGURED, control, true, Objects.requireNonNull(checkpoint));
    }
    static Pair capturePair(Path location, Set<Path> excluded, Budget budget, Control control) throws Exception {
        return capture(location, excluded, budget, control, true, () -> { });
    }
    private static Pair capture(Path location, Set<Path> excluded, Budget budget, Control owner, boolean paired,
            Checkpoint checkpoint) throws Exception {
        if (SourceIdentity.EDT.equals(owner.format()))
            throw new IllegalArgumentException("EDT source identity requires an active workspace checkpoint");
        return capture(location, excluded, budget, owner, paired, checkpoint, null);
    }

    record ManifestCapture(Pair receipts, Map<String, SourceManifest.Leaf> leaves) { }

    /** A lost metadata fence requires two independently read matching content observations. */
    static Pair fallbackPair(Path location, Set<Path> excluded, Control owner, Checkpoint checkpoint) throws Exception {
        Control control = owner.bounded(CONFIGURED.captureTimeoutMs());
        var timing = SourceReceiptMetricsSink.begin(owner.observer());
        long began = System.nanoTime();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("read_bytes", 0L);
        metrics.put("read_calls", 0L);
        metrics.put("files_opened", 0L);
        metrics.put("content_passes", 0L);
        metrics.put("status", "failed");
        Control observed = control.withObserver(sample -> {
            long bytes = ((Number) metrics.get("read_bytes")).longValue();
            long reads = ((Number) metrics.get("read_calls")).longValue();
            long opened = ((Number) metrics.get("files_opened")).longValue();
            long passes = ((Number) metrics.get("content_passes")).longValue();
            double hashing = ((Number) metrics.getOrDefault("hash_ms", 0.0)).doubleValue();
            metrics.putAll(sample);
            metrics.put("read_bytes", Math.addExact(bytes, ((Number) sample.getOrDefault("read_bytes", 0L)).longValue()));
            metrics.put("read_calls", Math.addExact(reads, ((Number) sample.getOrDefault("read_calls", 0L)).longValue()));
            metrics.put("files_opened", Math.addExact(opened, ((Number) sample.getOrDefault("files_opened", 0L)).longValue()));
            metrics.put("content_passes", passes + 1);
            metrics.put("hash_ms", hashing + ((Number) sample.getOrDefault("hash_ms", 0.0)).doubleValue());
        });
        String operation = UUID.randomUUID().toString();
        try {
            Pair first = fallbackContent(location, excluded, observed, checkpoint);
            Pair result = first;
            if (Boolean.TRUE.equals(first.full().get("complete"))) {
                Pair second = fallbackContent(location, excluded, observed, () -> { });
                boolean matched = "matched_at_checkpoints".equals(compare(first.full(), first.full(), second.full(), second.full()))
                        && "matched_at_checkpoints".equals(compare(first.protectedReceipt(), first.protectedReceipt(),
                                second.protectedReceipt(), second.protectedReceipt()));
                result = matched ? second : incomplete("source_changed_during_capture");
            }
            control.check();
            metrics.put("status", Boolean.TRUE.equals(result.full().get("complete")) ? "complete" : "incomplete");
            metrics.put("operation_id", operation);
            metrics.put("format", control.format());
            metrics.put("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
            return new Pair(result.full(), result.protectedReceipt(), metrics);
        } catch (Exception | LinkageError failure) {
            metrics.put("status", "failed");
            metrics.put("failure_type", failure.getClass().getSimpleName());
            throw failure;
        } finally {
            metrics.put("operation_id", operation);
            metrics.put("format", control.format());
            metrics.put("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
            SourceReceiptMetricsSink.publish(owner.observer(), Map.copyOf(metrics), timing);
        }
    }

    private static Pair fallbackContent(Path location, Set<Path> excluded, Control control, Checkpoint checkpoint) throws Exception {
        return SourceIdentity.MANIFEST.equals(control.format())
                ? captureManifest(location, excluded, control, checkpoint).receipts()
                : capturePair(location, excluded, control, checkpoint);
    }

    static ManifestCapture captureManifest(Path location, Set<Path> excluded, Control control, Checkpoint checkpoint) throws Exception {
        Map<String, SourceManifest.Leaf> leaves = new LinkedHashMap<>();
        Pair pair = capture(location, excluded, CONFIGURED, control, true, checkpoint, leaves);
        if (!Boolean.TRUE.equals(pair.full().get("complete"))) return new ManifestCapture(pair, Map.of());
        return new ManifestCapture(SourceManifest.receipts(location.toRealPath(), leaves, excluded, pair.metrics()), Map.copyOf(leaves));
    }

    private static Pair capture(Path location, Set<Path> excluded, Budget budget, Control owner, boolean paired,
            Checkpoint checkpoint, Map<String, SourceManifest.Leaf> leaves) throws Exception {
        Control control = owner.bounded(budget.captureTimeoutMs());
        var timing = SourceReceiptMetricsSink.begin(control.observer());
        long began = System.nanoTime();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("operation_id", UUID.randomUUID().toString());
        metrics.put("purpose", control.purpose());
        metrics.put("budget", budget.identity());
        metrics.put("read_bytes", 0L);
        metrics.put("read_calls", 0L);
        metrics.put("files_opened", 0L);
        metrics.put("read_scope", "content InputStream.read attempts, including EOF; excludes metadata I/O");
        metrics.put("content_buffer_bytes", 0);
        metrics.put("allocation_scope", "one content buffer per capture; path and attribute storage proportional to file count");
        metrics.put("wall_scope", "filesystem capture plus checkpoint callback; workspace editor timings recorded separately");
        Pair result;
        try {
            control.check();
            result = hash(location, excluded, budget, control, paired, metrics, checkpoint, leaves);
            control.check();
            metrics.put("status", Boolean.TRUE.equals(result.full().get("complete")) ? "complete" : "incomplete");
            metrics.put("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
        } catch (Exception failure) {
            metrics.put("status", "failed");
            metrics.put("failure_type", failure.getClass().getSimpleName());
            throw failure;
        } finally {
            metrics.put("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
            SourceReceiptMetricsSink.publish(control.observer(), Map.copyOf(metrics), timing);
        }
        Pair completed = new Pair(result.full(), result.protectedReceipt(), metrics);
        control.check();
        return completed;
    }

    private static Pair hash(Path location, Set<Path> excluded, Budget budget, Control control,
            boolean paired, Map<String, Object> metrics, Checkpoint checkpoint, Map<String, SourceManifest.Leaf> leaves) throws Exception {
        Path root = location.toRealPath();
        boolean[] linked = {false};
        long enumerationBegan = System.nanoTime();
        List<Path> allFiles = files(root, budget, control, linked);
        metrics.put("enumeration_ms", (System.nanoTime() - enumerationBegan) / 1_000_000.0);
        metrics.put("scope_files", allFiles.size());
        if (allFiles.isEmpty() || linked[0]) return incomplete(linked[0] ? "linked_source" : "no_sources");
        List<Path> selected = paired ? allFiles : allFiles.stream().filter(path -> !excluded.contains(path.toAbsolutePath().normalize())).toList();
        MessageDigest full = MessageDigest.getInstance("SHA-256");
        MessageDigest protectedDigest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        metrics.put("content_buffer_bytes", buffer.length);
        long total = 0, protectedBytes = 0;
        int protectedFiles = 0;
        Map<Path, BasicFileAttributes> snapshots = new LinkedHashMap<>();
        long hashingBegan = System.nanoTime();
        for (Path path : selected) {
            control.check();
            if (!path.toRealPath().startsWith(root)) return incomplete("linked_source");
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile() || before.size() > budget.maxFileBytes() || before.size() > budget.maxBytes() - total)
                return incomplete("source_size_or_type_limit");
            boolean protect = paired && !excluded.isEmpty() && !excluded.contains(path.toAbsolutePath().normalize());
            byte[] name = root.relativize(path).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8);
            full.update(name); full.update((byte) 0);
            if (protect) { protectedDigest.update(name); protectedDigest.update((byte) 0); }
            long read = 0;
            MessageDigest leaf = leaves == null ? null : MessageDigest.getInstance("SHA-256");
            try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                metrics.put("files_opened", Math.addExact(((Number) metrics.get("files_opened")).longValue(), 1));
                while (true) {
                    control.check();
                    metrics.put("read_calls", Math.addExact(((Number) metrics.get("read_calls")).longValue(), 1));
                    int count = stream.read(buffer);
                    if (count == -1) break;
                    read = Math.addExact(read, count);
                    metrics.put("read_bytes", Math.addExact(((Number) metrics.get("read_bytes")).longValue(), count));
                    control.check();
                    if (read > before.size()) return incomplete("source_changed_during_capture");
                    full.update(buffer, 0, count);
                    if (leaf != null) leaf.update(buffer, 0, count);
                    if (protect) protectedDigest.update(buffer, 0, count);
                }
            }
            control.check();
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (read != before.size() || !same(before, after)) return incomplete("source_changed_during_capture");
            snapshots.put(path, after);
            if (leaves != null) leaves.put(root.relativize(path).toString().replace('\\', '/'),
                    new SourceManifest.Leaf(read, HexFormat.of().formatHex(leaf.digest())));
            total = Math.addExact(total, read);
            full.update((byte) 0);
            if (protect) { protectedBytes = Math.addExact(protectedBytes, read); protectedFiles++; protectedDigest.update((byte) 0); }
        }
        metrics.put("hash_ms", (System.nanoTime() - hashingBegan) / 1_000_000.0);
        control.check();
        checkpoint.verify();
        control.check();
        enumerationBegan = System.nanoTime();
        if (!membershipUnchanged(location, root, allFiles, snapshots, budget, control)) return incomplete("source_changed_during_capture");
        metrics.put("membership_check_ms", (System.nanoTime() - enumerationBegan) / 1_000_000.0);
        Map<String, Object> receipt = receipt(root, full, selected.size(), total, !paired && !excluded.isEmpty(), budget);
        Map<String, Object> protectedReceipt = paired && !excluded.isEmpty()
                ? receipt(root, protectedDigest, protectedFiles, protectedBytes, !excluded.isEmpty(), budget) : receipt;
        metrics.put("full_bytes", total);
        metrics.put("protected_bytes", paired && !excluded.isEmpty() ? protectedBytes : total);
        return new Pair(receipt, protectedReceipt, Map.of());
    }

    private static boolean membershipUnchanged(Path location, Path root, List<Path> original,
            Map<Path, BasicFileAttributes> snapshots, Budget budget, Control control) throws IOException {
        boolean[] linked = {false};
        List<Path> current = files(root, budget, control, linked);
        if (linked[0] || !root.equals(location.toRealPath()) || !original.equals(current)) return false;
        for (var snapshot : snapshots.entrySet()) {
            control.check();
            if (!snapshot.getKey().toRealPath().startsWith(root) || !same(snapshot.getValue(),
                    Files.readAttributes(snapshot.getKey(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)))
                return false;
        }
        return true;
    }

    private static List<Path> files(Path root, Budget budget, Control control, boolean[] linked) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String name : List.of("src", "DT-INF", ".settings", ".project")) {
            control.check();
            Path item = root.resolve(name);
            if (!Files.exists(item, LinkOption.NOFOLLOW_LINKS)) continue;
            Files.walkFileTree(item, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
                    control.check();
                    if (Files.isSymbolicLink(path) || !path.toRealPath().startsWith(root)) {
                        linked[0] = true;
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                    control.check();
                    if (attributes.isSymbolicLink() || !attributes.isRegularFile()) linked[0] = true;
                    else files.add(path);
                    if (files.size() > budget.maxFiles()) throw new IOException("Source receipt file limit exceeded");
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        files.sort(Comparator.comparing(path -> root.relativize(path).toString()));
        return files;
    }

    static List<Path> checkpointFiles(Path root, Budget budget, Control control) throws IOException {
        boolean[] linked = {false};
        List<Path> selected = files(root, budget, control, linked);
        if (linked[0] || selected.isEmpty()) throw new IOException("Unverified source membership");
        return selected;
    }

    private static boolean same(BasicFileAttributes before, BasicFileAttributes after) {
        return after.isRegularFile() && before.size() == after.size()
                && before.lastModifiedTime().equals(after.lastModifiedTime()) && Objects.equals(before.fileKey(), after.fileKey());
    }
    private static Pair incomplete(String reason) {
        Map<String, Object> receipt = Map.of("complete", false, "reason", reason);
        return new Pair(receipt, receipt, Map.of());
    }
    private static Map<String, Object> receipt(Path root, MessageDigest digest, int files, long bytes,
            boolean excluded, Budget budget) {
        return Map.of("complete", true, "sha256", HexFormat.of().formatHex(digest.digest()), "files", files, "bytes", bytes,
                "scope", excluded ? "src,DT-INF,.settings,.project excluding assigned writes" : "src,DT-INF,.settings,.project",
                "project_location", root.toString(), "atomic", false, "budget", budget.identity());
    }
    public static String compare(Map<?, ?> before, Map<?, ?> launched, Map<?, ?> finished, Map<?, ?> current) {
        for (Map<?, ?> receipt : List.of(before, launched, finished, current))
            if (!Boolean.TRUE.equals(receipt.get("complete"))) return "unknown_incomplete_receipt";
        for (Map<?, ?> receipt : List.of(launched, finished, current))
            if (!sameIdentity(before, receipt)
                    || !Objects.equals(before.get("project_location"), receipt.get("project_location"))
                    || !Objects.equals(before.get("budget"), receipt.get("budget"))
                    || !Objects.equals(before.get("scope"), receipt.get("scope"))) return "changed";
        return "matched_at_checkpoints";
    }

    private static boolean sameIdentity(Map<?, ?> before, Map<?, ?> after) {
        if (!before.containsKey("source_identity") && !after.containsKey("source_identity"))
            return Objects.equals(before.get("sha256"), after.get("sha256"));
        try { return SourceIdentity.receipt(before).equals(SourceIdentity.receipt(after)); }
        catch (IllegalArgumentException invalid) { return false; }
    }
}

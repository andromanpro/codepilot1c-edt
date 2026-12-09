// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.lang.ref.SoftReference;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;

/** Reuse a v1 content receipt only across independently verified unchanged file and EDT states. */
public final class VerifiedSourceCheckpoint {
    public static final String PROPERTY = "codepilot.sourceReceipt.reuseVerifiedSnapshots";
    private static final Map<String, SoftReference<Entry>> ENTRIES = new ConcurrentHashMap<>();

    record Observation(Path root, Map<String, WindowsSourceFileState.State> files,
            Map<String, String> nativeSignatures) {
        Observation {
            files = Map.copyOf(files);
            nativeSignatures = Map.copyOf(nativeSignatures);
        }
    }

    @FunctionalInterface
    interface Observer {
        Observation read(Path location, SourceReceipt.Control control) throws Exception;
    }

    private VerifiedSourceCheckpoint() { }

    public static void clear() { ENTRIES.clear(); IndexedSourceCheckpoint.clear(); }

    public static SourceReceipt.Pair capture(String projectName, Set<Path> excluded, SourceReceipt.Control control,
            SourceReceipt.Checkpoint checkpoint) throws Exception {
        if (SourceIdentity.EDT.equals(control.format()))
            return EdtManagedSourceCheckpoint.capture(projectName, excluded, control, checkpoint);
        if (SourceIdentity.MANIFEST.equals(control.format()))
            return IndexedSourceCheckpoint.capture(projectName, excluded, control, checkpoint);
        if (!Boolean.getBoolean(PROPERTY)) return SourceReceipt.workspacePair(projectName, excluded, control, checkpoint);
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        ENTRIES.keySet().removeIf(name -> !ResourcesPlugin.getWorkspace().getRoot().getProject(name).isOpen());
        Entry entry;
        synchronized (ENTRIES) {
            SoftReference<Entry> reference = ENTRIES.get(projectName);
            entry = reference == null ? null : reference.get();
            if (entry == null) {
                entry = new Entry();
                ENTRIES.put(projectName, new SoftReference<>(entry));
            }
        }
        Entry selected = entry;
        return SourceReceipt.workspacePair(projectName, excluded, control, checkpoint,
                (location, paths, active, callback) -> selected.capture(location, paths, active, callback,
                        (root, owner) -> observe(project, root, owner)));
    }

    static Observation observe(IProject project, Path location, SourceReceipt.Control control) throws Exception {
        control.check();
        Path root = location.toRealPath();
        Map<String, String> nativeSignatures = NativeSourceSignatures.read(project);
        control.check();
        var files = WindowsSourceFileState.capture(root, control);
        control.check();
        return new Observation(root, files, nativeSignatures);
    }

    static final class Entry {
        private final ReentrantLock lock = new ReentrantLock();
        private Observation observation;
        private final Map<Set<Path>, SourceReceipt.Pair> projections = new LinkedHashMap<>();
        private SourceReceipt.Pair latest;

        SourceReceipt.Pair capture(Path location, Set<Path> excluded, SourceReceipt.Control control,
                SourceReceipt.Checkpoint checkpoint, Observer observer) throws Exception {
            try {
                while (!lock.tryLock(50, TimeUnit.MILLISECONDS)) control.check();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            }
            try {
                control.check();
                long began = System.nanoTime();
                var timing = SourceReceiptMetricsSink.begin(control.observer());
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("operation_id", UUID.randomUUID().toString());
                metrics.put("purpose", control.purpose());
                metrics.put("format", SourceIdentity.STREAM);
                metrics.put("budget", SourceReceipt.budget().identity());
                metrics.put("read_bytes", 0L);
                metrics.put("read_calls", 0L);
                metrics.put("files_opened", 0L);
                SourceReceipt.Pair result;
                try {
                    result = captureLocked(location, Set.copyOf(excluded), control.withObserver(metrics::putAll), checkpoint, observer);
                    metrics.putAll(result.metrics());
                    metrics.put("status", Boolean.TRUE.equals(result.full().get("complete")) ? "complete" : "incomplete");
                    metrics.putIfAbsent("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
                    result = new SourceReceipt.Pair(result.full(), result.protectedReceipt(), metrics);
                } catch (Exception | LinkageError failure) {
                    invalidate();
                    metrics.put("status", "failed");
                    metrics.put("failure_type", failure.getClass().getSimpleName());
                    throw failure;
                } finally {
                    metrics.putIfAbsent("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
                    SourceReceiptMetricsSink.publish(control.observer(), Map.copyOf(metrics), timing);
                }
                control.check();
                return result;
            } finally {
                lock.unlock();
            }
        }

        private SourceReceipt.Pair captureLocked(Path location, Set<Path> excluded, SourceReceipt.Control control,
                SourceReceipt.Checkpoint checkpoint, Observer observer) throws Exception {
            long began = System.nanoTime();
            Observation before;
            try {
                before = observer.read(location, control);
            } catch (Exception | LinkageError unavailable) {
                control.check();
                invalidate();
                return annotated(SourceReceipt.fallbackPair(location, excluded, control, checkpoint), began,
                        "full_fallback", unavailable.getClass().getSimpleName());
            }
            boolean unchanged = before.equals(observation);
            SourceReceipt.Pair cached = unchanged ? projections.get(excluded) : null;
            if (unchanged && excluded.isEmpty() && latest != null)
                cached = new SourceReceipt.Pair(latest.full(), latest.full(), Map.of());
            boolean reused = cached != null;
            SourceReceipt.Pair pair;
            if (reused) {
                checkpoint.verify();
                control.check();
                pair = new SourceReceipt.Pair(cached.full(), cached.protectedReceipt(), Map.of("read_bytes", 0L));
            } else {
                pair = SourceReceipt.capturePair(location, excluded, control, checkpoint);
            }
            Observation after;
            try {
                after = observer.read(location, control);
            } catch (Exception | LinkageError unavailable) {
                control.check();
                invalidate();
                return incomplete(pair, began, "source_checkpoint_unavailable");
            }
            control.check();
            if (!before.equals(after)) {
                invalidate();
                return incomplete(pair, began, "source_changed_during_capture");
            }
            if (!Boolean.TRUE.equals(pair.full().get("complete"))) {
                invalidate();
                return annotated(pair, began, "full_incomplete", null);
            }
            if (!unchanged) projections.clear();
            observation = after;
            latest = pair;
            projections.put(excluded, pair);
            if (!reused) return annotated(pair, began, "full_capture", null);

            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("operation_id", UUID.randomUUID().toString());
            metrics.put("purpose", control.purpose());
            metrics.put("budget", SourceReceipt.budget().identity());
            metrics.put("read_bytes", 0L);
            metrics.put("read_calls", 0L);
            metrics.put("files_opened", 0L);
            metrics.put("scope_files", after.files().size());
            metrics.put("metadata_files_checked", 2L * after.files().size());
            metrics.put("status", "complete");
            metrics.put("strategy", "verified_v1_reuse");
            metrics.put("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
            metrics.put("read_scope", "content bytes; metadata handles counted separately");
            SourceReceiptMetricsSink.publish(control.observer(), Map.copyOf(metrics), null);
            control.check();
            return new SourceReceipt.Pair(pair.full(), pair.protectedReceipt(), metrics);
        }

        private void invalidate() {
            observation = null;
            projections.clear();
            latest = null;
        }

        private static SourceReceipt.Pair incomplete(SourceReceipt.Pair pair, long began, String reason) {
            Map<String, Object> receipt = Map.of("complete", false, "reason", reason);
            return annotated(new SourceReceipt.Pair(receipt, receipt, pair.metrics()), began, "incomplete", reason);
        }

        private static SourceReceipt.Pair annotated(SourceReceipt.Pair pair, long began, String strategy, String reason) {
            Map<String, Object> metrics = new LinkedHashMap<>(pair.metrics());
            double total = (System.nanoTime() - began) / 1_000_000.0;
            metrics.put("checkpoint_wall_ms", total);
            Object inner = pair.metrics().get("wall_ms");
            metrics.put("metadata_check_ms", Math.max(0, total - (inner instanceof Number number ? number.doubleValue() : 0)));
            metrics.put("strategy", strategy);
            if (reason != null) metrics.put("fallback_reason", reason);
            return new SourceReceipt.Pair(pair.full(), pair.protectedReceipt(), metrics);
        }
    }
}

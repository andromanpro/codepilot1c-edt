// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.lang.ref.SoftReference;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.eclipse.core.resources.ResourcesPlugin;

/** Incremental content index bracketed by fresh native and independent NTFS observations. */
final class IndexedSourceCheckpoint {
    private static final Map<String, SoftReference<Entry>> ENTRIES = new ConcurrentHashMap<>();
    private IndexedSourceCheckpoint() { }
    static void clear() { ENTRIES.clear(); }

    static SourceReceipt.Pair capture(String projectName, Set<Path> excluded, SourceReceipt.Control control,
            SourceReceipt.Checkpoint checkpoint) throws Exception {
        var project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        Entry entry;
        synchronized (ENTRIES) {
            ENTRIES.keySet().removeIf(name -> !ResourcesPlugin.getWorkspace().getRoot().getProject(name).isOpen());
            SoftReference<Entry> reference = ENTRIES.get(projectName);
            entry = reference == null ? null : reference.get();
            if (entry == null) {
                entry = new Entry();
                ENTRIES.put(projectName, new SoftReference<>(entry));
            }
        }
        Entry selected = entry;
        return SourceReceipt.workspacePair(projectName, excluded, control, checkpoint,
                (root, paths, active, callback) -> selected.capture(root, paths, active, callback,
                        (location, owner) -> VerifiedSourceCheckpoint.observe(project, location, owner)));
    }

    static final class Entry {
        private final ReentrantLock lock = new ReentrantLock();
        private VerifiedSourceCheckpoint.Observation observation;
        private Map<String, SourceManifest.Leaf> leaves = Map.of();

        SourceReceipt.Pair capture(Path location, Set<Path> excluded, SourceReceipt.Control control,
                SourceReceipt.Checkpoint checkpoint, VerifiedSourceCheckpoint.Observer observer) throws Exception {
            control = control.withFormat(SourceIdentity.MANIFEST).bounded(SourceReceipt.budget().captureTimeoutMs());
            long began = System.nanoTime();
            var timing = SourceReceiptMetricsSink.begin(control.observer());
            String operation = UUID.randomUUID().toString();
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("read_bytes", 0L);
            metrics.put("read_calls", 0L);
            metrics.put("files_opened", 0L);
            metrics.put("status", "failed");
            boolean acquired = false;
            try {
                while (!(acquired = lock.tryLock(50, TimeUnit.MILLISECONDS))) control.check();
                metrics.put("lock_wait_ms", (System.nanoTime() - began) / 1_000_000.0);
                control.check();
                SourceReceipt.Pair result = captureLocked(location, excluded, control, checkpoint, observer, metrics);
                metrics.put("status", Boolean.TRUE.equals(result.full().get("complete")) ? "complete" : "incomplete");
                completeMetrics(metrics, control, operation, began);
                return new SourceReceipt.Pair(result.full(), result.protectedReceipt(), metrics);
            } catch (Exception | LinkageError failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                if (acquired) invalidate();
                metrics.put("failure_type", failure.getClass().getSimpleName());
                throw failure;
            } finally {
                if (acquired) lock.unlock();
                completeMetrics(metrics, control, operation, began);
                SourceReceiptMetricsSink.publish(control.observer(), Map.copyOf(metrics), timing);
            }
        }

        private SourceReceipt.Pair captureLocked(Path location, Set<Path> excluded, SourceReceipt.Control control,
                SourceReceipt.Checkpoint checkpoint, VerifiedSourceCheckpoint.Observer observer,
                Map<String, Object> metrics) throws Exception {
            VerifiedSourceCheckpoint.Observation before;
            long phaseBegan = System.nanoTime();
            try {
                before = observer.read(location, control);
                metrics.put("metadata_before_ms", (System.nanoTime() - phaseBegan) / 1_000_000.0);
            } catch (Exception | LinkageError unavailable) {
                control.check();
                invalidate();
                var full = SourceReceipt.fallbackPair(location, excluded, control.withObserver(ignored -> { }), checkpoint);
                metrics.putAll(full.metrics());
                metrics.put("strategy", "manifest_full_fallback");
                metrics.put("fallback_reason", unavailable.getClass().getSimpleName());
                return full;
            }
            boolean warm = observation != null && observation.root().equals(before.root());
            Set<String> nativeChanged = new HashSet<>();
            if (warm) {
                Set<String> names = new HashSet<>(observation.nativeSignatures().keySet());
                names.addAll(before.nativeSignatures().keySet());
                for (String name : names) {
                    if (!java.util.Objects.equals(observation.nativeSignatures().get(name), before.nativeSignatures().get(name))) {
                        if (!before.files().containsKey(name) && !observation.files().containsKey(name)) warm = false;
                        nativeChanged.add(name);
                    }
                }
            }
            Map<String, SourceManifest.Leaf> current = new LinkedHashMap<>();
            byte[] buffer = new byte[65536];
            metrics.put("content_buffer_bytes", buffer.length);
            phaseBegan = System.nanoTime();
            for (var item : before.files().entrySet()) {
                control.check();
                String name = item.getKey();
                SourceManifest.Leaf leaf = warm && item.getValue().equals(observation.files().get(name))
                        && !nativeChanged.contains(name) ? leaves.get(name) : null;
                if (leaf == null) leaf = SourceManifest.read(before.root().resolve(name), item.getValue().size(), buffer, control, metrics);
                current.put(name, leaf);
            }
            metrics.put("hash_ms", (System.nanoTime() - phaseBegan) / 1_000_000.0);
            phaseBegan = System.nanoTime();
            checkpoint.verify();
            metrics.put("native_callback_ms", (System.nanoTime() - phaseBegan) / 1_000_000.0);
            control.check();
            VerifiedSourceCheckpoint.Observation after;
            phaseBegan = System.nanoTime();
            try {
                after = observer.read(location, control);
                metrics.put("metadata_after_ms", (System.nanoTime() - phaseBegan) / 1_000_000.0);
            } catch (Exception | LinkageError unavailable) {
                control.check();
                invalidate();
                return incomplete("source_checkpoint_unavailable");
            }
            metrics.put("scope_files", before.files().size());
            metrics.put("metadata_files_checked", (long) before.files().size() + after.files().size());
            if (!before.equals(after)) {
                invalidate();
                return incomplete("source_changed_during_capture");
            }
            phaseBegan = System.nanoTime();
            SourceReceipt.Pair result = SourceManifest.receipts(before.root(), current, excluded, metrics);
            metrics.put("manifest_ms", (System.nanoTime() - phaseBegan) / 1_000_000.0);
            control.check();
            observation = after;
            leaves = Map.copyOf(current);
            metrics.put("strategy", warm ? "manifest_incremental" : "manifest_full_build");
            return result;
        }

        private void invalidate() {
            observation = null;
            leaves = Map.of();
        }

        private static SourceReceipt.Pair incomplete(String reason) {
            Map<String, Object> receipt = Map.of("complete", false, "reason", reason);
            return new SourceReceipt.Pair(receipt, receipt, Map.of());
        }

        private static void completeMetrics(Map<String, Object> metrics, SourceReceipt.Control control,
                String operation, long began) {
            metrics.put("operation_id", operation);
            metrics.put("purpose", control.purpose());
            metrics.put("format", SourceIdentity.MANIFEST);
            metrics.put("budget", SourceReceipt.budget().identity());
            metrics.put("wall_ms", (System.nanoTime() - began) / 1_000_000.0);
            metrics.put("checkpoint_wall_ms", metrics.get("wall_ms"));
            metrics.put("read_scope", "logical file content; metadata observations counted separately");
            metrics.put("wall_scope", "entire indexed checkpoint including metadata, callback and index publication");
        }
    }
}

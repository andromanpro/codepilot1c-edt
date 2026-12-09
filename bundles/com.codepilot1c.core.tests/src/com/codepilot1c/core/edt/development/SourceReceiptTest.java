/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Checkpoint semantics reused from upstream SourceReceiptTest with an independent temporary project. */
public class SourceReceiptTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void cleanFilesAndAddedSourcesAffectTheReceiptWithoutGit() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path sources = Files.createDirectory(root.resolve("src"));
        Files.writeString(sources.resolve("A.bsl"), "old");
        var before = SourceReceipt.capture(root);
        assertEquals(true, before.get("complete"));
        assertEquals(false, before.get("atomic"));
        Files.writeString(root.resolve("unrelated.log"), "ignored");
        assertEquals(before, SourceReceipt.capture(root));
        Files.writeString(sources.resolve("A.bsl"), "changed");
        var changed = SourceReceipt.capture(root);
        assertNotEquals(before.get("sha256"), changed.get("sha256"));
        assertEquals("changed", SourceReceipt.compare(before, before, changed, changed));
        Files.writeString(sources.resolve("B.bsl"), "new file");
        assertNotEquals(changed.get("sha256"), SourceReceipt.capture(root).get("sha256"));
    }

    @Test public void incompleteAndOversizedSourcesCannotBecomeMatched() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        try (RandomAccessFile file = new RandomAccessFile(root.resolve("src/large.bin").toFile(), "rw")) {
            file.setLength(17L * 1024 * 1024);
        }
        var receipt = SourceReceipt.capture(root);
        assertEquals(false, receipt.get("complete"));
        assertEquals("unknown_incomplete_receipt", SourceReceipt.compare(receipt, receipt, receipt, receipt));
    }

    @Test public void matchingCheckpointsRetainTheirLimitedMeaning() {
        var original = Map.<String, Object>of("complete", true, "sha256", "hash", "project_location", "first");
        assertEquals("matched_at_checkpoints", SourceReceipt.compare(original, original, original, original));
        var moved = Map.<String, Object>of("complete", true, "sha256", "hash", "project_location", "second");
        assertEquals("changed", SourceReceipt.compare(original, original, original, moved));
    }

    @Test public void protectedCheckpointExcludesOnlyTheAssignedFiles() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path sources = Files.createDirectory(root.resolve("src"));
        Path mutable = sources.resolve("Mutable.bsl");
        Files.writeString(mutable, "initial");
        var protectedBefore = SourceReceipt.capture(root, Set.of(mutable));
        assertEquals(true, protectedBefore.get("complete"));
        Files.writeString(mutable, "assigned change");
        assertEquals(protectedBefore, SourceReceipt.capture(root, Set.of(mutable)));
        Files.writeString(sources.resolve("Other.bsl"), "unassigned change");
        assertNotEquals(protectedBefore.get("sha256"), SourceReceipt.capture(root, Set.of(mutable)).get("sha256"));
    }

    @Test public void pairedCapturePreservesBothLegacyContentHashesAndReadsEachFileOnce() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path source = Files.createDirectories(root.resolve("src/A"));
        Files.createDirectories(root.resolve("src/AB"));
        Path assigned = source.resolve("Изменяемый.bsl");
        Files.write(assigned, new byte[] {0, 1, 0, 2});
        Files.writeString(root.resolve("src/AB/Other.bsl"), "protected");
        Object pair = paired(root, Set.of(assigned), 10, 1024, 1024, () -> false, Long.MAX_VALUE);
        assertEquals(SourceReceipt.capture(root).get("sha256"), part(pair, "full").get("sha256"));
        assertEquals(SourceReceipt.capture(root, Set.of(assigned)).get("sha256"), part(pair, "protectedReceipt").get("sha256"));
        assertEquals(13L, ((Number) part(pair, "metrics").get("read_bytes")).longValue());
        assertEquals(65536, ((Number) part(pair, "metrics").get("content_buffer_bytes")).intValue());
        assertEquals(4L, ((Number) part(pair, "metrics").get("read_calls")).longValue());
        assertEquals(2L, ((Number) part(pair, "metrics").get("files_opened")).longValue());
    }

    @Test public void pairedFullBudgetIncludesAssignedFilesAndCountBeforeExclusions() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path source = Files.createDirectory(root.resolve("src"));
        Path assigned = Files.writeString(source.resolve("Assigned.bsl"), "123456789");
        Files.writeString(source.resolve("Other.bsl"), "x");
        Object sized = paired(root, Set.of(assigned), 10, 8, 8, () -> false, Long.MAX_VALUE);
        assertEquals(false, part(sized, "full").get("complete"));
        assertThrows(java.io.IOException.class,
                () -> paired(root, Set.of(assigned), 1, 1024, 1024, () -> false, Long.MAX_VALUE));
    }

    @Test public void cancellationAndExpiredOwnerDeadlineCannotProduceACompletePair() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "content");
        assertThrows(java.io.IOException.class,
                () -> paired(root, Set.of(), 10, 1024, 1024, () -> true, Long.MAX_VALUE));
        assertThrows(java.io.IOException.class,
                () -> paired(root, Set.of(), 10, 1024, 1024, () -> false, System.nanoTime() - 1));
    }

    @Test public void cancellationIsPolledInsideAStreamAndClosesTheFile() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Path file = root.resolve("src/A.bin");
        try (RandomAccessFile stream = new RandomAccessFile(file.toFile(), "rw")) { stream.setLength(4L * 1024 * 1024); }
        var polls = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(java.io.IOException.class, () -> paired(root, Set.of(), 10, 8L * 1024 * 1024,
                8L * 1024 * 1024, () -> polls.incrementAndGet() > 40, Long.MAX_VALUE));
        assertTrue(polls.get() > 40);
        Files.delete(file);
        assertFalse(Files.exists(file));
    }

    @Test public void validatedBudgetRetainsDefaultsAndRejectsPartialOrOverflowingPolicies() throws Exception {
        Object defaults = parsedBudget(new Properties());
        assertEquals(20000, ((Number) defaults.getClass().getMethod("maxFiles").invoke(defaults)).intValue());
        assertEquals(256L * 1024 * 1024, ((Number) defaults.getClass().getMethod("maxBytes").invoke(defaults)).longValue());
        assertEquals(120000L, ((Number) defaults.getClass().getMethod("captureTimeoutMs").invoke(defaults)).longValue());
        Properties properties = new Properties();
        properties.setProperty("codepilot.sourceReceipt.maxFiles", "100000");
        assertThrows(IllegalArgumentException.class, () -> parsedBudget(properties));
        properties.setProperty("codepilot.sourceReceipt.maxBytes", "12884901888");
        properties.setProperty("codepilot.sourceReceipt.maxFileBytes", "268435456");
        properties.setProperty("codepilot.sourceReceipt.captureTimeoutMs", "600000");
        Object approved = parsedBudget(properties);
        assertEquals(12884901888L, ((Number) approved.getClass().getMethod("maxBytes").invoke(approved)).longValue());
        properties.setProperty("codepilot.sourceReceipt.maxBytes", "9223372036854775808");
        assertThrows(IllegalArgumentException.class, () -> parsedBudget(properties));
    }

    @Test public void pairedProtectedDigestStillRejectsUnassignedChanges() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Path assigned = Files.writeString(root.resolve("src/Assigned.bsl"), "old");
        Path protectedFile = Files.writeString(root.resolve("src/Protected.bsl"), "kept");
        Object first = paired(root, Set.of(assigned), 10, 1024, 1024, () -> false, Long.MAX_VALUE);
        Files.writeString(assigned, "new");
        Object second = paired(root, Set.of(assigned), 10, 1024, 1024, () -> false, Long.MAX_VALUE);
        assertEquals(part(first, "protectedReceipt").get("sha256"), part(second, "protectedReceipt").get("sha256"));
        Files.writeString(protectedFile, "changed");
        Object third = paired(root, Set.of(assigned), 10, 1024, 1024, () -> false, Long.MAX_VALUE);
        assertNotEquals(part(second, "protectedReceipt").get("sha256"), part(third, "protectedReceipt").get("sha256"));
    }

    @Test public void legacyProtectedCaptureKeepsItsExcludedSizeSemanticsWhilePairedFullRejects() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Path excluded = root.resolve("src/Assigned.bin");
        try (RandomAccessFile file = new RandomAccessFile(excluded.toFile(), "rw")) { file.setLength(17L * 1024 * 1024); }
        assertEquals(true, SourceReceipt.capture(root, Set.of(excluded)).get("complete"));
        var paired = SourceReceipt.capturePair(root, Set.of(excluded), SourceReceipt.Control.none("paired-limit"));
        assertEquals(false, paired.full().get("complete"));
        assertEquals(false, paired.protectedReceipt().get("complete"));
    }

    @Test public void configuredProfileIsImmutableAfterSystemPropertiesChange() throws Exception {
        var budget = SourceReceipt.budget();
        String name = "codepilot.sourceReceipt.maxFiles";
        String before = System.getProperty(name);
        try {
            System.setProperty(name, "1");
            assertSame(budget, SourceReceipt.budget());
            assertEquals(20000, SourceReceipt.budget().maxFiles());
        } finally {
            if (before == null) System.clearProperty(name); else System.setProperty(name, before);
        }
    }

    @Test public void abortedStreamPublishesPartialReadMetricsAndPreservesCancellationRegistration() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Path file = root.resolve("src/Large.bin");
        try (RandomAccessFile stream = new RandomAccessFile(file.toFile(), "rw")) { stream.setLength(4L * 1024 * 1024); }
        var polls = new java.util.concurrent.atomic.AtomicInteger();
        var events = new java.util.ArrayList<Map<String, Object>>();
        var control = new SourceReceipt.Control(() -> polls.incrementAndGet() > 40, Long.MAX_VALUE, "partial", events::add);
        assertThrows(java.io.IOException.class, () -> SourceReceipt.capturePair(root, Set.of(), control));
        assertEquals(1, events.size());
        long read = ((Number) events.get(0).get("read_bytes")).longValue();
        assertTrue(read > 0 && read < Files.size(file));
        assertEquals(read, ((Number) events.get(0).get("read_calls")).longValue() * 65536);
        assertEquals("failed", events.get(0).get("status"));
        var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        var called = new java.util.concurrent.atomic.AtomicBoolean();
        var owner = SourceReceipt.Control.forToken(cancellation, "owner").bounded(120000);
        try (var registration = owner.onCancel(() -> called.set(true))) {
            cancellation.cancel();
            assertTrue(called.get());
            assertThrows(java.io.IOException.class, owner::check);
        }
    }

    @Test public void approvedLargerFileBudgetStreamsBeyondTheDefaultFileLimit() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Path file = root.resolve("src/Large.bin");
        try (RandomAccessFile stream = new RandomAccessFile(file.toFile(), "rw")) { stream.setLength(17L * 1024 * 1024); }
        Object pair = paired(root, Set.of(), 10, 32L * 1024 * 1024, 32L * 1024 * 1024, () -> false, Long.MAX_VALUE);
        assertEquals(true, part(pair, "full").get("complete"));
        assertEquals(Files.size(file), ((Number) part(pair, "metrics").get("read_bytes")).longValue());
        assertEquals(65536, ((Number) part(pair, "metrics").get("content_buffer_bytes")).intValue());
    }

    @Test public void changedMembershipOrSharedPhysicalRootCannotPassTheFinalCheck() throws Exception {
        Path root = temporary.getRoot().toPath().toRealPath();
        Files.createDirectory(root.resolve("src"));
        Path file = Files.writeString(root.resolve("src/A.bsl"), "old");
        var attributes = Map.of(file, Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class));
        var method = SourceReceipt.class.getDeclaredMethod("membershipUnchanged", Path.class, Path.class,
                java.util.List.class, Map.class, SourceReceipt.Budget.class, SourceReceipt.Control.class);
        method.setAccessible(true);
        var control = SourceReceipt.Control.none("membership-regression");
        assertEquals(true, invoke(method, null, root, root, java.util.List.of(file), attributes, SourceReceipt.budget(), control));
        Path added = Files.writeString(root.resolve("src/B.bsl"), "new");
        assertEquals(false, invoke(method, null, root, root, java.util.List.of(file), attributes, SourceReceipt.budget(), control));
        Files.delete(added);
        Path other = temporary.newFolder("other-root").toPath();
        assertEquals(false, invoke(method, null, other, root, java.util.List.of(file), attributes, SourceReceipt.budget(), control));
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(attributes.get(file).lastModifiedTime().toMillis() + 2000));
        assertEquals(false, invoke(method, null, root, root, java.util.List.of(file), attributes, SourceReceipt.budget(), control));
    }

    @Test public void interruptedCaptureRetainsTheThreadInterruptFlag() throws Exception {
        try {
            Thread.currentThread().interrupt();
            assertThrows(java.io.IOException.class, () -> SourceReceipt.capturePair(temporary.getRoot().toPath(),
                    Set.of(), SourceReceipt.Control.none("interrupted")));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test public void observerCancellationCannotReturnACompletePublicPair() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "source");
        var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        var control = new SourceReceipt.Control(cancellation::isCancelled, Long.MAX_VALUE, "observer-cancel",
                metrics -> cancellation.cancel());
        assertThrows(java.io.IOException.class, () -> SourceReceipt.capturePair(root, Set.of(), control));
    }

    @Test public void checkedCheckpointRunsOnceAfterOneContentReadAndPreservesLegacyHashes() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Path assigned = Files.writeString(root.resolve("src/Assigned.bsl"), "own");
        Files.writeString(root.resolve("src/Protected.bsl"), "kept");
        var full = SourceReceipt.capture(root);
        var protectedReceipt = SourceReceipt.capture(root, Set.of(assigned));
        var callbacks = new java.util.concurrent.atomic.AtomicInteger();
        var pair = SourceReceipt.capturePair(root, Set.of(assigned), SourceReceipt.Control.none("checkpoint"),
                () -> callbacks.incrementAndGet());
        assertEquals(full, pair.full());
        assertEquals(protectedReceipt, pair.protectedReceipt());
        assertEquals(1, callbacks.get());
        assertEquals(7L, ((Number) pair.metrics().get("read_bytes")).longValue());
        assertEquals(2L, ((Number) pair.metrics().get("files_opened")).longValue());
        assertEquals(65536, ((Number) pair.metrics().get("content_buffer_bytes")).intValue());
    }

    @Test public void addedDeletedAndRewrittenSourcesInsideCheckpointFailTheFinalGuard() throws Exception {
        for (String mutation : java.util.List.of("added", "deleted", "rewritten")) {
            Path root = temporary.newFolder(mutation).toPath();
            Files.createDirectory(root.resolve("src"));
            Path source = Files.writeString(root.resolve("src/A.bsl"), "old");
            var pair = SourceReceipt.capturePair(root, Set.of(), SourceReceipt.Control.none(mutation), () -> {
                switch (mutation) {
                    case "added" -> Files.writeString(root.resolve("src/B.bsl"), "new");
                    case "deleted" -> Files.delete(source);
                    case "rewritten" -> {
                        var modified = Files.getLastModifiedTime(source);
                        Files.writeString(source, "new");
                        Files.setLastModifiedTime(source, java.nio.file.attribute.FileTime.fromMillis(modified.toMillis() + 2000));
                    }
                    default -> throw new AssertionError(mutation);
                }
            });
            assertEquals(mutation, false, pair.full().get("complete"));
            assertEquals(mutation, "source_changed_during_capture", pair.full().get("reason"));
            assertEquals(false, pair.protectedReceipt().get("complete"));
        }
    }

    @Test public void checkpointCancellationAndCheckedExceptionsAreSurfacedWithMetrics() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "source");
        var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        var metrics = new java.util.ArrayList<Map<String, Object>>();
        var control = new SourceReceipt.Control(cancellation::isCancelled, Long.MAX_VALUE, "checkpoint-cancel", metrics::add);
        assertThrows(java.io.InterruptedIOException.class,
                () -> SourceReceipt.capturePair(root, Set.of(), control, cancellation::cancel));
        assertEquals(1, metrics.size());
        assertEquals("failed", metrics.get(0).get("status"));
        assertEquals(6L, ((Number) metrics.get(0).get("read_bytes")).longValue());
        var expected = new java.io.IOException("native checkpoint unavailable");
        assertSame(expected, assertThrows(java.io.IOException.class, () -> SourceReceipt.capturePair(root, Set.of(),
                SourceReceipt.Control.none("checkpoint-error"), () -> { throw expected; })));
    }

    @Test public void workspaceCheckpointRejectsAnEditorDirtiedDuringTheNativeCallback() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "source");
        var dirty = new java.util.concurrent.atomic.AtomicBoolean();
        var editorQueries = new java.util.concurrent.atomic.AtomicInteger();
        var pair = SourceReceipt.workspaceCheckpointCapture(root, Set.of(), SourceReceipt.Control.none("editor-drift"),
                () -> dirty.set(true), () -> { editorQueries.incrementAndGet(); return dirty.get(); }, () -> root);
        assertEquals(2, editorQueries.get());
        assertEquals(false, pair.full().get("complete"));
        assertEquals("unsaved_editor", pair.full().get("reason"));
        assertEquals(false, pair.protectedReceipt().get("complete"));
        assertEquals("incomplete", pair.metrics().get("status"));
        assertEquals(6L, ((Number) pair.metrics().get("read_bytes")).longValue());
        double before = ((Number) pair.metrics().get("editor_check_before_ms")).doubleValue();
        double after = ((Number) pair.metrics().get("editor_check_after_ms")).doubleValue();
        assertEquals(before + after, ((Number) pair.metrics().get("editor_check_ms")).doubleValue(), 0);
    }

    @Test public void unavailableWorkspaceEditorQueryCannotCertifyTheCheckpoint() throws Exception {
        for (int failingQuery : new int[] {1, 2}) {
            Path root = temporary.newFolder("editor-query-" + failingQuery).toPath();
            Files.createDirectory(root.resolve("src"));
            Files.writeString(root.resolve("src/A.bsl"), "source");
            var editorQueries = new java.util.concurrent.atomic.AtomicInteger();
            var callbacks = new java.util.concurrent.atomic.AtomicInteger();
            var pair = SourceReceipt.workspaceCheckpointCapture(root, Set.of(), SourceReceipt.Control.none("editor-query"),
                    () -> callbacks.incrementAndGet(), () -> {
                        if (editorQueries.incrementAndGet() == failingQuery) throw new IllegalStateException("editor unavailable");
                        return false;
                    }, () -> root);
            assertEquals(false, pair.full().get("complete"));
            assertEquals("editor_check_unavailable", pair.full().get("reason"));
            assertEquals(failingQuery - 1, callbacks.get());
        }
    }

    @Test public void workspacePostEditorQueryIsCoveredByTheFinalFileGuard() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "source");
        var editorQueries = new java.util.concurrent.atomic.AtomicInteger();
        var pair = SourceReceipt.workspaceCheckpointCapture(root, Set.of(), SourceReceipt.Control.none("editor-file-drift"),
                () -> { }, () -> {
                    if (editorQueries.incrementAndGet() == 2) {
                        try {
                            Files.writeString(root.resolve("src/Added.bsl"), "saved during editor query");
                        } catch (java.io.IOException failure) {
                            throw new java.io.UncheckedIOException(failure);
                        }
                    }
                    return false;
                }, () -> root);
        assertEquals(2, editorQueries.get());
        assertEquals(false, pair.full().get("complete"));
        assertEquals("source_changed_during_capture", pair.full().get("reason"));
    }

    @Test public void workspaceProjectReboundDuringNativeCallbackCannotKeepTheOldWholeTreeReceipt() throws Exception {
        Path root = temporary.newFolder("original-project").toPath();
        Path other = temporary.newFolder("replacement-project").toPath();
        Files.createDirectory(root.resolve("src"));
        Files.createDirectory(other.resolve("src"));
        Path source = Files.writeString(root.resolve("src/A.bsl"), "same contents");
        Files.writeString(other.resolve("src/A.bsl"), "same contents");
        var before = Files.readAttributes(source, java.nio.file.attribute.BasicFileAttributes.class);
        var projectLocation = new java.util.concurrent.atomic.AtomicReference<>(root);
        var pair = SourceReceipt.workspaceCheckpointCapture(root, Set.of(), SourceReceipt.Control.none("project-rebound"),
                () -> projectLocation.set(other), () -> false, projectLocation::get);
        var after = Files.readAttributes(source, java.nio.file.attribute.BasicFileAttributes.class);
        assertEquals(before.size(), after.size());
        assertEquals(before.lastModifiedTime(), after.lastModifiedTime());
        assertEquals(before.fileKey(), after.fileKey());
        assertEquals(false, pair.full().get("complete"));
        assertEquals("source_project_location_changed", pair.full().get("reason"));
        assertEquals(false, pair.protectedReceipt().get("complete"));
    }

    @Test public void closedOrUnavailableWorkspaceProjectCannotKeepACompleteReceipt() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "source");
        for (String state : java.util.List.of("closed", "missing-location", "query-failed")) {
            var pair = SourceReceipt.workspaceCheckpointCapture(root, Set.of(), SourceReceipt.Control.none(state), () -> { },
                    () -> false, () -> switch (state) {
                        case "closed" -> null;
                        case "missing-location" -> root.resolve("missing");
                        case "query-failed" -> throw new IllegalStateException("project unavailable");
                        default -> throw new AssertionError(state);
                    });
            assertEquals(state, false, pair.full().get("complete"));
            assertEquals("source_project_unavailable", pair.full().get("reason"));
        }
    }

    @Test public void equivalentRealWorkspaceRootAliasRemainsAccepted() throws Exception {
        Path root = temporary.getRoot().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "source");
        var pair = SourceReceipt.workspaceCheckpointCapture(root, Set.of(), SourceReceipt.Control.none("project-alias"),
                () -> { }, () -> false, () -> root.resolve("src/.."));
        assertEquals(true, pair.full().get("complete"));
        assertEquals(SourceReceipt.capture(root), pair.full());
    }

    private static Object paired(Path root, Set<Path> excluded, int files, long bytes, long fileBytes,
            BooleanSupplier cancelled, long deadline) throws Exception {
        Class<?> budget = Class.forName(SourceReceipt.class.getName() + "$Budget");
        Class<?> control = Class.forName(SourceReceipt.class.getName() + "$Control");
        Object limits = budget.getConstructor(String.class, int.class, long.class, long.class, long.class)
                .newInstance("test", files, bytes, fileBytes, 120000L);
        Object owner = control.getConstructor(BooleanSupplier.class, long.class, String.class)
                .newInstance(cancelled, deadline, "regression");
        var method = SourceReceipt.class.getDeclaredMethod("capturePair", Path.class, Set.class, budget, control);
        method.setAccessible(true);
        return invoke(method, null, root, excluded, limits, owner);
    }

    @SuppressWarnings("unchecked") private static Map<String, Object> part(Object pair, String name) throws Exception {
        return (Map<String, Object>) pair.getClass().getMethod(name).invoke(pair);
    }

    private static Object parsedBudget(Properties properties) throws Exception {
        var method = SourceReceipt.class.getDeclaredMethod("parseBudget", Properties.class);
        method.setAccessible(true);
        return invoke(method, null, properties);
    }

    private static Object invoke(java.lang.reflect.Method method, Object target, Object... arguments) throws Exception {
        try { return method.invoke(target, arguments); }
        catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw new AssertionError(failure.getCause());
        }
    }
}

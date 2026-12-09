// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class IndexedSourceCheckpointTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path root;
    private Path file;
    private Path other;
    private long version;
    private long nativeVersion;
    private IndexedSourceCheckpoint.Entry entry;

    @Before public void prepare() throws Exception {
        root = temporary.getRoot().toPath().toRealPath();
        file = root.resolve("src/Probe.bsl");
        other = root.resolve("src/Other.bsl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "AAAA");
        Files.writeString(other, "UNCHANGED");
        entry = new IndexedSourceCheckpoint.Entry();
    }

    private VerifiedSourceCheckpoint.Observation state(Path location, SourceReceipt.Control control) throws Exception {
        control.check();
        Map<String, WindowsSourceFileState.State> files = new LinkedHashMap<>();
        for (Path path : SourceReceipt.checkpointFiles(root, SourceReceipt.budget(), control)) {
            String name = root.relativize(path).toString().replace('\\', '/');
            files.put(name, new WindowsSourceFileState.State(1, name.hashCode(), Files.size(path), 100,
                    path.equals(file) ? version : 0, 1));
        }
        return new VerifiedSourceCheckpoint.Observation(location.toRealPath(), files,
                Map.of("src/Probe.bsl", "native-" + nativeVersion));
    }

    private SourceReceipt.Pair capture(Set<Path> excluded, SourceReceipt.Checkpoint callback) throws Exception {
        return entry.capture(root, excluded, SourceReceipt.Control.none("index-test").withFormat(SourceIdentity.MANIFEST), callback, this::state);
    }

    @Test public void coldThenWarmMatchesIndependentFullManifest() throws Exception {
        var cold = capture(Set.of(), () -> { });
        var warm = capture(Set.of(), () -> { });
        assertEquals(13L, cold.metrics().get("read_bytes"));
        assertEquals("manifest_full_build", cold.metrics().get("strategy"));
        assertEquals(0L, warm.metrics().get("read_bytes"));
        assertEquals(cold.full(), warm.full());
        assertEquals(SourceReceipt.captureManifest(root, Set.of(), SourceReceipt.Control.none("independent"), () -> { }).receipts().full(), warm.full());
    }

    @Test public void editedFileAloneIsReadAndProtectedProjectionNeedsNoRead() throws Exception {
        var cold = capture(Set.of(file), () -> { });
        Files.writeString(file, "BBBB");
        version++;
        var edited = capture(Set.of(file), () -> { });
        assertEquals(4L, edited.metrics().get("read_bytes"));
        assertNotEquals(cold.full(), edited.full());
        assertEquals(cold.protectedReceipt(), edited.protectedReceipt());
        var projected = capture(Set.of(other), () -> { });
        assertEquals(0L, projected.metrics().get("read_bytes"));
        assertEquals(edited.full(), projected.full());
        assertNotEquals(edited.protectedReceipt(), projected.protectedReceipt());
    }

    @Test public void preservedMtimeExternalWriteUsesIndependentMetadata() throws Exception {
        var first = capture(Set.of(), () -> { });
        var time = Files.getLastModifiedTime(file);
        Files.writeString(file, "BBBB");
        Files.setLastModifiedTime(file, time);
        version++;
        var next = capture(Set.of(), () -> { });
        assertNotEquals(first.full(), next.full());
        assertEquals(4L, next.metrics().get("read_bytes"));
    }

    @Test public void nativeChangeReadsAffectedLeafEvenWithIdenticalMetadata() throws Exception {
        capture(Set.of(), () -> { });
        nativeVersion++;
        assertEquals(4L, capture(Set.of(), () -> { }).metrics().get("read_bytes"));
    }

    @Test public void newAndRemovedFilesChangeMembership() throws Exception {
        var first = capture(Set.of(), () -> { });
        Files.writeString(root.resolve("src/Added.bsl"), "NEW");
        var added = capture(Set.of(), () -> { });
        assertEquals(3L, added.metrics().get("read_bytes"));
        assertNotEquals(first.full(), added.full());
        Files.delete(other);
        var removed = capture(Set.of(), () -> { });
        assertEquals(0L, removed.metrics().get("read_bytes"));
        assertNotEquals(added.full(), removed.full());
        assertEquals(SourceReceipt.captureManifest(root, Set.of(), SourceReceipt.Control.none("independent"), () -> { }).receipts().full(), removed.full());
    }

    @Test public void changesDuringCallbackInvalidateTheWholeCheckpoint() throws Exception {
        capture(Set.of(), () -> { });
        var changed = capture(Set.of(), () -> { version++; Files.writeString(file, "BBBB"); });
        assertEquals(false, changed.full().get("complete"));
        assertEquals("source_changed_during_capture", changed.full().get("reason"));
        assertEquals(13L, capture(Set.of(), () -> { }).metrics().get("read_bytes"));
    }

    @Test public void cancellationCannotPublishPartialIndex() throws Exception {
        var cancelled = new AtomicBoolean();
        assertThrows(IOException.class, () -> entry.capture(root, Set.of(),
                new SourceReceipt.Control(cancelled::get, Long.MAX_VALUE, "cancel"), () -> cancelled.set(true), this::state));
        assertEquals(13L, capture(Set.of(), () -> { }).metrics().get("read_bytes"));
    }

    @Test public void callbackFailureInvalidatesIndex() throws Exception {
        capture(Set.of(), () -> { });
        assertThrows(IOException.class, () -> capture(Set.of(), () -> { throw new IOException("native failure"); }));
        assertEquals(13L, capture(Set.of(), () -> { }).metrics().get("read_bytes"));
    }

    @Test public void missingInitialObserverUsesFullV2Fallback() throws Exception {
        var result = entry.capture(root, Set.of(), SourceReceipt.Control.none("fallback"), () -> { },
                (location, control) -> { throw new IOException("observer unavailable"); });
        assertEquals("manifest_full_fallback", result.metrics().get("strategy"));
        assertEquals(SourceIdentity.MANIFEST, SourceIdentity.receipt(result.full()).format());
        assertEquals(26L, result.metrics().get("read_bytes"));
        assertEquals(2L, result.metrics().get("content_passes"));
    }

    @Test public void fallbackRechecksAChangedFileWithRestoredMtimeAfterTheCallback() throws Exception {
        var timestamp = Files.getLastModifiedTime(file);
        var result = entry.capture(root, Set.of(), SourceReceipt.Control.none("fallback-race"), () -> {
            Files.writeString(file, "BBBB");
            Files.setLastModifiedTime(file, timestamp);
        }, (location, control) -> { throw new IOException("metadata backend unavailable"); });
        assertEquals("A persistent write during fallback cannot certify the old content", false, result.full().get("complete"));
    }

    @Test public void missingClosingObserverRefusesReceiptAndInvalidatesIndex() throws Exception {
        capture(Set.of(), () -> { });
        var calls = new AtomicInteger();
        var result = entry.capture(root, Set.of(), SourceReceipt.Control.none("closing"), () -> { },
                (location, control) -> {
                    if (calls.incrementAndGet() == 2) throw new IOException("closing unavailable");
                    return state(location, control);
                });
        assertEquals(false, result.full().get("complete"));
        assertEquals(13L, capture(Set.of(), () -> { }).metrics().get("read_bytes"));
    }

    @Test public void warmReadAlwaysExecutesNativeCallback() throws Exception {
        capture(Set.of(), () -> { });
        var calls = new AtomicInteger();
        capture(Set.of(), calls::incrementAndGet);
        assertEquals(1, calls.get());
    }
}

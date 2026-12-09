// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class VerifiedSourceCheckpointTest {
    @Test public void packagedWindowsCheckpointDeclaresItsStdCallDependency() throws Exception {
        Path origin = Path.of(VerifiedSourceCheckpoint.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        java.util.jar.Manifest manifest;
        if (Files.isRegularFile(origin)) {
            try (var jar = new java.util.jar.JarFile(origin.toFile())) { manifest = jar.getManifest(); }
        } else {
            try (var stream = Files.newInputStream(Path.of("bundles/com.codepilot1c.core/META-INF/MANIFEST.MF"))) {
                manifest = new java.util.jar.Manifest(stream);
            }
        }
        String imports = manifest.getMainAttributes().getValue("Import-Package");
        assertTrue("Declare the StdCall package used by the NTFS reader",
                java.util.regex.Pattern.compile("(^|,)\\s*com\\.sun\\.jna\\.win32(?:;|,|$)").matcher(imports).find());
    }
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path root;
    private Path file;
    private final AtomicLong version = new AtomicLong(1);
    private final AtomicLong nativeVersion = new AtomicLong(1);
    private VerifiedSourceCheckpoint.Entry entry;

    @Before public void prepare() throws Exception {
        root = temporary.getRoot().toPath().toRealPath();
        file = root.resolve("src/Probe.bsl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "AAAA");
        entry = new VerifiedSourceCheckpoint.Entry();
    }

    private VerifiedSourceCheckpoint.Observation state(Path location, SourceReceipt.Control control) throws Exception {
        control.check();
        var metadata = new WindowsSourceFileState.State(1, 1, Files.size(file), 100, version.get(), 1);
        return new VerifiedSourceCheckpoint.Observation(location.toRealPath(), Map.of("src/Probe.bsl", metadata),
                Map.of("src/Probe.bsl", "native-" + nativeVersion.get()));
    }

    private SourceReceipt.Pair capture(Set<Path> excluded, SourceReceipt.Checkpoint checkpoint) throws Exception {
        return entry.capture(root, excluded, SourceReceipt.Control.none("cache-regression"), checkpoint, this::state);
    }

    @Test public void warmCheckpointRetainsGoldenV1HashesWithoutContentReads() throws Exception {
        var first = capture(Set.of(file), () -> { });
        var next = capture(Set.of(file), () -> { });
        assertEquals(first.full(), next.full());
        assertEquals(first.protectedReceipt(), next.protectedReceipt());
        assertEquals("verified_v1_reuse", next.metrics().get("strategy"));
        assertEquals(0L, next.metrics().get("read_bytes"));
        assertEquals(SourceReceipt.capture(root), next.full());
    }

    @Test public void fullProjectionReusesTheSameVerifiedContentIdentity() throws Exception {
        var first = capture(Set.of(file), () -> { });
        var next = capture(Set.of(), () -> { });
        assertEquals(first.full(), next.full());
        assertEquals(next.full(), next.protectedReceipt());
        assertEquals(0L, next.metrics().get("read_bytes"));
    }

    @Test public void warmCheckpointStillCallsTheFreshNativeAndEditorCallback() throws Exception {
        capture(Set.of(), () -> { });
        var called = new AtomicInteger();
        capture(Set.of(), called::incrementAndGet);
        assertEquals(1, called.get());
    }

    @Test public void sameSizeAndMtimeChangeCannotReuseTheOldHash() throws Exception {
        var first = capture(Set.of(), () -> { });
        var timestamp = Files.getLastModifiedTime(file);
        Files.writeString(file, "BBBB");
        Files.setLastModifiedTime(file, timestamp);
        version.incrementAndGet();
        var next = capture(Set.of(), () -> { });
        assertNotEquals(first.full().get("sha256"), next.full().get("sha256"));
        assertEquals("full_capture", next.metrics().get("strategy"));
        assertEquals(4L, next.metrics().get("read_bytes"));
    }

    @Test public void nativeStoreChangeInvalidatesReuseEvenWithTheSameFileMetadata() throws Exception {
        capture(Set.of(), () -> { });
        nativeVersion.incrementAndGet();
        assertEquals("full_capture", capture(Set.of(), () -> { }).metrics().get("strategy"));
    }

    @Test public void changedSourcesDuringWarmCallbackCannotCertifyTheCheckpoint() throws Exception {
        capture(Set.of(), () -> { });
        var changed = capture(Set.of(), () -> {
            Files.writeString(file, "BBBB");
            version.incrementAndGet();
        });
        assertEquals(false, changed.full().get("complete"));
        assertEquals("source_changed_during_capture", changed.full().get("reason"));
        assertEquals(0L, changed.metrics().get("read_bytes"));
        assertEquals("full_capture", capture(Set.of(), () -> { }).metrics().get("strategy"));
    }

    @Test public void unavailableInitialObserverFallsBackToTheExistingFullReader() throws Exception {
        var result = entry.capture(root, Set.of(), SourceReceipt.Control.none("unavailable"), () -> { },
                (location, control) -> { throw new IOException("unavailable"); });
        assertEquals(SourceReceipt.capture(root), result.full());
        assertEquals("full_fallback", result.metrics().get("strategy"));
    }

    @Test public void fallbackRejectsPersistentWritesWithRestoredMtimeDuringTheCallback() throws Exception {
        var timestamp = Files.getLastModifiedTime(file);
        var result = entry.capture(root, Set.of(), SourceReceipt.Control.none("fallback-race"), () -> {
            Files.writeString(file, "BBBB");
            Files.setLastModifiedTime(file, timestamp);
        }, (location, control) -> { throw new IOException("metadata unavailable"); });
        assertEquals(false, result.full().get("complete"));
        assertEquals("source_changed_during_capture", result.full().get("reason"));
    }

    @Test public void unavailableClosingObserverInvalidatesTheWarmCheckpoint() throws Exception {
        capture(Set.of(), () -> { });
        var calls = new AtomicInteger();
        var result = entry.capture(root, Set.of(), SourceReceipt.Control.none("closing"), () -> { },
                (location, control) -> {
                    if (calls.incrementAndGet() == 2) throw new IOException("closing unavailable");
                    return state(location, control);
                });
        assertEquals(false, result.full().get("complete"));
        assertEquals("full_capture", capture(Set.of(), () -> { }).metrics().get("strategy"));
    }

    @Test public void changingProtectedProjectionRequiresTheCorrectExistingHash() throws Exception {
        var first = capture(Set.of(), () -> { });
        var excluded = capture(Set.of(file), () -> { });
        assertEquals(first.full(), excluded.full());
        assertNotEquals(first.protectedReceipt(), excluded.protectedReceipt());
        assertEquals(SourceReceipt.capture(root, Set.of(file)), excluded.protectedReceipt());
    }

    @Test public void changedNativeStateDuringCallbackCannotBeAccepted() throws Exception {
        capture(Set.of(), () -> { });
        var result = capture(Set.of(), () -> nativeVersion.incrementAndGet());
        assertEquals(false, result.full().get("complete"));
    }

    @Test public void ntfsChangeTimeDetectsARealWriteWithRestoredMtime() throws Exception {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var before = WindowsSourceFileState.read(file);
        var timestamp = Files.getLastModifiedTime(file);
        Files.writeString(file, "BBBB");
        Files.setLastModifiedTime(file, timestamp);
        var after = WindowsSourceFileState.read(file);
        assertEquals(before.size(), after.size());
        assertEquals(before.modified(), after.modified());
        assertNotEquals(before.changed(), after.changed());
    }

    @Test public void openWriterMakesTheMetadataCheckpointUnavailable() throws Exception {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(new byte[] {66}));
            assertThrows(IOException.class, () -> WindowsSourceFileState.read(file));
        }
        assertEquals(4L, WindowsSourceFileState.read(file).size());
    }
}

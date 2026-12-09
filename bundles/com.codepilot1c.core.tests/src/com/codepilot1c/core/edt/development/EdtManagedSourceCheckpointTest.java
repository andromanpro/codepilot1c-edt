// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EdtManagedSourceCheckpointTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final Map<String, String> signatures = new LinkedHashMap<>(Map.of(
            "src/Probe.bsl", "a".repeat(64), "src/Other.bsl", "b".repeat(64), ".project", "c".repeat(64)));

    private SourceReceipt.Pair capture(Set<Path> excluded, SourceReceipt.Checkpoint callback) throws Exception {
        return EdtManagedSourceCheckpoint.capture(temporary.getRoot().toPath(), excluded,
                SourceReceipt.Control.none("managed-test"), callback,
                (root, control, metrics) -> Map.copyOf(signatures));
    }

    @Test public void usesNativeSignaturesWithoutReadingSourceFiles() throws Exception {
        SourceReceipt.Pair result = capture(Set.of(), () -> { });
        assertEquals(SourceIdentity.EDT, SourceIdentity.receipt(result.full()).format());
        assertEquals("edt_managed", result.full().get("verification_mode"));
        assertEquals("edt_known_resources_and_project_settings", result.full().get("coverage"));
        assertEquals(0L, result.metrics().get("full_tree_scans"));
        assertEquals(0L, result.metrics().get("files_opened"));
        assertEquals(0L, result.metrics().get("read_bytes"));
        assertEquals(2L, result.metrics().get("native_observations"));
        assertTrue(result.metrics().get("checkpoint_wall_ms") instanceof Number);
    }

    @Test public void stableStateCanBeReusedAndRetainsDeterministicIdentity() throws Exception {
        SourceReceipt.Pair first = capture(Set.of(), () -> { });
        String value = signatures.remove("src/Probe.bsl");
        signatures.put("src/Probe.bsl", value);
        assertEquals(first.full(), capture(Set.of(), () -> { }).full());
    }

    @Test public void canonicalIdentityKeepsUnsignedUtf8OrderingAndBothScopes() throws Exception {
        String supplementary = "src/\uD83E\uDDEA.bsl";
        String privateUse = "src/\uE001.bsl";
        signatures.put(supplementary, "d".repeat(64));
        signatures.put(privateUse, "e".repeat(64));

        SourceReceipt.Pair result = capture(Set.of(Path.of(privateUse), Path.of("src/Other.bsl")), () -> { });

        assertEquals("77bf1198aad1ed5d844554d19975e7fbe09dcdf0ae89db18d45f55a564797ae0",
                SourceIdentity.receipt(result.full()).sha256());
        assertEquals("b96dfa4aaaed54e3685d51a6d1fdca38599399335197a7e7d4d924c82efc243b",
                SourceIdentity.receipt(result.protectedReceipt()).sha256());
    }

    @Test public void assignedChangePreservesTheProtectedProjection() throws Exception {
        Set<Path> assigned = Set.of(temporary.getRoot().toPath().resolve("src/Probe.bsl"));
        SourceReceipt.Pair before = capture(assigned, () -> { });
        signatures.put("src/Probe.bsl", "d".repeat(64));
        SourceReceipt.Pair after = capture(assigned, () -> { });
        assertNotEquals(before.full(), after.full());
        assertEquals(before.protectedReceipt(), after.protectedReceipt());
    }

    @Test public void unassignedChangeChangesProtectedIdentity() throws Exception {
        Set<Path> assigned = Set.of(temporary.getRoot().toPath().resolve("src/Probe.bsl"));
        SourceReceipt.Pair before = capture(assigned, () -> { });
        signatures.put("src/Other.bsl", "d".repeat(64));
        assertNotEquals(before.protectedReceipt(), capture(assigned, () -> { }).protectedReceipt());
    }

    @Test public void creationAndDeletionChangeTheIdentity() throws Exception {
        SourceReceipt.Pair before = capture(Set.of(), () -> { });
        signatures.put("src/New.bsl", "e".repeat(64));
        assertNotEquals(before.full(), capture(Set.of(), () -> { }).full());
        signatures.remove("src/New.bsl");
        assertEquals(before.full(), capture(Set.of(), () -> { }).full());
    }

    @Test public void detectsAnEdtChangeAcrossTheNativeCheckpoint() throws Exception {
        SourceReceipt.Pair result = capture(Set.of(), () -> signatures.put("src/Probe.bsl", "f".repeat(64)));
        assertEquals(false, result.full().get("complete"));
        assertEquals("edt_resources_changed_during_checkpoint", result.full().get("reason"));
        assertEquals("incomplete", result.metrics().get("status"));
        assertEquals(true, capture(Set.of(), () -> { }).full().get("complete"));
    }

    @Test public void rejectsAnInvalidSignatureAfterTheNativeCheckpoint() {
        assertThrows(IllegalArgumentException.class,
                () -> capture(Set.of(), () -> signatures.put("src/Probe.bsl", "invalid")));
    }

    @Test public void cancellationBeforeObservationPreventsExecution() {
        AtomicInteger observations = new AtomicInteger();
        assertThrows(IOException.class, () -> EdtManagedSourceCheckpoint.capture(temporary.getRoot().toPath(), Set.of(),
                new SourceReceipt.Control(() -> true, Long.MAX_VALUE, "cancelled"), () -> { },
                (root, control, metrics) -> { observations.incrementAndGet(); return signatures; }));
        assertEquals(0, observations.get());
    }

    @Test public void cancellationInsideTheCheckpointPreventsSuccess() {
        AtomicBoolean cancelled = new AtomicBoolean();
        assertThrows(IOException.class, () -> EdtManagedSourceCheckpoint.capture(temporary.getRoot().toPath(), Set.of(),
                new SourceReceipt.Control(cancelled::get, Long.MAX_VALUE, "cancelled"), () -> cancelled.set(true),
                (root, control, metrics) -> signatures));
    }

    @Test public void unavailableOrMalformedSignaturesAreRejected() {
        signatures.clear();
        assertThrows(IllegalStateException.class, () -> capture(Set.of(), () -> { }));
        signatures.put("src/Probe.bsl", "unverified");
        assertThrows(IllegalArgumentException.class, () -> capture(Set.of(), () -> { }));
    }

    @Test public void exclusionCannotEscapeTheProject() {
        assertThrows(IllegalArgumentException.class,
                () -> capture(Set.of(temporary.getRoot().toPath().resolve("../other.bsl")), () -> { }));
    }

    @Test public void managedAndFilesystemIdentitiesKeepDistinctSemantics() {
        SourceIdentity managed = new SourceIdentity(SourceIdentity.EDT, "a".repeat(64), SourceIdentity.scope(List.of()));
        assertEquals(managed, SourceIdentity.parse(managed.value()));
        assertNotEquals(managed, new SourceIdentity(SourceIdentity.MANIFEST, managed.sha256(), managed.scope()));
        assertNotEquals(managed, SourceIdentity.legacy(managed.sha256()));
    }

    @Test public void filesystemCaptureCannotImpersonateAnEdtCheckpoint() {
        assertThrows(IllegalArgumentException.class, () -> SourceReceipt.capturePair(temporary.getRoot().toPath(), Set.of(),
                SourceReceipt.Control.none("filesystem").withFormat(SourceIdentity.EDT)));
    }
}

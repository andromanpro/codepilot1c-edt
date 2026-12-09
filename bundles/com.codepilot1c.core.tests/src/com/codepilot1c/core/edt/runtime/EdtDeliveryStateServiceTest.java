/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.runtime;

import static org.junit.Assert.*;
import java.util.Map;
import java.util.Optional;
import org.junit.Test;
import com.codepilot1c.core.edt.runtime.EdtDeliveryStateService.NativeState;
import com.codepilot1c.core.edt.runtime.EdtDeliveryStateService.Target;

public class EdtDeliveryStateServiceTest {
    @org.junit.Rule public org.junit.rules.TemporaryFolder temporary = new org.junit.rules.TemporaryFolder();
    private static class Fixture extends EdtDeliveryStateService {
        Target target = new Target(EdtExtensionUpdateServiceTest.project("ExtensionProject", true),
                EdtExtensionUpdateServiceTest.project("Parent", true),
                EdtExtensionUpdateServiceTest.infobase("File=test;Pwd=private;"), "ActualExtension", "1.0", "8.3.27.2342");
        Target current = target;
        NativeState before = new NativeState(true, "EQUAL", false, true, false);
        NativeState after = before;
        Optional<String> first = Optional.of("generation-one");
        Optional<String> second = first;
        int resolutions;
        int states;
        int generations;

        @Override protected Target resolve(String name) { return resolutions++ == 0 ? target : current; }
        @Override protected NativeState state(Target target) { return states++ == 0 ? before : after; }
        @Override protected Optional<String> generation(Target target) { return generations++ == 0 ? first : second; }
    }

    private static class CheckpointFixture extends Fixture {
        java.nio.file.Path root;
        int captures;
        int observations;
        int callbacks;
        com.codepilot1c.core.edt.development.SourceReceipt.Checkpoint duringCallback = () -> { };

        @Override public Map<String, Object> observe(String project) throws Exception {
            if (observations++ == 1) duringCallback.verify();
            return super.observe(project);
        }

        @Override protected com.codepilot1c.core.edt.development.SourceReceipt.Pair captureSources(String name,
                java.util.Set<java.nio.file.Path> excluded, com.codepilot1c.core.edt.development.SourceReceipt.Control control,
                com.codepilot1c.core.edt.development.SourceReceipt.Checkpoint checkpoint) throws Exception {
            captures++;
            return com.codepilot1c.core.edt.development.SourceReceipt.capturePair(root, excluded, control, () -> {
                callbacks++;
                checkpoint.verify();
            });
        }
    }

    private CheckpointFixture checkpointFixture() throws Exception {
        var fixture = new CheckpointFixture();
        fixture.root = temporary.newFolder().toPath();
        java.nio.file.Files.createDirectory(fixture.root.resolve("src"));
        java.nio.file.Files.writeString(fixture.root.resolve("src/Assigned.bsl"), "own");
        java.nio.file.Files.writeString(fixture.root.resolve("src/Protected.bsl"), "kept");
        return fixture;
    }

    private Map<String, Object> checkpoint(CheckpointFixture fixture) throws Exception {
        return fixture.observeWithSourceCheckpoint("ExtensionProject", java.util.Set.of(fixture.root.resolve("src/Assigned.bsl")),
                com.codepilot1c.core.edt.development.SourceReceipt.Control.none("native-checkpoint"));
    }

    @Test public void stableNativeObservationDoesNotCertifyTheSourceRevision() throws Exception {
        Fixture fixture = new Fixture();
        Map<String, Object> state = fixture.observe("ExtensionProject");
        assertEquals(true, state.get("snapshot_stable"));
        assertEquals(true, state.get("configuration_synchronized"));
        assertEquals(false, state.get("source_revision_verified"));
        assertEquals("ActualExtension", state.get("extension_name"));
        assertEquals("Parent", state.get("runtime_project"));
        assertFalse(state.toString().contains("private"));
        assertFalse(state.toString().contains("File="));
        assertEquals(2, fixture.generations);
    }

    @Test public void changedGenerationOrBindingCannotProduceAStableSnapshot() throws Exception {
        Fixture generation = new Fixture();
        generation.second = Optional.of("generation-two");
        assertEquals(false, generation.observe("ExtensionProject").get("snapshot_stable"));
        Fixture binding = new Fixture();
        binding.current = new Target(binding.target.project(), binding.target.owner(),
                EdtExtensionUpdateServiceTest.infobase("File=another;"), "ActualExtension", "1.0", "8.3.27.2342");
        assertEquals(false, binding.observe("ExtensionProject").get("snapshot_stable"));
    }

    @Test public void dirtyOrUnknownSynchronizationStateCannotReportSynchronized() throws Exception {
        Fixture dirty = new Fixture();
        dirty.before = dirty.after = new NativeState(true, "EQUAL", true, true, false);
        assertEquals(false, dirty.observe("ExtensionProject").get("configuration_synchronized"));
        Fixture unknown = new Fixture();
        unknown.before = unknown.after = new NativeState(true, "EQUAL", false, false, false);
        assertEquals(false, unknown.observe("ExtensionProject").get("configuration_synchronized"));
    }

    @Test public void unchangedDirtySourcesHaveAStableCheckpointBeforeAssignedDelivery() throws Exception {
        var fixture = checkpointFixture();
        fixture.before = fixture.after = new NativeState(true, "NOT_EQUAL", true, true, false);
        var result = checkpoint(fixture);
        assertEquals(true, result.get("snapshot_stable"));
        assertEquals(true, result.get("source_snapshot_stable"));
        assertEquals(true, result.get("protected_source_snapshot_stable"));
        assertEquals(false, result.get("configuration_synchronized"));
        assertEquals("NOT_EQUAL", result.get("equality"));
        assertEquals(true, result.get("project_dirty"));
        assertEquals(1, fixture.captures);
    }

    @Test public void activeFlowSkipsGenerationQueriesAndRemainsUnstable() throws Exception {
        Fixture busy = new Fixture();
        busy.before = busy.after = new NativeState(true, "LOADING", false, true, true);
        Map<String, Object> state = busy.observe("ExtensionProject");
        assertEquals(false, state.get("snapshot_stable"));
        assertEquals(false, state.get("generation_available"));
        assertEquals(0, busy.generations);
    }

    @Test public void emptyGenerationCannotReportSynchronized() throws Exception {
        Fixture missing = new Fixture();
        missing.first = missing.second = Optional.empty();
        assertEquals(false, missing.observe("ExtensionProject").get("configuration_synchronized"));
    }

    @Test public void publicStateOverloadsPreserveLegacySuccessAndCallerCancellation() throws Exception {
        EdtDeliveryStateService delivery = new EdtDeliveryStateService() {
            @Override public Map<String, Object> observeWithSources(String project, java.util.Set<java.nio.file.Path> excluded,
                    com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws Exception {
                control.check();
                return Map.of("fixture", "source-control");
            }
        };
        var tool = new com.codepilot1c.core.tools.development.EdtInfobaseStateTool(new EdtRuntimeService(), delivery);
        Map<String, Object> arguments = Map.of("project", "Fixture", "delivery_identity", true, "source_receipt", true,
                "source_format", com.codepilot1c.core.edt.development.SourceIdentity.STREAM);
        assertTrue(tool.execute(arguments).get().isSuccess());
        assertTrue(tool.execute(arguments, com.codepilot1c.core.tools.ToolExecutionContext.unscoped()).get().isSuccess());
        var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        cancellation.cancel();
        var refused = tool.execute(arguments, com.codepilot1c.core.tools.ToolExecutionContext.unscoped(), cancellation).get();
        assertFalse(refused.isSuccess());
        assertEquals("native_delivery_identity_unavailable", refused.getErrorMessage());
    }

    @Test public void pairedObservationKeepsBothFullCheckpointsAndProtectedStability() throws Exception {
        var root = temporary.getRoot().toPath();
        java.nio.file.Files.createDirectory(root.resolve("src"));
        var assigned = java.nio.file.Files.writeString(root.resolve("src/Assigned.bsl"), "own");
        java.nio.file.Files.writeString(root.resolve("src/Protected.bsl"), "kept");
        var captures = new java.util.concurrent.atomic.AtomicInteger();
        Fixture fixture = new Fixture() {
            @Override protected com.codepilot1c.core.edt.development.SourceReceipt.Pair captureSources(String name,
                    java.util.Set<java.nio.file.Path> excluded, com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws Exception {
                captures.incrementAndGet();
                return com.codepilot1c.core.edt.development.SourceReceipt.capturePair(root, excluded, control);
            }
        };
        var result = fixture.observeWithSources("ExtensionProject", java.util.Set.of(assigned),
                com.codepilot1c.core.edt.development.SourceReceipt.Control.none("paired-observation"));
        assertEquals(2, captures.get());
        assertEquals(true, result.get("source_snapshot_stable"));
        assertEquals(true, result.get("protected_source_snapshot_stable"));
        assertEquals(2, ((java.util.List<?>) result.get("source_capture_metrics")).size());
        assertEquals(com.codepilot1c.core.edt.development.SourceReceipt.capture(root, java.util.Set.of(assigned)).get("sha256"),
                ((Map<?, ?>) result.get("protected_source_receipt")).get("sha256"));
    }

    @Test public void cancellationDuringNativeObservationCannotStartTheSecondSourceCheckpoint() throws Exception {
        var root = temporary.getRoot().toPath();
        java.nio.file.Files.createDirectory(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("src/A.bsl"), "source");
        var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        var captures = new java.util.concurrent.atomic.AtomicInteger();
        Fixture fixture = new Fixture() {
            @Override protected Optional<String> generation(Target selected) { cancellation.cancel(); return Optional.of("generation-one"); }
            @Override protected com.codepilot1c.core.edt.development.SourceReceipt.Pair captureSources(String name,
                    java.util.Set<java.nio.file.Path> excluded, com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws Exception {
                captures.incrementAndGet();
                return com.codepilot1c.core.edt.development.SourceReceipt.capturePair(root, excluded, control);
            }
        };
        assertThrows(java.io.IOException.class, () -> fixture.observeWithSources("ExtensionProject", java.util.Set.of(),
                com.codepilot1c.core.edt.development.SourceReceipt.Control.forToken(cancellation, "cancel-observation")));
        assertEquals(1, captures.get());
    }

    @Test public void nativeCheckpointPreservesLegacyHashesWithOneCaptureAndOneCallback() throws Exception {
        var fixture = checkpointFixture();
        var result = checkpoint(fixture);
        assertEquals(1, fixture.captures);
        assertEquals(1, fixture.callbacks);
        assertEquals(2, fixture.observations);
        assertEquals(true, result.get("source_snapshot_stable"));
        assertEquals(true, result.get("protected_source_snapshot_stable"));
        assertEquals(true, result.get("configuration_synchronized"));
        assertEquals("native_bracketed_single_content_capture", result.get("source_observation_strategy"));
        var metrics = (java.util.List<?>) result.get("source_capture_metrics");
        assertEquals(1, metrics.size());
        assertEquals(7L, ((Number) ((Map<?, ?>) metrics.get(0)).get("read_bytes")).longValue());
        assertEquals(com.codepilot1c.core.edt.development.SourceReceipt.capture(fixture.root), result.get("source_receipt"));
        assertEquals(com.codepilot1c.core.edt.development.SourceReceipt.capture(fixture.root,
                java.util.Set.of(fixture.root.resolve("src/Assigned.bsl"))), result.get("protected_source_receipt"));
    }

    @Test public void sourceChangesDuringTheSecondNativeObservationCannotCertifyTheCheckpoint() throws Exception {
        for (String mutation : java.util.List.of("added", "deleted", "rewritten")) {
            var fixture = checkpointFixture();
            var source = fixture.root.resolve("src/Protected.bsl");
            fixture.duringCallback = () -> {
                switch (mutation) {
                    case "added" -> java.nio.file.Files.writeString(fixture.root.resolve("src/Added.bsl"), "new");
                    case "deleted" -> java.nio.file.Files.delete(source);
                    case "rewritten" -> {
                        var modified = java.nio.file.Files.getLastModifiedTime(source);
                        java.nio.file.Files.writeString(source, "edit");
                        java.nio.file.Files.setLastModifiedTime(source,
                                java.nio.file.attribute.FileTime.fromMillis(modified.toMillis() + 2000));
                    }
                    default -> throw new AssertionError(mutation);
                }
            };
            var result = checkpoint(fixture);
            assertEquals(mutation, false, result.get("source_snapshot_stable"));
            assertEquals(mutation, false, result.get("protected_source_snapshot_stable"));
            assertEquals(false, ((Map<?, ?>) result.get("source_receipt")).get("complete"));
        }
    }

    @Test public void generationDriftBetweenIndividuallyStableNativeSnapshotsIsRejected() throws Exception {
        var fixture = checkpointFixture();
        fixture.duringCallback = () -> fixture.first = fixture.second = Optional.of("generation-two");
        var result = checkpoint(fixture);
        assertEquals(false, result.get("snapshot_stable"));
        assertEquals(false, result.get("configuration_synchronized"));
        assertEquals(false, result.get("source_snapshot_stable"));
        assertEquals("generation-two", result.get("generation_id"));
        assertEquals(true, ((Map<?, ?>) result.get("source_checkpoint_native_before")).get("snapshot_stable"));
    }

    @Test public void everyNativeDeliveryIdentityFieldIsComparedAcrossTheContentCapture() throws Exception {
        for (String field : java.util.List.of("project", "owner", "binding", "configuration_kind", "extension_name",
                "configuration_version", "runtime_version")) {
            var fixture = checkpointFixture();
            var original = fixture.target;
            fixture.duringCallback = () -> fixture.current = switch (field) {
                case "project" -> new Target(EdtExtensionUpdateServiceTest.project("OtherProject", true), original.owner(),
                        original.infobase(), original.extensionName(), original.configurationVersion(), original.runtimeVersion());
                case "owner" -> new Target(original.project(), EdtExtensionUpdateServiceTest.project("OtherParent", true),
                        original.infobase(), original.extensionName(), original.configurationVersion(), original.runtimeVersion());
                case "binding" -> new Target(original.project(), original.owner(), EdtExtensionUpdateServiceTest.infobase("File=other;"),
                        original.extensionName(), original.configurationVersion(), original.runtimeVersion());
                case "configuration_kind" -> new Target(original.project(), original.owner(), original.infobase(),
                        null, original.configurationVersion(), original.runtimeVersion());
                case "extension_name" -> new Target(original.project(), original.owner(), original.infobase(),
                        "OtherExtension", original.configurationVersion(), original.runtimeVersion());
                case "configuration_version" -> new Target(original.project(), original.owner(), original.infobase(),
                        original.extensionName(), "2.0", original.runtimeVersion());
                case "runtime_version" -> new Target(original.project(), original.owner(), original.infobase(),
                        original.extensionName(), original.configurationVersion(), "8.3.28.1000");
                default -> throw new AssertionError(field);
            };
            var result = checkpoint(fixture);
            assertEquals(field, false, result.get("snapshot_stable"));
            assertEquals(field, false, result.get("source_snapshot_stable"));
        }
    }

    @Test public void nativeProjectStateDriftAndUnstableEndpointsCannotCertifyTheSource() throws Exception {
        for (NativeState state : java.util.List.of(new NativeState(false, "EQUAL", false, true, false),
                new NativeState(true, "DIFFERENT", false, true, false), new NativeState(true, "EQUAL", true, true, false),
                new NativeState(true, "EQUAL", false, false, false), new NativeState(true, "LOADING", false, true, true))) {
            var fixture = checkpointFixture();
            fixture.duringCallback = () -> fixture.before = fixture.after = state;
            assertEquals(false, checkpoint(fixture).get("source_snapshot_stable"));
        }
        var unstableBefore = checkpointFixture();
        unstableBefore.second = Optional.of("generation-two");
        assertEquals(false, checkpoint(unstableBefore).get("source_snapshot_stable"));
        var unsynchronizedBefore = checkpointFixture();
        unsynchronizedBefore.before = unsynchronizedBefore.after = new NativeState(true, "EQUAL", true, true, false);
        unsynchronizedBefore.duringCallback = () -> unsynchronizedBefore.before = unsynchronizedBefore.after =
                new NativeState(true, "EQUAL", false, true, false);
        assertEquals(false, checkpoint(unsynchronizedBefore).get("source_snapshot_stable"));
    }

    @Test public void nativeCheckpointCancellationAndExceptionAreSurfaced() throws Exception {
        var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        var cancelled = checkpointFixture();
        cancelled.duringCallback = cancellation::cancel;
        assertThrows(java.io.InterruptedIOException.class, () -> cancelled.observeWithSourceCheckpoint("ExtensionProject",
                java.util.Set.of(), com.codepilot1c.core.edt.development.SourceReceipt.Control.forToken(cancellation, "cancel")));
        assertEquals(1, cancelled.callbacks);
        var failed = checkpointFixture();
        var expected = new java.io.IOException("native observation unavailable");
        failed.duringCallback = () -> { throw expected; };
        assertSame(expected, assertThrows(java.io.IOException.class, () -> checkpoint(failed)));
        assertEquals(1, failed.callbacks);
    }

    @Test public void incompleteContentCaptureCannotClaimAStableNativeSourceCheckpoint() throws Exception {
        var fixture = checkpointFixture();
        java.nio.file.Files.delete(fixture.root.resolve("src/Assigned.bsl"));
        java.nio.file.Files.delete(fixture.root.resolve("src/Protected.bsl"));
        var result = checkpoint(fixture);
        assertEquals(1, fixture.captures);
        assertEquals(0, fixture.callbacks);
        assertEquals(1, fixture.observations);
        assertEquals(false, result.get("source_snapshot_stable"));
        assertEquals(false, result.get("protected_source_snapshot_stable"));
        assertEquals(false, result.get("snapshot_stable"));
        assertEquals(false, ((Map<?, ?>) result.get("source_receipt")).get("complete"));
    }
}

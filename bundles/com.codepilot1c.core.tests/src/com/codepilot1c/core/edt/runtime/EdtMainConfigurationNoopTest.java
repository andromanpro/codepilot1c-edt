/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.runtime;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.Map;
import java.util.function.Predicate;

import org.apache.commons.lang3.tuple.Triple;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseChangesResolutionResult;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IInfobaseSynchronizationFlow.ComputableWithFlow;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IUpdateInfobaseFlow;

public class EdtMainConfigurationNoopTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void pureEmptyDeltaFinishesTheOwnedFlowWithoutEnteringTheNativeBody() throws Exception {
        FlowProbe probe = emptyProbe();

        executeFlow(probe, () -> { }, probe::nativeBody);

        assertEquals(0, probe.nativeCalls);
        assertEquals(1, probe.collections);
        assertEquals(1, probe.finishes);
        assertEquals(0, probe.cancels);
        assertTrue(probe.finished);
        assertTrue(probe.resolution.isFinished());
        assertEquals(InfobaseChangesResolutionResult.NO_CHANGES,
                probe.resolution.getInfobaseChangesResolutionResult());
    }

    @Test public void generationChangedAfterEmptyCollectionRejectsBeforeFinish() throws Exception {
        FlowProbe probe = emptyProbe();
        String[] generation = {"approved"};
        probe.afterCollection = () -> generation[0] = "changed";

        assertThrows(EdtToolException.class, () -> executeFlow(probe,
                () -> EdtMainConfigurationUpdate.requireGeneration("approved", generation[0]), probe::nativeBody));

        assertRejected(probe);
        assertEquals(1, probe.collections);
    }

    @Test public void cancellationAfterEmptyCollectionRejectsBeforeFinish() throws Exception {
        FlowProbe probe = emptyProbe();
        boolean[] cancelled = {false};
        probe.afterCollection = () -> cancelled[0] = true;

        assertThrows(OperationCanceledException.class, () -> executeFlow(probe,
                () -> { if (cancelled[0]) throw new OperationCanceledException(); }, probe::nativeBody));

        assertRejected(probe);
    }

    @Test public void missingBaselineAfterEmptyCollectionRejectsBeforeFinish() throws Exception {
        FlowProbe probe = emptyProbe();
        probe.afterCollection = () -> Files.delete(probe.dump);

        assertThrows(EdtToolException.class, () -> executeFlow(probe,
                () -> { }, probe::nativeBody));

        assertRejected(probe);
    }

    @Test public void changedTargetAfterEmptyCollectionRejectsBeforeFinish() throws Exception {
        FlowProbe probe = emptyProbe();
        boolean[] targetChanged = {false};
        probe.afterCollection = () -> targetChanged[0] = true;

        assertThrows(EdtToolException.class, () -> executeFlow(probe, () -> {
            if (targetChanged[0]) throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "Target changed");
        }, probe::nativeBody));

        assertRejected(probe);
    }

    @Test public void fullReloadRequiredAfterEmptyCollectionRejectsBeforeFinish() throws Exception {
        FlowProbe probe = emptyProbe();
        probe.afterCollection = () -> probe.full = true;

        assertThrows(EdtToolException.class, () -> executeFlow(probe,
                () -> { }, probe::nativeBody));

        assertRejected(probe);
    }

    @Test public void missingSynchronizationInformationRejectsBeforeCollection() throws Exception {
        FlowProbe probe = emptyProbe();
        probe.hasSynchronizationInfo = false;

        assertThrows(EdtToolException.class, () -> executeFlow(probe,
                () -> { }, probe::nativeBody));

        assertRejected(probe);
        assertEquals(0, probe.collections);
    }

    @Test public void removedOnlyDeltaRejectsBeforeEnteringTheNativeBody() throws Exception {
        FlowProbe probe = emptyProbe();
        probe.delta = Triple.of(Set.of(), Set.of(), Set.of("Catalog.Removed"));

        assertThrows(EdtToolException.class, () -> executeFlow(probe,
                () -> { }, probe::nativeBody));

        assertRejected(probe);
    }

    @Test public void malformedDeltaRejectsBeforeEnteringTheNativeBody() throws Exception {
        for (Object delta : new Object[] {null, new Object(), Triple.of(null, Set.of(), Set.of()),
                Triple.of(Set.of(), "unknown", Set.of()), Triple.of(Set.of(), Set.of(), "unknown")}) {
            FlowProbe probe = emptyProbe();
            probe.delta = delta;

            assertThrows(RuntimeException.class, () -> executeFlow(probe,
                    () -> { }, probe::nativeBody));

            assertRejected(probe);
        }
    }

    @Test public void normalDeltaEntersTheNativeBodyOnceAndReadsDeltaAtBothBoundaries() throws Exception {
        FlowProbe probe = emptyProbe();
        Triple<?, ?, ?> delta = Triple.of(Set.of(new Object()), Set.of(new Object()), Set.of("Catalog.Removed"));
        probe.delta = delta;

        executeFlow(probe, () -> { }, probe::nativeBody);

        assertSame(delta, probe.delta);
        assertEquals(1, probe.nativeCalls);
        assertEquals(2, probe.collections);
        assertEquals(1, probe.finishes);
        assertEquals(0, probe.cancels);
    }

    @Test public void nativeReaderStillRejectsAnEmptyDeltaAfterTheInitialNonemptyRead() throws Exception {
        FlowProbe probe = emptyProbe();
        probe.delta = Triple.of(Set.of(new Object()), Set.of(), Set.of());
        probe.afterCollection = () -> {
            if (probe.collections == 2) probe.delta = Triple.of(Set.of(), Set.of(), Set.of());
        };

        assertThrows(EdtToolException.class, () -> executeFlow(probe,
                () -> { }, probe::nativeBody));

        assertEquals(1, probe.nativeCalls);
        assertEquals(2, probe.collections);
        assertEquals(0, probe.finishes);
        assertEquals(1, probe.cancels);
    }

    @Test public void collectionFailureIsPreservedAndCancelsTheOwnedFlow() throws Exception {
        FlowProbe probe = emptyProbe();
        IllegalStateException failure = new IllegalStateException("Native collection failed");
        probe.collectionFailure = failure;

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> executeFlow(probe, () -> { }, probe::nativeBody)));

        assertRejected(probe);
        assertEquals(1, probe.collections);
    }

    @Test public void rawSourceResourceChangesRejectBeforeFinish() throws Exception {
        for (String path : new String[] {"src/CommonModules/Probe/Module.bsl", "DT-INF/PROJECT.PMF",
                ".settings/project.prefs", ".project", "SRC/Configuration/Configuration.mdo"}) {
            for (int group = 0; group < 3; group++) {
                FlowProbe probe = emptyProbe();
                if (group == 0) probe.rawAdded = Map.of(path, new Object());
                if (group == 1) probe.rawUpdated = Map.of(path, new Object());
                if (group == 2) probe.rawRemoved = Set.of(path);

                assertThrows(EdtToolException.class, () -> executeFlow(probe, () -> { }, probe::nativeBody));

                assertRejected(probe);
            }
        }
    }

    @Test public void documentationResourceChangesAllowOwnedNoop() throws Exception {
        FlowProbe probe = emptyProbe();
        probe.rawAdded = Map.of("Code.md", new Object());
        probe.rawUpdated = Map.of("native-output-context.json", new Object(), "src2/Code.md", new Object());
        probe.rawRemoved = Set.of("docs/Old.md", "docs/src");

        executeFlow(probe, () -> { }, probe::nativeBody);

        assertEquals(0, probe.nativeCalls);
        assertEquals(1, probe.finishes);
        assertEquals(0, probe.cancels);
    }

    @Test public void unknownRawResourceGroupsRejectBeforeFinish() throws Exception {
        for (Object[] groups : new Object[][] {{null, Map.of(), Set.of()},
                {Map.of(), Set.of(), Set.of()}, {Map.of(), Map.of(), Map.of()}}) {
            FlowProbe probe = emptyProbe();
            probe.rawAdded = groups[0];
            probe.rawUpdated = groups[1];
            probe.rawRemoved = groups[2];

            assertThrows(EdtToolException.class, () -> executeFlow(probe, () -> { }, probe::nativeBody));

            assertRejected(probe);
        }
    }

    @Test public void unknownOrAmbiguousRawPathsRejectBeforeFinish() throws Exception {
        for (Object path : new Object[] {null, new Object(), "", "../src/Module.bsl", "docs/../Code.md",
                "/Code.md", "C:/project/Code.md", "docs//Code.md", "src./Module.bsl", "src /Module.bsl"}) {
            FlowProbe probe = emptyProbe();
            var paths = new java.util.HashMap<Object, Object>();
            paths.put(path, new Object());
            probe.rawUpdated = paths;

            assertThrows(EdtToolException.class, () -> executeFlow(probe, () -> { }, probe::nativeBody));

            assertRejected(probe);
        }
    }

    @Test public void rawSourceChangedDuringTheFinalIdentityCheckRejectsBeforeFinish() throws Exception {
        FlowProbe probe = emptyProbe();
        probe.rawUpdated = Map.of("Code.md", new Object());
        int[] identityChecks = {0};
        int[] scopeChecks = {0};

        assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> {
            identityChecks[0]++;
            if (identityChecks[0] == 3) {
                assertEquals(1, scopeChecks[0]);
                probe.rawUpdated = Map.of("src/CommonModules/Probe/Module.bsl", new Object());
            }
        }, () -> {
            scopeChecks[0]++;
            EdtMainConfigurationUpdate.requireRawResourcesOutsideSourceScope(
                    probe.rawAdded, probe.rawUpdated, probe.rawRemoved);
        }, probe::nativeBody));

        assertEquals(3, identityChecks[0]);
        assertEquals(2, scopeChecks[0]);
        assertRejected(probe);
    }

    @Test public void allowedRawResourcesAreCheckedTwiceBeforeTheSameFlowFinishes() throws Exception {
        FlowProbe probe = emptyProbe();
        int[] scopeChecks = {0};

        EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> { }, () -> {
            assertEquals(0, probe.finishes);
            scopeChecks[0]++;
            EdtMainConfigurationUpdate.requireRawResourcesOutsideSourceScope(
                    probe.rawAdded, probe.rawUpdated, probe.rawRemoved);
        }, probe::nativeBody);

        assertEquals(2, scopeChecks[0]);
        assertEquals(1, probe.finishes);
        assertEquals(0, probe.nativeCalls);
        assertEquals(0, probe.cancels);
    }

    private static void executeFlow(FlowProbe probe, EdtMainConfigurationUpdate.Check beforeImport,
            EdtMainConfigurationUpdate.UpdateBody body) throws Exception {
        EdtMainConfigurationUpdate.executeFlow(probe.flow, beforeImport,
                () -> EdtMainConfigurationUpdate.requireRawResourcesOutsideSourceScope(
                        probe.rawAdded, probe.rawUpdated, probe.rawRemoved), body);
    }

    private FlowProbe emptyProbe() throws Exception {
        return new FlowProbe(temporary.newFile().toPath());
    }

    private static void assertRejected(FlowProbe probe) {
        assertEquals(0, probe.nativeCalls);
        assertEquals(0, probe.finishes);
        assertEquals(1, probe.cancels);
        assertTrue(probe.finished);
    }

    private static final class FlowProbe {
        final Path dump;
        final IUpdateInfobaseFlow flow;
        Object delta = Triple.of(Set.of(), Set.of(), Set.of());
        Object rawAdded = Map.of(), rawUpdated = Map.of(), rawRemoved = Set.of();
        boolean full, finished;
        boolean hasSynchronizationInfo = true;
        int nativeCalls, collections, finishes, cancels;
        RuntimeException collectionFailure;
        InfobaseSyncResolution resolution;
        EdtMainConfigurationUpdate.Check afterCollection = () -> { };

        FlowProbe(Path dump) throws Exception {
            this.dump = dump.toAbsolutePath();
            Files.writeString(this.dump, "native-baseline");
            flow = (IUpdateInfobaseFlow) Proxy.newProxyInstance(IUpdateInfobaseFlow.class.getClassLoader(),
                    new Class<?>[] {IUpdateInfobaseFlow.class}, (proxy, method, arguments) -> {
                        switch (method.getName()) {
                            case "isFullReloadRequired": return full;
                            case "hasSynchronizationInfo": return hasSynchronizationInfo;
                            case "getCurrentConfigDumpInfoPath": return this.dump;
                            case "isFinished": return finished;
                            case "finish": finished = true; finishes++; return null;
                            case "cancel": finished = true; cancels++; return null;
                            case "collectEdtObjectChanges":
                                collections++;
                                if (collectionFailure != null) throw collectionFailure;
                                afterCollection.run();
                                return delta;
                            case "computeInFlow":
                                var computation = (ComputableWithFlow<?, ?, ?>) arguments[0];
                                resolution = (InfobaseSyncResolution) computation.compute();
                                @SuppressWarnings("unchecked")
                                var predicate = (Predicate<InfobaseSyncResolution>) arguments[1];
                                if (predicate.test(resolution)) ((IUpdateInfobaseFlow) proxy).finish();
                                return resolution;
                            default: throw new AssertionError("Unexpected flow operation " + method.getName());
                        }
                    });
        }

        InfobaseSyncResolution nativeBody(IUpdateInfobaseFlow guarded) {
            nativeCalls++;
            guarded.collectEdtObjectChanges();
            return new InfobaseSyncResolution(true);
        }
    }
}

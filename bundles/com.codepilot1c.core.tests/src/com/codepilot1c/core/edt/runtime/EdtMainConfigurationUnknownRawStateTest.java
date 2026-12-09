/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.runtime;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.function.Predicate;

import org.apache.commons.lang3.tuple.Triple;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IInfobaseSynchronizationFlow.ComputableWithFlow;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IUpdateInfobaseFlow;

public class EdtMainConfigurationUnknownRawStateTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void unknownRawStateCannotAcknowledgeAnEmptyNativeDelta() throws Exception {
        FlowProbe probe = new FlowProbe(temporary.newFile().toPath(), true);

        assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow,
                () -> { }, probe::nativeBody));

        assertEquals(0, probe.nativeCalls);
        assertEquals(0, probe.finishes);
        assertEquals(1, probe.cancels);
    }

    @Test public void nonemptyNativeDeltaKeepsTheExistingBodyWithTheSameApi() throws Exception {
        FlowProbe probe = new FlowProbe(temporary.newFile().toPath(), false);

        EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> { }, probe::nativeBody);

        assertEquals(1, probe.nativeCalls);
        assertEquals(1, probe.finishes);
        assertEquals(0, probe.cancels);
    }

    private static final class FlowProbe {
        final IUpdateInfobaseFlow flow;
        boolean finished;
        int nativeCalls, finishes, cancels;

        FlowProbe(Path dump, boolean empty) throws Exception {
            Files.writeString(dump, "native-baseline");
            Object delta = Triple.of(empty ? Set.of() : Set.of(new Object()), Set.of(), Set.of());
            flow = (IUpdateInfobaseFlow) Proxy.newProxyInstance(IUpdateInfobaseFlow.class.getClassLoader(),
                    new Class<?>[] {IUpdateInfobaseFlow.class}, (proxy, method, arguments) -> {
                        switch (method.getName()) {
                            case "isFullReloadRequired": return false;
                            case "hasSynchronizationInfo": return true;
                            case "getCurrentConfigDumpInfoPath": return dump.toAbsolutePath();
                            case "isFinished": return finished;
                            case "finish": finished = true; finishes++; return null;
                            case "cancel": finished = true; cancels++; return null;
                            case "collectEdtObjectChanges": return delta;
                            case "computeInFlow":
                                var computation = (ComputableWithFlow<?, ?, ?>) arguments[0];
                                Object result = computation.compute();
                                @SuppressWarnings("unchecked")
                                var predicate = (Predicate<Object>) arguments[1];
                                if (predicate.test(result)) ((IUpdateInfobaseFlow) proxy).finish();
                                return result;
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

package com.codepilot1c.core.edt.observability;

import static org.junit.Assert.*;

import java.time.Instant;
import java.util.List;
import java.lang.reflect.Proxy;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.wst.server.core.IServer;
import org.eclipse.wst.server.core.ServerUtil;
import org.junit.Test;

public class StandaloneControlContractTest {
    private static final String SESSION = "3b5ef5ad-4cb3-4625-a3e2-12bfa270fabc";

    @Test
    public void parsesSessionBlocksAndAnExactCredentialPrompt() {
        String prompt = "Authentication in the infobase is required to perform the operation\nUser: Password:\n";
        assertEquals(List.of(SESSION), StandaloneSessionSnapshot.parse(prompt + "session : " + SESSION
                + "\napp-id : 1CV8\n"));
        assertEquals(List.of(), StandaloneSessionSnapshot.parse(prompt));
        assertEquals(List.of(), StandaloneSessionSnapshot.parse(""));
    }

    @Test
    public void malformedOrDuplicatedRowsDoNotBecomeAnEmptySessionList() {
        assertNull(StandaloneSessionSnapshot.parse("Password:"));
        assertNull(StandaloneSessionSnapshot.parse("session : " + SESSION + "\nsession : " + SESSION));
        assertNull(StandaloneSessionSnapshot.parse("session : unfinished"));
    }

    @Test
    public void priorPidOnlyBlocksIfItStillBelongsToTheOriginalProcess() {
        var current = ProcessHandle.current();
        Instant birth = current.info().startInstant().orElseThrow();
        var original = new StandaloneServerHold.State("bound", "observe", "stop", current.pid(),
                birth.toString(), current.pid(), birth.toString());
        var reused = new StandaloneServerHold.State("bound", "observe", "stop", current.pid(),
                birth.toString(), current.pid(), birth.minusSeconds(1).toString());
        assertTrue(original.ownedByCurrentHost());
        assertTrue(original.priorProcessAlive());
        assertFalse(reused.priorProcessAlive());
    }

    @Test
    public void onlyPendingWstJobsForTheSelectedServerCount() {
        var selected = serverRule();
        var other = serverRule();
        Job pending = new Job("Standalone WST job fixture") {
            @Override public boolean belongsTo(Object family) {
                return ServerUtil.SERVER_JOB_FAMILY.equals(family);
            }
            @Override protected IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor) {
                return Status.OK_STATUS;
            }
        };
        pending.setRule((ISchedulingRule) selected);
        pending.schedule(60_000);
        try {
            assertTrue(StandaloneServerControl.nativeWorkPending(selected));
            assertFalse(StandaloneServerControl.nativeWorkPending(other));
        } finally {
            pending.cancel();
        }
        assertFalse(StandaloneServerControl.nativeWorkPending(selected));
    }

    private static IServer serverRule() {
        return (IServer) Proxy.newProxyInstance(IServer.class.getClassLoader(),
                new Class<?>[] {IServer.class, ISchedulingRule.class}, (self, method, args) -> switch (method.getName()) {
                    case "equals", "contains", "isConflicting" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    case "toString" -> "Standalone test server";
                    default -> throw new AssertionError(method);
                });
    }
}

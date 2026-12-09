// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class DirectClientShutdownTest {
    private static final Instant STARTED=Instant.parse("2026-11-15T12:00:00Z");

    @Test public void actualExitDoesNotDependOnTheOnExitFuture()throws Exception {
        AtomicInteger observations=new AtomicInteger();
        var process=process(observations,Optional.of(STARTED),1);
        assertTrue(DirectTestClientService.awaitClientExit(process,STARTED,100));
        assertEquals(2,observations.get());
    }

    @Test public void aDifferentBirthTimeProvesTheOriginalProcessExited()throws Exception {
        var process=process(new AtomicInteger(),Optional.of(STARTED.plusSeconds(1)),Integer.MAX_VALUE);
        assertTrue(DirectTestClientService.awaitClientExit(process,STARTED,100));
    }

    @Test public void aLiveProcessWithUnknownIdentityRemainsUnconfirmed()throws Exception {
        var process=process(new AtomicInteger(),Optional.empty(),Integer.MAX_VALUE);
        assertFalse(DirectTestClientService.awaitClientExit(process,STARTED,0));
    }

    @Test public void aLiveOriginalProcessRemainsUnconfirmedAfterItsBudget()throws Exception {
        var process=process(new AtomicInteger(),Optional.of(STARTED),Integer.MAX_VALUE);
        assertFalse(DirectTestClientService.awaitClientExit(process,STARTED,0));
    }

    @Test public void interruptionPropagatesToTheOperationOwner()throws Exception {
        var process=process(new AtomicInteger(),Optional.of(STARTED),Integer.MAX_VALUE);
        Thread.currentThread().interrupt();
        try{assertThrows(InterruptedException.class,()->DirectTestClientService.awaitClientExit(process,STARTED,100));}
        finally{Thread.interrupted();}
    }

    private static ProcessHandle process(AtomicInteger observations,Optional<Instant> born,int liveObservations){
        var info=(ProcessHandle.Info)Proxy.newProxyInstance(ProcessHandle.Info.class.getClassLoader(),new Class<?>[]{ProcessHandle.Info.class},
                (proxy,method,arguments)->"startInstant".equals(method.getName())?born:Optional.empty());
        return (ProcessHandle)Proxy.newProxyInstance(ProcessHandle.class.getClassLoader(),new Class<?>[]{ProcessHandle.class},
                (proxy,method,arguments)->switch(method.getName()){
                    case "isAlive"->observations.incrementAndGet()<=liveObservations;
                    case "info"->info;
                    case "onExit"->throw new AssertionError("Exit confirmation must observe process identity");
                    default->throw new AssertionError("Unexpected process operation: "+method.getName());
                });
    }
}

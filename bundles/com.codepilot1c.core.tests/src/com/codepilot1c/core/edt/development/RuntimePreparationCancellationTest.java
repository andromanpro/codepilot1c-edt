// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.runtime.agent.CancellationSource;

public class RuntimePreparationCancellationTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();

    @Test public void cancelledQueuedPreparationStartsNoEnvironmentOrClient()throws Exception {
        RuntimePreparationServiceTest fixture=new RuntimePreparationServiceTest();
        RuntimePreparationServiceTest.Fake backend=fixture.new Fake();
        RuntimePreparationService service=new RuntimePreparationService(temporary.newFolder().toPath(),backend);
        CancellationSource cancellation=new CancellationSource();
        cancellation.cancel();
        Map<String,Object> request=fixture.args();
        request.put("engine","testclient");
        String id=(String)service.prepare(request,cancellation).get("preparation_id");
        Map<String,Object> result=done(service,id);
        assertEquals("cancelled",result.get("state"));
        assertEquals(0,backend.starts);
        assertEquals(0,backend.envs);
        var preview=service.cleanupPreview(id);
        assertEquals("cleaned",service.cleanup(id,(String)preview.get("plan_sha256")).get("state"));
    }

    @Test public void cancellationAfterEnvironmentReservationPreventsTheClientStart()throws Exception {
        RuntimePreparationServiceTest fixture=new RuntimePreparationServiceTest();
        CountDownLatch environmentEntered=new CountDownLatch(1),environmentGate=new CountDownLatch(1);
        RuntimePreparationServiceTest.Fake backend=fixture.new Fake() {
            @Override public Map<String,Object> prepareEnvironment(java.util.function.Consumer<String> reserved) {
                Map<String,Object> result=super.prepareEnvironment(reserved);
                environmentEntered.countDown();
                try { if(!environmentGate.await(4,TimeUnit.SECONDS))throw new IllegalStateException("Fixture environment timed out"); }
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
                return result;
            }
        };
        RuntimePreparationService service=new RuntimePreparationService(temporary.newFolder().toPath(),backend);
        CancellationSource cancellation=new CancellationSource();
        Map<String,Object> request=fixture.args();
        request.put("engine","testclient");
        String id=(String)service.prepare(request,cancellation).get("preparation_id");
        assertTrue(environmentEntered.await(3,TimeUnit.SECONDS));
        try {
            cancellation.cancel();
            assertThrows(IllegalStateException.class,()->service.cleanupPreview(id));
        } finally {environmentGate.countDown();}
        assertEquals("cancelled",done(service,id).get("state"));
        assertEquals(0,backend.starts);
        var preview=service.cleanupPreview(id);
        service.cleanup(id,(String)preview.get("plan_sha256"));
        assertEquals(java.util.List.of("python_environment"),backend.cleaned);
    }

    private static Map<String,Object> done(RuntimePreparationService service,String id)throws Exception {
        for(int attempt=0;attempt<500;attempt++) {
            Map<String,Object> status=service.status(id);
            if(Boolean.TRUE.equals(status.get("terminal")))return status;
            Thread.sleep(10);
        }
        throw new AssertionError("Original runtime preparation has not settled");
    }
}

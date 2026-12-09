// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UiRunCancellationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private UiRunServiceTest fixtures;
    private UiRunServiceTest.Fake backend;
    private UiRunService service;

    @Before public void prepare() throws Exception {
        fixtures = new UiRunServiceTest();
        backend = fixtures.new Fake();
        service = new UiRunService(temporary.newFolder().toPath(), backend);
    }

    private Object call(String method, Class<?>[] types, Object... arguments) throws Exception {
        try {
            return UiRunService.class.getMethod(method, types).invoke(service, arguments);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> cancel(String id) throws Exception {
        return (Map<String,Object>) call("cancel", new Class<?>[]{String.class}, id);
    }

    private Map<String,Object> done(String id) throws Exception {
        for (int attempt = 0; attempt < 500; attempt++) {
            Map<String,Object> result = service.status(id);
            if (Boolean.TRUE.equals(result.get("terminal"))) return result;
            Thread.sleep(10);
        }
        throw new AssertionError("Original UI operation has not settled");
    }

    @Test public void cancellationRetainsOwnershipUntilPreparationActuallyFinishes() throws Exception {
        backend.gate = new CountDownLatch(1);
        String id = (String) service.start(fixtures.args()).get("ui_run_id");
        assertTrue(backend.entered.await(3, TimeUnit.SECONDS));
        try {
            Map<String,Object> requested = cancel(id);
            assertEquals(true, requested.get("cancellation_requested"));
            assertEquals(false, requested.get("terminal"));
            assertThrows(IllegalStateException.class, () -> service.cleanupPreview(id));
            assertEquals(0, backend.cleans);
        } finally {
            backend.gate.countDown();
        }
        Map<String,Object> result = done(id);
        assertEquals("cancelled", result.get("state"));
        assertEquals(false, result.get("test_passed"));
        assertEquals(false, result.get("outcome_unknown"));
        assertEquals(true, result.get("cleanup_verified"));
        assertEquals(0, backend.submits);
        assertEquals(1, backend.cleans);
        assertEquals(result.get("state"), cancel(id).get("state"));
    }

    @Test public void cleanedCancellationBeforeDispatchAllowsAnotherAssignment() throws Exception {
        backend.gate = new CountDownLatch(1);
        String id = (String) service.start(fixtures.args()).get("ui_run_id");
        assertTrue(backend.entered.await(3, TimeUnit.SECONDS));
        try { cancel(id); } finally { backend.gate.countDown(); }
        done(id);
        Map<String,Object> next = fixtures.args();
        next.put("idempotency_key", "next");
        assertEquals("completed", done((String) service.start(next).get("ui_run_id")).get("state"));
    }

    @Test public void reviewRequiresCurrentReceiptAndKeepsOriginalUnknownEvidence() throws Exception {
        backend.unknown = true;
        backend.passed = false;
        String id = (String) service.start(fixtures.args()).get("ui_run_id");
        Map<String,Object> result = done(id);
        assertEquals(true, result.get("outcome_unknown"));
        Map<String,Object> next = fixtures.args();
        next.put("idempotency_key", "next");
        assertThrows(IllegalStateException.class, () -> service.start(next));
        @SuppressWarnings("unchecked") Map<String,Object> preview = (Map<String,Object>) call(
                "reviewPreview", new Class<?>[]{String.class}, id);
        Class<?>[] types = {String.class, String.class, String.class};
        assertThrows(IllegalStateException.class, () -> call("review", types, id, "0".repeat(64), "Checked business state"));
        call("review", types, id, preview.get("receipt_sha256"), "Verified and restored the assigned test records");
        assertEquals(true, service.details(id).get("outcome_unknown"));
        assertEquals(true, service.status(id).get("outcome_reviewed"));
        assertEquals(1, backend.submits);
        backend.unknown = false;
        backend.passed = true;
        assertEquals("completed", done((String) service.start(next).get("ui_run_id")).get("state"));
    }

    @Test public void incompleteCleanupCannotBeReviewedAway() throws Exception {
        backend.unknown = true;
        backend.cleanupFails = true;
        String id = (String) service.start(fixtures.args()).get("ui_run_id");
        done(id);
        assertThrows(IllegalStateException.class, () -> call("reviewPreview", new Class<?>[]{String.class}, id));
    }

    @Test public void cancellationAfterDispatchRetainsUnknownBusinessOutcomeAndWaitsForCollection() throws Exception {
        CountDownLatch collectionEntered=new CountDownLatch(1);
        CountDownLatch collectionGate=new CountDownLatch(1);
        UiRunServiceTest.Fake deferred=fixtures.new Fake() {
            @Override public Map<String,Object> collect(String session,String client,Map<String,Object> receipt) {
                collectionEntered.countDown();
                try { if(!collectionGate.await(4,TimeUnit.SECONDS))throw new IllegalStateException("Fixture collection timed out"); }
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
                return super.collect(session,client,receipt);
            }
        };
        service=new UiRunService(temporary.newFolder().toPath(),deferred);
        String id=(String)service.start(fixtures.args()).get("ui_run_id");
        assertTrue(collectionEntered.await(3,TimeUnit.SECONDS));
        try {
            assertEquals(false,cancel(id).get("terminal"));
            assertEquals(0,deferred.cleans);
        } finally {collectionGate.countDown();}
        Map<String,Object> result=done(id);
        assertEquals("cancelled",result.get("state"));
        assertEquals(true,result.get("outcome_unknown"));
        assertEquals(false,result.get("test_passed"));
        assertEquals(true,result.get("cleanup_verified"));
        assertEquals(1,deferred.submits);
        assertTrue(service.details(id).containsKey("details"));
        Map<String,Object> next=fixtures.args();
        next.put("idempotency_key","replacement-after-cancel");
        assertThrows(IllegalStateException.class,()->service.start(next));
    }
}

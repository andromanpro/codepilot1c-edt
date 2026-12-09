package com.codepilot1c.core.edt.infobase;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.core.edt.infobase.NativeUpdateInteraction.CancelOutcome;

public class NativeUpdateCancelAuditTest {
    @Test
    public void cancelledRequestCannotDispatchQueuedSelection() {
        var pressed = new AtomicInteger();
        var decisions = new ArrayList<CancelOutcome>();
        CancellationToken expired = new CancellationToken() {
            @Override public boolean isCancelled() { return true; }
            @Override public Registration onCancel(Runnable action) { return () -> {}; }
        };
        assertThrows(IllegalStateException.class, () -> NativeUpdateInteraction.dispatchCancel(
                expired, pressed::incrementAndGet, () -> true, decisions::add));
        assertEquals(0, pressed.get());
        assertTrue(decisions.isEmpty());
    }

    @Test
    public void failedHandlerKeepsSameQuestionEligibleForRetry() {
        var questionOpen = new AtomicBoolean(true);
        var decisions = new ArrayList<CancelOutcome>();
        assertThrows(IllegalStateException.class, () -> NativeUpdateInteraction.dispatchCancel(
                CancellationToken.none(), () -> { throw new IllegalStateException("handler failed"); },
                questionOpen::get, decisions::add));
        assertEquals(List.of(CancelOutcome.QUESTION_RETAINED), decisions);
        NativeUpdateInteraction.dispatchCancel(CancellationToken.none(), () -> questionOpen.set(false),
                questionOpen::get, decisions::add);
        assertEquals(List.of(CancelOutcome.QUESTION_RETAINED, CancelOutcome.REQUESTED), decisions);
    }

    @Test
    public void normalReturnWithOpenQuestionDoesNotConfirmTheCancel() {
        var decisions = new ArrayList<CancelOutcome>();
        assertThrows(IllegalStateException.class, () -> NativeUpdateInteraction.dispatchCancel(
                CancellationToken.none(), () -> {}, () -> true, decisions::add));
        assertEquals(List.of(CancelOutcome.QUESTION_RETAINED), decisions);
    }
}

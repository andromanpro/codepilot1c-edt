// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.debug;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DebugLaunchReceiptsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void recoveredReceiptSurvivesNewStoreWithoutStartingAgain() throws Exception {
        Path root = temporary.newFolder().toPath();
        var requested = target("ProjectA", "registration-a", 'a');
        AtomicInteger starts = new AtomicInteger();
        DebugLaunchReceipts.Launch launch = () -> {
            starts.incrementAndGet();
            return Map.of("status", "debug_started", "owned_debug_session_id", "original-client");
        };
        var original = new DebugLaunchReceipts(root).execute(requested, "key", launch, ignored -> true);
        var received = new DebugLaunchReceipts(root).execute(requested, "key", launch, ignored -> true);
        assertEquals(original, received);
        assertEquals("original-client", received.get("owned_debug_session_id"));
        assertEquals(1, starts.get());

        assertThrows(IllegalArgumentException.class, () -> new DebugLaunchReceipts(root)
                .execute(target("ProjectA", "registration-changed", 'b'), "key", launch, ignored -> false));
        assertEquals(1, starts.get());
    }

    @Test public void aliasesShareInFlightDatabaseAndUnrelatedDatabaseCanStillStart() throws Exception {
        var journal = new DebugLaunchReceipts(temporary.newFolder().toPath());
        var first = target("ProjectA", "registration-a", 'a');
        var alias = target("ProjectB", "registration-b", 'a');
        var unrelated = target("ProjectC", "registration-c", 'b');
        DebugLaunchReceipts.Launch blocked = () -> { throw new AssertionError("A duplicate client was dispatched"); };
        journal.execute(first, "start", () -> {
            assertThrows(IllegalStateException.class, () -> journal.execute(alias, "alias", blocked, ignored -> false));
            assertEquals("debug_started", journal.execute(unrelated, "third",
                    () -> Map.of("status", "debug_started"), ignored -> true).get("status"));
            return Map.of("status", "debug_started");
        }, ignored -> true);
        assertThrows(IllegalStateException.class, () -> journal.execute(alias, "alias", blocked, ignored -> true));
        assertEquals("debug_started", journal.execute(alias, "alias",
                () -> Map.of("status", "debug_started"), ignored -> false).get("status"));
    }

    @Test public void explicitLookupAndConfirmationUseTheOriginalBinding() throws Exception {
        Path root = temporary.newFolder().toPath();
        var journal = new DebugLaunchReceipts(root);
        var original = target("ProjectA", "registration-a", 'a');
        var current = target("ProjectA", "registration-changed", 'b');
        var receipt = journal.execute(original, "key", () -> Map.of("status", "debug_started"), ignored -> true);
        assertThrows(IllegalArgumentException.class, () -> journal.execute(current, "key",
                () -> { throw new AssertionError("Receipt replayed"); }, ignored -> false));
        assertThrows(IllegalArgumentException.class, () -> journal.lookup("ProjectA", "OtherConfiguration", "key"));
        assertThrows(IllegalStateException.class, () -> journal.confirmStopped("ProjectA", null, "key", () -> false));
        var recovered = new DebugLaunchReceipts(root).lookup("ProjectA", null, "key");
        assertEquals(receipt, recovered);
        assertEquals("registration-a", recovered.get("receipt_base_uuid"));
        var stopped = journal.confirmStopped("ProjectA", "RuntimeClient", "key", () -> true);
        assertEquals(receipt.get("launch_receipt_id"), stopped.get("launch_receipt_id"));
        assertEquals(true, stopped.get("confirmed_stopped"));
    }

    @Test public void unknownOutcomeRequiresQuiescenceAndOriginalKeyNeverReplays() throws Exception {
        Path root = temporary.newFolder().toPath();
        var first = target("ProjectA", "registration-a", 'a');
        var alias = target("ProjectB", "registration-b", 'a');
        var journal = new DebugLaunchReceipts(root);
        assertThrows(IOException.class, () -> journal.execute(first, "start", () -> {
            throw new IOException("Reply lost before settlement");
        }, ignored -> false));

        var recovered = new DebugLaunchReceipts(root);
        DebugLaunchReceipts.Launch blocked = () -> { throw new AssertionError("A duplicate client was dispatched"); };
        var unknown = recovered.execute(first, "start", blocked, ignored -> false);
        assertEquals("outcome_unknown", unknown.get("status"));
        assertThrows(IllegalStateException.class, () -> recovered.execute(alias, "alias", blocked, ignored -> false));
        assertThrows(IllegalStateException.class, () -> recovered.confirmStopped(first, "start", () -> false));
        var stopped = recovered.confirmStopped(first, "start", () -> true);
        assertEquals(unknown.get("launch_receipt_id"), stopped.get("launch_receipt_id"));
        assertEquals(true, stopped.get("confirmed_stopped"));
        assertEquals(stopped, recovered.execute(first, "start", blocked, ignored -> false));
        assertEquals("debug_started", recovered.execute(alias, "alias",
                () -> Map.of("status", "debug_started"), ignored -> false).get("status"));
    }

    private static DebugLaunchReceipts.Target target(String project, String registration, char physicalHash) {
        return new DebugLaunchReceipts.Target(project, "RuntimeClient", registration, String.valueOf(physicalHash).repeat(64));
    }
}

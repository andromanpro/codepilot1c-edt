// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import static org.junit.Assert.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonParser;

public class DeliveryJobReceiptsTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();

    @Test
    public void laterRegistryRecoversOnlyTheNativeOutcomeForTheOriginalId() throws Exception {
        var storage = directory.newFolder().toPath();
        var first = BackgroundJobRegistry.createForTest(new DeliveryJobReceipts(storage));
        String delivered;
        String failed;
        try {
            delivered = first.startJob("edt_update_extension", () -> """
                    {"updated":true,"status":"updated","extension_project":"Extension","engine":"EDT.reloadInfobase",
                     "details":{"infobase_connection":"test-private-connection"}}
                    """);
            failed = first.startJob("edt_update_infobase", () -> { throw new IllegalStateException("test-private-error"); });
            assertEquals(BackgroundJobRegistry.JobState.DONE, first.awaitStatus(delivered, 3000).orElseThrow().getState());
            assertEquals(BackgroundJobRegistry.JobState.FAILED, first.awaitStatus(failed, 3000).orElseThrow().getState());
        } finally {
            first.shutdown();
        }

        var reopened = BackgroundJobRegistry.createForTest(new DeliveryJobReceipts(storage));
        try {
            var original = reopened.awaitStatus(delivered, 0).orElseThrow();
            var result = JsonParser.parseString(original.getResult()).getAsJsonObject();
            assertTrue(result.get("updated").getAsBoolean());
            assertTrue(result.get("recovered_from_receipt").getAsBoolean());
            assertEquals("Extension", result.get("extension_project").getAsString());
            assertFalse(result.has("details"));
            assertFalse(reopened.getStatus(failed).orElseThrow().getError().contains("test-private-error"));
            assertTrue(reopened.getStatus("../another-workspace").isEmpty());
            reopened.setClockForTest(Clock.fixed(Instant.now().plus(Duration.ofHours(2)), ZoneOffset.UTC));
            assertTrue(reopened.awaitStatus(delivered, 0).isEmpty());
        } finally {
            reopened.shutdown();
        }
    }
}

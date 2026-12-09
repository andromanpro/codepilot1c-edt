// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

public class SavedBslValidationTest {
    private static final String EXPECTED = "42".repeat(32);

    @Test public void acceptsOnlyACompletedCheckOfTheSameSavedRevision() throws Exception {
        Fixture fixture = new Fixture();
        var result = fixture.run();
        assertEquals("completed", result.status());
        assertTrue(result.scheduled());
        assertEquals(EXPECTED, result.source_sha256());
        assertEquals(EXPECTED, result.final_sha256());
        assertEquals(2, fixture.reads);
    }

    @Test public void refusesAnUnexpectedStartingHashWithoutScheduling() throws Exception {
        Fixture fixture = new Fixture();
        fixture.current = new SavedBslValidation.Revision("32".repeat(32), 10, 20);
        var result = fixture.run();
        assertEquals("stale_source", result.status());
        assertFalse(result.scheduled());
        assertEquals(0, fixture.schedules);
        assertEquals(1, fixture.reads);
    }

    @Test public void rejectsAFileRewrittenWithTheSameBytesWhileChecksWereRunning() throws Exception {
        Fixture fixture = new Fixture();
        fixture.afterWait = new SavedBslValidation.Revision(EXPECTED, 11, 21);
        var result = fixture.run();
        assertEquals("source_changed", result.status());
        assertTrue(result.scheduled());
        assertEquals(EXPECTED, result.final_sha256());
    }

    @Test public void reportsTimeoutAfterSchedulingWithoutClaimingFinalState() throws Exception {
        Fixture fixture = new Fixture();
        fixture.finished = false;
        var result = fixture.run();
        assertEquals("timed_out", result.status());
        assertTrue(result.scheduled());
        assertEquals(1, fixture.reads);
        assertNull(result.final_sha256());
    }

    @Test public void checkedWriteSeparatesAShiftedErrorFromANewIdenticalError() {
        byte[] before = "Procedure P()\r\nMissing();\r\nEndProcedure\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] after = "// comment\nProcedure P()\nMissing();\nEndProcedure\nMissing();\n"
                .getBytes(StandardCharsets.UTF_8);
        var previous = new EdtChangeSetService.BslError(2, "marker", "rule", "Not found");
        var shifted = new EdtChangeSetService.BslError(3, "marker", "rule", "Not found");
        var added = new EdtChangeSetService.BslError(5, "marker", "rule", "Not found");
        assertTrue(EdtChangeSetService.addedErrors(before, after, List.of(previous), List.of(shifted)).isEmpty());
        assertEquals(List.of(added), EdtChangeSetService.addedErrors(before, after,
                List.of(previous), List.of(shifted, added)));
    }

    @Test public void checkedWriteCountsRepeatedMarkersAndKeepsMarkerSourcesDistinct() {
        byte[] bytes = "Missing();\n".getBytes(StandardCharsets.UTF_8);
        var previous = new EdtChangeSetService.BslError(1, "marker", "rule1", "Not found");
        var otherRule = new EdtChangeSetService.BslError(1, "marker", "rule2", "Not found");
        assertEquals(List.of(previous, otherRule), EdtChangeSetService.addedErrors(bytes, bytes,
                List.of(previous), List.of(previous, previous, otherRule)));
    }

    @Test public void checkedWriteMatchesAnOldMarkerAcrossASmallEditInALongModule() {
        String oldText = "// existing\n".repeat(5000) + "Missing();\n";
        byte[] before = oldText.getBytes(StandardCharsets.UTF_8);
        byte[] after = ("// added line\n" + oldText).getBytes(StandardCharsets.UTF_8);
        var previous = new EdtChangeSetService.BslError(5001, "marker", "rule", "Not found");
        var shifted = new EdtChangeSetService.BslError(5002, "marker", "rule", "Not found");
        assertTrue(EdtChangeSetService.addedErrors(before, after, List.of(previous), List.of(shifted)).isEmpty());
    }

    private static final class Fixture implements SavedBslValidation.Target {
        private SavedBslValidation.Revision current = new SavedBslValidation.Revision(EXPECTED, 10, 20);
        private SavedBslValidation.Revision afterWait = current;
        private boolean finished = true;
        private int reads;
        private int schedules;

        SavedBslValidation.Result run() throws Exception {
            return SavedBslValidation.verify("Probe", "src/Module.bsl", EXPECTED, 5000, System.nanoTime(), this);
        }

        @Override
        public SavedBslValidation.Revision capture(long deadline) {
            reads++;
            return current;
        }

        @Override
        public void schedule(long deadline) {
            schedules++;
        }

        @Override
        public boolean await(long waitMs) {
            current = afterWait;
            return finished;
        }
    }
}

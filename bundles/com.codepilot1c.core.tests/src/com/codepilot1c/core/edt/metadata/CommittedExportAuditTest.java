package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.*;
import org.junit.Test;

public class CommittedExportAuditTest {
    @Test
    public void committedModelReportsSuccessfulPendingAndFailedExport() {
        var completed = EdtMetadataService.reportCommittedExport(() -> true);
        var pending = EdtMetadataService.reportCommittedExport(() -> false);
        var failed = EdtMetadataService.reportCommittedExport(() -> { throw new IllegalStateException("synthetic export refusal"); });
        assertTrue(completed.modelCommitted());
        assertTrue(pending.modelCommitted());
        assertTrue(failed.modelCommitted());
        assertEquals("completed", completed.state());
        assertEquals("pending", pending.state());
        assertEquals("failed", failed.state());
        assertEquals("synthetic export refusal", failed.error());
        assertTrue(failed.nextAction().contains("only the source export"));
    }
}

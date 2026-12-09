package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SourceReceiptDefaultMetricsFailureTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void globalLoggingFailurePreservesSuccessAndPrimaryCancellation() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "synthetic");
        var pair = SourceReceipt.capturePair(root, Set.of(), SourceReceipt.Control.none("logging-failure"));
        assertEquals(true, pair.full().get("complete"));
        var cancelled = new SourceReceipt.Control(() -> true, Long.MAX_VALUE, "cancelled");
        IOException failure = assertThrows(IOException.class, () -> SourceReceipt.capturePair(root, Set.of(), cancelled));
        assertEquals("source_capture_cancelled", failure.getMessage());
        assertEquals(true, SourceReceiptMetricsSink.status().get("enabled"));
        assertEquals("incomplete", SourceReceiptMetricsSink.status().get("status"));
        assertEquals(2L, SourceReceiptMetricsSink.status().get("events_seen"));
        assertEquals(0L, SourceReceiptMetricsSink.status().get("events_written"));
        assertEquals(2L, SourceReceiptMetricsSink.status().get("events_dropped"));
    }
}

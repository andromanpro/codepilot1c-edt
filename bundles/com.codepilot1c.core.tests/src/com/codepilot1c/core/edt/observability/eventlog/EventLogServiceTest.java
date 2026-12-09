package com.codepilot1c.core.edt.observability.eventlog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EventLogServiceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void filtersAndPagesNewestFirstIncludingTheFirstRecordOnExactBoundary() throws Exception {
        Path base = createLog();
        Path log = base.resolve("1Cv8Log");
        Files.writeString(log.resolve("20261124000000.lgp"), partition(
                row(20261124100000L, "E", "first"),
                row(20261124100100L, "I", "skip"),
                row(20261124100200L, "E", "last")));
        // This partition name does not delimit its actual last day.
        Files.writeString(log.resolve("20261123000000.lgp"), partition(row(20261124093000L, "E", "previous")));
        var q = new EventLogService.Query();
        q.sinceRaw = 20261124100000L;
        q.severities = Set.of("Error");
        q.eventContains = "fixtureevent";
        q.limit = 1;
        var first = new EventLogService().query(base, q);
        assertEquals(List.of("last"), first.records.stream().map(record -> record.comment).toList());
        assertTrue(first.hasMore);
        q.offset = 1;
        var second = new EventLogService().query(base, q);
        assertEquals(List.of("first"), second.records.stream().map(record -> record.comment).toList());
        assertFalse(second.hasMore);
    }

    @Test
    public void tornTailKeepsCompleteRecordsAndIsReported() throws Exception {
        Path base = createLog();
        Files.writeString(base.resolve("1Cv8Log/20261124000000.lgp"),
                partition(row(20261124100000L, "E", "last complete")) + "\n{20261124100900,N,");
        var result = new EventLogService().query(base, new EventLogService.Query());
        assertEquals(1, result.records.size());
        assertTrue(result.partialTail);
        assertEquals(20261124100000L, result.latestDecodedRaw);
    }

    @Test
    public void emptyFilteredPageStillReportsDecodedCoverageAndUndecodableEntries() throws Exception {
        Path base = createLog();
        Files.writeString(base.resolve("1Cv8Log/20261124000000.lgp"), partition(
                row(20261124100000L, "I", "healthy record"), "{20261124100100,N,0}"));
        var q = new EventLogService.Query();
        q.severities = Set.of("Error");
        var result = new EventLogService().query(base, q);
        assertTrue(result.records.isEmpty());
        assertEquals(2, result.scanned);
        assertEquals(1, result.skippedUndecodable);
        assertEquals(20261124100000L, result.latestDecodedRaw);
    }

    @Test
    public void cappedPartitionReportsIncompleteWithoutPresentingItsOldPrefixAsNewest() throws Exception {
        Path base = createLog();
        Files.writeString(base.resolve("1Cv8Log/20261124000000.lgp"),
                partition(row(20261124100000L, "E", "first"), row(20261124100100L, "E", "last")));
        var result = new EventLogService(1).query(base, new EventLogService.Query());
        assertTrue(result.scanCapHit);
        assertTrue(result.records.isEmpty());
    }

    @Test
    public void sqliteAndOversizedOffsetsFailExplicitly() throws Exception {
        Path base = createLog();
        Files.createFile(base.resolve("1Cv8Log/1Cv8.lgd"));
        var service = new EventLogService();
        assertThrows(UnsupportedOperationException.class, () -> service.query(base, new EventLogService.Query()));
        var q = new EventLogService.Query();
        q.offset = Integer.MAX_VALUE;
        assertThrows(IllegalArgumentException.class, () -> service.query(base, q));
    }

    private Path createLog() throws Exception {
        Path base = temporary.newFolder().toPath();
        Path log = Files.createDirectory(base.resolve("1Cv8Log"));
        Files.writeString(log.resolve("1Cv8.lgf"), "1CV8LOG(ver 2.0)\n{4,\"FixtureEvent\",1}");
        return base;
    }

    private static String partition(String... rows) {
        return "1CV8LOG(ver 2.0)\n00000000-0000-0000-0000-000000000000\n" + String.join(",\n", rows);
    }

    private static String row(long timestamp, String severity, String comment) {
        return "{" + timestamp + ",N,{0,0},0,0,0,0,1," + severity + ",\"" + comment
                + "\",0,{S,\"\"},\"\",0,0,0,0}";
    }
}

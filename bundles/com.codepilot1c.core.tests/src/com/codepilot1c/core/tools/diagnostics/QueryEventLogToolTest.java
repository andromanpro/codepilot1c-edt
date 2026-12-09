package com.codepilot1c.core.tools.diagnostics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseReferences;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.observability.eventlog.EventLogService;

public class QueryEventLogToolTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void legacyDirectoryOnlyAssertsTheSelectedTarget() throws Exception {
        var base = createBase(temporary.newFolder().toPath());
        Path unrelated = temporary.newFolder().toPath();
        var tool = new QueryEventLogTool(new EventLogService(), (p, uuid) -> base);
        var mismatch = tool.execute(Map.of(
                "project", "Fixture", "log_dir", unrelated.toString())).join();
        assertFalse(mismatch.isSuccess());
        assertTrue(mismatch.getErrorMessage().contains("LOG_DIR_MISMATCH"));
    }

    @Test
    public void baseSwitchDuringReadDoesNotReturnOldRecords() throws Exception {
        var first = createBase(temporary.newFolder().toPath());
        var second = createBase(temporary.newFolder().toPath());
        AtomicInteger calls = new AtomicInteger();
        var tool = new QueryEventLogTool(new EventLogService(), (p, uuid) ->
                calls.getAndIncrement() == 0 ? first : second);
        var result = tool.execute(Map.of("project", "Fixture")).join();
        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("EVENT_LOG_TARGET_CHANGED"));
        assertEquals(2, calls.get());
    }

    @Test
    public void standaloneJournalUsesOnlyTheBoundServerDirectory() throws Exception {
        Path server = temporary.newFolder().toPath();
        Path log = Files.createDirectory(server.resolve("log-data"));
        Files.writeString(log.resolve("1Cv8.lgf"), "1CV8LOG(ver 2.0)\n{4,\"FixtureEvent\",1}");
        UUID base = UUID.randomUUID();
        var tool = new QueryEventLogTool(new EventLogService(), (p, uuid) -> {
            throw new AssertionError("Standalone application must not use the direct association");
        }, (p, app) -> {
            assertEquals("ServerApplication.fixture", app);
            return new QueryEventLogTool.StandaloneJournal(base, server, "a".repeat(64));
        });
        var result = tool.execute(Map.of("project", "Fixture", "application_id", "ServerApplication.fixture",
                "base_uuid", base.toString(), "log_dir", log.toString())).join();
        assertTrue(result.getErrorMessage(), result.isSuccess());
        assertEquals(log.toString(), result.getStructuredData().get("log_dir").getAsString());
        assertEquals("a".repeat(64), result.getStructuredData().get("target_binding_sha256").getAsString());
        var wrongBase = tool.execute(Map.of("project", "Fixture", "application_id", "ServerApplication.fixture",
                "base_uuid", UUID.randomUUID().toString())).join();
        assertTrue(wrongBase.getErrorMessage().contains("EVENT_LOG_BASE_MISMATCH"));
        var wrongPath = tool.execute(Map.of("project", "Fixture", "application_id", "ServerApplication.fixture",
                "base_uuid", base.toString(), "log_dir", server.resolve("1Cv8Log").toString())).join();
        assertTrue(wrongPath.getErrorMessage().contains("LOG_DIR_MISMATCH"));
    }

    @Test
    public void standaloneRebindingDoesNotReturnPreviousJournal() throws Exception {
        Path server = temporary.newFolder().toPath();
        Path log = Files.createDirectory(server.resolve("log-data"));
        Files.writeString(log.resolve("1Cv8.lgf"), "1CV8LOG(ver 2.0)\n{4,\"FixtureEvent\",1}");
        UUID base = UUID.randomUUID();
        AtomicInteger reads = new AtomicInteger();
        var tool = new QueryEventLogTool(new EventLogService(), (p, uuid) -> null, (p, app) ->
                new QueryEventLogTool.StandaloneJournal(base, server, reads.getAndIncrement() == 0 ? "old" : "new"));
        var changed = tool.execute(Map.of("project", "Fixture", "application_id", "ServerApplication.fixture")).join();
        assertTrue(changed.getErrorMessage().contains("EVENT_LOG_TARGET_CHANGED"));
        assertEquals(2, reads.get());
    }

    @Test
    public void malformedDateDoesNotBecomeUnboundedQuery() {
        assertThrows(IllegalArgumentException.class, () -> QueryEventLogTool.parseMoment("yesterday"));
        assertThrows(IllegalArgumentException.class, () -> QueryEventLogTool.parseMoment("2026-02-30T00:00:00"));
        assertEquals(20261124111213L, QueryEventLogTool.parseMoment("2026-11-24T11:12:13"));
    }

    @Test
    public void continuationNeverExceedsTheSupportedOffset() {
        var query = new EventLogService.Query();
        query.offset = EventLogService.MAX_OFFSET - 1;
        var result = new EventLogService.Result();
        result.hasMore = true;
        result.records.add(new com.codepilot1c.core.edt.observability.eventlog.EventLogRecord());
        var available = QueryEventLogTool.response(query, result);
        assertTrue(available.get("has_more").getAsBoolean());
        assertEquals(EventLogService.MAX_OFFSET, available.get("next_offset").getAsInt());

        query.offset++;
        var capped = QueryEventLogTool.response(query, result);
        assertFalse(capped.get("has_more").getAsBoolean());
        assertTrue(capped.get("pagination_limit_hit").getAsBoolean());
        assertFalse(capped.has("next_offset"));
        assertTrue(capped.has("pagination_hint"));
    }

    private static InfobaseReference createBase(Path path) throws Exception {
        Path log = Files.createDirectory(path.resolve("1Cv8Log"));
        Files.writeString(log.resolve("1Cv8.lgf"), "1CV8LOG(ver 2.0)\n{4,\"FixtureEvent\",1}");
        var reference = InfobaseReferences.newFileInfobaseReference(path.toString());
        reference.setUuid(UUID.randomUUID());
        return reference;
    }
}

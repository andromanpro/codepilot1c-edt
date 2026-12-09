package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class WarmV1MetricsRegressionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void warmChangedFencePublishesOneIncompleteEvent() throws Exception {
        verify(false);
    }

    @Test public void warmUnavailableFencePublishesOneIncompleteEvent() throws Exception {
        verify(true);
    }

    private void verify(boolean unavailable) throws Exception {
        Path root = temporary.getRoot().toPath().toRealPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "AAAA");
        var version = new AtomicLong(1);
        VerifiedSourceCheckpoint.Observer stable = (path, control) -> new VerifiedSourceCheckpoint.Observation(path,
                Map.of("src/A.bsl", new WindowsSourceFileState.State(1, 1, 4, 100, version.get(), 1)),
                Map.of("src/A.bsl", "native"));
        var entry = new VerifiedSourceCheckpoint.Entry();
        entry.capture(root, Set.of(), SourceReceipt.Control.none("prime"), () -> { }, stable);
        var calls = new AtomicInteger();
        var events = new ArrayList<Map<String, Object>>();
        var pair = entry.capture(root, Set.of(), new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "warm", events::add),
                () -> { if (!unavailable) version.incrementAndGet(); }, (path, control) -> {
                    if (calls.incrementAndGet() == 2 && unavailable) throw new IOException("closing unavailable");
                    return stable.read(path, control);
                });
        assertEquals(false, pair.full().get("complete"));
        assertEquals("One final warm checkpoint event is required", 1, events.size());
        assertEquals("incomplete", events.get(0).get("status"));
        assertEquals(0L, events.get(0).get("read_bytes"));
        assertNotNull(events.get(0).get("operation_id"));
    }
}

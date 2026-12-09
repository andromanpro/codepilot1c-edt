package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SourceReceiptDefaultMetricsEnabledTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path project() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "synthetic");
        return root;
    }

    @Test public void defaultConstructorsAndTransformsPublishExactlyOnceEach() throws Exception {
        assertEquals(true, SourceReceiptMetricsSink.status().get("enabled"));
        long before = ((Number) SourceReceiptMetricsSink.status().get("events_written")).longValue();
        var first = SourceReceipt.Control.none("default-fixture");
        var source = new com.codepilot1c.runtime.agent.CancellationSource();
        var second = SourceReceipt.Control.forToken(source, "token-fixture").bounded(120000)
                .withPurpose("transformed-fixture").withCancellation(() -> false).withToken(source);
        assertSame(first.observer(), second.observer());
        Path project = project();
        assertEquals(SourceReceipt.capturePair(project, Set.of(), first).full(), SourceReceipt.capturePair(project, Set.of(), second).full());
        assertEquals(before + 2, SourceReceiptMetricsSink.status().get("events_written"));
        Path file = Path.of(System.getProperty(SourceReceiptMetricsSink.PROPERTY));
        List<String> lines = Files.readAllLines(file);
        assertEquals(before + 2, lines.size());
        for (String line : lines) {
            var event = JsonParser.parseString(line).getAsJsonObject();
            assertTrue(event.get("jvm_pid").getAsLong() > 0);
            assertTrue(event.get("thread_id").getAsLong() > 0);
            assertTrue(event.has("calling_thread_cpu_ns"));
        }
    }

    @Test public void explicitCallbacksKeepIdentityLegacyShapeAndTheirOwnOutput() throws Exception {
        long before = ((Number) SourceReceiptMetricsSink.status().get("events_written")).longValue();
        List<Map<String, Object>> events = new ArrayList<>();
        Consumer<Map<String, Object>> callback = events::add;
        var control = new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "explicit", callback);
        assertSame(callback, control.observer());
        SourceReceipt.capturePair(project(), Set.of(), control);
        assertEquals(1, events.size());
        assertFalse(events.get(0).containsKey("calling_thread_cpu_ns"));
        assertEquals(before, SourceReceiptMetricsSink.status().get("events_written"));
        AtomicInteger calls = new AtomicInteger();
        RuntimeException expected = new IllegalStateException("explicit callback failure");
        Consumer<Map<String, Object>> throwing = metrics -> { calls.incrementAndGet(); throw expected; };
        var five = new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "five", throwing, ignored -> () -> { });
        assertSame(throwing, five.observer());
        assertSame(expected, assertThrows(IllegalStateException.class, () -> SourceReceipt.capturePair(project(), Set.of(), five)));
        assertEquals(1, calls.get());
        assertEquals(before, SourceReceiptMetricsSink.status().get("events_written"));
    }
}

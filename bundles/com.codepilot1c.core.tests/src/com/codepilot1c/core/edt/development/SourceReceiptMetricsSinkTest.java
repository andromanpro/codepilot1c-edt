package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SourceReceiptMetricsSinkTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path project() throws IOException {
        Path root = temporary.newFolder().toPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/Assigned.bsl"), "SECRET_PAYLOAD\u0000\u0414\u0430\u043d\u043d\u044b\u0435");
        Files.writeString(root.resolve("src/Protected.bsl"), "protected");
        return root;
    }

    private SourceReceipt.Pair capture(Path project, Consumer<Map<String, Object>> observer) throws Exception {
        return SourceReceipt.capturePair(project, Set.of(project.resolve("src/Assigned.bsl")),
                new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "fixture-capture", observer));
    }

    private List<JsonObject> events(Path file) throws IOException {
        List<JsonObject> result = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) result.add(JsonParser.parseString(line).getAsJsonObject());
        return result;
    }

    @Test public void disabledDefaultAndExplicitCallbacksKeepTheLegacyReceiptAndMetrics() throws Exception {
        assertEquals(false, SourceReceiptMetricsSink.status().get("enabled"));
        Path project = project();
        List<Map<String, Object>> observed = new ArrayList<>();
        var pair = capture(project, observed::add);
        assertEquals(1, observed.size());
        assertEquals(pair.metrics().keySet(), observed.get(0).keySet());
        assertFalse(pair.metrics().containsKey("calling_thread_cpu_ns"));
        assertFalse(pair.metrics().containsKey("jvm_pid"));
        assertEquals(true, pair.full().get("complete"));
        assertEquals(0L, SourceReceiptMetricsSink.status().get("events_written"));
    }

    @Test public void enabledSinkWritesNumericEventAndExactReceiptHashes() throws Exception {
        Path project = project();
        var baseline = capture(project, ignored -> { });
        Path file = temporary.getRoot().toPath().resolve("metrics.ndjson");
        AtomicLong cpu = new AtomicLong(100);
        var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> cpu.getAndAdd(10));
        var pair = capture(project, sink);
        assertEquals(baseline.full(), pair.full());
        assertEquals(baseline.protectedReceipt(), pair.protectedReceipt());
        assertEquals(baseline.metrics().keySet(), pair.metrics().keySet());
        JsonObject event = events(file).get(0);
        assertEquals(1, event.get("schema_version").getAsInt());
        assertEquals("fixture-capture", event.get("purpose").getAsString());
        assertEquals(10, event.get("calling_thread_cpu_ns").getAsLong());
        assertEquals(pair.metrics().get("operation_id"), event.get("operation_id").getAsString());
        assertEquals(1L, sink.status().get("events_seen"));
        assertEquals(1L, sink.status().get("events_written"));
        assertEquals(0L, sink.status().get("events_dropped"));
        assertFalse(Files.readString(file).contains("SECRET_PAYLOAD"));
        assertFalse(Files.readString(file).contains(project.toString()));
    }

    @Test public void indexedFormatAndPhaseTimesSurviveTheSafeEventWhitelist() throws Exception {
        Map<String, Object> metrics = new LinkedHashMap<>(capture(project(), ignored -> { }).metrics());
        metrics.put("format", SourceIdentity.MANIFEST);
        metrics.put("strategy", "manifest_incremental");
        metrics.put("fallback_reason", "IOException");
        metrics.put("read_scope", "SECRET_PAYLOAD");
        metrics.put("wall_scope", "SECRET_PAYLOAD");
        List<String> phases = List.of("lock_wait_ms", "metadata_before_ms", "metadata_after_ms", "native_callback_ms", "manifest_ms");
        for (String phase : phases) metrics.put(phase, 0.125);
        metrics.put("content_passes", 2L);
        Path file = temporary.getRoot().toPath().resolve("indexed.ndjson");
        new SourceReceiptMetricsSink.Sink(file.toString(), () -> -1L).accept(metrics);
        JsonObject event = events(file).get(0);
        assertTrue("The indexed format must survive persistence", event.has("format"));
        assertEquals(SourceIdentity.MANIFEST, event.get("format").getAsString());
        for (String phase : phases) assertEquals(0.125, event.get(phase).getAsDouble(), 0.0);
        assertEquals(2, event.get("content_passes").getAsLong());
        assertEquals("IOException", event.get("fallback_reason").getAsString());
        assertTrue(event.get("wall_scope").getAsString().contains("indexed checkpoint"));
        assertFalse(Files.readString(file).contains("SECRET_PAYLOAD"));
    }

    @Test public void unavailableAndThrowingCpuClocksProduceExplicitJsonNull() throws Exception {
        for (boolean throwing : List.of(false, true)) {
            Path file = temporary.getRoot().toPath().resolve("cpu-" + throwing + ".ndjson");
            var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> {
                if (throwing) throw new UnsupportedOperationException("cpu unavailable");
                return -1L;
            });
            capture(project(), sink);
            assertTrue(events(file).get(0).get("calling_thread_cpu_ns").isJsonNull());
            assertNull(sink.status().get("error_type"));
            assertEquals("active", sink.status().get("status"));
        }
    }

    @Test public void destinationFailurePreservesSuccessfulCaptureAndReportsGap() throws Exception {
        Path file = temporary.getRoot().toPath().resolve("missing/metrics.ndjson");
        var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> -1L);
        assertEquals(true, capture(project(), sink).full().get("complete"));
        assertEquals("incomplete", sink.status().get("status"));
        assertEquals(1L, sink.status().get("events_seen"));
        assertEquals(0L, sink.status().get("events_written"));
        assertEquals(1L, sink.status().get("events_dropped"));
        assertFalse(Files.exists(file));
    }

    @Test public void existingFileIsPreservedAndFurtherCallsKeepCoverageIncomplete() throws Exception {
        Path file = temporary.newFile().toPath();
        Files.writeString(file, "existing");
        var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> -1L);
        Path project = project();
        capture(project, sink);
        capture(project, sink);
        assertEquals("existing", Files.readString(file));
        assertEquals(2L, sink.status().get("events_dropped"));
        assertEquals(0L, sink.status().get("events_written"));
    }

    @Test public void changedDestinationAfterFirstAppendIsDetected() throws Exception {
        Path file = temporary.getRoot().toPath().resolve("changed.ndjson");
        var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> -1L);
        Path project = project();
        capture(project, sink);
        Files.writeString(file, "");
        capture(project, sink);
        assertEquals("", Files.readString(file));
        assertEquals("incomplete", sink.status().get("status"));
        assertEquals(1L, sink.status().get("events_written"));
        assertEquals(1L, sink.status().get("events_dropped"));
    }

    @Test public void cancellationPublishesFailureAndLoggingFailureKeepsOriginalException() throws Exception {
        for (boolean broken : List.of(false, true)) {
            Path file = temporary.getRoot().toPath().resolve(broken ? "missing/cancel.ndjson" : "cancel.ndjson");
            var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> -1L);
            var control = new SourceReceipt.Control(() -> true, Long.MAX_VALUE, "cancel-fixture", sink);
            IOException failure = assertThrows(IOException.class, () -> SourceReceipt.capturePair(project(), Set.of(), control));
            assertEquals("source_capture_cancelled", failure.getMessage());
            if (broken) assertEquals(1L, sink.status().get("events_dropped"));
            else {
                assertEquals("failed", events(file).get(0).get("status").getAsString());
                assertEquals(0, events(file).get(0).get("read_bytes").getAsLong());
            }
        }
    }

    @Test public void explicitObserverIdentityInvocationAndExceptionStayExact() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        RuntimeException expected = new IllegalStateException("original explicit observer");
        Consumer<Map<String, Object>> observer = metrics -> { calls.incrementAndGet(); throw expected; };
        var control = new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "explicit", observer);
        var transformed = control.withPurpose("transformed").bounded(120000).withCancellation(() -> false)
                .withToken(com.codepilot1c.runtime.agent.CancellationToken.none());
        assertSame(observer, transformed.observer());
        assertSame(expected, assertThrows(IllegalStateException.class, () -> SourceReceipt.capturePair(project(), Set.of(), transformed)));
        assertEquals(1, calls.get());
        Consumer<Map<String, Object>> other = ignored -> { };
        var explicitFive = new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "five", other, ignored -> () -> { });
        assertSame(other, explicitFive.withPurpose("five-transformed").observer());
    }

    @Test public void explicitObserverExceptionOnAFailedCaptureKeepsItsPreviousPrecedence() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        RuntimeException expected = new IllegalStateException("original explicit observer failure");
        Consumer<Map<String, Object>> observer = metrics -> { calls.incrementAndGet(); throw expected; };
        var control = new SourceReceipt.Control(() -> true, Long.MAX_VALUE, "explicit-failed", observer);
        assertSame(expected, assertThrows(IllegalStateException.class, () -> SourceReceipt.capturePair(project(), Set.of(), control)));
        assertEquals(1, calls.get());
    }

    @Test public void partialCancelledReadPublishesItsActualCounters() throws Exception {
        Path project = project();
        Path large = project.resolve("src/Large.bin");
        try (var file = new java.io.RandomAccessFile(large.toFile(), "rw")) { file.setLength(4L * 1024 * 1024); }
        Path output = temporary.getRoot().toPath().resolve("partial.ndjson");
        var sink = new SourceReceiptMetricsSink.Sink(output.toString(), () -> -1L);
        AtomicInteger polls = new AtomicInteger();
        var control = new SourceReceipt.Control(() -> polls.incrementAndGet() > 40, Long.MAX_VALUE, "partial", sink);
        assertThrows(IOException.class, () -> SourceReceipt.capturePair(project, Set.of(), control));
        JsonObject event = events(output).get(0);
        assertEquals("failed", event.get("status").getAsString());
        assertTrue(event.get("read_bytes").getAsLong() > 0);
        assertTrue(event.get("read_bytes").getAsLong() < Files.size(large));
        assertEquals(1L, sink.status().get("events_written"));
    }

    @Test public void failedMetricsDestinationKeepsTheOriginalFilesystemException() throws Exception {
        Path missingProject = temporary.getRoot().toPath().resolve("absent-project");
        Path missingOutput = temporary.getRoot().toPath().resolve("absent-output/metrics.ndjson");
        var sink = new SourceReceiptMetricsSink.Sink(missingOutput.toString(), () -> -1L);
        var control = new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "missing-source", sink);
        var failure = assertThrows(java.nio.file.NoSuchFileException.class,
                () -> SourceReceipt.capturePair(missingProject, Set.of(), control));
        assertEquals(missingProject.toString(), failure.getFile());
        assertEquals(1L, sink.status().get("events_dropped"));
        assertFalse(Files.exists(missingOutput));
    }

    @Test public void concurrentCapturesAppendWholeUniqueEvents() throws Exception {
        Path file = temporary.getRoot().toPath().resolve("concurrent.ndjson");
        var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> -1L);
        Path project = project();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> capture(project, sink));
            var second = executor.submit(() -> capture(project, sink));
            assertEquals(first.get().full(), second.get().full());
        } finally { executor.shutdownNow(); }
        var records = events(file);
        assertEquals(2, records.size());
        assertEquals(2, new HashSet<>(records.stream().map(value -> value.get("operation_id").getAsString()).toList()).size());
        assertEquals(2L, sink.status().get("events_written"));
    }

    @Test public void whitelistDropsUnknownPayloadAndBudgetFields() throws Exception {
        Map<String, Object> metrics = new LinkedHashMap<>(capture(project(), ignored -> { }).metrics());
        metrics.put("source_path", "SECRET_PAYLOAD");
        metrics.put("command", "SECRET_PAYLOAD");
        metrics.put("api_key", "SECRET_PAYLOAD");
        metrics.put("purpose", "F:/SECRET_PAYLOAD");
        Map<String, Object> budget = new LinkedHashMap<>((Map<String, Object>) metrics.get("budget"));
        budget.put("api_key", "SECRET_PAYLOAD");
        metrics.put("budget", budget);
        Path file = temporary.getRoot().toPath().resolve("whitelist.ndjson");
        var sink = new SourceReceiptMetricsSink.Sink(file.toString(), () -> -1L);
        sink.accept(metrics);
        assertFalse(Files.readString(file).contains("SECRET_PAYLOAD"));
        assertFalse(events(file).get(0).has("source_path"));
        assertEquals("redacted", events(file).get(0).get("purpose").getAsString());
    }
}

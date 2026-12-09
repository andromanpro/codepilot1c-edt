// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/** Optional per-JVM numeric capture diagnostics for controls using the default observer. */
public final class SourceReceiptMetricsSink {
    public static final String PROPERTY = "codepilot.sourceReceipt.metricsFile";
    private static final Consumer<Map<String, Object>> NO_OP = ignored -> { };
    private static final Sink DEFAULT = configured();
    private SourceReceiptMetricsSink() { }

    static Consumer<Map<String, Object>> defaultObserver() { return DEFAULT == null ? NO_OP : DEFAULT; }

    static Timing begin(Consumer<Map<String, Object>> observer) {
        return observer instanceof Sink sink ? new Timing(Thread.currentThread().getId(), sink.cpu()) : null;
    }

    static void publish(Consumer<Map<String, Object>> observer, Map<String, Object> metrics, Timing timing) {
        if (observer instanceof Sink sink) sink.accept(metrics, timing);
        else observer.accept(metrics);
    }

    /** Coverage is limited to default-observer calls. Explicit callbacks retain their own output. */
    public static Map<String, Object> status() {
        return DEFAULT == null ? Map.of("enabled", false, "status", "disabled", "coverage", "default_observer_only",
                "events_seen", 0L, "events_written", 0L, "events_dropped", 0L) : DEFAULT.status();
    }

    private static Sink configured() {
        try {
            String file = System.getProperty(PROPERTY);
            return file == null ? null : new Sink(file, cpuClock());
        } catch (RuntimeException unavailable) {
            return new Sink(unavailable);
        }
    }

    private static LongSupplier cpuClock() {
        try {
            var threads = ManagementFactory.getThreadMXBean();
            return () -> threads.isCurrentThreadCpuTimeSupported() && threads.isThreadCpuTimeEnabled()
                    ? threads.getCurrentThreadCpuTime() : -1L;
        } catch (RuntimeException unavailable) { return () -> -1L; }
    }

    record Timing(long threadId, long cpuNanos) { }

    static final class Sink implements Consumer<Map<String, Object>> {
        private static final Gson JSON = new GsonBuilder().serializeNulls().create();
        private static final Set<String> NUMERIC = Set.of("wall_ms", "enumeration_ms", "hash_ms", "membership_check_ms",
                "read_bytes", "read_calls", "files_opened", "scope_files", "content_buffer_bytes", "full_bytes", "protected_bytes",
                "metadata_files_checked", "metadata_check_ms", "checkpoint_wall_ms", "lock_wait_ms",
                "metadata_before_ms", "metadata_after_ms", "native_callback_ms", "manifest_ms", "content_passes");
        private final Path file;
        private final LongSupplier clock;
        private final long pid = available(() -> ProcessHandle.current().pid());
        private final long jvmStarted = available(() -> ManagementFactory.getRuntimeMXBean().getStartTime());
        private Object fileKey;
        private long fileBytes;
        private long seen;
        private long written;
        private long dropped;
        private String errorType;

        Sink(String configuredFile, LongSupplier clock) {
            Path selected = null;
            try {
                if (configuredFile.isBlank()) throw new IllegalArgumentException("Blank metrics destination");
                selected = Path.of(configuredFile).toAbsolutePath().normalize();
            } catch (RuntimeException invalid) { errorType = invalid.getClass().getSimpleName(); }
            this.file = selected;
            this.clock = clock;
        }

        Sink(RuntimeException unavailable) {
            file = null;
            clock = () -> -1L;
            errorType = unavailable.getClass().getSimpleName();
        }

        long cpu() {
            return available(clock);
        }

        private static long available(LongSupplier value) {
            try { return value.getAsLong(); }
            catch (RuntimeException unavailable) { return -1L; }
        }

        @Override public void accept(Map<String, Object> metrics) { accept(metrics, null); }

        void accept(Map<String, Object> metrics, Timing timing) {
            final byte[] encoded;
            try { encoded = (JSON.toJson(event(metrics, timing)) + "\n").getBytes(StandardCharsets.UTF_8); }
            catch (RuntimeException failed) { failure(failed); return; }
            synchronized (this) {
                seen++;
                if (errorType != null) { dropped++; return; }
                try {
                    if (written == 0) {
                        Files.write(file, encoded, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    } else {
                        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!attributes.isRegularFile() || attributes.size() != fileBytes || !Objects.equals(fileKey, attributes.fileKey())) {
                            throw new IOException("Metrics destination identity changed");
                        }
                        Files.write(file, encoded, StandardOpenOption.WRITE, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS);
                    }
                    var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    long expected = Math.addExact(fileBytes, encoded.length);
                    if (!attributes.isRegularFile() || attributes.size() != expected) throw new IOException("Metrics append incomplete");
                    fileKey = attributes.fileKey();
                    fileBytes = expected;
                    written++;
                } catch (IOException | RuntimeException failed) {
                    dropped++;
                    errorType = failed.getClass().getSimpleName();
                }
            }
        }

        private synchronized void failure(RuntimeException failed) {
            seen++;
            dropped++;
            if (errorType == null) errorType = failed.getClass().getSimpleName();
        }

        private Map<String, Object> event(Map<String, Object> metrics, Timing timing) {
            long ended = timing == null ? -1L : cpu();
            Long elapsed = timing != null && timing.threadId() == Thread.currentThread().getId()
                    && timing.cpuNanos() >= 0 && ended >= timing.cpuNanos() ? ended - timing.cpuNanos() : null;
            String operation = String.valueOf(metrics.get("operation_id"));
            if (!operation.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) {
                throw new IllegalArgumentException("Capture operation identity required");
            }
            String status = String.valueOf(metrics.get("status"));
            if (!Set.of("complete", "incomplete", "failed").contains(status)) throw new IllegalArgumentException("Capture status required");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("schema_version", 1);
            result.put("event", "source_capture");
            result.put("operation_id", operation);
            result.put("purpose", token(metrics.get("purpose")));
            result.put("status", status);
            result.put("captured_at", Instant.now().toString());
            result.put("jvm_pid", pid);
            result.put("jvm_start_time_ms", jvmStarted);
            result.put("thread_id", Thread.currentThread().getId());
            for (String key : NUMERIC) if (metrics.get(key) instanceof Number value) result.put(key, value);
            if (metrics.get("failure_type") != null) result.put("failure_type", token(metrics.get("failure_type")));
            if (metrics.get("strategy") != null) result.put("strategy", token(metrics.get("strategy")));
            if (metrics.get("fallback_reason") != null) result.put("fallback_reason", token(metrics.get("fallback_reason")));
            Object format = metrics.getOrDefault("format", SourceIdentity.STREAM);
            result.put("format", Set.of(SourceIdentity.STREAM, SourceIdentity.MANIFEST).contains(format) ? format : "redacted");
            if (metrics.get("budget") instanceof Map<?, ?> budget) {
                Map<String, Object> selected = new LinkedHashMap<>();
                selected.put("profile", token(budget.get("profile")));
                for (String key : Set.of("max_files", "max_bytes", "max_file_bytes", "capture_timeout_ms")) {
                    if (budget.get(key) instanceof Number value) selected.put(key, value);
                }
                result.put("budget", selected);
            }
            result.put("calling_thread_cpu_ns", elapsed);
            result.put("cpu_scope", "capture calling thread before observer and append");
            result.put("read_scope", "logical content InputStream.read attempts including EOF");
            result.put("wall_scope", SourceIdentity.MANIFEST.equals(format)
                    ? "entire indexed checkpoint including metadata and native callback; excludes workspace editor query and observer append"
                    : "filesystem capture excluding workspace editor query and observer append");
            return result;
        }

        private static String token(Object value) {
            return value instanceof String text && text.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}") ? text : "redacted";
        }

        synchronized Map<String, Object> status() {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("enabled", true);
            value.put("status", errorType == null ? "active" : "incomplete");
            value.put("coverage", "default_observer_only");
            value.put("events_seen", seen);
            value.put("events_written", written);
            value.put("events_dropped", dropped);
            value.put("error_type", errorType);
            return Collections.unmodifiableMap(value);
        }
    }
}

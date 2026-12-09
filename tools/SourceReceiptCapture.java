/* SPDX-License-Identifier: AGPL-3.0-only */
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import com.codepilot1c.core.edt.development.SourceReceipt;
import com.google.gson.GsonBuilder;

/** One complete filesystem capture using the product's actual SourceReceipt class. */
public final class SourceReceiptCapture {
    public static void main(String[] arguments) throws Exception {
        Path project = Path.of(arguments[0]).toRealPath();
        Path output = Path.of(arguments[1]);
        Set<Path> excluded = new LinkedHashSet<>();
        for (int index = 2; index < arguments.length; index++) {
            Path selected = project.resolve(arguments[index]).toRealPath();
            if (!selected.startsWith(project)) throw new IllegalArgumentException("Excluded source is outside the project");
            excluded.add(selected);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "running");
        result.put("project", project.toString());
        result.put("source_receipt_class", SourceReceipt.class.getProtectionDomain().getCodeSource().getLocation().toString());
        result.put("java_version", System.getProperty("java.version"));
        result.put("pid", ProcessHandle.current().pid());
        var control = new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "single-paired-source-pilot",
                metrics -> result.put("observed_metrics", metrics));
        var threads = ManagementFactory.getThreadMXBean();
        long cpuBefore = threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : -1;
        long began = System.nanoTime();
        int exitCode = 1;
        try {
            var pair = SourceReceipt.capturePair(project, excluded, control);
            result.put("full", pair.full());
            result.put("protected", pair.protectedReceipt());
            result.put("metrics", pair.metrics());
            if (!Boolean.TRUE.equals(pair.full().get("complete"))
                    || !Boolean.TRUE.equals(pair.protectedReceipt().get("complete"))) {
                throw new IllegalStateException("Complete full and protected receipts are required");
            }
            result.put("status", "passed");
            exitCode = 0;
        } catch (Exception | LinkageError failure) {
            result.put("status", "failed");
            result.put("error_type", failure.getClass().getSimpleName());
            result.put("error", String.valueOf(failure.getMessage()));
        } finally {
            long cpuAfter = cpuBefore >= 0 ? threads.getCurrentThreadCpuTime() : -1;
            result.put("capture_wall_ms", (System.nanoTime() - began) / 1_000_000.0);
            result.put("capture_current_thread_cpu_ns", cpuBefore >= 0 && cpuAfter >= cpuBefore ? cpuAfter - cpuBefore : null);
            result.put("cpu_scope", "Capture calling thread only. Background JVM threads are excluded.");
            Path temporary = output.resolveSibling(output.getFileName() + ".tmp");
            Files.writeString(temporary, new GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(result), StandardCharsets.UTF_8);
            Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
        }
        System.exit(exitCode);
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Bounded process counters only: no payloads, credentials or token estimates retained. */
public final class AgentMetrics {
    private static final Map<String, Counter> COUNTERS = new TreeMap<>();
    private static final String SINCE = Instant.now().toString();

    private AgentMetrics() {}

    public static void record(String tool, long requestBytes, long responseBytes, long ms, boolean failed) {
        record(tool, null, requestBytes, responseBytes, ms, failed);
    }

    public static synchronized void record(String tool, String entry, long requestBytes, long responseBytes,
            long ms, boolean failed) {
        if (tool == null) return;
        if (!COUNTERS.containsKey(tool) && COUNTERS.size() >= 256) tool = "other";
        var counter = COUNTERS.computeIfAbsent(tool, key -> new Counter());
        counter.calls++;
        counter.requestBytes += requestBytes;
        counter.responseBytes += responseBytes;
        counter.durationMs += ms;
        if (failed) counter.failures++;
        if (entry != null && counter.entries.size() < 16) counter.entries.add(entry);
    }

    public static synchronized Map<String, Object> snapshot() {
        List<Map<String, Object>> rows = new ArrayList<>();
        long calls = 0;
        long request = 0;
        long response = 0;
        for (var item : COUNTERS.entrySet()) {
            var counter = item.getValue();
            Map<String, Object> row = new LinkedHashMap<>(Map.of("tool", item.getKey(), "calls", counter.calls,
                    "request_bytes", counter.requestBytes, "response_bytes", counter.responseBytes,
                    "duration_ms", counter.durationMs, "failures", counter.failures));
            if (!counter.entries.isEmpty()) row.put("mcp_entries", List.copyOf(counter.entries));
            rows.add(row);
            calls += counter.calls;
            request += counter.requestBytes;
            response += counter.responseBytes;
        }
        return Map.of("since", SINCE, "scope", "this_edt_process", "calls", calls,
                "request_bytes", request, "response_bytes", response, "tools", rows, "token_usage_measured", false);
    }

    private static final class Counter {
        private long calls;
        private long requestBytes;
        private long responseBytes;
        private long durationMs;
        private long failures;
        private final TreeSet<String> entries = new TreeSet<>();
    }
}

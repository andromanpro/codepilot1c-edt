// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.debug;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

import com.codepilot1c.core.edt.development.DirectClientJournal;
import com.codepilot1c.core.edt.infobase.InfobasePaths;

/** Keeps the original debug outcome available after a lost MCP response. */
final class DebugLaunchReceipts {
    private static final Object LOCK = new Object();
    private static final String HOST = java.util.UUID.randomUUID().toString();
    private static final java.util.Set<Path> IN_FLIGHT = new java.util.HashSet<>();

    record Target(String project, String configuration, String baseUuid, String databaseIdentity) {
        Target {
            Objects.requireNonNull(project);
            Objects.requireNonNull(configuration);
            Objects.requireNonNull(baseUuid);
            if (databaseIdentity == null || !databaseIdentity.matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("A physical database identity is required");
            }
        }

        Map<String, String> scope() {
            return Map.of("project", project, "configuration", configuration,
                    "base_uuid", baseUuid, "database_identity", databaseIdentity);
        }
    }

    @FunctionalInterface
    interface Launch {
        Map<String, Object> start() throws Exception;
    }

    private final Path root;

    DebugLaunchReceipts(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    Map<String, Object> execute(Target target, String key, Launch dispatch,
            Predicate<Map<String, Object>> running) throws Exception {
        String id = receiptId(target, key);
        Path file = root.resolve(id + ".json");
        DirectClientJournal journal;
        var receipt = new LinkedHashMap<String, Object>(target.scope());
        synchronized (LOCK) {
            journal = open();
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                var prior = response(read(journal, id, target));
                if ("outcome_unknown".equals(prior.get("status")) && IN_FLIGHT.contains(file)) {
                    prior.put("status", "launching");
                }
                return prior;
            }
            try (var files = Files.list(root)) {
                var names = files.map(path -> path.getFileName().toString())
                        .filter(name -> name.matches("[a-f0-9]{64}[.]json")).iterator();
                while (names.hasNext()) {
                    var other = journal.read(names.next().substring(0, 64));
                    if (!target.databaseIdentity().equals(other.get("database_identity"))) continue;
                    if (Boolean.TRUE.equals(other.get("confirmed_stopped"))) continue;
                    if (!"completed".equals(other.get("state")) || !HOST.equals(other.get("host")) || running.test(other)) {
                        throw new IllegalStateException("An earlier debug launch for the physical database must settle first");
                    }
                }
            }
            receipt.put("receipt_id", id);
            receipt.put("host", HOST);
            receipt.put("state", "claimed");
            journal.write(id, receipt);
            IN_FLIGHT.add(file);
        }
        try {
            Map<String, Object> result = dispatch.start();
            receipt.put("result", result);
            receipt.put("state", "completed");
            synchronized (LOCK) {
                journal.write(id, receipt);
                return response(receipt);
            }
        } finally {
            synchronized (LOCK) {
                IN_FLIGHT.remove(file);
            }
        }
    }

    Map<String, Object> confirmStopped(Target target, String key, java.util.function.BooleanSupplier idle)
            throws Exception {
        synchronized (LOCK) {
            DirectClientJournal journal = open();
            String id = receiptId(target, key);
            return confirmStopped(journal, id, read(journal, id, target), idle);
        }
    }

    Map<String, Object> lookup(String project, String configuration, String key) throws Exception {
        synchronized (LOCK) {
            String id = receiptId(project, key);
            var prior = response(readOriginal(open(), id, project, configuration));
            if ("outcome_unknown".equals(prior.get("status")) && IN_FLIGHT.contains(root.resolve(id + ".json"))) {
                prior.put("status", "launching");
            }
            return prior;
        }
    }

    Map<String, Object> confirmStopped(String project, String configuration, String key,
            java.util.function.BooleanSupplier idle) throws Exception {
        synchronized (LOCK) {
            DirectClientJournal journal = open();
            String id = receiptId(project, key);
            return confirmStopped(journal, id, readOriginal(journal, id, project, configuration), idle);
        }
    }

    private Map<String, Object> confirmStopped(DirectClientJournal journal, String id, Map<String, Object> receipt,
            java.util.function.BooleanSupplier idle) throws Exception {
        if (!Boolean.TRUE.equals(receipt.get("confirmed_stopped"))) {
            if (IN_FLIGHT.contains(root.resolve(id + ".json")) || !idle.getAsBoolean()) {
                throw new IllegalStateException("The debug client is not confirmed stopped");
            }
            receipt.put("confirmed_stopped", true);
            journal.write(id, receipt);
        }
        return response(receipt);
    }

    private DirectClientJournal open() throws Exception {
        Files.createDirectories(root);
        if (!root.equals(root.toRealPath()) || Files.isSymbolicLink(root)) {
            throw new IllegalStateException("Debug launch receipt location changed");
        }
        return new DirectClientJournal(root);
    }

    private static String receiptId(Target target, String key) {
        return receiptId(target.project(), key);
    }

    private static String receiptId(String project, String key) {
        if (key == null || !key.matches("[A-Za-z0-9_.:-]{1,128}")) {
            throw new IllegalArgumentException("Invalid idempotency_key");
        }
        return InfobasePaths.hash(project + "\n" + key);
    }

    private static Map<String, Object> readOriginal(DirectClientJournal journal, String id,
            String project, String configuration) throws Exception {
        var receipt = journal.read(id);
        if (!id.equals(receipt.get("receipt_id")) || !project.equals(receipt.get("project"))
                || (configuration != null && !configuration.equals(receipt.get("configuration")))) {
            throw new IllegalArgumentException("Idempotency key belongs to different debug launch arguments");
        }
        return receipt;
    }

    private static Map<String, Object> read(DirectClientJournal journal, String id, Target target) throws Exception {
        var receipt = journal.read(id);
        if (!id.equals(receipt.get("receipt_id"))
                || !target.scope().entrySet().stream().allMatch(e -> e.getValue().equals(receipt.get(e.getKey())))) {
            throw new IllegalArgumentException("Idempotency key belongs to different debug launch arguments");
        }
        return receipt;
    }

    private static Map<String, Object> response(Map<String, Object> receipt) {
        var out = new LinkedHashMap<String, Object>();
        if (receipt.get("result") instanceof Map<?, ?> result) {
            result.forEach((name, value) -> out.put((String) name, value));
        } else {
            out.put("status", "outcome_unknown");
        }
        out.put("launch_receipt_id", receipt.get("receipt_id"));
        out.put("receipt_base_uuid", receipt.get("base_uuid"));
        out.put("receipt_configuration", receipt.get("configuration"));
        out.put("confirmed_stopped", Boolean.TRUE.equals(receipt.get("confirmed_stopped")));
        out.put("historical", !HOST.equals(receipt.get("host")) || Boolean.TRUE.equals(receipt.get("confirmed_stopped")));
        return out;
    }
}

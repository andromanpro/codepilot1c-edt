/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.edt.development.SourceIdentity;
import com.codepilot1c.core.tools.workspace.YaxunitRunContract;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Host-owned latest test witnesses, bounded by the assigned cases and invalidated before writes. */
final class WorkerTestEvidence {
    private JsonObject expected;
    private final JsonObject policy;
    private JsonObject deliveryReceipt;
    private JsonObject deliveryAttempt;
    private JsonObject nativeFailure;
    private boolean requiresStateVerification;
    private final Set<String> assigned;
    private final String project;
    private final Path projectPath;
    private final Set<Path> initiallyAbsentWritable;
    private final Map<String, JsonObject> latest = new LinkedHashMap<>();
    private long sequence;

    WorkerTestEvidence(PreparedWorkerTask task, String project) {
        this.expected = task.expectedDelivery();
        this.policy = task.deliveryPolicy();
        this.assigned = task.tests();
        this.project = project;
        this.projectPath = task.project();
        this.initiallyAbsentWritable = task.initiallyAbsentWritableFiles();
    }

    synchronized void before(String tool, Map<String, Object> arguments) {
        if (Set.of("write_file", "edit_file", "edt_update_extension", "edt_diagnostics").contains(tool)
                || WorkerSemanticAccess.isMutation(tool, arguments)) {
            latest.clear();
            if (policy != null) {
                expected = null;
                deliveryReceipt = null;
            }
        }
        if ("run_yaxunit_tests".equals(tool)) {
            for (Object name : (List<?>) arguments.get("tests")) latest.remove(name);
        }
    }

    synchronized JsonObject expectedDelivery() { return expected == null ? null : expected.deepCopy(); }
    synchronized boolean requiresStateVerification() { return requiresStateVerification; }
    synchronized boolean nativeStateRequiresVerification() { return nativeFailure != null; }

    synchronized boolean unverifiedSpreadsheet(String template, JsonObject result) {
        JsonObject export = result != null && result.has("export") && result.get("export").isJsonObject()
                ? result.getAsJsonObject("export") : null;
        String state = export != null && export.has("state") && export.get("state").isJsonPrimitive()
                ? export.get("state").getAsString() : "unknown";
        if (result != null && truth(result, "applied") && "completed".equals(state)) return false;
        latest.clear();
        requiresStateVerification = true;
        nativeFailure = new JsonObject();
        nativeFailure.addProperty("error_code", "SPREADSHEET_EXPORT_UNVERIFIED");
        nativeFailure.addProperty("template_fqn", template);
        nativeFailure.addProperty("export_state", state);
        return true;
    }

    static void confirmNativeState(JsonObject result) throws IOException {
        if (result == null || !result.has("verification")) return;
        JsonObject verification = result.getAsJsonObject("verification");
        WorkerUiRunTool.confirmReviewed(verification);
        if (!verification.has("native_failure")) return;
        JsonObject failure = verification.getAsJsonObject("native_failure");
        if (!failure.has("base_reservation")) return;
        com.codepilot1c.core.edt.runtime.EdtLaunchProcessRegistry.getInstance()
                .confirmYaxunitStopped(failure.getAsJsonObject("base_reservation"));
    }

    synchronized void delivered(WorkerDeliveryCoordinator.Completed completed) {
        latest.clear();
        expected = completed.expectedDelivery().deepCopy();
        deliveryReceipt = completed.receipt().deepCopy();
    }

    synchronized void deliveryFailed(WorkerDeliveryCoordinator.Prepared prepared) {
        latest.clear();
        expected = null;
        deliveryReceipt = null;
        requiresStateVerification = true;
        deliveryAttempt = new JsonObject();
        deliveryAttempt.addProperty("delivery_id", prepared.id());
        deliveryAttempt.addProperty("started_at", prepared.startedAt());
        prepared.sourceIdentity().write(deliveryAttempt, "source_sha256", "source_identity");
    }

    synchronized void record(Map<String, Object> arguments, ToolResult result) throws IOException {
        JsonObject nativeResult = result == null ? null : result.getStructuredData();
        if (nativeResult != null && (truth(nativeResult, "requires_state_verification")
                || nativeResult.has("error_code") && nativeResult.get("error_code").isJsonPrimitive()
                        && "PROCESS_STOP_FAILED".equals(nativeResult.get("error_code").getAsString()))) {
            latest.clear();
            requiresStateVerification = true;
            nativeFailure = new JsonObject();
            for (String key : List.of("op_id", "error_code", "run_dir", "process_diagnostics_path", "base_reservation")) {
                if (nativeResult.has(key)) nativeFailure.add(key, nativeResult.get(key).deepCopy());
            }
            return;
        }
        if (result == null || !result.isSuccess() || expected == null && policy == null) return;
        if (expected == null) throw new IOException("Assigned changes have no verified native delivery");
        JsonObject body = result.getStructuredData();
        if (body == null || !verified(body, expected, project)) throw new IOException("Native test evidence is unverified");
        Path report = Path.of(PreparedWorkerTask.text(body, "run_dir")).resolve("result.json");
        Path junit = Path.of(PreparedWorkerTask.text(body, "junit_xml_path"));
        Set<String> cases = new LinkedHashSet<>();
        for (Object name : (List<?>) arguments.get("tests")) cases.add((String) name);
        String junitHash = digest(junit);
        verifyCases(junit, cases);
        if (!junitHash.equals(digest(junit))) throw new IOException("Native JUnit report changed during capture");
        String reportHash = digest(report);
        JsonObject stored;
        try (var reader = Files.newBufferedReader(report)) {
            stored = JsonParser.parseReader(reader).getAsJsonObject();
        }
        if (!body.equals(stored) || !reportHash.equals(digest(report))) {
            throw new IOException("Native result differs from its primary report");
        }
        JsonObject receipt = new JsonObject();
        receipt.addProperty("sequence", ++sequence);
        receipt.addProperty("op_id", PreparedWorkerTask.text(body, "op_id"));
        receipt.addProperty("result_file", report.toString());
        receipt.addProperty("result_sha256", reportHash);
        receipt.addProperty("junit_file", junit.toString());
        receipt.addProperty("junit_sha256", junitHash);
        if (deliveryReceipt != null) receipt.add("delivery_id", deliveryReceipt.get("delivery_id").deepCopy());
        JsonArray tests = new JsonArray();
        for (Object name : (List<?>) arguments.get("tests")) tests.add((String) name);
        receipt.add("tests", tests);
        for (Object name : (List<?>) arguments.get("tests")) latest.put((String) name, receipt);
    }

    synchronized JsonObject snapshot() {
        JsonObject result = new JsonObject();
        boolean hasNativeEvidence = expected != null || policy != null || requiresStateVerification;
        if (!hasNativeEvidence && initiallyAbsentWritable.isEmpty()) return result;
        JsonArray absent = new JsonArray();
        initiallyAbsentWritable.stream().sorted()
                .map(path -> projectPath.relativize(path).toString().replace('\\', '/')).forEach(absent::add);
        result.add("initially_absent_writable", absent);
        if (!hasNativeEvidence) return result;
        if (expected != null) result.add("expected_delivery", expected.deepCopy());
        if (policy != null) result.add("delivery_policy", policy.deepCopy());
        if (deliveryReceipt != null) result.add("delivery_receipt", deliveryReceipt.deepCopy());
        if (deliveryAttempt != null) result.add("delivery_attempt", deliveryAttempt.deepCopy());
        if (nativeFailure != null) result.add("native_failure", nativeFailure.deepCopy());
        if (requiresStateVerification) result.addProperty("requires_state_verification", true);
        result.addProperty("project", project);
        result.addProperty("project_path", projectPath.toString());
        result.addProperty("complete", expected != null && !requiresStateVerification && latest.keySet().equals(assigned));
        JsonArray receipts = new JsonArray();
        new LinkedHashSet<>(latest.values()).stream()
                .sorted(Comparator.comparingLong(value -> value.get("sequence").getAsLong()))
                .forEach(value -> receipts.add(value.deepCopy()));
        result.add("receipts", receipts);
        return result;
    }

    static boolean required(JsonObject specification) {
        JsonObject assignment = specification.getAsJsonObject("assignment");
        return assignment != null && (assignment.has("expected_delivery") || assignment.has("delivery") || assignment.has("ui_execution"));
    }

    static void verify(JsonObject specification, JsonObject result) throws IOException {
        JsonObject assignment = specification.getAsJsonObject("assignment");
        WorkerUiRunTool.verify(assignment, result == null ? null : result.getAsJsonObject("verification"));
        if (assignment == null || !assignment.has("expected_delivery") && !assignment.has("delivery")) return;
        JsonObject evidence = result == null ? null : result.getAsJsonObject("verification");
        if (evidence == null || !truth(evidence, "complete") || truth(evidence, "requires_state_verification")) {
            throw new IOException("Full assigned native test evidence is required for acceptance");
        }
        JsonObject expected = evidence.getAsJsonObject("expected_delivery");
        if (expected == null) throw new IOException("Verified native delivery is missing");
        YaxunitRunContract.delivery(new com.google.gson.Gson().fromJson(expected, Map.class));
        JsonObject delivery = null;
        if (assignment.has("delivery")) {
            JsonObject policy = assignment.getAsJsonObject("delivery");
            delivery = evidence.getAsJsonObject("delivery_receipt");
            if (delivery == null || !policy.equals(evidence.get("delivery_policy"))
                    || !policy.equals(delivery.get("policy")) || !expected.equals(delivery.get("expected_delivery"))
                    || !policy.get("target_binding").equals(expected.get("target_binding"))) {
                throw new IOException("Native delivery differs from its architect authorization");
            }
            java.util.UUID.fromString(PreparedWorkerTask.text(delivery, "delivery_id"));
            SourceIdentity.read(delivery, "protected_source_sha256", "protected_source_identity");
            JsonObject initial = delivery.getAsJsonObject("initial_observation");
            JsonObject updated = delivery.getAsJsonObject("native_result");
            JsonObject nativeState = delivery.getAsJsonObject("native_state");
            boolean configuration = "native_configuration".equals(PreparedWorkerTask.text(policy, "mode"));
            if (configuration
                    && (nativeState == null || updated == null || !"configuration".equals(PreparedWorkerTask.text(nativeState, "configuration_kind"))
                            || !evidence.get("project").equals(nativeState.get("runtime_project"))
                            || !evidence.get("project").equals(updated.get("project_name"))
                            || !"incremental".equals(PreparedWorkerTask.text(updated, "update_mode"))
                            || !"main_configuration".equals(PreparedWorkerTask.text(updated, "delivery_scope")))) {
                throw new IOException("Main configuration delivery identity differs from its policy");
            }
            if (configuration) verifyGenerationLineage(policy, initial, delivery, updated, expected);
            if (initial == null || !SourceIdentity.read(policy, "initial_source_sha256", "initial_source_identity")
                    .equals(SourceIdentity.receipt(new com.google.gson.Gson().fromJson(initial.get("source_receipt"), Map.class)))
                    || !truth(updated, "updated")
                    || !(configuration ? EdtRuntimeService.MAIN_CONFIGURATION_ENGINE : "EDT.reloadInfobase")
                            .equals(PreparedWorkerTask.text(updated, "engine"))
                    || !policy.get("target_binding").equals(updated.get("target_binding"))
                    || !YaxunitRunContract.verifyDelivery(YaxunitRunContract.delivery(
                            new com.google.gson.Gson().fromJson(expected, Map.class)),
                            new com.google.gson.Gson().fromJson(delivery.get("native_state"), Map.class)).isEmpty()) {
                throw new IOException("Native delivery observations do not confirm the authorized transition");
            }
        } else if (!assignment.get("expected_delivery").equals(expected)) {
            throw new IOException("Assigned native delivery changed");
        }
        if (!PreparedWorkerTask.text(evidence, "project_path")
                .equals(Path.of(PreparedWorkerTask.text(specification, "project_path")).toRealPath().toString())) {
            throw new IOException("Native evidence belongs to another physical project");
        }
        Set<String> assigned = PreparedWorkerTask.strings(assignment, "tests", 500);
        Set<String> observed = new LinkedHashSet<>();
        Set<String> operations = new LinkedHashSet<>();
        for (var item : evidence.getAsJsonArray("receipts")) {
            JsonObject receipt = item.getAsJsonObject();
            if (delivery != null && !delivery.get("delivery_id").equals(receipt.get("delivery_id"))) {
                throw new IOException("Test receipt belongs to a different delivery");
            }
            if (!operations.add(PreparedWorkerTask.text(receipt, "op_id"))) throw new IOException("Duplicate native run");
            Path report = Path.of(PreparedWorkerTask.text(receipt, "result_file"));
            Path junit = Path.of(PreparedWorkerTask.text(receipt, "junit_file"));
            if (!PreparedWorkerTask.text(receipt, "result_sha256").equals(digest(report))
                    || !PreparedWorkerTask.text(receipt, "junit_sha256").equals(digest(junit))) {
                throw new IOException("Primary native test evidence changed");
            }
            JsonObject body;
            try (var reader = Files.newBufferedReader(report)) {
                body = JsonParser.parseReader(reader).getAsJsonObject();
            }
            if (!verified(body, expected, PreparedWorkerTask.text(evidence, "project"))
                    || !PreparedWorkerTask.text(receipt, "op_id").equals(PreparedWorkerTask.text(body, "op_id"))
                    || !junit.equals(Path.of(PreparedWorkerTask.text(body, "junit_xml_path")))) {
                throw new IOException("Native receipt identity differs from its result");
            }
            Set<String> cases = PreparedWorkerTask.strings(receipt, "tests", 500);
            if (cases.isEmpty() || !assigned.containsAll(cases)) throw new IOException("Tests exceed assignment");
            verifyCases(junit, cases);
            if (!PreparedWorkerTask.text(receipt, "result_sha256").equals(digest(report))
                    || !PreparedWorkerTask.text(receipt, "junit_sha256").equals(digest(junit))) {
                throw new IOException("Primary test reports changed during acceptance");
            }
            observed.addAll(cases);
        }
        if (!observed.equals(assigned)) throw new IOException("Assigned native test coverage is incomplete");
    }

    private static void verifyGenerationLineage(JsonObject policy, JsonObject initial, JsonObject delivery,
            JsonObject updated, JsonObject expected) throws IOException {
        JsonArray lineage = delivery.getAsJsonArray("generation_lineage");
        String checkpoint = PreparedWorkerTask.text(policy, "initial_generation_id");
        if (initial == null || !checkpoint.equals(PreparedWorkerTask.text(initial, "generation_id"))
                || !truth(initial, "configuration_synchronized") || lineage == null || lineage.isEmpty()) {
            throw new IOException("Approved initial database checkpoint is unverified");
        }
        Set<String> deliveries = new LinkedHashSet<>();
        JsonObject last = null;
        for (var item : lineage) {
            JsonObject transition = item.getAsJsonObject();
            String id = PreparedWorkerTask.text(transition, "delivery_id");
            java.util.UUID.fromString(id);
            SourceIdentity source = SourceIdentity.read(transition, "source_sha256", "source_identity").full();
            if (!deliveries.add(id) || !checkpoint.equals(PreparedWorkerTask.text(transition, "generation_before"))
                    || !source.format().equals(SourceIdentity.read(policy, "initial_source_sha256", "initial_source_identity").format())) {
                throw new IOException("Database generation checkpoints do not form the authorized delivery lineage");
            }
            checkpoint = PreparedWorkerTask.text(transition, "generation_after");
            if (checkpoint.length() > 4096) throw new IOException("Invalid delivered database generation");
            last = transition;
        }
        if (!last.get("delivery_id").equals(delivery.get("delivery_id"))
                || !last.get("generation_before").equals(updated.get("generation_before"))
                || !SourceIdentity.read(last, "source_sha256", "source_identity")
                        .equals(SourceIdentity.read(expected, "source_sha256", "source_identity"))
                || !checkpoint.equals(PreparedWorkerTask.text(expected, "generation_id"))) {
            throw new IOException("The latest database checkpoint differs from its delivery receipt");
        }
    }

    private static void verifyCases(Path junit, Set<String> cases) throws IOException {
        try {
            if (!YaxunitRunContract.verifyAssignedReport(junit, cases).isEmpty()) {
                throw new IOException("JUnit cases differ from the assigned run");
            }
        } catch (Exception invalid) {
            throw new IOException("Assigned native JUnit cases cannot be verified");
        }
    }

    private static boolean verified(JsonObject body, JsonObject expected, String project) {
        return truth(body, "tests_verified") && truth(body, "delivery_verified")
                && expected.equals(body.get("expected_delivery"))
                && project.equals(PreparedWorkerTask.text(body, "project_name"));
    }

    private static boolean truth(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                && object.getAsJsonPrimitive(key).isBoolean() && object.get(key).getAsBoolean();
    }

    private static String digest(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Primary report is unavailable");
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[65536];
                int length;
                while ((length = stream.read(buffer)) != -1) hash.update(buffer, 0, length);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}

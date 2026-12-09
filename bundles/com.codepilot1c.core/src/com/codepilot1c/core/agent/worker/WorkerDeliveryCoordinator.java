/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import com.codepilot1c.core.edt.development.SourceReceipt;
import com.codepilot1c.core.edt.development.SourceIdentity;
import com.codepilot1c.core.edt.runtime.EdtDeliveryStateService;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.workspace.YaxunitRunContract;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Captures approved source/database checkpoints around an assigned native delivery. */
final class WorkerDeliveryCoordinator {
    @FunctionalInterface interface Observation {
        Map<String, Object> read() throws Exception;
        default Map<String, Object> read(SourceReceipt.Control control) throws Exception {
            control.check();
            Map<String, Object> result = read();
            control.check();
            return result;
        }
    }
    record Prepared(String id, String startedAt, SourceIdentity sourceIdentity, String generationBefore) { }
    record Completed(JsonObject expectedDelivery, JsonObject receipt) { }

    private final JsonObject policy;
    private final String project;
    private final boolean configuration;
    private final Observation nativeState;
    private final Observation protectedSources;
    private final SourceReceipt.Control control;
    private SourceIdentity protectedIdentity;
    private JsonObject initialObservation;
    private String generationCheckpoint;
    private final JsonArray generationLineage = new JsonArray();

    WorkerDeliveryCoordinator(PreparedWorkerTask task, String project) {
        this(task, project, SourceReceipt.Control.none("worker-delivery"));
    }

    WorkerDeliveryCoordinator(PreparedWorkerTask task, String project, SourceReceipt.Control control) {
        this(task, project, new Observation() {
            @Override public Map<String, Object> read() throws Exception { return read(control); }
            @Override public Map<String, Object> read(SourceReceipt.Control active) throws Exception {
                return new EdtDeliveryStateService().observeWithSourceCheckpoint(project, task.writableFiles(), active);
            }
        }, null, control);
    }

    WorkerDeliveryCoordinator(PreparedWorkerTask task, String project,
            Observation nativeState, Observation protectedSources) {
        this(task, project, nativeState, protectedSources, SourceReceipt.Control.none("worker-delivery-fixture"));
    }

    private WorkerDeliveryCoordinator(PreparedWorkerTask task, String project,
            Observation nativeState, Observation protectedSources, SourceReceipt.Control control) {
        this.policy = task.deliveryPolicy();
        this.configuration = "native_configuration".equals(PreparedWorkerTask.text(policy, "mode"));
        this.project = project;
        this.nativeState = nativeState;
        this.protectedSources = protectedSources;
        this.control = control.withFormat(SourceIdentity.read(policy, "initial_source_sha256", "initial_source_identity").format());
    }

    synchronized void initialize() throws IOException {
        Map<String, Object> initialState = observe(configuration, control.withPurpose("worker-initialize"));
        SourceIdentity initial = SourceIdentity.read(policy, "initial_source_sha256", "initial_source_identity");
        require(initial.equals(sourceHash(initialState)), "Approved initial source revision changed");
        protectedIdentity = protectedHash(initialState);
        if (configuration) {
            generationCheckpoint = PreparedWorkerTask.text(policy, "initial_generation_id");
            require(generationCheckpoint.equals(initialState.get("generation_id")),
                    "Approved initial database generation changed");
        }
        initialObservation = new Gson().toJsonTree(initialState).getAsJsonObject();
        control.check();
    }

    synchronized String expectedGeneration() { return generationCheckpoint; }

    synchronized Prepared prepare() throws IOException {
        return prepare(() -> false);
    }

    synchronized Prepared prepare(java.util.function.BooleanSupplier cancelled) throws IOException {
        var active = control.withCancellation(cancelled).withPurpose("worker-prepare");
        Map<String, Object> current = observe(false, active);
        require(!configuration || generationCheckpoint.equals(current.get("generation_id")),
                "Database generation changed outside the assigned delivery");
        require(protectedIdentity.equals(protectedHash(current)), "Unassigned sources changed during preparation");
        active.check();
        return new Prepared(UUID.randomUUID().toString(), Instant.now().toString(), sourceHash(current), generationCheckpoint);
    }

    synchronized Completed finish(Prepared prepared, ToolResult result) throws IOException {
        return finish(prepared, result, () -> false);
    }

    synchronized Completed finish(Prepared prepared, ToolResult result, java.util.function.BooleanSupplier cancelled) throws IOException {
        var active = control.withCancellation(cancelled).withPurpose("worker-finish");
        active.check();
        require(result != null && result.isSuccess(), "Assigned native delivery did not succeed");
        JsonObject nativeResult;
        try {
            nativeResult = result.getStructuredData() == null
                    ? JsonParser.parseString(result.getContent()).getAsJsonObject() : result.getStructuredData().deepCopy();
        } catch (RuntimeException malformed) {
            throw new IOException("Native delivery result is unavailable");
        }
        require(truth(nativeResult, "updated")
                && "updated".equals(PreparedWorkerTask.text(nativeResult, "status"))
                && (configuration ? EdtRuntimeService.MAIN_CONFIGURATION_ENGINE : "EDT.reloadInfobase")
                        .equals(PreparedWorkerTask.text(nativeResult, "engine"))
                && project.equals(PreparedWorkerTask.text(nativeResult, configuration ? "project_name" : "extension_project"))
                && (!configuration || "incremental".equals(PreparedWorkerTask.text(nativeResult, "update_mode"))
                        && "main_configuration".equals(PreparedWorkerTask.text(nativeResult, "delivery_scope"))
                        && generationCheckpoint.equals(prepared.generationBefore())
                        && prepared.generationBefore().equals(PreparedWorkerTask.text(nativeResult, "generation_before")))
                && policy.get("target_binding").equals(nativeResult.get("target_binding")),
                "Native delivery result differs from its assigned target");
        Map<String, Object> current = observe(true, active);
        require(prepared.sourceIdentity().equals(sourceHash(current)), "Sources changed during delivery");
        require(protectedIdentity.equals(protectedHash(current)), "Unassigned sources changed during delivery");
        JsonObject expected = new JsonObject();
        expected.add("target_binding", policy.get("target_binding").deepCopy());
        expected.addProperty("generation_id", (String) current.get("generation_id"));
        prepared.sourceIdentity().write(expected, "source_sha256", "source_identity");
        YaxunitRunContract.delivery(new Gson().fromJson(expected, Map.class));
        JsonObject receipt = new JsonObject();
        receipt.addProperty("delivery_id", prepared.id());
        receipt.addProperty("started_at", prepared.startedAt());
        receipt.addProperty("completed_at", Instant.now().toString());
        receipt.add("policy", policy.deepCopy());
        receipt.add("initial_observation", initialObservation.deepCopy());
        protectedIdentity.write(receipt, "protected_source_sha256", "protected_source_identity");
        receipt.add("expected_delivery", expected.deepCopy());
        receipt.add("native_result", nativeResult);
        receipt.add("native_state", new Gson().toJsonTree(current));
        active.check();
        if (configuration) {
            JsonObject transition = new JsonObject();
            transition.addProperty("delivery_id", prepared.id());
            transition.addProperty("generation_before", prepared.generationBefore());
            transition.addProperty("generation_after", (String) current.get("generation_id"));
            prepared.sourceIdentity().write(transition, "source_sha256", "source_identity");
            generationLineage.add(transition);
            receipt.add("generation_lineage", generationLineage.deepCopy());
            generationCheckpoint = (String) current.get("generation_id");
        }
        return new Completed(expected, receipt);
    }

    private Map<String, Object> observe(boolean synchronizedRequired, SourceReceipt.Control active) throws IOException {
        Map<String, Object> value;
        try { value = nativeState.read(active); }
        catch (IOException aborted) { throw aborted; }
        catch (Exception unavailable) { throw new IOException("Native delivery observation is unavailable", unavailable); }
        require(project.equals(value.get("project"))
                && (configuration ? "configuration" : "extension").equals(value.get("configuration_kind"))
                && (!configuration || project.equals(value.get("runtime_project")))
                && policy.get("target_binding").getAsString().equals(value.get("target_binding"))
                && Boolean.TRUE.equals(value.get("snapshot_stable"))
                && Boolean.TRUE.equals(value.get("source_snapshot_stable"))
                && value.get("generation_id") instanceof String generation && !generation.isBlank(),
                "Native project observation differs from the approved target");
        if (synchronizedRequired) {
            require(Boolean.TRUE.equals(value.get("configuration_synchronized")), "Assigned configuration is not synchronized");
        }
        sourceHash(value);
        return value;
    }

    private SourceIdentity protectedHash(Map<String, Object> observation) throws IOException {
        try {
            if (protectedSources != null) return completeHash(protectedSources.read(control));
            require(Boolean.TRUE.equals(observation.get("protected_source_snapshot_stable"))
                    && observation.get("protected_source_receipt") instanceof Map<?, ?>, "Stable protected source checkpoint required");
            return completeHash((Map<?, ?>) observation.get("protected_source_receipt"));
        }
        catch (IOException aborted) { throw aborted; }
        catch (Exception unavailable) { throw new IOException("Protected source checkpoint is unavailable", unavailable); }
    }

    private static SourceIdentity sourceHash(Map<String, Object> state) throws IOException {
        if (!(state.get("source_receipt") instanceof Map<?, ?> receipt)) throw new IOException("Source checkpoint missing");
        return completeHash(receipt);
    }

    private static SourceIdentity completeHash(Map<?, ?> receipt) throws IOException {
        try { return SourceIdentity.receipt(receipt); }
        catch (IllegalArgumentException invalid) { throw new IOException("Complete source checkpoint required", invalid); }
    }

    private static boolean truth(JsonObject value, String key) {
        return value.has(key) && value.get(key).isJsonPrimitive() && value.getAsJsonPrimitive(key).isBoolean()
                && value.get(key).getAsBoolean();
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
}

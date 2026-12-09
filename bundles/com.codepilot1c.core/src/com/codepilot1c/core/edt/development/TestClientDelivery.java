// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.runtime.EdtDeliveryStateService;
import com.codepilot1c.core.edt.runtime.EdtExtensionUpdateService;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.tools.workspace.YaxunitRunContract;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Optional delivery pin for a TestClient whose application belongs to the parent project. */
public record TestClientDelivery(String extensionProject, YaxunitRunContract.Delivery expected) {
    private static final String DESCRIPTION =
            "Test a delivered extension through its parent project. Supply extension_project together with the current "
            + "expected_delivery from edt_infobase_state (delivery_identity=true, source_receipt=true), including "
            + "target_binding, generation_id and the source identity from source_receipt.";

    public static Map<String, Object> schemaFields() {
        return Map.of(
                "extension_project", Map.of("type", "string", "minLength", 1, "maxLength", 256,
                        "description", DESCRIPTION),
                "expected_delivery", Map.of("type", "object", "additionalProperties", false,
                        "properties", Map.of("target_binding", Map.of("type", "string", "pattern", "^[a-f0-9]{64}$"),
                                "generation_id", Map.of("type", "string", "minLength", 1, "maxLength", 4096),
                                "source_sha256", Map.of("type", "string", "pattern", "^[a-f0-9]{64}$"),
                                "source_identity", JsonParser.parseString(SourceIdentity.fullSchema())),
                        "required", List.of("target_binding", "generation_id"),
                        "oneOf", List.of(Map.of("required", List.of("source_sha256")),
                                Map.of("required", List.of("source_identity")))));
    }

    public static JsonObject addSchemaFields(JsonObject schema) {
        var fields = schema.getAsJsonObject("properties");
        var gson = new Gson();
        schemaFields().forEach((key, value) -> fields.add(key, gson.toJsonTree(value)));
        var dependencies = new JsonObject();
        dependencies.add("extension_project", gson.toJsonTree(List.of("expected_delivery")));
        dependencies.add("expected_delivery", gson.toJsonTree(List.of("extension_project")));
        schema.add("dependentRequired", dependencies);
        return schema;
    }

    public static TestClientDelivery read(Map<String, Object> request) {
        if (!request.containsKey("extension_project") && !request.containsKey("expected_delivery")) return null;
        String extension = RuntimeExecutionPlan.required(request, "extension_project");
        if (extension.length() > 256 || !extension.equals(extension.strip()))
            throw new IllegalArgumentException("An exact extension_project name is required");
        return new TestClientDelivery(extension, YaxunitRunContract.delivery(request.get("expected_delivery")));
    }

    static void copyFields(Map<String, Object> source, Map<String, Object> destination) {
        for (String key : List.of("extension_project", "expected_delivery")) {
            if (source.containsKey(key)) destination.put(key, source.get(key));
        }
    }

    public boolean synchronizedTarget(EdtRuntimeService runtime, String project, InfobaseReference base) throws Exception {
        var target = new EdtExtensionUpdateService().resolve(extensionProject, project);
        if (!base.getUuid().equals(target.infobase().getUuid()) || !expected.targetBinding().equals(target.binding())
                || !Objects.equals(base.getConnectionString().asConnectionString(),
                        target.infobase().getConnectionString().asConnectionString())) {
            throw new IllegalStateException("Assigned extension delivery belongs to another base binding");
        }
        if (!project.equals(target.base().getName()) || !extensionProject.equals(target.extension().getName())) {
            throw new IllegalStateException("Assigned extension delivery belongs to another project");
        }
        return Boolean.TRUE.equals(runtime.synchronizationState(extensionProject, target.infobase())
                .get("configuration_synchronized"));
    }

    Map<String, Object> verify(String project, CancellationToken cancellation) throws Exception {
        var control = SourceReceipt.Control.forToken(cancellation, "testclient-delivery")
                .bounded(SourceReceipt.budget().captureTimeoutMs()).withFormat(expected.sourceIdentity().format());
        var current = new EdtDeliveryStateService().observeWithSourceCheckpoint(extensionProject, Set.of(), control);
        verifyObservation(project, current);
        var receipt = new LinkedHashMap<String, Object>();
        for (String key : List.of("project", "runtime_project", "extension_name", "target_binding", "generation_id")) {
            receipt.put(key, current.get(key));
        }
        if (expected.sourceIdentity().legacy()) receipt.put("source_sha256", expected.sourceSha256());
        else receipt.put("source_identity", expected.sourceIdentity().value());
        return Map.copyOf(receipt);
    }

    void verifyObservation(String project, Map<String, Object> current) {
        if (!"extension".equals(current.get("configuration_kind")) || !extensionProject.equals(current.get("project"))
                || !project.equals(current.get("runtime_project"))) {
            throw new IllegalStateException("Assigned delivery is for another extension or parent project");
        }
        var errors = YaxunitRunContract.verifyDelivery(expected, current);
        if (!errors.isEmpty()) throw new IllegalStateException("Assigned extension delivery is not current: " + String.join(", ", errors));
    }
}

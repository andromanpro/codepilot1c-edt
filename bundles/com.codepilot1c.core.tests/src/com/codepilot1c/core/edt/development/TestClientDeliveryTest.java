// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.codepilot1c.core.mcp.host.McpRuntimeRouting;
import com.codepilot1c.core.tools.development.EdtRuntimePrepareTool;
import com.codepilot1c.core.tools.development.EdtTestClientTool;
import com.codepilot1c.core.tools.development.EdtUiRunTool;
import com.google.gson.Gson;
import com.google.gson.JsonParser;

public class TestClientDeliveryTest {
    @Test public void enterpriseOverrideRequiresExactConfiguredUserAndApplication() {
        var env = Map.of("CODEPILOT_TESTCLIENT_USER", "Buyer", "CODEPILOT_TESTCLIENT_BASE_UUID", "base",
                "CODEPILOT_TESTCLIENT_PASSWORD", "fixture");
        assertNull(TestClientAccess.configured(null, "base", env));
        var access = TestClientAccess.configured("Buyer", "base", env);
        assertTrue(access.isInfobaseAuthentication());
        assertEquals("Buyer", access.getUserName());
        assertThrows(IllegalArgumentException.class, () -> TestClientAccess.configured("Buyer", "other", env));
        assertThrows(IllegalArgumentException.class, () -> TestClientAccess.configured("Admin", "base", env));
        assertThrows(IllegalArgumentException.class, () -> TestClientAccess.configured("Buyer", "base", Map.of()));
    }
    private static final String BINDING = "b".repeat(64);
    private static final String HASH = "a".repeat(64);

    @Test public void extensionAndDeliveryAreAnExplicitPair() {
        assertNull(TestClientDelivery.read(Map.of("project", "Parent")));
        assertThrows(IllegalArgumentException.class, () -> TestClientDelivery.read(Map.of("extension_project", "Ext")));
        assertThrows(IllegalArgumentException.class, () -> TestClientDelivery.read(Map.of("expected_delivery", expected())));
        assertThrows(IllegalArgumentException.class, () -> TestClientDelivery.read(
                Map.of("extension_project", " Ext ", "expected_delivery", expected())));
    }

    @Test public void launchRejectsDifferentParentKindBindingGenerationAndSource() {
        var delivery = TestClientDelivery.read(Map.of("extension_project", "Ext", "expected_delivery", expected()));
        var current = new LinkedHashMap<>(Map.<String,Object>of("project", "Ext", "runtime_project", "Parent",
                "configuration_kind", "extension", "target_binding", BINDING, "generation_id", "fresh",
                "configuration_synchronized", true, "snapshot_stable", true, "source_snapshot_stable", true,
                "source_receipt", Map.of("complete", true, "sha256", HASH)));
        delivery.verifyObservation("Parent", current);
        for (var mismatch : Map.<String,Object>of("runtime_project", "Other", "configuration_kind", "configuration",
                "project", "Neighbor", "target_binding", "c".repeat(64), "generation_id", "stale",
                "source_receipt", Map.of("complete", true, "sha256", "e".repeat(64)),
                "snapshot_stable", false).entrySet()) {
            var drift = new LinkedHashMap<>(current);
            drift.put(mismatch.getKey(), mismatch.getValue());
            assertThrows(mismatch.getKey(), IllegalStateException.class, () -> delivery.verifyObservation("Parent", drift));
        }
    }

    @Test public void allUiEntryPointsPublishTheSameDeliveryPin() {
        var gson = new Gson();
        var route = gson.toJsonTree(McpRuntimeRouting.definition().get("inputSchema")).getAsJsonObject();
        for (var schema : List.of(route, JsonParser.parseString(new EdtTestClientTool().getParameterSchema()).getAsJsonObject(),
                JsonParser.parseString(new EdtRuntimePrepareTool().getParameterSchema()).getAsJsonObject(),
                JsonParser.parseString(new EdtUiRunTool().getParameterSchema()).getAsJsonObject())) {
            assertTrue(schema.getAsJsonObject("properties").has("extension_project"));
            var pin = schema.getAsJsonObject("properties").getAsJsonObject("expected_delivery");
            assertTrue(pin.getAsJsonObject("properties").getAsJsonObject("source_identity").has("required"));
            assertEquals(2, pin.getAsJsonArray("oneOf").size());
        }
    }

    private static Map<String,Object> expected() {
        return Map.of("target_binding", BINDING, "generation_id", "fresh", "source_sha256", HASH);
    }
}

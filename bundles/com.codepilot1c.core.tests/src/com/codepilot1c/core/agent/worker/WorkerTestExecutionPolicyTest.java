/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.tools.AgentWorkerTool;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.workspace.RunYaxunitTestsTool;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Checks architect-owned execution settings through the ordinary published worker surface. */
public class WorkerTestExecutionPolicyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void omittedModelTimeoutsReceiveTheArchitectPolicyBeforeDispatch() throws Exception {
        Probe probe = new Probe(policy());
        assertFalse(call(probe.tools(), arguments()).error());
        assertEquals(1800, probe.fixture.lastArguments.get("timeout_s"));
        assertEquals(180, probe.fixture.lastArguments.get("startup_timeout_s"));
        assertEquals(1, probe.fixture.dispatches.get());
    }

    @Test public void explicitIntegralValuesMatchingPolicyRemainAllowed() throws Exception {
        Probe probe = new Probe(policy());
        JsonObject arguments = arguments();
        arguments.addProperty("timeout_s", 1800.0);
        arguments.addProperty("startup_timeout_s", 180.0);
        assertFalse(call(probe.tools(), arguments).error());
        assertEquals(1800, ((Number) probe.fixture.lastArguments.get("timeout_s")).intValue());
        assertEquals(180, ((Number) probe.fixture.lastArguments.get("startup_timeout_s")).intValue());
    }

    @Test public void conflictingAndMalformedModelValuesNeverReachTheHandler() throws Exception {
        Probe probe = new Probe(policy());
        ScopedWorkerToolRuntime runtime = probe.tools();
        for (String field : new String[] {"timeout_s", "startup_timeout_s"}) {
            for (JsonElement value : new JsonElement[] {JsonParser.parseString("60"),
                    JsonParser.parseString("\"180\""), JsonNull.INSTANCE, JsonParser.parseString("true")}) {
                JsonObject arguments = arguments();
                arguments.add(field, value);
                assertEquals("WORKER_SCOPE_DENIED", call(runtime, arguments).code());
            }
        }
        assertEquals(0, probe.fixture.dispatches.get());
    }

    @Test public void publishedTimeoutsShowTheSameConstantsAndOmissionDefaults() throws Exception {
        Probe probe = new Probe(policy());
        ToolDefinition definition = probe.tools().tools().stream()
                .filter(tool -> tool.name().equals("run_yaxunit_tests")).findFirst().orElseThrow();
        JsonObject properties = definition.inputSchema().getAsJsonObject("properties");
        for (var entry : Map.of("timeout_s", 1800, "startup_timeout_s", 180).entrySet()) {
            JsonObject parameter = properties.getAsJsonObject(entry.getKey());
            assertTrue("Publish the assigned constant", parameter.has("enum"));
            assertEquals(1, parameter.getAsJsonArray("enum").size());
            assertEquals(entry.getValue().intValue(), parameter.getAsJsonArray("enum").get(0).getAsInt());
            assertEquals(entry.getValue().intValue(), parameter.get("default").getAsInt());
            assertTrue(parameter.get("description").getAsString().contains("host supplies"));
            assertFalse(definition.inputSchema().getAsJsonArray("required")
                    .contains(new com.google.gson.JsonPrimitive(entry.getKey())));
        }
    }

    @Test public void legacyTasksPreserveTheirModelSelectedTimeoutsAndOriginalSchema() throws Exception {
        Probe probe = new Probe(null);
        ScopedWorkerToolRuntime runtime = probe.tools();
        JsonObject arguments = arguments();
        arguments.addProperty("timeout_s", 45);
        arguments.addProperty("startup_timeout_s", 15);
        assertFalse(call(runtime, arguments).error());
        assertEquals(45, ((Number) probe.fixture.lastArguments.get("timeout_s")).intValue());
        assertEquals(15, ((Number) probe.fixture.lastArguments.get("startup_timeout_s")).intValue());
        JsonObject properties = runtime.tools().stream().filter(tool -> tool.name().equals("run_yaxunit_tests"))
                .findFirst().orElseThrow().inputSchema().getAsJsonObject("properties");
        assertFalse(properties.getAsJsonObject("timeout_s").has("enum"));
        assertFalse(properties.getAsJsonObject("startup_timeout_s").has("enum"));
    }

    @Test public void aPartialPolicyPinsOnlyItsDeclaredSetting() throws Exception {
        JsonObject policy = new JsonObject();
        policy.addProperty("startup_timeout_s", 180);
        Probe probe = new Probe(policy);
        JsonObject arguments = arguments();
        arguments.addProperty("timeout_s", 45);
        assertFalse(call(probe.tools(), arguments).error());
        assertEquals(45, ((Number) probe.fixture.lastArguments.get("timeout_s")).intValue());
        assertEquals(180, probe.fixture.lastArguments.get("startup_timeout_s"));
    }

    @Test public void invalidArchitectPoliciesAreRejectedDuringTaskPreparation() throws Exception {
        for (String policy : new String[] {"null", "[]", "{}", "{\"timeout_s\":0}",
                "{\"timeout_s\":-1}", "{\"timeout_s\":1.5}", "{\"timeout_s\":2147483648}",
                "{\"startup_timeout_s\":null}", "{\"startup_timeout_s\":\"180\"}",
                "{\"startup_timeout_s\":true}", "{\"unrecognized\":180}"}) {
            Probe probe = new Probe(JsonParser.parseString(policy));
            assertThrows("Invalid policy " + policy, RuntimeException.class,
                    () -> new PreparedWorkerTask(probe.specification));
            assertEquals(0, probe.fixture.dispatches.get());
        }
    }

    @Test public void executionSettingsRequireAnAssignedNativeTestTool() throws Exception {
        Probe probe = new Probe(policy());
        JsonArray tools = new JsonArray();
        tools.add("read_file");
        tools.add("ask_architect");
        probe.specification.add("allowed_tools", tools);
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(probe.specification));
    }

    @Test public void publicSubmitAndArchitectRevisionSchemasDeclareTheOptionalPolicy() {
        JsonObject properties = JsonParser.parseString(new AgentWorkerTool().getParameterSchema())
                .getAsJsonObject().getAsJsonObject("properties");
        JsonObject submit = properties.getAsJsonObject("specification").getAsJsonObject("properties")
                .getAsJsonObject("assignment");
        JsonObject revision = properties.getAsJsonObject("answer").getAsJsonObject("properties")
                .getAsJsonObject("revised_assignment");
        for (JsonObject assignment : new JsonObject[] {submit, revision}) {
            assertTrue("Declare the policy on the public assignment", assignment.getAsJsonObject("properties")
                    .has("test_execution"));
            JsonObject policy = assignment.getAsJsonObject("properties").getAsJsonObject("test_execution");
            assertFalse(policy.get("additionalProperties").getAsBoolean());
            assertEquals(1, policy.get("minProperties").getAsInt());
            assertEquals(java.util.Set.of("timeout_s", "startup_timeout_s"),
                    policy.getAsJsonObject("properties").keySet());
            for (var setting : policy.getAsJsonObject("properties").entrySet()) {
                assertEquals(1, setting.getValue().getAsJsonObject().get("minimum").getAsInt());
                assertEquals(Integer.MAX_VALUE, setting.getValue().getAsJsonObject().get("maximum").getAsInt());
            }
        }
    }

    private final class Probe {
        final EmbeddedWorkerBackendTest.Fixture fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final JsonObject specification = fixture.spec("test-execution-policy");

        Probe(JsonElement policy) throws Exception {
            JsonArray allowed = new JsonArray();
            allowed.add("run_yaxunit_tests");
            allowed.add("ask_architect");
            specification.add("allowed_tools", allowed);
            if (policy != null) specification.getAsJsonObject("assignment").add("test_execution", policy);
            RunYaxunitTestsTool real = new RunYaxunitTestsTool();
            fixture.available = Map.of("run_yaxunit_tests", fixture.tool("run_yaxunit_tests", real.getParameterSchema()));
            fixture.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("Domain boundary reached"));
        }

        ScopedWorkerToolRuntime tools() throws Exception {
            return fixture.tools(specification, ignored -> { });
        }
    }

    private static JsonObject policy() {
        JsonObject result = new JsonObject();
        result.addProperty("timeout_s", 1800);
        result.addProperty("startup_timeout_s", 180);
        return result;
    }

    private static JsonObject arguments() {
        JsonObject result = new JsonObject();
        result.addProperty("project_name", "LogicalProject");
        JsonArray tests = new JsonArray();
        tests.add("Suite.Happy");
        result.add("tests", tests);
        return result;
    }

    private static ToolExecutionResult call(ScopedWorkerToolRuntime runtime, JsonObject arguments) throws Exception {
        return runtime.execute("run_yaxunit_tests", arguments, CancellationToken.none())
                .toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}

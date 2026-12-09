/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.edt.lang.BslMethodBodyRequest;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.bsl.BslGetMethodBodyTool;
import com.codepilot1c.core.tools.file.EditFileTool;
import com.codepilot1c.core.tools.file.ReadFileTool;
import com.codepilot1c.core.tools.file.WriteTool;
import com.codepilot1c.core.tools.workspace.RunYaxunitTestsTool;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.codepilot1c.ui.tools.GetDiagnosticsTool;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Normal worker entry points with real tool schemas and observable domain-boundary doubles.
 * These tests establish the published contract and normalized dispatch, without native EDT.
 */
public class WorkerToolContractTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void readPublishesItsRequiredPathAndDispatchesOnlyAssignedFiles() throws Exception {
        Probe probe = new Probe(new ReadFileTool());
        assertSurface(probe.definition(), "path start_line end_line source", "path");
        assertTrue(required(probe.definition()).contains("path"));
        assertFalse(probe.call(args("path", "src/Module.bsl")).error());
        assertEquals("LogicalProject/src/Module.bsl", probe.base.lastArguments.get("path"));
        assertEquals("WORKER_SCOPE_DENIED", probe.call(args("path", "src/Hidden.bsl")).code());
        assertEquals(1, probe.base.dispatches.get());
    }

    @Test public void editPublishesOnlyWorkerPermittedOverrideAndPreservesTargetedArguments() throws Exception {
        EditFileTool real = new EditFileTool();
        assertFalse(properties(schema(real)).getAsJsonObject("allow_metadata_descriptor_edit").has("enum"));
        Probe probe = new Probe(real);
        assertSurface(probe.definition(), "path content old_text new_text edits create", "path");
        JsonObject edit = args("path", "src/Module.bsl");
        edit.addProperty("old_text", "original");
        edit.addProperty("new_text", "edited");
        edit.addProperty("allow_metadata_descriptor_edit", false);
        assertFalse(probe.call(edit).error());
        assertEquals("original", probe.base.lastArguments.get("old_text"));
        assertEquals("edited", probe.base.lastArguments.get("new_text"));
        edit.addProperty("allow_metadata_descriptor_edit", true);
        ToolExecutionResult denied = probe.call(edit);
        assertEquals("WORKER_SCOPE_DENIED", denied.code());
        assertTrue(denied.message().contains("allow_metadata_descriptor_edit"));
        assertEquals(1, probe.base.dispatches.get());
    }

    @Test public void writePublishesTrueOverwriteAndRetainsFullContentDispatch() throws Exception {
        WriteTool real = new WriteTool();
        Probe probe = new Probe(real);
        assertTrue(properties(schema(real)).has("allow_supported_object_edit"));
        assertSurface(probe.definition(), "path content overwrite allow_empty", "path content overwrite");
        assertTrue(required(probe.definition()).contains("overwrite"));
        assertEquals(array(true), properties(probe.definition().inputSchema())
                .getAsJsonObject("overwrite").getAsJsonArray("enum"));
        JsonObject write = args("path", "src/Module.bsl");
        write.addProperty("content", "replacement");
        write.addProperty("overwrite", true);
        assertFalse(probe.call(write).error());
        assertEquals(true, probe.base.lastArguments.get("overwrite"));
        assertEquals("replacement", probe.base.lastArguments.get("content"));
        write.addProperty("allow_supported_object_edit", true);
        ToolExecutionResult denied = probe.call(write);
        assertEquals("WORKER_SCOPE_DENIED", denied.code());
        assertTrue(denied.message().contains("allow_supported_object_edit"));
        assertTrue(denied.message().contains("Omit"));
        assertEquals(1, probe.base.dispatches.get());
        write.remove("allow_supported_object_edit");
        // The actual handler rejects false before touching workspace services.
        probe.base.available = Map.of("write_file", real);
        ScopedWorkerToolRuntime actual = probe.base.tools(probe.spec, ignored -> { });
        write.addProperty("overwrite", false);
        assertEquals("TOOL_EXECUTION_FAILED", actual.execute("write_file", write, CancellationToken.none())
                .toCompletableFuture().get(5, TimeUnit.SECONDS).code());
    }

    @Test public void bslRequiresProjectAndNormalizesSrcRelativeModule() throws Exception {
        Probe probe = new Probe(new BslGetMethodBodyTool());
        assertSurface(probe.definition(), "projectName filePath name names kind start_line context_lines body_offset expected_body_sha256", "projectName filePath");
        assertTrue(required(probe.definition()).contains("projectName"));
        JsonObject request = args("projectName", "LogicalProject");
        request.addProperty("filePath", "Module.bsl");
        request.addProperty("name", "Check");
        assertFalse(probe.call(request).error());
        assertEquals("Module.bsl", probe.base.lastArguments.get("filePath"));
        assertEquals("Check", probe.base.lastArguments.get("name"));
        request.addProperty("projectName", "OtherProject");
        assertEquals("WORKER_SCOPE_DENIED", probe.call(request).code());
        assertEquals(1, probe.base.dispatches.get());
    }

    @Test public void diagnosticsPublishesAndUsesAssignedProjectDefaults() throws Exception {
        Probe probe = new Probe(new GetDiagnosticsTool());
        assertSurface(probe.definition(), "scope path file project_name object severity max_items wait_ms include_runtime_markers format group_by max_groups check_ids module_paths", "");
        assertEquals(array("project", "file", "module"), properties(probe.definition().inputSchema())
                .getAsJsonObject("scope").getAsJsonArray("enum"));
        JsonObject request = args("scope", "file");
        request.addProperty("file", "src/Module.bsl");
        assertFalse(probe.call(request).error());
        assertEquals("LogicalProject", probe.base.lastArguments.get("project_name"));
        assertEquals("LogicalProject/src/Module.bsl", probe.base.lastArguments.get("path"));
        assertFalse(probe.base.lastArguments.containsKey("file"));
        request.addProperty("scope", "all");
        assertEquals("WORKER_SCOPE_DENIED", probe.call(request).code());
        assertEquals(1, probe.base.dispatches.get());
    }

    @Test public void testsPublishAssignedSelectionAndRejectGlobalOnlyCapabilities() throws Exception {
        RunYaxunitTestsTool real = new RunYaxunitTestsTool();
        assertTrue(properties(schema(real)).has("filters"));
        assertTrue(properties(schema(real)).has("junit_xml_path"));
        assertTrue(properties(schema(real)).has("async"));
        Probe probe = new Probe(real);
        assertSurface(probe.definition(), "project_name tests expected_contexts expected_count allow_all_tests timeout_s startup_timeout_s update_database expected_delivery keep_connected", "project_name tests");
        JsonObject properties = properties(probe.definition().inputSchema());
        assertTrue(required(probe.definition()).contains("project_name"));
        assertTrue(required(probe.definition()).contains("tests"));
        assertFalse(properties.has("filters"));
        assertFalse(properties.has("junit_xml_path"));
        assertTrue("Reject undeclared YAxUnit properties in the published schema",
                probe.definition().inputSchema().has("additionalProperties"));
        assertFalse(probe.definition().inputSchema().get("additionalProperties").getAsBoolean());
        assertFalse("Preserve the broader global UI schema", schema(real).has("additionalProperties"));
        JsonObject tests = properties.getAsJsonObject("tests");
        assertEquals(1, tests.get("minItems").getAsInt());
        assertTrue(tests.get("uniqueItems").getAsBoolean());
        assertEquals(array("Suite.Happy", "Suite.Second"), tests.getAsJsonObject("items").getAsJsonArray("enum"));
        for (String flag : new String[] {"allow_all_tests", "update_database"}) {
            assertEquals(array(false), properties.getAsJsonObject(flag).getAsJsonArray("enum"));
        }
        JsonObject request = args("project_name", "LogicalProject");
        request.add("tests", array("Suite.Happy"));
        request.addProperty("allow_all_tests", false);
        request.addProperty("update_database", false);
        assertFalse(probe.call(request).error());
        assertEquals(false, probe.base.lastArguments.get("allow_all_tests"));
        assertEquals(false, probe.base.lastArguments.get("update_database"));
        for (String field : new String[] {"filters", "junit_xml_path", "allow_all_tests", "update_database", "async"}) {
            JsonObject forbidden = request.deepCopy();
            if (field.equals("filters") || field.equals("junit_xml_path")) forbidden.addProperty(field, "unused");
            else forbidden.addProperty(field, true);
            assertEquals("WORKER_SCOPE_DENIED", probe.call(forbidden).code());
        }
        JsonObject wider = request.deepCopy();
        wider.add("tests", array("Suite.Unassigned"));
        assertEquals("WORKER_SCOPE_DENIED", probe.call(wider).code());
        JsonObject duplicate = request.deepCopy();
        duplicate.add("tests", array("Suite.Happy", "Suite.Happy"));
        assertEquals("WORKER_SCOPE_DENIED", probe.call(duplicate).code());
        assertEquals(1, probe.base.dispatches.get());
    }

    @Test public void localNumericBoundsDescribeExistingHandlerLimits() {
        JsonObject bsl = properties(schema(new BslGetMethodBodyTool()));
        assertTrue("Declare the existing start_line minimum", bsl.getAsJsonObject("start_line").has("minimum"));
        assertTrue("Declare the existing context_lines minimum", bsl.getAsJsonObject("context_lines").has("minimum"));
        assertEquals(1, bsl.getAsJsonObject("start_line").get("minimum").getAsInt());
        assertEquals(0, bsl.getAsJsonObject("context_lines").get("minimum").getAsInt());
        JsonObject runner = properties(schema(new RunYaxunitTestsTool()));
        assertEquals(Integer.MAX_VALUE, runner.getAsJsonObject("expected_count").get("maximum").getAsInt());
        JsonObject timeout = runner.getAsJsonObject("timeout_s");
        assertEquals(1, timeout.get("minimum").getAsInt());
        assertEquals(Integer.MAX_VALUE, timeout.get("maximum").getAsInt());
        assertEquals(300, RunYaxunitTestsTool.executionTimeoutSeconds(Map.of()));
        assertEquals(Integer.MAX_VALUE, RunYaxunitTestsTool.executionTimeoutSeconds(Map.of("timeout_s", Integer.MAX_VALUE)));
        assertThrows(RuntimeException.class, () -> RunYaxunitTestsTool.executionTimeoutSeconds(Map.of("timeout_s", 0)));
        assertThrows(RuntimeException.class, () -> RunYaxunitTestsTool.executionTimeoutSeconds(Map.of("timeout_s", 2147483648L)));
        new BslMethodBodyRequest("LogicalProject", "Module.bsl", "Check", "any", 0, 1).validate();
        assertThrows(RuntimeException.class,
                () -> new BslMethodBodyRequest("LogicalProject", "Module.bsl", "Check", "any", -1, 1).validate());
        assertThrows(RuntimeException.class,
                () -> new BslMethodBodyRequest("LogicalProject", "Module.bsl", "Check", "any", 0, 0).validate());
    }

    @Test public void architectQuestionDeclaresTextLimitsAndPerformsActualHandoff() throws Exception {
        EmbeddedWorkerBackendTest.Fixture fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        JsonObject spec = fixture.spec("architect-contract");
        spec.add("allowed_tools", array("ask_architect"));
        AtomicReference<JsonObject> received = new AtomicReference<>();
        ScopedWorkerToolRuntime runtime = fixture.tools(spec, received::set);
        ToolDefinition definition = runtime.tools().get(0);
        recordDefinition(definition);
        assertSurface(definition, "reason question evidence impact options partial_work", "reason question evidence impact options partial_work");
        assertTrue(definition.description().contains("UTF-16"));
        assertTrue(definition.description().contains("code points"));
        for (String field : new String[] {"question", "evidence", "impact", "options", "partial_work"}) {
            JsonObject property = properties(definition.inputSchema()).getAsJsonObject(field);
            assertEquals(1, property.get("minLength").getAsInt());
            assertEquals(16000, property.get("maxLength").getAsInt());
        }
        JsonObject question = question();
        ToolExecutionResult result = runtime.execute("ask_architect", question, CancellationToken.none())
                .toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(result.error());
        assertNotNull(received.get().get("question_id"));
        received.set(null);
        question.addProperty("partial_work", " ");
        assertTrue(runtime.execute("ask_architect", question, CancellationToken.none())
                .toCompletableFuture().get(5, TimeUnit.SECONDS).error());
        assertNull(received.get());
        JsonObject unicode = question();
        unicode.addProperty("evidence", "\uD83D\uDE00".repeat(8001));
        assertEquals(8001, unicode.get("evidence").getAsString().codePointCount(0, 16002));
        assertThrows(IllegalArgumentException.class, () -> ArchitectQuestionTool.validate(unicode));
        JsonObject boundary = question();
        boundary.addProperty("evidence", "\uD83D\uDE00".repeat(8000));
        ArchitectQuestionTool.validate(boundary);
    }

    private final class Probe {
        final EmbeddedWorkerBackendTest.Fixture base = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final JsonObject spec;
        final ScopedWorkerToolRuntime runtime;
        final String name;
        final java.util.Set<String> globalRequired = new java.util.HashSet<>();

        Probe(ITool real) throws Exception {
            name = real.getName();
            JsonObject globalSchema = schema(real);
            if (globalSchema.has("required")) {
                for (var value : globalSchema.getAsJsonArray("required")) globalRequired.add(value.getAsString());
            }
            spec = base.spec("tool-contract");
            spec.add("allowed_tools", array(name, "ask_architect"));
            if ("run_yaxunit_tests".equals(name)) {
                spec.getAsJsonObject("assignment").add("tests", array("Suite.Happy", "Suite.Second"));
            }
            base.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("Domain boundary reached"));
            base.available = Map.of(name, base.tool(name, real.getParameterSchema()));
            runtime = base.tools(spec, ignored -> { });
            recordDefinition(definition());
        }

        ToolDefinition definition() {
            return runtime.tools().stream().filter(value -> value.name().equals(name)).findFirst().orElseThrow();
        }

        ToolExecutionResult call(JsonObject arguments) throws Exception {
            ToolExecutionResult result = runtime.execute(name, arguments, CancellationToken.none())
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
            if (!result.error()) assertTrue("Normalized arguments miss global required fields", base.lastArguments.keySet().containsAll(globalRequired));
            return result;
        }
    }

    static void recordDefinition(ToolDefinition definition) throws java.io.IOException {
        String directory = System.getProperty("worker.contract.schema.dir");
        if (directory == null) return;
        java.nio.file.Path output = java.nio.file.Path.of(directory);
        java.nio.file.Files.createDirectories(output);
        java.nio.file.Files.writeString(output.resolve(definition.name() + ".json"),
                definition.inputSchema().toString(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void assertSurface(ToolDefinition definition, String fields, String required) {
        java.util.Set<String> expectedFields = fields.isEmpty() ? java.util.Set.of() : java.util.Set.of(fields.split(" "));
        java.util.Set<String> expectedRequired = required.isEmpty() ? java.util.Set.of() : java.util.Set.of(required.split(" "));
        assertEquals("Review newly exposed worker properties", expectedFields, properties(definition.inputSchema()).keySet());
        assertEquals("Review changed worker required fields", expectedRequired, required(definition));
    }

    private static JsonObject question() {
        JsonObject question = args("reason", "missing_information");
        for (String field : new String[] {"question", "evidence", "impact", "options", "partial_work"}) {
            question.addProperty(field, "Concrete synthetic " + field);
        }
        return question;
    }

    private static JsonObject schema(ITool tool) {
        return JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject();
    }

    private static JsonObject properties(JsonObject schema) {
        return schema.getAsJsonObject("properties");
    }

    private static java.util.Set<String> required(ToolDefinition definition) {
        java.util.Set<String> result = new java.util.HashSet<>();
        for (var value : definition.inputSchema().getAsJsonArray("required")) result.add(value.getAsString());
        return result;
    }

    private static JsonObject args(String key, String value) {
        JsonObject result = new JsonObject();
        result.addProperty(key, value);
        return result;
    }

    private static JsonArray array(String... values) {
        JsonArray result = new JsonArray();
        for (String value : values) result.add(value);
        return result;
    }

    private static JsonArray array(boolean value) {
        JsonArray result = new JsonArray();
        result.add(value);
        return result;
    }
}

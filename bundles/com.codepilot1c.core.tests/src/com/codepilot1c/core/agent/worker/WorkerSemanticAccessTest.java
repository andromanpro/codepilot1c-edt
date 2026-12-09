// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Proxy;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.eclipse.core.resources.IProject;
import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.bsl.BslGetMethodBodyTool;
import com.codepilot1c.core.tools.metadata.CreateMetadataTool;
import com.codepilot1c.core.tools.metadata.EdtValidateRequestTool;
import com.codepilot1c.core.tools.metadata.GetPlatformDocumentationTool;
import com.codepilot1c.core.tools.workspace.SearchInCodeTool;
import com.codepilot1c.core.tools.extension.ExtensionManageTool;
import com.codepilot1c.core.tools.dcs.DcsManageTool;
import com.codepilot1c.core.tools.development.EdtExternalBuildTool;
import com.codepilot1c.core.tools.development.EdtSpreadsheetTool;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class WorkerSemanticAccessTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void aClosedParentIsReportedAsChangedContextBeforeDispatch() throws Exception {
        Fixture fixture = new Fixture(new SearchInCodeTool()).withParent();
        fixture.assignment.add("semantic_read_projects", array("parent"));
        var runtime = fixture.runtime();
        fixture.parentProject = null;
        var result = call(runtime, "edt_search_in_code", fields("projectName", "ParentERP", "query", "PublicApi"));
        assertEquals("WORKER_CONTEXT_CHANGED", result.code());
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void assignedProjectDiscoveryUsesTheFixedProjectAndRejectsAnotherProject() throws Exception {
        Fixture fixture = new Fixture(new SearchInCodeTool());
        fixture.assignment.add("semantic_read_projects", array("task"));
        var runtime = fixture.runtime();
        JsonObject request = fields("query", "PublicApi");
        assertFalse(call(runtime, "edt_search_in_code", request).error());
        assertEquals("LogicalProject", fixture.base.lastArguments.get("projectName"));
        request.addProperty("projectName", "OtherProject");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_search_in_code", request).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void discoveryRequiresAnExplicitArchitectGrant() throws Exception {
        Fixture fixture = new Fixture(new SearchInCodeTool());
        assertThrows(IllegalArgumentException.class, fixture::runtime);
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void platformReferenceUsesOnlyTheAssignedProject() throws Exception {
        var tool = new GetPlatformDocumentationTool();
        String name = tool.getName();
        Fixture fixture = new Fixture(tool).withParent();
        var runtime = fixture.runtime();
        JsonObject schema = runtime.tools().stream().filter(def -> name.equals(def.name()))
                .findFirst().orElseThrow().inputSchema();
        assertEquals(array("LogicalProject"), schema.getAsJsonObject("properties")
                .getAsJsonObject("project").getAsJsonArray("enum"));
        assertEquals(array(), schema.getAsJsonArray("required"));

        JsonObject request = fields("global_name", "WriteJSON");
        assertFalse(call(runtime, name, request).error());
        assertEquals("LogicalProject", fixture.base.lastArguments.get("project"));
        assertEquals("WriteJSON", fixture.base.lastArguments.get("global_name"));
        for (String project : List.of("ParentERP", "OtherProject")) {
            request.addProperty("project", project);
            assertEquals("WORKER_SCOPE_DENIED", call(runtime, name, request).code());
        }
        assertEquals(1, fixture.base.dispatches.get());

        fixture.specification.add("allowed_tools", array("ask_architect"));
        var unassigned = fixture.runtime();
        assertTrue(unassigned.tools().stream().noneMatch(def -> name.equals(def.name())));
        assertEquals("UNKNOWN_TOOL", call(unassigned, name, fields("global_name", "WriteJSON")).code());
    }

    @Test public void semanticModuleReadPinsNewSourcesBeforeDependentActions() throws Exception {
        Fixture fixture = new Fixture(new BslGetMethodBodyTool());
        fixture.assignment.add("semantic_read_projects", array("task"));
        var runtime = fixture.runtime();
        JsonObject request = fields("projectName", "LogicalProject", "filePath", "Hidden.bsl", "name", "PublicApi");
        assertFalse(call(runtime, "bsl_get_method_body", request).error());
        assertEquals("Hidden.bsl", fixture.base.lastArguments.get("filePath"));
        assertEquals(1, runtime.verification().getAsJsonObject("discovered_context").size());
        Files.writeString(fixture.base.root.resolve("src/Hidden.bsl"), "changed after the API read");
        assertEquals("WORKER_CONTEXT_CHANGED", call(runtime, "bsl_get_method_body", request).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void batchMethodReadKeepsTheSameSourceScopeAndPinsItsSnapshot() throws Exception {
        Fixture fixture = new Fixture(new BslGetMethodBodyTool());
        fixture.assignment.add("semantic_read_projects", array("task"));
        var runtime = fixture.runtime();
        JsonObject request = fields("projectName", "LogicalProject", "filePath", "Hidden.bsl");
        request.add("names", array("First", "Missing", "Second"));
        assertFalse(call(runtime, "bsl_get_method_body", request).error());
        assertEquals(3, ((List<?>) fixture.base.lastArguments.get("names")).size());
        request.addProperty("filePath", "../outside.bsl");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "bsl_get_method_body", request).code());
        request.addProperty("filePath", "Hidden.bsl");
        Files.writeString(fixture.base.root.resolve("src/Hidden.bsl"), "changed after batch read");
        assertEquals("WORKER_CONTEXT_CHANGED", call(runtime, "bsl_get_method_body", request).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void creationIsConfinedToExactAssignedMetadataObjects() throws Exception {
        Fixture fixture = new Fixture(new CreateMetadataTool());
        fixture.assignment.add("metadata_objects", array("DataProcessor.Allowed"));
        var runtime = fixture.runtime();
        JsonObject request = fields("project", "LogicalProject", "kind", "DataProcessor", "name", "Allowed", "validation_token", "fixture");
        assertFalse(call(runtime, "create_metadata", request).error());
        assertEquals("DataProcessor.Allowed", fixture.base.lastArguments.get("expected_fqn"));
        request.addProperty("expected_fqn", "DataProcessor.Other");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "create_metadata", request).code());
        request.remove("expected_fqn");
        request.addProperty("name", "Other");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "create_metadata", request).code());
        request.addProperty("name", "Allowed.Injected");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "create_metadata", request).code());
        request.addProperty("project", "ParentProject");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "create_metadata", request).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void validationChecksItsPayloadAndTheAssignedOperationBeforeIssuingAToken() throws Exception {
        Fixture fixture = new Fixture(new EdtValidateRequestTool(), new CreateMetadataTool());
        fixture.assignment.add("metadata_objects", array("DataProcessor.Allowed"));
        var runtime = fixture.runtime();
        JsonObject request = fields("project", "LogicalProject", "operation", "create_metadata");
        JsonObject payload = fields("project", "LogicalProject", "kind", "DataProcessor", "name", "Allowed");
        request.add("payload", payload);
        assertFalse(call(runtime, "edt_validate_request", request).error());
        payload.addProperty("project", "OtherProject");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_validate_request", request).code());
        payload.addProperty("project", "LogicalProject");
        payload.addProperty("name", "Other");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_validate_request", request).code());
        request.addProperty("operation", "delete_metadata");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_validate_request", request).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void exploreCannotAcquireSemanticMutationTools() throws Exception {
        Fixture fixture = new Fixture(new CreateMetadataTool());
        fixture.specification.addProperty("profile", "explore");
        fixture.assignment.add("write_files", array());
        fixture.assignment.add("metadata_objects", array("DataProcessor.Allowed"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.specification));
    }

    @Test public void extensionOperationsRequireAnAssignedParent() throws Exception {
        Fixture fixture = new Fixture(new ExtensionManageTool());
        fixture.assignment.add("metadata_objects", array("Document.Purchase"));
        assertThrows(IllegalArgumentException.class, fixture::runtime);
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void extensionAdoptionPinsTheValidationBaseAndTheWritableExtension() throws Exception {
        Fixture fixture = new Fixture(new ExtensionManageTool()).withParent();
        fixture.assignment.add("metadata_objects", array("Document.Purchase"));
        var runtime = fixture.runtime();
        JsonObject request = fields("command", "adopt", "source_object_fqn", "Document.Purchase", "validation_token", "fixture");
        assertFalse(call(runtime, "extension_manage", request).error());
        assertEquals("ParentERP", fixture.base.lastArguments.get("project"));
        assertEquals("ParentERP", fixture.base.lastArguments.get("base_project"));
        assertEquals("LogicalProject", fixture.base.lastArguments.get("extension_project"));
        assertEquals(AgentCapability.MUTATING, fixture.base.lastContext.delegationCeiling());
        JsonObject properties = runtime.tools().stream().filter(tool -> "extension_manage".equals(tool.name()))
                .findFirst().orElseThrow().inputSchema().getAsJsonObject("properties");
        assertFalse(properties.has("project"));
        assertFalse(properties.has("base_project"));
        assertFalse(properties.has("extension_project"));
        assertEquals(array("adopt", "set_state"), properties.getAsJsonObject("command").getAsJsonArray("enum"));
    }

    @Test public void extensionScopeRejectsForeignProjectsObjectsAndLifecycleCommands() throws Exception {
        Fixture fixture = new Fixture(new ExtensionManageTool()).withParent();
        fixture.assignment.add("metadata_objects", array("Document.Purchase"));
        var runtime = fixture.runtime();
        JsonObject request = fields("command", "adopt", "source_object_fqn", "Document.Purchase", "validation_token", "fixture");
        for (String key : List.of("project", "base_project", "extension_project")) {
            JsonObject foreign = request.deepCopy();
            foreign.addProperty(key, "OtherProject");
            assertEquals("WORKER_SCOPE_DENIED", call(runtime, "extension_manage", foreign).code());
        }
        for (String command : List.of("create", "list_projects", "list_objects")) {
            request.addProperty("command", command);
            assertEquals("WORKER_SCOPE_DENIED", call(runtime, "extension_manage", request).code());
        }
        request.addProperty("command", "adopt");
        request.addProperty("source_object_fqn", "Document.Other");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "extension_manage", request).code());
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void extensionValidationNormalizesTheSamePayloadBeforeTokenIssuance() throws Exception {
        Fixture fixture = new Fixture(new ExtensionManageTool(), new EdtValidateRequestTool()).withParent();
        fixture.assignment.add("metadata_objects", array("Document.Purchase"));
        var runtime = fixture.runtime();
        JsonObject request = fields("operation", "extension_manage");
        var validationSchema=runtime.tools().stream().filter(tool->"edt_validate_request".equals(tool.name())).findFirst().orElseThrow().inputSchema();
        assertFalse(validationSchema.getAsJsonArray("required").contains(new com.google.gson.JsonPrimitive("project")));
        JsonObject payload = fields("command", "set_state", "source_object_fqn", "Document.Purchase", "property_name", "Synonym", "state", "EXTENDED");
        request.add("payload", payload);
        assertFalse(call(runtime, "edt_validate_request", request).error());
        assertEquals("ParentERP", fixture.base.lastArguments.get("project"));
        Map<?, ?> normalized = (Map<?, ?>) fixture.base.lastArguments.get("payload");
        assertEquals("ParentERP", normalized.get("project"));
        assertEquals("ParentERP", normalized.get("base_project"));
        assertEquals("LogicalProject", normalized.get("extension_project"));
        payload.addProperty("source_object_fqn", "Document.Other");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_validate_request", request).code());
        payload.addProperty("source_object_fqn", "Document.Purchase");
        payload.addProperty("extension_project", "OtherProject");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_validate_request", request).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void dcsCommandsStayWithinTheAssignedOwner() throws Exception {
        Fixture fixture = new Fixture(new DcsManageTool());
        fixture.assignment.add("metadata_objects", array("Report.PurchaseSummary"));
        var runtime = fixture.runtime();
        JsonObject request = fields("command", "get_summary", "owner_fqn", "Report.PurchaseSummary");
        assertFalse(call(runtime, "dcs_manage", request).error());
        assertEquals("LogicalProject", fixture.base.lastArguments.get("project"));
        request.addProperty("command", "create_schema");
        request.addProperty("validation_token", "fixture");
        assertFalse(call(runtime, "dcs_manage", request).error());
        request.addProperty("owner_fqn", "Report.Other");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "dcs_manage", request).code());
        request.addProperty("owner_fqn", "Report.PurchaseSummary");
        request.addProperty("command", "unknown");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "dcs_manage", request).code());
        assertEquals(2, fixture.base.dispatches.get());
    }

    @Test public void dcsReadsPreserveEvidenceAndCannotIssueMutationTokens() throws Exception {
        Fixture fixture = new Fixture(new DcsManageTool(), new EdtValidateRequestTool());
        fixture.assignment.add("metadata_objects", array("Report.PurchaseSummary"));
        var runtime = fixture.runtime();
        JsonObject request = fields("project", "LogicalProject", "operation", "dcs_manage");
        JsonObject payload = fields("project", "LogicalProject", "command", "get_summary", "owner_fqn", "Report.PurchaseSummary");
        request.add("payload", payload);
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_validate_request", request).code());
        assertFalse(WorkerSemanticAccess.isMutation("dcs_manage", Map.of("command", "get_summary")));
        assertFalse(WorkerSemanticAccess.isMutation("dcs_manage", Map.of("command", "list_nodes")));
        payload.addProperty("command", "upsert_dataset");
        assertTrue(WorkerSemanticAccess.isMutation("dcs_manage", Map.of("command", "upsert_dataset")));
        assertFalse(call(runtime, "edt_validate_request", request).error());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void assignedExternalBuildKeepsTheBaseProjectAndArtifactUnderHostControl() throws Exception {
        var tool = new EdtExternalBuildTool();
        String name = tool.getName();
        Fixture fixture = new Fixture(tool).withParent();
        assertThrows(IllegalArgumentException.class, fixture::runtime);
        fixture.assignment.addProperty("external_artifact_fqn", "ExternalReport.Проверка");
        fixture.assignment.add("metadata_objects", array("ExternalReport.Проверка"));
        var runtime = fixture.runtime();
        JsonObject schema = runtime.tools().stream().filter(definition -> name.equals(definition.name()))
                .findFirst().orElseThrow().inputSchema();
        assertFalse(schema.get("additionalProperties").getAsBoolean());
        assertTrue(schema.getAsJsonObject("properties").keySet().isEmpty());
        assertFalse(call(runtime, name, new JsonObject()).error());
        assertEquals(Map.of("project", "ParentERP", "external_project", "LogicalProject",
                "object_fqn", "ExternalReport.Проверка"), fixture.base.lastArguments);
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, name, fields("action", "cleanup")).code());
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, name, fields("project", "OtherProject")).code());
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, name,
                fields("object_fqn", "ExternalReport.Other")).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void spreadsheetDispatchUsesTheExactAssignedTemplateAndProject() throws Exception {
        Fixture fixture = new Fixture(new EdtSpreadsheetTool()).withParent();
        assertThrows(IllegalArgumentException.class, fixture::runtime);
        fixture.withSpreadsheet();
        var runtime = fixture.runtime();
        String tool = "edt_spreadsheet";
        String template = "DataProcessor.Purchases.Template.Order";
        JsonObject schema = runtime.tools().stream().filter(def -> tool.equals(def.name()))
                .findFirst().orElseThrow().inputSchema();
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals(array(template), properties.getAsJsonObject("template_fqn").getAsJsonArray("enum"));
        assertEquals(array("LogicalProject"), properties.getAsJsonObject("project").getAsJsonArray("enum"));

        JsonObject request = fields("template_fqn", template);
        assertFalse(call(runtime, tool, request).error());
        assertEquals("LogicalProject", fixture.base.lastArguments.get("project"));
        request.addProperty("project", "ParentERP");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, tool, request).code());
        request.remove("project");
        request.addProperty("template_fqn", "DataProcessor.Purchases.Template.Other");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, tool, request).code());
        request.addProperty("template_fqn", template);
        fixture.base.linkOutside.set(true);
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, tool, request).code());
        fixture.base.linkOutside.set(false);
        Files.writeString(fixture.base.root.resolve("src/DataProcessors/Purchases/Templates/Order/Template.mxl"),
                "Unassigned legacy source");
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, tool, request).code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void spreadsheetCanPreviewButCannotWriteWithMissingPreviewHash() throws Exception {
        Fixture fixture = new Fixture(new EdtSpreadsheetTool()).withSpreadsheet();
        var runtime = fixture.runtime();
        JsonObject request = fields("template_fqn", "DataProcessor.Purchases.Template.Order");
        request.add("patch", new JsonObject());
        assertFalse(call(runtime, "edt_spreadsheet", request).error());
        assertFalse(WorkerSemanticAccess.isMutation("edt_spreadsheet", Map.of("patch", Map.of())));
        request.addProperty("apply", true);
        assertEquals("WORKER_SCOPE_DENIED", call(runtime, "edt_spreadsheet", request).code());
        assertEquals(1, fixture.base.dispatches.get());

        JsonObject receipt = new JsonObject();
        receipt.addProperty("applied", true);
        receipt.add("export", fields("state", "pending"));
        fixture.base.action = arguments -> CompletableFuture.completedFuture(ToolResult.success(receipt.toString(), receipt));
        request.addProperty("expected_preview_sha256", "a".repeat(64));
        var result = call(runtime, "edt_spreadsheet", request);
        assertEquals(ToolExecutionResult.RETURN_CONTROL, result.code());
        assertEquals("pending", runtime.verification().getAsJsonObject("native_failure").get("export_state").getAsString());
        assertEquals(ToolExecutionResult.RETURN_CONTROL, call(runtime, "edt_spreadsheet", request).code());
        assertEquals(2, fixture.base.dispatches.get());
    }

    @Test public void completedSpreadsheetExportKeepsControlWithTheWorker() throws Exception {
        Fixture fixture = new Fixture(new EdtSpreadsheetTool()).withSpreadsheet();
        JsonObject receipt = new JsonObject();
        receipt.addProperty("applied", true);
        receipt.add("export", fields("state", "completed"));
        fixture.base.action = arguments -> CompletableFuture.completedFuture(ToolResult.success(receipt.toString(), receipt));
        var runtime = fixture.runtime();
        JsonObject request = fields("template_fqn", "DataProcessor.Purchases.Template.Order",
                "expected_preview_sha256", "a".repeat(64));
        request.add("patch", new JsonObject());
        request.addProperty("apply", true);
        assertFalse(call(runtime, "edt_spreadsheet", request).error());
        assertFalse(runtime.verification().has("native_failure"));
        request.remove("apply");
        request.remove("patch");
        assertFalse(call(runtime, "edt_spreadsheet", request).error());
        assertEquals(2, fixture.base.dispatches.get());
    }

    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture base = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final JsonObject specification = base.spec("semantic-access");
        final JsonObject assignment = specification.getAsJsonObject("assignment");
        IProject parentProject;

        Fixture(ITool... actual) throws Exception {
            Map<String, ITool> available = new LinkedHashMap<>();
            JsonArray names = new JsonArray();
            for (ITool tool : actual) {
                available.put(tool.getName(), base.tool(tool.getName(), tool.getParameterSchema()));
                names.add(tool.getName());
            }
            names.add("ask_architect");
            specification.add("allowed_tools", names);
            base.available = available;
            base.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("Native boundary reached"));
        }

        Fixture withParent() throws Exception {
            Path parent = temporary.newFolder().toPath().toRealPath();
            Path environment = base.root.resolve("environment.txt");
            Files.writeString(environment, "Synthetic assigned parent and configuration context");
            specification.add("input_files", array("src/Module.bsl", "environment.txt"));
            assignment.add("read_files", array("src/Module.bsl", "environment.txt"));
            assignment.addProperty("schema_version", 2);
            assignment.addProperty("context_revision", "extension-access-1");
            JsonObject declared = fields("project_path", parent.toString());
            declared.add("read_files", array());
            assignment.add("parent_project", declared);
            JsonObject source = fields("id", "environment", "project", "task", "path", "environment.txt", "version", "synthetic-1",
                    "sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(environment))));
            JsonArray sources = new JsonArray();
            sources.add(source);
            assignment.add("context_sources", sources);
            JsonObject evidence = new JsonObject();
            for (String category : List.of("configuration", "platform", "bsp", "rules")) {
                JsonObject item = fields("status", "applicable");
                item.add("source_ids", array("environment"));
                evidence.add(category, item);
            }
            assignment.add("context_evidence", evidence);
            parentProject = (IProject) Proxy.newProxyInstance(IProject.class.getClassLoader(), new Class<?>[] {IProject.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getName" -> "ParentERP";
                        case "isOpen", "exists" -> true;
                        case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(parent.toString());
                        default -> null;
                    });
            return this;
        }

        Fixture withSpreadsheet() throws Exception {
            String path = "src/DataProcessors/Purchases/Templates/Order/Template.mxlx";
            Path file = base.root.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "Native spreadsheet fixture");
            specification.getAsJsonArray("input_files").add(path);
            assignment.getAsJsonArray("write_files").add(path);
            assignment.add("metadata_objects", array("DataProcessor.Purchases"));
            JsonObject outputs = new JsonObject();
            outputs.add("DataProcessor.Purchases", array(path));
            assignment.add("metadata_outputs", outputs);
            return this;
        }

        ScopedWorkerToolRuntime runtime() throws Exception {
            return new ScopedWorkerToolRuntime(new PreparedWorkerTask(specification), base.project,
                    specification.get("profile").getAsString(), "synthetic-job", base.available, ignored -> { }, () -> parentProject);
        }
    }

    private static ToolExecutionResult call(ScopedWorkerToolRuntime runtime, String name, JsonObject arguments) throws Exception {
        return runtime.execute(name, arguments, CancellationToken.none()).toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static JsonObject fields(String... pairs) {
        JsonObject result = new JsonObject();
        for (int index = 0; index < pairs.length; index += 2) result.addProperty(pairs[index], pairs[index + 1]);
        return result;
    }

    private static JsonArray array(String... strings) {
        JsonArray result = new JsonArray();
        for (String string : strings) result.add(string);
        return result;
    }
}

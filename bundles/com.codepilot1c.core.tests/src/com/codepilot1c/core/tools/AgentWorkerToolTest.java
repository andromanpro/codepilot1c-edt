/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.tools;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.agent.worker.WorkerBackend;
import com.codepilot1c.core.agent.worker.WorkerService;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;

public class AgentWorkerToolTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private String previous;

    @Before public void enableFixtureWorker() {
        previous = System.getProperty("codepilot.worker.enabled");
        System.setProperty("codepilot.worker.enabled", "true");
    }
    @After public void restoreWorkerSetting() {
        if (previous == null) System.clearProperty("codepilot.worker.enabled");
        else System.setProperty("codepilot.worker.enabled", previous);
    }

    @Test public void schemaRequiresPreparedAssignmentAndAllowsArchitectRevision() {
        JsonObject schema = JsonParser.parseString(new AgentWorkerTool().getParameterSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties");
        JsonObject specification = properties.getAsJsonObject("specification");
        assertTrue(specification.getAsJsonArray("required").contains(new com.google.gson.JsonPrimitive("assignment")));
        JsonObject assignment = specification.getAsJsonObject("properties").getAsJsonObject("assignment");
        assertEquals(assignment, properties.getAsJsonObject("answer").getAsJsonObject("properties").get("revised_assignment"));
        assertFalse(assignment.get("additionalProperties").getAsBoolean());
    }

    @Test public void mixedActionsKeepLegacyConfirmationSemanticsAndSensitivePayloads() {
        AgentWorkerTool tool = new AgentWorkerTool();
        assertTrue(tool.getTags().contains("sensitive"));
        assertFalse(tool.getTags().contains("read-only"));
        assertFalse(tool.isMutating());
        assertFalse(tool.requiresConfirmation());
        assertFalse(tool.isDestructive());
    }

    @Test public void disabledWorkerReturnsFailureWithoutOpeningAService() throws Exception {
        System.setProperty("codepilot.worker.enabled", "false");
        ToolResult result = new AgentWorkerTool().execute(Map.of("action", "list")).get(2, TimeUnit.SECONDS);
        assertFalse(result.isSuccess());
        assertEquals("worker_disabled", result.getErrorMessage());
    }

    @Test public void normalEntrySchemaAllowsTheAlreadyRestrictedMainDeliveryTool() {
        JsonObject schema = JsonParser.parseString(new AgentWorkerTool().getParameterSchema()).getAsJsonObject();
        JsonArray allowed = schema.getAsJsonObject("properties").getAsJsonObject("specification")
                .getAsJsonObject("properties").getAsJsonObject("allowed_tools")
                .getAsJsonObject("items").getAsJsonArray("enum");
        assertTrue(allowed.contains(new com.google.gson.JsonPrimitive("edt_diagnostics")));
        assertTrue(allowed.contains(new com.google.gson.JsonPrimitive("edt_update_extension")));
    }

    @Test public void normalEntryPublishesExtendedPermissionsAndKnowledge() {
        JsonObject schema = JsonParser.parseString(new AgentWorkerTool().getParameterSchema()).getAsJsonObject();
        JsonObject specification = schema.getAsJsonObject("properties").getAsJsonObject("specification").getAsJsonObject("properties");
        JsonArray names = specification.getAsJsonObject("allowed_tools").getAsJsonObject("items").getAsJsonArray("enum");
        for (String name : java.util.List.of("skill", "edt_search_in_code", "create_metadata", "mutate_form_model", "edt_validate_request")) {
            assertTrue("Missing normal-entry tool " + name, names.contains(new com.google.gson.JsonPrimitive(name)));
        }
        JsonObject fields = specification.getAsJsonObject("assignment").getAsJsonObject("properties");
        assertTrue(fields.has("knowledge"));
        assertTrue(fields.has("semantic_read_projects"));
        assertTrue(fields.has("external_artifact_fqn"));
        assertTrue(fields.has("metadata_objects"));
        assertTrue(fields.has("metadata_outputs"));
    }

    @Test public void normalMcpSubmitExecutesTheActualPinnedSkillInItsBackend() throws Exception {
        Path project = temporary.newFolder("extended-worker-project").toPath().toRealPath();
        Files.writeString(project.resolve("Module.bsl"), "fixture");
        JsonObject specification = specification(project);
        JsonArray allowed = specification.getAsJsonArray("allowed_tools");
        allowed.add("skill");
        allowed.add("edt_search_in_code");
        JsonObject assignment = specification.getAsJsonObject("assignment");
        JsonArray projects = new JsonArray(); projects.add("task");
        assignment.add("semantic_read_projects", projects);
        var material = new com.codepilot1c.core.skills.SkillCatalog(project, temporary.newFolder("skill-home").toPath())
                .readMaterial("bsp", "SKILL.md", true);
        JsonObject resource = new JsonObject();
        resource.addProperty("name", material.name());
        resource.addProperty("resource", material.resource());
        resource.addProperty("sha256", material.sha256());
        JsonArray knowledge = new JsonArray(); knowledge.add(resource);
        assignment.add("knowledge", knowledge);
        WorkerBackend backend = (id, spec, checkpoint) -> new WorkerBackend.Run() {
            private final CompletableFuture<JsonObject> completed = executeOnce();
            @Override public CompletableFuture<JsonObject> result() { return completed; }
            private CompletableFuture<JsonObject> executeOnce() {
                try {
                    var assigned = new com.codepilot1c.core.agent.worker.PreparedWorkerTask(spec);
                    var model = (org.eclipse.core.resources.IProject) java.lang.reflect.Proxy.newProxyInstance(
                            org.eclipse.core.resources.IProject.class.getClassLoader(), new Class<?>[] {org.eclipse.core.resources.IProject.class},
                            (proxy, method, arguments) -> switch (method.getName()) {
                                case "exists", "isOpen" -> true;
                                case "getName" -> "ExtendedProject";
                                case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(project.toString());
                                default -> null;
                            });
                    var runtime = new com.codepilot1c.core.agent.worker.ScopedWorkerToolRuntime(assigned, model, "explore", id,
                            Map.of("read_file", new com.codepilot1c.core.tools.file.ReadFileTool(),
                                    "edt_search_in_code", new com.codepilot1c.core.tools.workspace.SearchInCodeTool()), ignored -> { });
                    JsonObject request = new JsonObject(); request.addProperty("name", "bsp");
                    var read = runtime.execute("skill", request, com.codepilot1c.runtime.agent.CancellationToken.none())
                            .toCompletableFuture().get(5, TimeUnit.SECONDS);
                    if (read.error()) throw new IllegalStateException("Assigned skill execution failed");
                    JsonObject result = new JsonObject();
                    result.addProperty("status", "COMPLETED");
                    result.add("verification", runtime.verification());
                    return CompletableFuture.completedFuture(result);
                } catch (Exception failure) {
                    return CompletableFuture.failedFuture(failure);
                }
            }
            @Override public void cancel() { }
        };
        try (WorkerService service = new WorkerService(temporary.newFolder("extended-worker-store").toPath(), project, backend)) {
            ToolResult submitted = new AgentWorkerTool(service).execute(Map.of("action", "submit", "specification",
                    new Gson().fromJson(specification, Map.class))).get();
            assertTrue(submitted.getContentForLlm(), submitted.isSuccess());
            String id = submitted.getStructuredData().get("job_id").getAsString();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!"COMPLETED".equals(service.status(id, false).get("status").getAsString()) && System.nanoTime() < deadline) Thread.sleep(5);
            JsonObject result = service.status(id, true);
            assertEquals("COMPLETED", result.get("status").getAsString());
            JsonObject proof = result.getAsJsonObject("result").getAsJsonObject("verification").getAsJsonArray("knowledge_reads")
                    .get(0).getAsJsonObject();
            assertEquals(material.sha256(), proof.get("sha256").getAsString());
        }
    }

    @Test public void submitUsesMcpNumbersAndReadOnlyCallerCannotMutate() throws Exception {
        Path project = temporary.newFolder("project").toPath();
        Files.writeString(project.resolve("Module.bsl"), "fixture");
        AtomicInteger starts = new AtomicInteger();
        WorkerBackend backend = (id, spec, checkpoint) -> {
            starts.incrementAndGet();
            return new WorkerBackend.Run() {
                @Override public CompletableFuture<JsonObject> result() {
                    JsonObject result = new JsonObject();
                    result.addProperty("status", "COMPLETED");
                    return CompletableFuture.completedFuture(result);
                }
                @Override public void cancel() { }
            };
        };
        try (WorkerService service = new WorkerService(temporary.newFolder("store").toPath(), project, backend)) {
            AgentWorkerTool tool = new AgentWorkerTool(service);
            JsonObject specification = specification(project);
            Map<String, Object> parsed = new Gson().fromJson(specification, new TypeToken<Map<String, Object>>() { }.getType());
            ToolExecutionContext readOnly = new ToolExecutionContext("explore", AgentCapability.READ_ONLY, 0);
            ToolResult denied = tool.execute(Map.of("action", "submit", "specification", parsed), readOnly).get();
            assertEquals("worker_submission_requires_mutating_parent", denied.getErrorMessage());
            assertEquals(0, starts.get());
            ToolResult submitted = tool.execute(Map.of("action", "submit", "specification", parsed)).get();
            assertTrue(submitted.getContentForLlm(), submitted.isSuccess());
            String id = submitted.getStructuredData().get("job_id").getAsString();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!"COMPLETED".equals(service.status(id, false).get("status").getAsString()) && System.nanoTime() < deadline) Thread.sleep(5);
            ToolResult result = tool.execute(Map.of("action", "result", "job_id", id), readOnly).get();
            assertTrue(result.isSuccess());
            assertEquals("COMPLETED", result.getStructuredData().get("status").getAsString());
            assertEquals(1, starts.get());
            JsonObject missing = specification.deepCopy();
            missing.addProperty("request_id", "missing-assignment");
            missing.remove("assignment");
            Map<String, Object> invalid = new Gson().fromJson(missing, new TypeToken<Map<String, Object>>() { }.getType());
            assertFalse(tool.execute(Map.of("action", "submit", "specification", invalid)).get().isSuccess());
            assertEquals(1, starts.get());
        }
    }

    @Test public void auditPublicOverloadsPreserveCancellationAndLegacySuccess() throws Exception {
        Path project = temporary.newFolder("audit-project").toPath();
        Files.writeString(project.resolve("Module.bsl"), "fixture");
        WorkerBackend backend = (id, spec, checkpoint) -> new WorkerBackend.Run() {
            @Override public CompletableFuture<JsonObject> result() {
                JsonObject value = new JsonObject();
                value.addProperty("status", "COMPLETED");
                return CompletableFuture.completedFuture(value);
            }
            @Override public void cancel() { }
        };
        try (WorkerService service = new WorkerService(temporary.newFolder("audit-store").toPath(), project, backend)) {
            String id = service.submit(specification(project)).get("job_id").getAsString();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!"COMPLETED".equals(service.status(id, false).get("status").getAsString()) && System.nanoTime() < deadline) Thread.sleep(5);
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "accepted");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 0);
            var polls = new AtomicInteger();
            var late = new com.codepilot1c.core.edt.development.SourceReceipt.Control(
                    () -> polls.incrementAndGet() > 1, Long.MAX_VALUE, "late-audit-cancel");
            assertThrows(java.io.IOException.class, () -> service.recordAudit(id, audit, late));
            assertFalse(service.status(id, false).has("audits"));
            var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
            cancellation.cancel();
            ToolResult result = new AgentWorkerTool(service).execute(Map.of("action", "audit", "job_id", id,
                    "audit", new Gson().fromJson(audit, Map.class)), ToolExecutionContext.unscoped(), cancellation).get();
            assertFalse(result.isSuccess());
            assertFalse(service.status(id, false).has("audits"));
            AgentWorkerTool tool = new AgentWorkerTool(service);
            Map<String, Object> parameters = Map.of("action", "audit", "job_id", id, "audit", new Gson().fromJson(audit, Map.class));
            assertTrue(tool.execute(parameters).get().isSuccess());
            assertTrue(tool.execute(parameters, ToolExecutionContext.unscoped()).get().isSuccess());
            assertEquals(2, service.status(id, false).getAsJsonArray("audits").size());
        }
    }

    private static JsonObject specification(Path project) throws Exception {
        JsonObject result = new JsonObject();
        result.addProperty("request_id", "mcp-request");
        result.addProperty("task", "Inspect the assigned fixture");
        result.addProperty("project_path", project.toString());
        result.addProperty("profile", "explore");
        result.addProperty("provider_id", "fixture");
        result.addProperty("model", "fixture-model");
        result.addProperty("experiment_arm", "mcp-contract");
        result.addProperty("max_steps", 3);
        result.addProperty("timeout_ms", 5000);
        JsonArray tools = new JsonArray(); tools.add("read_file"); tools.add("ask_architect");
        result.add("allowed_tools", tools);
        JsonArray inputs = new JsonArray(); inputs.add("Module.bsl");
        result.add("input_files", inputs);
        JsonObject assignment = new JsonObject();
        assignment.addProperty("schema_version", 2);
        for (String field : java.util.Set.of("architecture", "configuration", "bsp", "rules", "acceptance_criteria")) {
            assignment.addProperty(field, "Synthetic fixture context");
        }
        assignment.add("read_files", inputs.deepCopy());
        assignment.add("write_files", new JsonArray());
        assignment.add("tests", new JsonArray());
        assignment.addProperty("context_revision", "synthetic1");
        JsonObject source = new JsonObject();
        source.addProperty("id", "fixture");
        source.addProperty("project", "task");
        source.addProperty("path", "Module.bsl");
        source.addProperty("version", "synthetic1");
        source.addProperty("sha256", java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(project.resolve("Module.bsl")))));
        JsonArray sources = new JsonArray();
        sources.add(source);
        assignment.add("context_sources", sources);
        JsonObject evidence = new JsonObject();
        for (String category : java.util.List.of("configuration", "platform", "rules", "bsp")) {
            JsonObject item = new JsonObject();
            JsonArray references = new JsonArray();
            if ("bsp".equals(category)) {
                item.addProperty("status", "not_applicable");
                item.addProperty("reason", "This synthetic read fixture has no BSP calls");
            } else {
                item.addProperty("status", "applicable");
                references.add("fixture");
            }
            item.add("source_ids", references);
            evidence.add(category, item);
        }
        assignment.add("context_evidence", evidence);
        result.add("assignment", assignment);
        return result;
    }
}

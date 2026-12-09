/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.eclipse.core.resources.IProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.edt.development.SourceReceipt;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class WorkerDeliveryCoordinatorTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void versionedAssignmentsDeliverTestAndAuditBothNativeModes() throws Exception {
        for (boolean configuration : List.of(false, true)) {
            Fixture fixture = new Fixture(configuration, true);
            // Serializing and parsing models the persisted queue/resume boundary.
            var persisted = com.google.gson.JsonParser.parseString(fixture.spec.toString()).getAsJsonObject();
            new PreparedWorkerTask(persisted);
            var runtime = fixture.runtime();
            assertFalse(runtime.execute("edit_file", object("path", "src/Module.bsl"), CancellationToken.none()).toCompletableFuture().get().error());
            assertFalse(runtime.execute(configuration ? "edt_diagnostics" : "edt_update_extension", new JsonObject(),
                    CancellationToken.none()).toCompletableFuture().get().error());
            JsonObject tests = object("project_name", "LogicalProject");
            tests.add("tests", array("Suite.Happy"));
            assertFalse(runtime.execute("run_yaxunit_tests", tests, CancellationToken.none()).toCompletableFuture().get().error());
            JsonObject result = new JsonObject();
            result.add("verification", runtime.verification());
            WorkerTestEvidence.verify(persisted, result);
            JsonObject pin = runtime.verification().getAsJsonObject("expected_delivery");
            assertTrue(pin.has("source_identity"));
            assertFalse(pin.has("source_sha256"));
            var receipt = runtime.verification().getAsJsonObject("delivery_receipt");
            assertTrue(receipt.has("protected_source_identity"));
            assertFalse(receipt.has("protected_source_sha256"));
            JsonObject mixed = persisted.deepCopy();
            mixed.getAsJsonObject("assignment").getAsJsonObject("delivery").addProperty("initial_source_sha256", "a".repeat(64));
            assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(mixed));
        }
    }

    @Test public void versionedProtectedSourcesStillBlockUnassignedChanges() throws Exception {
        Fixture fixture = new Fixture(true, true);
        var runtime = fixture.runtime();
        Files.writeString(fixture.base.root.resolve("src/Unexpected.bsl"), "unassigned");
        assertTrue(runtime.execute("edt_diagnostics", new JsonObject(), CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void controlledFlowEditsDeliversAndVerifiesTheAssignedCases() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        JsonObject tests = object("project_name", "LogicalProject");
        tests.add("tests", array("Suite.Happy"));
        assertEquals("WORKER_DELIVERY_REQUIRED", runtime.execute("run_yaxunit_tests", tests,
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.base.dispatches.get());
        assertTrue(runtime.execute("edt_update_extension", object("extension_project", "Other"),
                CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(0, fixture.base.dispatches.get());

        assertFalse(runtime.execute("edit_file", object("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().error());
        assertFalse(runtime.execute("edt_update_extension", new JsonObject(),
                CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals("LogicalProject", fixture.base.lastArguments.get("extension_project"));
        assertEquals("ParentERP", fixture.base.lastArguments.get("base_project"));
        assertEquals("b".repeat(64), fixture.base.lastArguments.get("expected_target_binding"));
        assertEquals(false, fixture.base.lastArguments.get("allow_conflict_override"));
        assertEquals(false, fixture.base.lastArguments.get("async"));
        assertFalse(runtime.execute("run_yaxunit_tests", tests,
                CancellationToken.none()).toCompletableFuture().get().error());
        JsonObject result = new JsonObject();
        result.add("verification", runtime.verification());
        assertTrue(runtime.verification().get("complete").getAsBoolean());
        assertEquals("generation-after", runtime.verification().getAsJsonObject("expected_delivery")
                .get("generation_id").getAsString());
        WorkerTestEvidence.verify(fixture.spec, result);

        runtime.execute("edit_file", object("path", "src/Module.bsl"), CancellationToken.none()).toCompletableFuture().get();
        assertFalse(runtime.verification().get("complete").getAsBoolean());
        assertEquals("WORKER_DELIVERY_REQUIRED", runtime.execute("run_yaxunit_tests", tests,
                CancellationToken.none()).toCompletableFuture().get().code());
    }

    @Test public void changedInitialCheckpointFailsBeforeModelOrMutation() throws Exception {
        Fixture fixture = new Fixture();
        Files.writeString(fixture.base.module, "changed before worker setup");
        assertThrows(IOException.class, fixture::runtime);
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void unassignedSourcesCannotJoinTheNativeDelivery() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        Files.writeString(fixture.base.root.resolve("src/Other.bsl"), "unassigned change");
        assertTrue(runtime.execute("edt_update_extension", new JsonObject(),
                CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void failedOrRacingDeliveryQuarantinesDependentMutations() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        fixture.changeDuringDelivery = true;
        assertEquals("WORKER_DELIVERY_UNVERIFIED", runtime.execute("edt_update_extension", new JsonObject(),
                CancellationToken.none()).toCompletableFuture().get().code());
        assertTrue(runtime.verification().get("requires_state_verification").getAsBoolean());
        assertEquals("WORKER_CONTEXT_CHANGED", runtime.execute("edit_file", object("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(1, fixture.base.dispatches.get());
    }

    @Test public void ambiguousDeliveryPermissionsAreRejected() throws Exception {
        Fixture fixture = new Fixture();
        JsonObject missing = fixture.spec.deepCopy();
        missing.getAsJsonObject("assignment").remove("delivery");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(missing));
        JsonObject both = fixture.spec.deepCopy();
        both.getAsJsonObject("assignment").add("expected_delivery", new JsonObject());
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(both));
        JsonObject otherParent = fixture.spec.deepCopy();
        otherParent.getAsJsonObject("assignment").remove("parent_project");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(otherParent));
    }

    @Test public void mainConfigurationUsesOnlyTheBoundCanonicalUpdateAndFullTestLineage() throws Exception {
        Fixture fixture = new Fixture(true);
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        var definition = runtime.tools().stream().filter(tool -> "edt_diagnostics".equals(tool.name())).findFirst().orElseThrow();
        assertFalse(definition.inputSchema().get("additionalProperties").getAsBoolean());
        assertTrue(definition.inputSchema().getAsJsonObject("properties").isEmpty());
        for (String key : List.of("command", "project_name", "expected_target_binding", "expected_generation_id", "full_reload", "async", "allow_conflict_override")) {
            assertEquals("WORKER_SCOPE_DENIED", runtime.execute("edt_diagnostics", object(key, "unassigned"),
                    CancellationToken.none()).toCompletableFuture().get().code());
        }
        assertEquals(0, fixture.base.dispatches.get());
        runtime.execute("edit_file", object("path", "src/Module.bsl"), CancellationToken.none()).toCompletableFuture().get();
        assertFalse(runtime.execute("edt_diagnostics", new JsonObject(), CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals("update_infobase", fixture.base.lastArguments.get("command"));
        assertEquals("LogicalProject", fixture.base.lastArguments.get("project_name"));
        assertEquals("b".repeat(64), fixture.base.lastArguments.get("expected_target_binding"));
        assertEquals(false, fixture.base.lastArguments.get("full_reload"));
        assertEquals("generation-before", fixture.base.lastArguments.get("expected_generation_id"));
        assertEquals(false, fixture.base.lastArguments.get("allow_conflict_override"));
        assertEquals(false, fixture.base.lastArguments.get("async"));
        assertEquals(false, fixture.base.lastArguments.get("dry_run"));
        JsonObject tests = object("project_name", "LogicalProject");
        tests.add("tests", array("Suite.Happy"));
        assertFalse(runtime.execute("run_yaxunit_tests", tests, CancellationToken.none()).toCompletableFuture().get().error());
        JsonObject result = new JsonObject();
        result.add("verification", runtime.verification());
        WorkerTestEvidence.verify(fixture.spec, result);
        runtime.execute("edit_file", object("path", "src/Module.bsl"), CancellationToken.none()).toCompletableFuture().get();
        assertFalse(runtime.verification().get("complete").getAsBoolean());
        assertEquals("WORKER_DELIVERY_REQUIRED", runtime.execute("run_yaxunit_tests", tests,
                CancellationToken.none()).toCompletableFuture().get().code());
    }

    @Test public void mainConfigurationCannotDeliverUnassignedSourcesOrAnotherNativeKind() throws Exception {
        Fixture fixture = new Fixture(true);
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        Files.writeString(fixture.base.root.resolve("src/Other.bsl"), "unassigned change");
        assertEquals("WORKER_CONTEXT_CHANGED", runtime.execute("edt_diagnostics", new JsonObject(),
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.base.dispatches.get());
        Fixture wrongKind = new Fixture(true);
        wrongKind.observedKind = "extension";
        assertThrows(IOException.class, wrongKind::runtime);
        Fixture wrongOwner = new Fixture(true);
        wrongOwner.observedOwner = "OtherProject";
        assertThrows(IOException.class, wrongOwner::runtime);
    }

    @Test public void mainConfigurationRequiresItsOwnDeliveryToolAndNoParent() throws Exception {
        Fixture fixture = new Fixture(true);
        JsonObject parent = fixture.spec.deepCopy();
        parent.getAsJsonObject("assignment").add("parent_project", object("project_path", fixture.parent.toString()));
        parent.getAsJsonObject("assignment").getAsJsonObject("parent_project").add("read_files", array());
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(parent));
        JsonObject wrongTool = fixture.spec.deepCopy();
        wrongTool.add("allowed_tools", array("edt_update_extension", "run_yaxunit_tests", "ask_architect"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(wrongTool));
        JsonObject noPolicy = fixture.spec.deepCopy();
        noPolicy.getAsJsonObject("assignment").remove("delivery");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(noPolicy));
        JsonObject noGeneration = fixture.spec.deepCopy();
        noGeneration.getAsJsonObject("assignment").getAsJsonObject("delivery").remove("initial_generation_id");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(noGeneration));
    }

    @Test public void extensionDeliveryCanUseOnlyUiCasesBoundToItsParent() throws Exception {
        Fixture fixture = new Fixture();
        fixture.spec.add("allowed_tools", array("edt_update_extension", "edt_ui_run", "ask_architect"));
        JsonObject assignment = fixture.spec.getAsJsonObject("assignment");
        assignment.add("tests", array());
        JsonObject ui = com.google.gson.JsonParser.parseString("""
                {"target":"parent","base_uuid":"11111111-1111-4111-8111-111111111111",
                 "cases":["Print order"],"windows":["Supplier order"],"driver":"testpilot",
                 "forms":["Document.Purchase.Form.ItemForm"],"operation_timeout_s":25,"readiness_timeout_s":90}
                """).getAsJsonObject();
        assignment.add("ui_execution", ui);
        assertEquals(ui, new PreparedWorkerTask(fixture.spec).uiExecution());
        ui.addProperty("target", "task");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
        ui.addProperty("target", "parent");
        assignment.add("tests", array("UnassignedUnitTest"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
    }

    @Test public void mainConfigurationRejectsForeignInitialOrLaterDatabaseGeneration() throws Exception {
        Fixture initial = new Fixture(true);
        initial.generation = "foreign-generation";
        assertThrows(IOException.class, initial::runtime);
        Fixture later = new Fixture(true);
        ScopedWorkerToolRuntime runtime = later.runtime();
        later.generation = "foreign-generation";
        assertTrue(runtime.execute("edt_diagnostics", new JsonObject(), CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(0, later.base.dispatches.get());
    }

    @Test public void mainConfigurationUsesItsOwnLastConfirmedCheckpointForAnotherDelivery() throws Exception {
        Fixture fixture = new Fixture(true);
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        assertFalse(runtime.execute("edt_diagnostics", new JsonObject(), CancellationToken.none()).toCompletableFuture().get().error());
        String delivered = fixture.generation;
        runtime.execute("edit_file", object("path", "src/Module.bsl"), CancellationToken.none()).toCompletableFuture().get();
        assertFalse(runtime.execute("edt_diagnostics", new JsonObject(), CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(delivered, fixture.base.lastArguments.get("expected_generation_id"));
        assertEquals(2, runtime.verification().getAsJsonObject("delivery_receipt").getAsJsonArray("generation_lineage").size());
        JsonObject tests = object("project_name", "LogicalProject");
        tests.add("tests", array("Suite.Happy"));
        assertFalse(runtime.execute("run_yaxunit_tests", tests, CancellationToken.none()).toCompletableFuture().get().error());
        JsonObject result = new JsonObject();
        result.add("verification", runtime.verification());
        WorkerTestEvidence.verify(fixture.spec, result);
        JsonObject tampered = result.deepCopy();
        tampered.getAsJsonObject("verification").getAsJsonObject("delivery_receipt")
                .getAsJsonArray("generation_lineage").get(0).getAsJsonObject().addProperty("generation_before", "foreign-generation");
        assertThrows(IOException.class, () -> WorkerTestEvidence.verify(fixture.spec, tampered));
    }

    @Test public void pairedDeliveryCannotSubstituteAnUnstableOrMissingProtectedCheckpoint() throws Exception {
        Fixture fixture = new Fixture(true);
        var stable = new java.util.concurrent.atomic.AtomicBoolean(true);
        var observations = new java.util.concurrent.atomic.AtomicInteger();
        PreparedWorkerTask task = new PreparedWorkerTask(fixture.spec);
        WorkerDeliveryCoordinator.Observation paired = () -> {
            observations.incrementAndGet();
            var result = new java.util.LinkedHashMap<String, Object>(fixture.observe());
            result.put("protected_source_receipt", SourceReceipt.capture(fixture.base.root, task.writableFiles()));
            result.put("protected_source_snapshot_stable", stable.get());
            return result;
        };
        new WorkerDeliveryCoordinator(task, "LogicalProject", paired, null).initialize();
        assertEquals(1, observations.get());
        stable.set(false);
        assertThrows(IOException.class, () -> new WorkerDeliveryCoordinator(task, "LogicalProject", paired, null).initialize());
        assertThrows(IOException.class,
                () -> new WorkerDeliveryCoordinator(task, "LogicalProject", fixture::observe, null).initialize());
    }

    @Test public void cancellationInsideDeliveryPreparationDoesNotInvokeDelivery() throws Exception {
        Fixture fixture = new Fixture();
        var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        var cancelDuringPrepare = new java.util.concurrent.atomic.AtomicBoolean();
        WorkerDeliveryCoordinator.Observation observation = new WorkerDeliveryCoordinator.Observation() {
            @Override public Map<String, Object> read() throws Exception {
                return fixture.observe();
            }
            @Override public Map<String, Object> read(SourceReceipt.Control active) throws Exception {
                if (cancelDuringPrepare.get()) cancellation.cancel();
                active.check();
                return fixture.observe();
            }
        };
        ScopedWorkerToolRuntime runtime = new ScopedWorkerToolRuntime(new PreparedWorkerTask(fixture.spec),
                fixture.base.project, "code", "cancel-during-prepare", fixture.base.available,
                ignored -> { }, () -> fixture.parentProject,
                (task, name) -> new WorkerDeliveryCoordinator(task, name, observation,
                        () -> SourceReceipt.capture(fixture.base.root, task.writableFiles())));
        assertFalse(cancellation.isCancelled());
        cancelDuringPrepare.set(true);
        var result = runtime.execute("edt_update_extension", new JsonObject(), cancellation).toCompletableFuture().get();
        assertEquals("WORKER_CANCELLED", result.code());
        assertTrue(cancellation.isCancelled());
        assertEquals(0, fixture.base.dispatches.get());
        assertEquals("generation-before", fixture.generation);
        assertFalse(runtime.verification().has("delivery_receipt"));
    }

    @Test public void extensionDeliveryContractUsesRealSchemasAndHostOnlyArguments() throws Exception {
        assertDeliveryContract(false);
    }

    @Test public void configurationDeliveryContractUsesRealSchemasAndHostOnlyArguments() throws Exception {
        assertDeliveryContract(true);
    }

    private void assertDeliveryContract(boolean configuration) throws Exception {
        Fixture fixture = new Fixture(configuration);
        var extension = new com.codepilot1c.core.tools.workspace.EdtUpdateExtensionTool();
        var diagnostics = new com.codepilot1c.core.tools.diagnostics.EdtDiagnosticsTool();
        var tests = new com.codepilot1c.core.tools.workspace.RunYaxunitTestsTool();
        fixture.base.available = Map.of(
                "edit_file", fixture.base.tool("edit_file", new com.codepilot1c.core.tools.file.EditFileTool().getParameterSchema()),
                "run_yaxunit_tests", fixture.base.tool("run_yaxunit_tests", tests.getParameterSchema()),
                "edt_update_extension", fixture.base.tool("edt_update_extension", extension.getParameterSchema()),
                "edt_diagnostics", fixture.base.tool("edt_diagnostics", diagnostics.getParameterSchema()));
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        String name = configuration ? "edt_diagnostics" : "edt_update_extension";
        var definition = runtime.tools().stream().filter(value -> value.name().equals(name)).findFirst().orElseThrow();
        WorkerToolContractTest.recordDefinition(definition);
        assertEquals(java.util.Set.of(), definition.inputSchema().getAsJsonObject("properties").keySet());
        assertTrue(!definition.inputSchema().has("required") || definition.inputSchema().getAsJsonArray("required").isEmpty());
        assertFalse(definition.inputSchema().get("additionalProperties").getAsBoolean());
        assertEquals("WORKER_SCOPE_DENIED", runtime.execute(name, object("command", "launch_app"),
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.base.dispatches.get());
        assertFalse(runtime.execute(name, new JsonObject(), CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(false, fixture.base.lastArguments.get("async"));
        assertEquals(false, fixture.base.lastArguments.get("dry_run"));
        assertEquals(false, fixture.base.lastArguments.get("allow_conflict_override"));
        assertEquals(true, fixture.base.lastArguments.get("keep_connected"));
        assertEquals("b".repeat(64), fixture.base.lastArguments.get("expected_target_binding"));
        JsonObject globalSchema = com.google.gson.JsonParser.parseString(configuration
                ? diagnostics.getParameterSchema() : extension.getParameterSchema()).getAsJsonObject();
        for (var field : globalSchema.getAsJsonArray("required")) {
            assertTrue("Host arguments miss a global required field", fixture.base.lastArguments.containsKey(field.getAsString()));
        }
        if (configuration) {
            assertEquals("update_infobase", fixture.base.lastArguments.get("command"));
            assertEquals("LogicalProject", fixture.base.lastArguments.get("project_name"));
            assertEquals("generation-before", fixture.base.lastArguments.get("expected_generation_id"));
            assertEquals(false, fixture.base.lastArguments.get("full_reload"));
        } else {
            assertEquals("LogicalProject", fixture.base.lastArguments.get("extension_project"));
            assertEquals("ParentERP", fixture.base.lastArguments.get("base_project"));
        }
        JsonObject request = object("project_name", "LogicalProject");
        request.add("tests", array("Suite.Happy"));
        assertFalse(runtime.execute("run_yaxunit_tests", request, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals("generation-after", ((Map<?, ?>) fixture.base.lastArguments.get("expected_delivery")).get("generation_id"));
        assertTrue(runtime.verification().get("complete").getAsBoolean());
    }

    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture base = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final Path parent = temporary.newFolder().toPath().toRealPath();
        final IProject parentProject;
        final JsonObject spec = base.spec("controlled-delivery");
        String generation = "generation-before";
        boolean synchronizedState;
        boolean changeDuringDelivery;
        int reports;
        final boolean configuration;
        final boolean manifest;
        String observedKind;
        String observedOwner = "LogicalProject";

        Fixture() throws Exception {
            this(false);
        }

        Fixture(boolean configuration) throws Exception {
            this(configuration, false);
        }

        Fixture(boolean configuration, boolean manifest) throws Exception {
            this.configuration = configuration;
            this.manifest = manifest;
            synchronizedState = configuration;
            observedKind = configuration ? "configuration" : "extension";
            Path context = base.root.resolve("environment.txt");
            Files.writeString(context, "Synthetic configuration and platform; preserve the assigned native parent");
            parentProject = (IProject) Proxy.newProxyInstance(IProject.class.getClassLoader(), new Class<?>[] {IProject.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getName" -> "ParentERP";
                        case "isOpen", "exists" -> true;
                        case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(parent.toString());
                        default -> null;
                    });
            spec.add("allowed_tools", array("edit_file", "run_yaxunit_tests",
                    configuration ? "edt_diagnostics" : "edt_update_extension", "ask_architect"));
            spec.add("input_files", array("src/Module.bsl", "environment.txt"));
            JsonObject assignment = spec.getAsJsonObject("assignment");
            assignment.addProperty("schema_version", 2);
            assignment.addProperty("context_revision", "controlled-delivery-1");
            assignment.add("read_files", array("src/Module.bsl", "environment.txt"));
            JsonObject declaredParent = object("project_path", parent.toString());
            declaredParent.add("read_files", array());
            if (!configuration) assignment.add("parent_project", declaredParent);
            JsonObject source = object("id", "environment");
            source.addProperty("project", "task");
            source.addProperty("path", "environment.txt");
            source.addProperty("version", "synthetic-1");
            source.addProperty("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(context))));
            JsonArray sources = new JsonArray();
            sources.add(source);
            assignment.add("context_sources", sources);
            JsonObject evidence = new JsonObject();
            for (String category : List.of("configuration", "platform", "rules", "bsp")) {
                JsonObject item = object("status", "applicable");
                item.add("source_ids", array("environment"));
                evidence.add(category, item);
            }
            assignment.add("context_evidence", evidence);
            JsonObject policy = object("mode", configuration ? "native_configuration" : "native_extension");
            policy.addProperty("target_binding", "b".repeat(64));
            com.codepilot1c.core.edt.development.SourceIdentity.receipt(receipt(java.util.Set.of()))
                    .write(policy, "initial_source_sha256", "initial_source_identity");
            if (configuration) policy.addProperty("initial_generation_id", generation);
            assignment.add("delivery", policy);
            base.available = Map.of("edit_file", base.tool("edit_file", "{\"type\":\"object\"}"),
                    "run_yaxunit_tests", base.tool("run_yaxunit_tests", "{\"type\":\"object\",\"properties\":{\"tests\":{},\"allow_all_tests\":{},\"expected_delivery\":{}}}"),
                    "edt_update_extension", base.tool("edt_update_extension", "{\"type\":\"object\",\"properties\":{\"expected_target_binding\":{}}}"),
                    "edt_diagnostics", base.tool("edt_diagnostics", new com.codepilot1c.core.tools.diagnostics.EdtDiagnosticsTool().getParameterSchema()));
            base.action = parameters -> {
                try {
                    if (parameters.containsKey("extension_project") || "update_infobase".equals(parameters.get("command"))) {
                        generation = "generation-after";
                        synchronizedState = true;
                        if (changeDuringDelivery) Files.writeString(base.root.resolve("src/Unassigned.bsl"), "racing change");
                        JsonObject result = object("status", "updated");
                        result.addProperty("updated", true);
                        result.addProperty(configuration ? "project_name" : "extension_project", "LogicalProject");
                        if (configuration) {
                            result.addProperty("update_mode", "incremental");
                            result.addProperty("delivery_scope", "main_configuration");
                            result.addProperty("generation_before", (String) parameters.get("expected_generation_id"));
                        }
                        else result.addProperty("base_project", "ParentERP");
                        result.addProperty("engine", configuration ? com.codepilot1c.core.edt.runtime.EdtRuntimeService.MAIN_CONFIGURATION_ENGINE : "EDT.reloadInfobase");
                        result.addProperty("target_binding", "b".repeat(64));
                        return CompletableFuture.completedFuture(ToolResult.success(result.toString(), result));
                    }
                    if (parameters.containsKey("tests")) return CompletableFuture.completedFuture(report(parameters));
                    Files.writeString(base.module, "edited");
                    synchronizedState = false;
                    return CompletableFuture.completedFuture(ToolResult.success("Edited"));
                } catch (Exception failed) {
                    return CompletableFuture.failedFuture(failed);
                }
            };
        }

        Map<String, Object> observe() throws Exception {
            return Map.of("project", "LogicalProject", "configuration_kind", observedKind, "target_binding", "b".repeat(64),
                    "generation_id", generation, "snapshot_stable", true, "source_snapshot_stable", true,
                    "configuration_synchronized", synchronizedState, "source_receipt", receipt(java.util.Set.of()),
                    "runtime_project", observedOwner);
        }

        ScopedWorkerToolRuntime runtime() throws Exception {
            return new ScopedWorkerToolRuntime(new PreparedWorkerTask(spec), base.project, "code", "job", base.available,
                    ignored -> { }, () -> parentProject,
                    (task, name) -> new WorkerDeliveryCoordinator(task, name, this::observe,
                            () -> receipt(task.writableFiles())));
        }

        Map<String, Object> receipt(java.util.Set<Path> excluded) throws Exception {
            if (!manifest) return SourceReceipt.capture(base.root, excluded);
            Map<String, com.codepilot1c.core.edt.development.SourceManifest.Leaf> leaves = new java.util.LinkedHashMap<>();
            try (var paths = Files.walk(base.root.resolve("src"))) {
                for (Path path : paths.filter(Files::isRegularFile).toList()) {
                    byte[] data = Files.readAllBytes(path);
                    leaves.put(base.root.relativize(path).toString().replace('\\', '/'),
                            new com.codepilot1c.core.edt.development.SourceManifest.Leaf(data.length,
                                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))));
                }
            }
            var pair = com.codepilot1c.core.edt.development.SourceManifest.receipts(base.root, leaves, excluded, Map.of());
            return excluded.isEmpty() ? pair.full() : pair.protectedReceipt();
        }

        ToolResult report(Map<String, Object> parameters) throws Exception {
            Path run = Files.createDirectory(base.root.resolve("report-" + ++reports));
            Path junit = run.resolve("junit.xml");
            Files.writeString(junit, "<testsuite><testcase classname='Suite' name='Happy'/></testsuite>");
            JsonObject result = object("project_name", "LogicalProject");
            result.addProperty("op_id", "native-" + reports);
            result.addProperty("run_dir", run.toString());
            result.addProperty("junit_xml_path", junit.toString());
            result.addProperty("tests_verified", true);
            result.addProperty("delivery_verified", true);
            result.add("expected_delivery", new Gson().toJsonTree(parameters.get("expected_delivery")));
            Files.writeString(run.resolve("result.json"), result.toString());
            return ToolResult.success(result.toString(), result);
        }
    }

    private static JsonObject object(String key, String value) {
        JsonObject object = new JsonObject();
        object.addProperty(key, value);
        return object;
    }

    private static JsonArray array(String... values) {
        JsonArray result = new JsonArray();
        for (String value : values) result.add(value);
        return result;
    }
}

/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.BiFunction;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;

import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolDefinition;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.codepilot1c.runtime.agent.ToolRuntime;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;

/** Fixed job-owned tools with explicit project, file and test confinement. */
public final class ScopedWorkerToolRuntime implements ToolRuntime {
    static final Set<String> DELIVERY_TOOLS = Set.of("edt_update_extension", "edt_diagnostics");
    private static final Set<String> FILE_WRITE_TOOLS = Set.of("edit_file", "write_file");
    private static final Set<String> PROTECTED_OVERRIDES = Set.of(
            "allow_supported_object_edit", "allow_metadata_descriptor_edit");
    private final PreparedWorkerTask task;
    private final IProject project;
    private final Supplier<IProject> parentProject;
    private final String parentProjectName;
    private final ToolExecutionContext context;
    private final Map<String, ITool> tools = new LinkedHashMap<>();
    private final List<ToolDefinition> definitions;
    private final WorkerTestEvidence verification;
    private final WorkerDeliveryCoordinator delivery;
    private final com.codepilot1c.core.edt.development.SourceReceipt.Control captureControl;
    private com.codepilot1c.core.tools.SkillTool knowledgeTool;
    private WorkerUiRunTool uiTool;
    private final Set<Path> nativeCreations = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public ScopedWorkerToolRuntime(PreparedWorkerTask task, IProject project, String profile,
            String jobId, Map<String, ITool> available, Consumer<JsonObject> questions) throws IOException {
        this(task, project, profile, jobId, available, questions, () -> null);
    }

    public ScopedWorkerToolRuntime(PreparedWorkerTask task, IProject project, String profile,
            String jobId, Map<String, ITool> available, Consumer<JsonObject> questions,
            Supplier<IProject> parentProject) throws IOException {
        this(task, project, profile, jobId, available, questions, parentProject, WorkerDeliveryCoordinator::new);
    }

    public ScopedWorkerToolRuntime(PreparedWorkerTask task, IProject project, String profile,
            String jobId, Map<String, ITool> available, Consumer<JsonObject> questions,
            Supplier<IProject> parentProject, com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        this(task, project, profile, jobId, available, questions, parentProject,
                (assigned, name) -> new WorkerDeliveryCoordinator(assigned, name, control), control);
    }

    ScopedWorkerToolRuntime(PreparedWorkerTask task, IProject project, String profile,
            String jobId, Map<String, ITool> available, Consumer<JsonObject> questions,
            Supplier<IProject> parentProject, BiFunction<PreparedWorkerTask, String, WorkerDeliveryCoordinator> deliveries)
            throws IOException {
        this(task, project, profile, jobId, available, questions, parentProject, deliveries,
                com.codepilot1c.core.edt.development.SourceReceipt.Control.none("worker-tools"));
    }

    private ScopedWorkerToolRuntime(PreparedWorkerTask task, IProject project, String profile,
            String jobId, Map<String, ITool> available, Consumer<JsonObject> questions,
            Supplier<IProject> parentProject, BiFunction<PreparedWorkerTask, String, WorkerDeliveryCoordinator> deliveries,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        this.task = task;
        this.project = project;
        this.parentProject = java.util.Objects.requireNonNull(parentProject);
        this.captureControl = java.util.Objects.requireNonNull(control);
        checkProject(project, task.project());
        if (task.parent() == null) {
            this.parentProjectName = null;
        } else {
            IProject parent = parentProject.get();
            checkProject(parent, task.parent());
            this.parentProjectName = parent.getName();
        }
        this.verification = new WorkerTestEvidence(task, project.getName());
        this.context = new ToolExecutionContext(profile,
                "explore".equals(profile) ? AgentCapability.READ_ONLY : AgentCapability.MUTATING,
                0, task.project().toString(), jobId,
                new com.codepilot1c.core.tools.file.InitialFileCreationTracker(task.initiallyAbsentWritableFiles()));
        for (String name : task.tools().stream().sorted().toList()) {
            if (!WorkerToolCatalog.supports(name)) throw new IllegalArgumentException("Unsupported worker tool");
            ITool tool;
            if ("ask_architect".equals(name)) tool = new ArchitectQuestionTool(questions);
            else if ("skill".equals(name)) tool = knowledgeTool = com.codepilot1c.core.tools.SkillTool.frozen(task.knowledge());
            else if ("edt_ui_run".equals(name)) {
                if (!available.containsKey(name)) throw new IllegalArgumentException("Assigned UI runner unavailable");
                Supplier<IProject> uiProject = "parent".equals(task.uiExecution().get("target").getAsString()) ? parentProject : () -> project;
                tool = uiTool = new WorkerUiRunTool(task, jobId, uiProject);
            }
            else tool = available.get(name);
            if (tool == null || !name.equals(tool.getName())) {
                throw new IllegalArgumentException("Assigned tool unavailable");
            }
            if ("run_yaxunit_tests".equals(name)) {
                JsonObject properties = JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject()
                        .getAsJsonObject("properties");
                if (properties == null || !properties.has("tests") || !properties.has("allow_all_tests")) {
                    throw new IllegalArgumentException("Exact YAxUnit selection unavailable");
                }
                if ((task.expectedDelivery() != null || task.deliveryPolicy() != null) && !properties.has("expected_delivery")) {
                    throw new IllegalArgumentException("Pinned YAxUnit delivery unavailable");
                }
            }
            if ("edt_update_extension".equals(name)) {
                JsonObject properties = JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject()
                        .getAsJsonObject("properties");
                if (properties == null || !properties.has("expected_target_binding")) {
                    throw new IllegalArgumentException("Bound native extension delivery unavailable");
                }
            }
            if ("edt_diagnostics".equals(name)) {
                JsonObject properties = JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject()
                        .getAsJsonObject("properties");
                if (properties == null || !properties.keySet().containsAll(Set.of("command", "expected_target_binding",
                        "allow_conflict_override", "expected_generation_id", "full_reload", "async", "keep_connected"))) {
                    throw new IllegalArgumentException("Bound native configuration delivery unavailable");
                }
            }
            tools.put(name, tool);
        }
        definitions = tools.entrySet().stream()
                .map(entry -> workerDefinition(entry.getKey(), entry.getValue())).toList();
        delivery = task.deliveryPolicy() == null ? null : deliveries.apply(task, project.getName());
        if (delivery != null) delivery.initialize();
    }

    private ToolDefinition workerDefinition(String name, ITool tool) {
        if ("get_diagnostics".equals(name)) return diagnosticsDefinition(tool);
        boolean nativeDelivery = DELIVERY_TOOLS.contains(name);
        boolean externalBuild = "edt_external_build".equals(name);
        JsonObject schema = JsonParser.parseString(nativeDelivery || externalBuild
                ? "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{}}"
                : tool.getParameterSchema()).getAsJsonObject();
        String description = nativeDelivery
                ? "Deliver the assigned project to the architect-approved infobase. The host fixes the command and all target parameters and records the new test pin. Pass an empty object."
                : tool.getDescription();
        if (externalBuild) {
            description = "Build the assigned external object through EDT and return the artifact path and SHA-256. Pass an empty object.";
        }
        if ("run_yaxunit_tests".equals(name)) {
            schema.addProperty("additionalProperties", false);
            JsonObject properties = schema.getAsJsonObject("properties");
            properties.remove("filters");
            properties.remove("junit_xml_path");
            properties.remove("async");
            JsonObject tests = properties.getAsJsonObject("tests");
            tests.addProperty("type", "array");
            tests.addProperty("minItems", 1);
            tests.addProperty("uniqueItems", true);
            JsonObject items = new JsonObject();
            items.addProperty("type", "string");
            JsonArray assigned = new JsonArray();
            task.tests().stream().sorted().forEach(assigned::add);
            items.add("enum", assigned);
            tests.add("items", items);
            tests.addProperty("description", "Required nonempty unique subset of the exact cases in assignment.tests.");
            JsonArray required = schema.has("required") ? schema.getAsJsonArray("required") : new JsonArray();
            if (!required.contains(new com.google.gson.JsonPrimitive("project_name"))) required.add("project_name");
            if (!required.contains(new com.google.gson.JsonPrimitive("tests"))) required.add("tests");
            schema.add("required", required);
            for (String flag : List.of("allow_all_tests", "update_database")) {
                JsonObject parameter = new JsonObject();
                parameter.addProperty("type", "boolean");
                parameter.add("enum", JsonParser.parseString("[false]"));
                parameter.addProperty("description", "The worker host fixes this flag to false.");
                properties.add(flag, parameter);
            }
            for (var setting : task.testExecution().entrySet()) {
                JsonObject parameter = properties.getAsJsonObject(setting.getKey());
                if (parameter == null) throw new IllegalArgumentException("Assigned test execution setting unavailable");
                JsonArray permitted = new JsonArray();
                permitted.add(setting.getValue());
                parameter.add("enum", permitted);
                parameter.addProperty("default", setting.getValue());
                parameter.addProperty("description", "Fixed by assignment.test_execution. The host supplies this value when omitted.");
            }
            description = "Run the assigned exact YAxUnit cases in the assigned project. project_name and tests are required. "
                    + "Module filters and custom report paths are unavailable. The host keeps update_database and allow_all_tests false "
                    + "and supplies the architect-assigned or host-delivered expected_delivery pin when available. "
                    + "An assigned test_execution policy fixes its timeouts and the host supplies omitted values.";
        }
        if (FILE_WRITE_TOOLS.contains(name)) {
            JsonObject properties = schema.has("properties") ? schema.getAsJsonObject("properties") : new JsonObject();
            PROTECTED_OVERRIDES.forEach(properties::remove);
            schema.add("properties", properties);
            if ("write_file".equals(name) && !task.tools().contains("edit_file")) {
                description = "Overwrite an assigned file through EDT. For a targeted change, read the file, "
                        + "preserve its other content, and send the full revised content with overwrite=true.";
            }
        }
        if ("create_metadata".equals(name)) {
            schema.getAsJsonObject("properties").remove("expected_fqn");
            JsonArray kinds = new JsonArray();
            JsonArray names = new JsonArray();
            task.semanticAccess().objects().stream().map(fqn -> fqn.substring(0, fqn.indexOf('.'))).distinct().sorted().forEach(kinds::add);
            task.semanticAccess().objects().stream().map(fqn -> fqn.substring(fqn.indexOf('.') + 1)).distinct().sorted().forEach(names::add);
            schema.getAsJsonObject("properties").getAsJsonObject("kind").add("enum", kinds);
            schema.getAsJsonObject("properties").getAsJsonObject("name").add("enum", names);
        }
        if ("edt_validate_request".equals(name)) {
            JsonArray operations = new JsonArray();
            task.tools().stream().filter(WorkerSemanticAccess::usesRequestValidation).sorted().forEach(operations::add);
            schema.getAsJsonObject("properties").getAsJsonObject("operation").add("enum", operations);
        }
        if ("edt_spreadsheet".equals(name)) {
            JsonArray templates = new JsonArray();
            task.semanticAccess().spreadsheetTemplates().stream().sorted().forEach(templates::add);
            schema.getAsJsonObject("properties").getAsJsonObject("template_fqn").add("enum", templates);
        }
        if ("extension_manage".equals(name)) {
            JsonObject properties = schema.getAsJsonObject("properties");
            for (String key : List.copyOf(properties.keySet())) {
                if (!Set.of("command", "source_object_fqn", "update_if_exists", "property_name", "state", "validation_token").contains(key))
                    properties.remove(key);
            }
            schema.addProperty("additionalProperties", false);
            properties.getAsJsonObject("command").add("enum", JsonParser.parseString("[\"adopt\",\"set_state\"]"));
            schema.add("required", JsonParser.parseString("[\"command\",\"source_object_fqn\",\"validation_token\"]"));
            description = "Adopt an assigned parent object or set its assigned extension property state. "
                    + "The host supplies the fixed base and extension projects. Validate with operation=extension_manage "
                    + "and the same command/payload, then use the returned one-time token.";
        }
        if (WorkerSemanticAccess.supports(name)) {
            JsonObject properties = schema.getAsJsonObject("properties");
            String key = properties.has("projectName") ? "projectName" : "project";
            JsonArray projects = new JsonArray();
            boolean read = WorkerSemanticAccess.READ_TOOLS.contains(name);
            boolean module = "bsl_module_exports".equals(name);
            boolean ownInspection = Set.of("edt_metadata_details", "inspect_form_layout").contains(name)
                    && !task.semanticAccess().objects().isEmpty();
            if (!read || module || ownInspection || task.semanticAccess().readProjects().contains("task")) projects.add(project.getName());
            if ("edt_validate_request".equals(name) && task.tools().contains("extension_manage")) projects.add(parentProjectName);
            if (read && task.parent() != null && (module || task.semanticAccess().readProjects().contains("parent"))) {
                projects.add(parentProjectName);
            }
            if (!"extension_manage".equals(name)) {
                properties.getAsJsonObject(key).add("enum", projects);
                JsonArray required = schema.has("required") ? schema.getAsJsonArray("required") : new JsonArray();
                if (!required.contains(new com.google.gson.JsonPrimitive(key))) required.add(key);
                schema.add("required", required);
            }
        }
        if ("inspect_platform_reference".equals(name)) {
            JsonObject projectParameter = schema.getAsJsonObject("properties").getAsJsonObject("project");
            JsonArray projects = new JsonArray();
            projects.add(project.getName());
            projectParameter.add("enum", projects);
            projectParameter.addProperty("description", "Optional. The host selects the assigned project.");
            schema.getAsJsonArray("required").remove(new com.google.gson.JsonPrimitive("project"));
        }
        if ("edt_validate_request".equals(name) && task.tools().contains("extension_manage")) {
            JsonArray required=new JsonArray();
            for(var field:schema.getAsJsonArray("required"))if(!"project".equals(field.getAsString()))required.add(field);
            schema.add("required",required);
            schema.getAsJsonObject("properties").getAsJsonObject("project").addProperty("description",
                    "Optional assigned validation project. The host selects the parent for extension_manage and the task for other operations.");
        }
        return new ToolDefinition(name, description, schema, Optional.empty(), "ask_architect".equals(name));
    }

    private ToolDefinition diagnosticsDefinition(ITool tool) {
        JsonObject schema = JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject();
        JsonObject properties = schema.has("properties") ? schema.getAsJsonObject("properties") : new JsonObject();
        schema.add("properties", properties);
        JsonObject workerParameters = JsonParser.parseString("""
                {
                  "scope":{"type":"string","enum":["project","file","module"],"default":"project",
                    "description":"Diagnostics scope inside the assigned worker project."},
                  "project_name":{"type":"string",
                    "description":"Optional assigned project name. The host supplies it when omitted and rejects a different project."},
                  "path":{"type":"string"},
                  "file":{"type":"string"}
                }
                """).getAsJsonObject();
        String pathDescription = "Assigned-project-relative path such as src/Module.bsl, or workspace-relative path "
                + project.getName() + "/src/Module.bsl. Required for scope=file/module.";
        workerParameters.getAsJsonObject("path").addProperty("description", pathDescription);
        workerParameters.getAsJsonObject("file").addProperty("description", "Alias for path. " + pathDescription);
        for (String name : workerParameters.keySet()) {
            properties.add(name, workerParameters.get(name));
        }
        return new ToolDefinition("get_diagnostics",
                "Read diagnostics in the assigned worker project. The host defaults project_name. "
                        + "Choose project, file or module. File and module paths remain limited to assigned readable files.",
                schema, Optional.empty(), false);
    }

    @Override public List<ToolDefinition> tools() { return definitions; }

    @Override public CompletionStage<ToolExecutionResult> execute(
            String name, JsonObject arguments, CancellationToken cancellation) {
        var activeControl = captureControl.withToken(cancellation);
        if (cancellation.isCancelled()) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_CANCELLED", "Worker cancelled"));
        }
        if (verification.nativeStateRequiresVerification() || uiTool != null && uiTool.needsReview()) {
            return CompletableFuture.completedFuture(new ToolExecutionResult(true, ToolExecutionResult.RETURN_CONTROL,
                    "Architect state verification is required before further tools", verification.snapshot()));
        }
        ITool tool = tools.get(name);
        if (tool == null) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("UNKNOWN_TOOL", "Tool outside assigned scope"));
        }
        final Map<String, Object> safe;
        final ToolExecutionContext callContext;
        final WorkerDeliveryCoordinator.Prepared preparedDelivery;
        final Set<Path> nativeOutputs;
        try {
            if (!"ask_architect".equals(name) && !task.contextIsCurrent()) {
                return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_CONTEXT_CHANGED",
                        "Context sources changed. Ask the architect before dependent actions."));
            }
            if (verification.requiresStateVerification()
                    && (Set.of("write_file", "edit_file", "edt_update_extension", "edt_diagnostics", "run_yaxunit_tests", "edt_ui_run", "edt_external_build").contains(name)
                            || WorkerSemanticAccess.isMutation(name, new Gson().fromJson(arguments, Map.class)))) {
                return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_CONTEXT_CHANGED",
                        "A native delivery needs architect state verification before dependent actions."));
            }
            if (Set.of("run_yaxunit_tests", "edt_ui_run").contains(name) && delivery != null && verification.expectedDelivery() == null) {
                return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_DELIVERY_REQUIRED",
                        "Deliver the assigned changes through the assigned native delivery tool before running tests."));
            }
            if ("edt_ui_run".equals(name)) uiTool.expectedDelivery(verification.expectedDelivery(),project.getName());
            safe = scope(name, new Gson().fromJson(arguments, new TypeToken<Map<String, Object>>() { }.getType()));
            IProject target = target(name, safe);
            callContext = target == project ? context : new ToolExecutionContext(context.parentProfileId(),
                    AgentCapability.READ_ONLY, context.delegationDepth(), task.parent().toString(), context.sessionId());
            preparedDelivery = DELIVERY_TOOLS.contains(name) ? delivery.prepare(activeControl::isCancelled) : null;
            nativeOutputs = task.semanticAccess().outputs(name, safe).stream()
                    .filter(path -> context.initialFileCreation().requiresCreation(path)
                            && !project.getFile(portable(task.project().relativize(path))).exists())
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
        } catch (IOException changed) {
            if (activeControl.isCancelled() || Thread.currentThread().isInterrupted()) {
                return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_CANCELLED", "Worker cancelled"));
            }
            if (changed instanceof ParentProjectUnavailable) {
                return CompletableFuture.completedFuture(ToolExecutionResult.failure(
                        "WORKER_CONTEXT_CHANGED", changed.getMessage()));
            }
            return CompletableFuture.completedFuture(ToolExecutionResult.failure(
                    "WORKER_CONTEXT_CHANGED",
                    "Delivery preparation or assigned sources changed. Ask the architect before dependent actions."));
        } catch (ProtectedOverrideDenied denied) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_SCOPE_DENIED", denied.getMessage()));
        } catch (RuntimeException denied) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_SCOPE_DENIED", "Tool arguments exceed assignment"));
        }
        WorkerToolOperations.Lease lease = Set.of("write_file", "edit_file", "edt_update_extension", "edt_diagnostics", "run_yaxunit_tests", "edt_ui_run", "edt_external_build").contains(name)
                || WorkerSemanticAccess.isMutation(name, safe) ? WorkerToolOperations.begin(task.project()) : null;
        if (cancellation.isCancelled()) {
            if (lease != null) lease.close();
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("WORKER_CANCELLED", "Worker cancelled"));
        }
        CompletionStage<ToolResult> operation;
        CancellationToken toolCancellation = DELIVERY_TOOLS.contains(name) || "run_yaxunit_tests".equals(name)
                ? activeControl : cancellation;
        try {
            verification.before(name, safe);
            if (uiTool != null && (Set.of("write_file", "edit_file", "edt_update_extension", "edt_diagnostics").contains(name)
                    || WorkerSemanticAccess.isMutation(name, safe))) uiTool.invalidate();
            operation = java.util.Objects.requireNonNull(tool.execute(safe, callContext, toolCancellation));
        }
        catch (RuntimeException | Error failed) {
            if (lease != null) lease.close();
            if (preparedDelivery != null) verification.deliveryFailed(preparedDelivery);
            throw failed;
        }
        if (preparedDelivery != null) operation = operation.whenComplete((result, failure) -> {
            if (failure != null || result == null || !result.isSuccess()) verification.deliveryFailed(preparedDelivery);
        });
        CompletionStage<ToolExecutionResult> settled = operation.thenApply(result -> {
            if ("edt_spreadsheet".equals(name) && WorkerSemanticAccess.isMutation(name, safe)
                    && result != null && result.isSuccess()
                    && verification.unverifiedSpreadsheet((String) safe.get("template_fqn"), result.getStructuredData())) {
                return new ToolExecutionResult(true, ToolExecutionResult.RETURN_CONTROL,
                        "Spreadsheet export requires architect verification. Do not retry the model write.",
                        verification.snapshot());
            }
            if (result != null && result.isSuccess()) {
                var change = result.getSourceChange();
                if (change != null && project.getLocationURI() != null
                        && project.getLocationURI().toString().equals(change.projectLocation())) {
                    com.codepilot1c.core.session.AgentReviewJournal.record("worker-" + context.sessionId(),
                            context.sessionId(), name, change);
                }
                nativeCreations.addAll(nativeOutputs);
                for (Path path : nativeOutputs) {
                    IFile file = project.getFile(portable(task.project().relativize(path)));
                    if (context.initialFileCreation().recordNativeCreation(path, file)) nativeCreations.remove(path);
                }
            }
            if (preparedDelivery != null && result != null && result.isSuccess()) {
                try {
                    WorkerDeliveryCoordinator.Completed completed = delivery.finish(preparedDelivery, result, activeControl::isCancelled);
                    activeControl.check();
                    verification.delivered(completed);
                    JsonObject answer = new JsonObject();
                    answer.addProperty("updated", true);
                    answer.add("delivery_id", completed.receipt().get("delivery_id").deepCopy());
                    answer.add("expected_delivery", completed.expectedDelivery().deepCopy());
                    return outcome(ToolResult.success(answer.toString(), answer));
                } catch (IOException | RuntimeException unverified) {
                    verification.deliveryFailed(preparedDelivery);
                    return ToolExecutionResult.failure("WORKER_DELIVERY_UNVERIFIED",
                            "Native delivery could not be verified. Ask the architect before dependent actions.");
                }
            }
            if ("run_yaxunit_tests".equals(name)) {
                try { verification.record(safe, result); }
                catch (IOException | RuntimeException invalidEvidence) {
                    return ToolExecutionResult.failure("WORKER_TEST_EVIDENCE_INVALID", "Native test evidence is unavailable or inconsistent");
                }
                if (verification.nativeStateRequiresVerification()) {
                    return new ToolExecutionResult(true, ToolExecutionResult.RETURN_CONTROL,
                            "Native process cleanup requires architect verification", result.getStructuredData());
                }
            }
            if ("edt_ui_run".equals(name) && uiTool.needsReview()) {
                return new ToolExecutionResult(true, ToolExecutionResult.RETURN_CONTROL,
                        "UI outcome or owned cleanup needs architect verification", result.getStructuredData());
            }
            return outcome(result);
        });
        if (lease == null) return settled;
        CompletableFuture<ToolExecutionResult> response = new CompletableFuture<>();
        // The response owns no cancellation path to the native stage. Release before waking its caller.
        settled.whenComplete((result, failure) -> {
            lease.close();
            if (failure == null) response.complete(result);
            else response.completeExceptionally(failure);
        });
        return response;
    }

    public JsonObject verification() {
        JsonObject snapshot = verification.snapshot();
        if (knowledgeTool != null) snapshot.add("knowledge_reads", knowledgeTool.readReceipts());
        if (uiTool != null) {
            JsonObject ui = uiTool.snapshot();
            snapshot.add("ui_execution", ui);
            boolean existingComplete = !snapshot.has("complete") || snapshot.get("complete").getAsBoolean();
            snapshot.addProperty("complete", existingComplete && ui.get("complete").getAsBoolean());
            if (uiTool.needsReview()) snapshot.addProperty("requires_state_verification", true);
        }
        JsonObject discovered = task.discoveredContext();
        if (!discovered.isEmpty()) snapshot.add("discovered_context", discovered);
        int pending = WorkerToolOperations.pending(task.project());
        if (pending > 0) {
            snapshot.addProperty("tool_operations_pending", pending);
            snapshot.addProperty("requires_state_verification", true);
        }
        return snapshot;
    }

    private Map<String, Object> scope(String name, Map<String, Object> arguments) throws IOException {
        Map<String, Object> safe = new HashMap<>(arguments);
        if ("ask_architect".equals(name)) return safe;
        checkProject();
        IProject target = target(name, safe);
        if ("extension_manage".equals(name)) {
            scopeExtension(safe);
            task.semanticAccess().check(name, safe, false);
            return safe;
        }
        if ("edt_validate_request".equals(name) && "extension_manage".equals(safe.get("operation"))) {
            if (!Set.of("project", "operation", "payload").containsAll(safe.keySet())
                    || !(safe.get("payload") instanceof Map<?, ?> payload)) {
                throw new IllegalArgumentException("Assigned extension validation payload required");
            }
            Map<String, Object> normalized = new LinkedHashMap<>();
            for (var item : payload.entrySet()) normalized.put((String) item.getKey(), item.getValue());
            scopeExtension(normalized);
            safe.put("payload", normalized);
            fixedProject(safe, "project", parentProjectName);
            task.semanticAccess().check(name, safe, false);
            return safe;
        }
        for (String key : Set.of("project", "projectName", "project_name")) {
            if (safe.containsKey(key) && !target.getName().equals(safe.get(key))) {
                throw new IllegalArgumentException("Project mismatch");
            }
        }
        for (String key : PROTECTED_OVERRIDES) {
            boolean architectApproved = "allow_supported_object_edit".equals(key)
                    && task.allowsSupportedObjectEdit() && FILE_WRITE_TOOLS.contains(name);
            if (safe.containsKey(key) && !Boolean.FALSE.equals(safe.get(key))
                    && !(architectApproved && Boolean.TRUE.equals(safe.get(key)))) {
                throw new ProtectedOverrideDenied(key);
            }
        }
        switch (name) {
            case "read_file", "edit_file", "write_file" -> {
                Path file = file(safe.get("path"), !"read_file".equals(name), false, target);
                safe.put("path", workspace(file, target));
                if (!"read_file".equals(name) && task.allowsSupportedObjectEdit()) {
                    safe.put("allow_supported_object_edit", true);
                }
            }
            case "bsl_get_method_body" -> {
                requireProject(safe, "projectName", target);
                Path file = file(safe.get("filePath"), false, true, target);
                Path src = root(target).resolve("src");
                if (!file.startsWith(src)) throw new IllegalArgumentException("Module outside src");
                safe.put("filePath", portable(src.relativize(file)));
            }
            case "bsl_module_exports" -> {
                requireProject(safe, "projectName", target);
                Path file = file(safe.get("filePath"), false, true, target);
                safe.put("filePath", portable(root(target).resolve("src").relativize(file)));
            }
            case "get_diagnostics" -> {
                safe.putIfAbsent("project_name", project.getName());
                requireProject(safe, "project_name", project);
                String scope = String.valueOf(safe.getOrDefault("scope", "project"));
                if (!Set.of("project", "file", "module").contains(scope)) {
                    throw new IllegalArgumentException("Invalid diagnostic scope");
                }
                safe.put("scope", scope);
                if (!"project".equals(scope)) {
                    safe.put("path", workspace(file(safe.containsKey("path") ? safe.get("path") : safe.get("file"), false, false, project), project));
                    safe.remove("file");
                }
            }
            case "run_yaxunit_tests" -> {
                requireProject(safe, "project_name", project);
                Object selection = safe.get("tests");
                if (!(selection instanceof List<?> tests) || tests.isEmpty()
                        || tests.stream().anyMatch(value -> !(value instanceof String test) || !task.tests().contains(test))
                        || new java.util.HashSet<>(tests).size() != tests.size()
                        || safe.containsKey("filters") || safe.containsKey("junit_xml_path") || safe.containsKey("async")
                        || safe.containsKey("update_database") && !Boolean.FALSE.equals(safe.get("update_database"))
                        || safe.containsKey("allow_all_tests") && !Boolean.FALSE.equals(safe.get("allow_all_tests"))) {
                    throw new IllegalArgumentException("Tests outside assigned selection");
                }
                safe.put("update_database", false);
                safe.put("allow_all_tests", false);
                for (var setting : task.testExecution().entrySet()) {
                    if (safe.containsKey(setting.getKey()) && !new com.google.gson.JsonPrimitive(setting.getValue())
                            .equals(new Gson().toJsonTree(safe.get(setting.getKey())))) {
                        throw new IllegalArgumentException("Test execution setting differs from architect policy");
                    }
                    safe.put(setting.getKey(), setting.getValue());
                }
                JsonObject expected = verification.expectedDelivery();
                if (safe.containsKey("expected_delivery")
                        && !java.util.Objects.equals(expected, new Gson().toJsonTree(safe.get("expected_delivery")))) {
                    throw new IllegalArgumentException("Model cannot replace the assigned delivery");
                }
                if (expected != null) safe.put("expected_delivery", new Gson().fromJson(expected, Map.class));
            }
            case "edt_update_extension" -> {
                if (task.deliveryPolicy() == null || !safe.isEmpty()) {
                    throw new IllegalArgumentException("Only the host may choose native delivery arguments");
                }
                IProject parent = checkedParentProject();
                safe.put("extension_project", project.getName());
                safe.put("base_project", parent.getName());
                safe.put("expected_target_binding", PreparedWorkerTask.text(task.deliveryPolicy(), "target_binding"));
                safe.put("async", false);
                safe.put("dry_run", false);
                safe.put("keep_connected", true);
                safe.put("allow_conflict_override", false);
            }
            case "edt_diagnostics" -> {
                if (task.deliveryPolicy() == null || !safe.isEmpty()
                        || !"native_configuration".equals(PreparedWorkerTask.text(task.deliveryPolicy(), "mode"))) {
                    throw new IllegalArgumentException("Only the host may choose native configuration delivery arguments");
                }
                safe.put("command", "update_infobase");
                safe.put("project_name", project.getName());
                safe.put("expected_target_binding", PreparedWorkerTask.text(task.deliveryPolicy(), "target_binding"));
                safe.put("expected_generation_id", delivery.expectedGeneration());
                safe.put("full_reload", false);
                safe.put("async", false);
                safe.put("dry_run", false);
                safe.put("keep_connected", true);
                safe.put("allow_conflict_override", false);
            }
            case "edt_external_build" -> {
                if (!safe.isEmpty()) throw new IllegalArgumentException("Only the host may choose external build arguments");
                safe.put("project", checkedParentProject().getName());
                safe.put("external_project", project.getName());
                safe.put("object_fqn", task.semanticAccess().externalArtifactFqn());
            }
            case "edt_ui_run" -> { uiTool.request(safe); }
            case "edt_spreadsheet" -> {
                fixedProject(safe, "project", project.getName());
                task.semanticAccess().check(name, safe, false);
                Path source = task.semanticAccess().spreadsheetFile((String) safe.get("template_fqn"));
                boolean write = WorkerSemanticAccess.isMutation(name, safe);
                file(portable(task.project().relativize(source)), write, false, project);
                Path legacy = source.resolveSibling("Template.mxl");
                String legacyRelative = portable(task.project().relativize(legacy));
                if (java.nio.file.Files.exists(legacy, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        || project.getFile(legacyRelative).exists()) {
                    file(legacyRelative, write, false, project);
                }
            }
            case "inspect_platform_reference" -> safe.putIfAbsent("project", project.getName());
            case "ask_architect", "skill" -> { }
            default -> {
                if (!WorkerSemanticAccess.supports(name)) throw new IllegalArgumentException("Unsupported worker tool");
                String projectKey = Set.of("edt_search_in_code", "scan_metadata_index", "edt_metadata_details", "edt_find_references", "validate_query")
                        .contains(name) ? "projectName" : "project";
                safe.putIfAbsent(projectKey, target.getName());
                requireProject(safe, projectKey, target);
                task.semanticAccess().check(name, safe, target != project);
                if ("create_metadata".equals(name)) {
                    String fqn = com.codepilot1c.core.edt.metadata.MetadataKind.fromString((String) safe.get("kind")).getFqnPrefix()
                            + "." + safe.get("name");
                    if (safe.containsKey("expected_fqn") && !fqn.equals(safe.get("expected_fqn"))) {
                        throw new IllegalArgumentException("The host fixes the assigned metadata FQN");
                    }
                    safe.put("expected_fqn", fqn);
                }
            }
        }
        for (String key : Set.of("modulePath", "filePath", "file", "path")) {
            if (arguments.containsKey(key)) {
                file(arguments.get(key), Set.of("edit_file", "write_file").contains(name),
                        Set.of("bsl_get_method_body", "bsl_module_exports").contains(name) && "filePath".equals(key), target);
            }
        }
        return safe;
    }

    private void scopeExtension(Map<String, Object> arguments) {
        if (task.parent() == null || !Set.of("command", "source_object_fqn", "update_if_exists", "property_name",
                "state", "validation_token", "project", "base_project", "extension_project").containsAll(arguments.keySet())) {
            throw new IllegalArgumentException("Assigned extension operation required");
        }
        fixedProject(arguments, "project", parentProjectName);
        fixedProject(arguments, "base_project", parentProjectName);
        fixedProject(arguments, "extension_project", project.getName());
    }

    private static void fixedProject(Map<String, Object> arguments, String key, String value) {
        if (arguments.containsKey(key) && !value.equals(arguments.get(key))) {
            throw new IllegalArgumentException("Assigned project cannot be replaced");
        }
        arguments.put(key, value);
    }

    private static final class ProtectedOverrideDenied extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        ProtectedOverrideDenied(String parameter) {
            super("Parameter " + parameter + " cannot be enabled by the worker. Omit it and retry the assigned edit. "
                    + "The host supplies an architect-approved supported-object override when needed. No write was attempted.");
        }
    }

    private Path file(Object raw, boolean write, boolean module, IProject target) throws IOException {
        if (!(raw instanceof String value) || value.isBlank()) throw new IllegalArgumentException("Path required");
        value = value.replace('\\', '/');
        if (value.startsWith(target.getName() + "/")) value = value.substring(target.getName().length() + 1);
        if (module && !value.startsWith("src/")) value = "src/" + value;
        boolean semanticBsl = !write && value.startsWith("src/") && value.toLowerCase(java.util.Locale.ROOT).endsWith(".bsl")
                && task.semanticAccess().allowsModuleDiscovery(target != project);
        Path file = module && !write || semanticBsl ? task.semanticModule(root(target), value) : task.file(root(target), value, write);
        IFile resource = target.getFile(portable(root(target).relativize(file)));
        if (resource.getLocation() == null
                || !file.equals(resource.getLocation().toFile().toPath().toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("Linked workspace resource outside assignment");
        }
        if (write && nativeCreations.contains(file) && context.initialFileCreation().recordNativeCreation(file, resource)) {
            nativeCreations.remove(file);
        }
        return file;
    }

    private void checkProject() throws IOException {
        checkProject(project, task.project());
        if (task.parent() != null) checkedParentProject();
    }

    private IProject checkedParentProject() throws IOException {
        IProject parent = parentProject.get();
        try {
            checkProject(parent, task.parent());
            if (!parentProjectName.equals(parent.getName())) {
                throw new IllegalArgumentException("Workspace parent project name mismatch");
            }
        } catch (IllegalArgumentException | IOException mismatch) {
            throw new ParentProjectUnavailable(mismatch);
        }
        return parent;
    }

    private static final class ParentProjectUnavailable extends IOException {
        private static final long serialVersionUID = 1L;

        ParentProjectUnavailable(Throwable cause) {
            super("Assigned parent project was closed or its identity changed. Ask the architect before dependent actions.",
                    cause);
        }
    }

    private static void checkProject(IProject project, Path expected) throws IOException {
        if (project == null || !project.exists() || !project.isOpen() || project.getLocation() == null
                || !expected.equals(project.getLocation().toFile().toPath().toRealPath())) {
            throw new IllegalArgumentException("Workspace project identity mismatch");
        }
    }

    private IProject target(String name, Map<String, Object> arguments) throws IOException {
        if (task.parent() != null && (Set.of("read_file", "bsl_get_method_body").contains(name)
                || WorkerSemanticAccess.READ_TOOLS.contains(name))) {
            IProject parent = checkedParentProject();
            Object path = arguments.get("path");
            if ("read_file".equals(name) && path instanceof String value
                    && value.replace('\\', '/').startsWith(parent.getName() + "/")
                    || "bsl_get_method_body".equals(name) && parent.getName().equals(arguments.get("projectName"))) {
                return parent;
            }
            if (WorkerSemanticAccess.READ_TOOLS.contains(name)
                    && (parent.getName().equals(arguments.get("projectName")) || parent.getName().equals(arguments.get("project")))) return parent;
        }
        return project;
    }

    private static void requireProject(Map<String, Object> arguments, String key, IProject target) {
        if (!target.getName().equals(arguments.get(key))) throw new IllegalArgumentException("Explicit project required");
    }

    private Path root(IProject target) { return target == project ? task.project() : task.parent(); }
    private String workspace(Path file, IProject target) { return target.getName() + "/" + portable(root(target).relativize(file)); }
    private static String portable(Path path) { return path.toString().replace('\\', '/'); }

    private static ToolExecutionResult outcome(ToolResult result) {
        if (result == null) return ToolExecutionResult.failure("TOOL_EXECUTION_FAILED", "Tool returned no result");
        if (result.getType() == ToolResult.ToolResultType.HANDOFF) {
            return result.isSuccess()
                    ? ToolExecutionResult.handoff(result.getContentForLlm(), result.getStructuredData())
                    : ToolExecutionResult.handoffFailure("Architect question rejected");
        }
        return new ToolExecutionResult(!result.isSuccess(), result.isSuccess() ? "OK" : "TOOL_EXECUTION_FAILED",
                result.isSuccess() ? "Tool completed" : "Tool failed", new Gson().toJsonTree(result.getContentForLlm()));
    }
}

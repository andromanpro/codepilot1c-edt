/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.tools;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.agent.worker.EmbeddedWorkerBackend;
import com.codepilot1c.core.agent.worker.EdtWorkerSessionHost;
import com.codepilot1c.core.agent.worker.ExternalWorkerBackend;
import com.codepilot1c.core.agent.worker.RoutingWorkerBackend;
import com.codepilot1c.core.agent.worker.WorkerService;
import com.codepilot1c.core.mcp.host.McpHostManager;
import com.codepilot1c.core.internal.VibeCorePlugin;
import com.codepilot1c.core.internal.HeadlessModeSignal;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

/** Experimental bounded worker control surface, enabled only on an isolated host. */
@ToolMeta(name = "agent_worker", category = "general", tags = {"workspace", "sensitive"})
public final class AgentWorkerTool extends AbstractTool {
    private static WorkerService defaultService;
    private static boolean admissionClosed;
    private final WorkerService suppliedService;

    public AgentWorkerTool() { this(null); }
    AgentWorkerTool(WorkerService suppliedService) { this.suppliedService = suppliedService; }

    @Override public String getDescription() {
        return "Submit a bounded task to the CodePilot worker, inspect status/questions, record an architect reply or audit, cancel it, or checkpoint an idle headless host. Use release_notes with an accepted job_id for a user-facing draft and verified case list. The default execution_mode is embedded. Explicit external mode requires a configured host-owned controller profile. Native test assignments require expected_delivery or an architect-authorized delivery policy and complete primary test evidence before acceptance. Use only the configured isolated project root.";
    }

    @Override public String getParameterSchema() {
        return """
                {
                  "type":"object",
                  "properties":{
                    "action":{"type":"string","enum":["submit","status","result","release_notes","cancel","list","audit","answer","checkpoint"]},
                    "job_id":{"type":"string"},
                    "specification":{
                      "type":"object",
                      "additionalProperties":false,
                      "properties":{
                        "request_id":{"type":"string"},
                        "task":{"type":"string"},
                        "assignment":%s,
                        "project_path":{"type":"string"},
                        "profile":{"type":"string","enum":["code","explore","qa","metadata"]},
                        "provider_id":{"type":"string"},
                        "model":{"type":"string"},
                        "execution_mode":{"type":"string","enum":["embedded","external"],"description":"Optional execution location. Omission preserves the embedded worker contract."},
                        "allowed_tools":{"type":"array","maxItems":30,"uniqueItems":true,"items":{"type":"string","enum":%s}},
                        "input_files":{"type":"array","items":{"type":"string"}},
                        "max_steps":{"type":"integer","minimum":1,"maximum":100},
                        "timeout_ms":{"type":"integer","minimum":100,"maximum":3600000},
                        "experiment_arm":{"type":"string"},
                        "attempt":{"type":"integer","minimum":1},
                        "previous_job_id":{"type":"string"},
                        "architect_answer_id":{"type":"string","description":"Recorded architect reply that authorizes this continuation of previous_job_id. Increment attempt and preserve the verified input set."}
                      },
                      "required":["request_id","task","assignment","project_path","profile","provider_id","model","allowed_tools","input_files","max_steps","timeout_ms","experiment_arm"]
                    },
                    "answer":{
                      "type":"object",
                      "additionalProperties":false,
                      "properties":{
                        "revised_assignment":%s,
                        "answer_id":{"type":"string"},
                        "question_id":{"type":"string"},
                        "specification_sha256":{"type":"string"},
                        "message":{"type":"string"},
                        "classification":{"type":"string","enum":["preparation_omission","new_execution_fact","source_conflict","context_already_sufficient"]},
                        "elapsed_ms":{"type":"integer","minimum":0},
                        "verified_inputs":{"type":"object","additionalProperties":{"type":"string"}},
                        "verified_context":{"type":"object","description":"Schema 2 requires the current context snapshot, including its revision, source identities, versions and hashes."}
                      },
                      "required":["answer_id","question_id","specification_sha256","message","classification","elapsed_ms","verified_inputs"]
                    },
                    "audit":{
                      "type":"object",
                      "properties":{
                        "verdict":{"type":"string","enum":["accepted","changes_required","rejected"]},
                        "artifact_sha256":{"type":"string"},
                        "elapsed_ms":{"type":"integer","minimum":0},
                        "state_verified":{"type":"boolean","description":"Explicit auditor confirmation that project, infobase and owned processes were checked after an interrupted or failed job. Clears only this job's quarantine after its backend has stopped."}
                      },
                      "required":["verdict","artifact_sha256","elapsed_ms"]
                    }
                  },
                  "required":["action"]
                }
                """.formatted(assignmentSchema(), new Gson().toJson(com.codepilot1c.core.agent.worker.WorkerToolCatalog.names()), assignmentSchema());
    }

    private static String assignmentSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                  "schema_version":{"type":"integer","enum":[1,2],"description":"Version 2 carries versioned source evidence and optional native parent-project reads. Version 1 is a legacy unverified-context contract."},
                  "architecture":{"type":"string"},"configuration":{"type":"string"},
                  "bsp":{"type":"string"},"rules":{"type":"string"},"acceptance_criteria":{"type":"string"},
                  "read_files":{"type":"array","maxItems":500,"items":{"type":"string"}},
                  "write_files":{"type":"array","maxItems":500,"items":{"type":"string"}},
                  "semantic_read_projects":{"type":"array","maxItems":2,"uniqueItems":true,"items":{"type":"string","enum":["task","parent"]}},
                  "external_artifact_fqn":{"type":"string","description":"Architect-assigned ExternalReport or ExternalDataProcessor FQN for edt_external_build. The native parent_project must also be assigned."},
                  "metadata_objects":{"type":"array","maxItems":100,"uniqueItems":true,"items":{"type":"string"},"description":"Canonical top-level FQN ownership for semantic mutations, including extension name prefixes."},
                  "metadata_outputs":{"type":"object","maxProperties":100,"additionalProperties":{"type":"array","maxItems":500,"uniqueItems":true,"items":{"type":"string"}},"description":"Owned FQN to exact writable artifact paths. Covers initially absent writable src files created through native metadata operations."},
                  "knowledge":{"type":"array","minItems":1,"maxItems":64,"items":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string"},"resource":{"type":"string"},"sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"}},"required":["name","resource","sha256"]},"description":"Immutable architect-pinned skill resource snapshot. Requires the skill tool."},
                  "tests":{"type":"array","maxItems":500,"items":{"type":"string"}},
                  "ui_execution":{"type":"object","additionalProperties":false,"required":["target","base_uuid","cases","windows","operation_timeout_s","readiness_timeout_s"],"properties":{
                    "target":{"type":"string","enum":["task","parent"]},"base_uuid":{"type":"string","format":"uuid"},
                    "cases":{"type":"array","minItems":1,"maxItems":32,"uniqueItems":true,"items":{"type":"string"}},
                    "windows":{"type":"array","minItems":1,"maxItems":32,"uniqueItems":true,"items":{"type":"string"}},
                    "driver":{"enum":["direct","testpilot"],"default":"direct"},
                    "forms":{"type":"array","minItems":1,"maxItems":32,"uniqueItems":true,"items":{"type":"string","minLength":1,"maxLength":512}},
                    "operation_timeout_s":{"type":"integer","minimum":5,"maximum":300},
                    "readiness_timeout_s":{"type":"integer","minimum":10,"maximum":180}
                  },"allOf":[{"if":{"required":["driver"],"properties":{"driver":{"const":"testpilot"}}},"then":{"required":["forms"]},"else":{"not":{"required":["forms"]}}}],"description":"Assigned UI cases, pinned test base and driver. TestPilot requires exact allowed form names for dynamic captions. The worker supplies semantic steps, while the host owns launch, cleanup and primary evidence."},
                  "test_execution":{"type":"object","additionalProperties":false,"minProperties":1,"properties":{
                    "timeout_s":{"type":"integer","minimum":1,"maximum":2147483647},
                    "startup_timeout_s":{"type":"integer","minimum":1,"maximum":2147483647}
                  },"description":"Optional architect-owned native test timeouts. The host supplies omitted tool arguments and rejects conflicting values. Requires run_yaxunit_tests. Effective startup wait is min(startup_timeout_s, timeout_s), including unchanged defaults for unspecified settings."},
                  "delivery":{"type":"object","additionalProperties":false,"properties":{
                    "mode":{"type":"string","enum":["native_extension","native_configuration"]},
                    "target_binding":{"type":"string","pattern":"^[a-f0-9]{64}$"},
                    "initial_source_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"},
                    "initial_source_identity":%s,
                    "initial_generation_id":{"type":"string","minLength":1,"maxLength":4096}
                  },"required":["mode","target_binding"],
                    "oneOf":[{"required":["initial_source_sha256"]},{"required":["initial_source_identity"]}],
                    "allOf":[{"if":{"properties":{"mode":{"const":"native_configuration"}}},"then":{"required":["initial_generation_id"]},"else":{"not":{"required":["initial_generation_id"]}}}],
                    "description":"Authorize native delivery of the assigned project with complete source lineage. native_extension requires edt_update_extension and its declared parent_project. native_configuration requires the restricted edt_diagnostics main-only incremental command, initial_generation_id from the prepared synchronized database and no parent_project. Both require exact tests and the approved full initial source checkpoint. Mutually exclusive with expected_delivery."},
                  "expected_delivery":{"type":"object","additionalProperties":false,"properties":{
                    "target_binding":{"type":"string","pattern":"^[a-f0-9]{64}$"},
                    "generation_id":{"type":"string","minLength":1,"maxLength":4096},
                    "source_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"},
                    "source_identity":%s
                  },"required":["target_binding","generation_id"],
                    "oneOf":[{"required":["source_sha256"]},{"required":["source_identity"]}],
                    "description":"Pin a pre-delivered version for native tests. Use this or controlled delivery for new native test assignments. The host fixes test parameters and verifies full assigned coverage before accepted audit."},
                  "context_revision":{"type":"string","maxLength":1000},
                  "parent_project":{"type":"object","additionalProperties":false,"properties":{
                    "project_path":{"type":"string"},
                    "read_files":{"type":"array","maxItems":100,"items":{"type":"string"}}
                  },"required":["project_path","read_files"]},
                  "context_sources":{"type":"array","minItems":1,"maxItems":100,"items":{
                    "type":"object","additionalProperties":false,"properties":{
                      "id":{"type":"string"},"project":{"type":"string","enum":["task","parent"]},
                      "path":{"type":"string"},"version":{"type":"string"},
                      "sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"}
                    },"required":["id","project","path","version","sha256"]}},
                  "context_evidence":{"type":"object","additionalProperties":false,
                    "properties":{"configuration":%s,"platform":%s,"bsp":%s,"rules":%s},
                    "required":["configuration","platform","bsp","rules"]}
                },"required":["schema_version","architecture","configuration","bsp","rules",
                  "acceptance_criteria","read_files","write_files","tests"],
                  "oneOf":[{"properties":{"schema_version":{"const":1}}},
                    {"properties":{"schema_version":{"const":2}},
                     "required":["context_revision","context_sources","context_evidence"]}]}
                """.formatted(com.codepilot1c.core.edt.development.SourceIdentity.fullSchema(),
                        com.codepilot1c.core.edt.development.SourceIdentity.fullSchema(),
                        evidenceSchema(), evidenceSchema(), evidenceSchema(), evidenceSchema());
    }

    private static String evidenceSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                  "status":{"type":"string","enum":["applicable","not_applicable"]},
                  "source_ids":{"type":"array","maxItems":100,"items":{"type":"string"}},
                  "reason":{"type":"string","description":"Required for BSP non-applicability."}
                },"required":["status","source_ids"]}
                """;
    }

    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return doExecute(parameters, ToolExecutionContext.unscoped());
    }

    @Override protected CompletableFuture<ToolResult> doExecute(
            ToolParameters parameters, ToolExecutionContext context) {
        return doExecute(parameters, context, com.codepilot1c.runtime.agent.CancellationToken.none());
    }

    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters, ToolExecutionContext context,
            com.codepilot1c.runtime.agent.CancellationToken cancellation) {
        try {
            if (!Boolean.getBoolean("codepilot.worker.enabled")) {
                return CompletableFuture.completedFuture(ToolResult.failure("worker_disabled"));
            }
            String action = parameters.requireString("action");
            JsonObject raw = new Gson().toJsonTree(parameters.getRaw()).getAsJsonObject();
            if (java.util.Set.of("submit", "cancel", "audit", "answer", "checkpoint").contains(action)
                    && context.delegationCeiling() == AgentCapability.READ_ONLY) {
                return CompletableFuture.completedFuture(ToolResult.failure("worker_submission_requires_mutating_parent"));
            }
            if ("checkpoint".equals(action) && (!Boolean.getBoolean(HeadlessModeSignal.HEADLESS_PROPERTY)
                    || !HeadlessModeSignal.APPLICATION_ID.equals(System.getProperty(HeadlessModeSignal.ECLIPSE_APPLICATION_PROPERTY)))) {
                return CompletableFuture.completedFuture(ToolResult.failure("worker_checkpoint_requires_headless_host"));
            }
            WorkerService service = service();
            JsonObject output = new JsonObject();
            switch (action) {
                case "submit" -> {
                    JsonObject specification = raw.getAsJsonObject("specification");
                    if (specification == null || !specification.has("assignment")) {
                        throw new IllegalArgumentException("Prepared architect assignment required");
                    }
                    output = service.submitPrepared(specification);
                }
                case "status", "result" -> output = service.status(parameters.requireString("job_id"), "result".equals(action));
                case "release_notes" -> output = service.draftReleaseNotes(parameters.requireString("job_id"));
                case "cancel" -> output = service.cancel(parameters.requireString("job_id"));
                case "audit" -> output = service.recordAudit(parameters.requireString("job_id"), raw.getAsJsonObject("audit"),
                        com.codepilot1c.core.edt.development.SourceReceipt.Control.forToken(cancellation == null
                                ? com.codepilot1c.runtime.agent.CancellationToken.none() : cancellation, "worker-audit")
                                .bounded(com.codepilot1c.core.edt.development.SourceReceipt.budget().captureTimeoutMs()));
                case "answer" -> output = service.recordAnswer(parameters.requireString("job_id"), raw.getAsJsonObject("answer"));
                case "list" -> output.add("jobs", service.list());
                case "checkpoint" -> output = service.checkpoint(AgentWorkerTool::saveWorkspace);
                default -> throw new IllegalArgumentException("Unknown worker action");
            }
            return CompletableFuture.completedFuture(ToolResult.success(output.toString(), output));
        } catch (IOException | RuntimeException failure) {
            // Provider content, task text and arguments never become diagnostic messages.
            JsonObject output = new JsonObject();
            output.addProperty("error", "worker_request_failed");
            output.addProperty("failure_type", failure.getClass().getSimpleName());
            return CompletableFuture.completedFuture(ToolResult.failure("worker_request_failed", output));
        }
    }

    public static java.util.List<com.codepilot1c.core.session.AgentReviewJournal.WorkerTask> reviewJobs(Path project)
            throws IOException {
        if (project == null || !Boolean.getBoolean("codepilot.worker.enabled")) {
            return java.util.List.of();
        }
        return new AgentWorkerTool().service().reviewJobs(project);
    }

    private static void saveWorkspace() {
        try {
            IStatus status = ResourcesPlugin.getWorkspace().save(true, new NullProgressMonitor());
            if (!status.isOK()) throw new IllegalStateException("Full workspace save returned findings");
        } catch (CoreException failure) {
            throw new IllegalStateException("Full workspace save failed", failure);
        }
    }

    public static WorkerService configuredService() throws IOException {
        if (!Boolean.getBoolean("codepilot.worker.enabled")) {
            throw new IllegalStateException("Worker is disabled");
        }
        return new AgentWorkerTool().service();
    }

    private WorkerService service() throws IOException {
        if (suppliedService != null) return suppliedService;
        synchronized (AgentWorkerTool.class) {
            if (admissionClosed) throw new IllegalStateException("Worker host is stopping");
            if (defaultService == null) {
                String root = System.getProperty("codepilot.worker.projectRoot", "");
                if (root.isBlank()) throw new IllegalStateException("Isolated worker project root is required");
                Path store = VibeCorePlugin.getDefault().getStateLocation().toFile().toPath().resolve("worker");
                Path providers = Path.of(System.getProperty("codepilot.worker.providersDirectory", store.resolve("providers").toString()));
                EdtWorkerSessionHost host = new EdtWorkerSessionHost(providers);
                ExternalWorkerBackend external = new ExternalWorkerBackend(host, () -> {
                    var server = McpHostManager.getInstance().getServer();
                    if (server == null) throw new IllegalStateException("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE");
                    return server.getWorkerExternalSessions().orElseThrow(
                            () -> new IllegalStateException("EXTERNAL_WORKER_ENDPOINT_UNAVAILABLE"));
                }, providers);
                defaultService = new WorkerService(store, Path.of(root),
                        new RoutingWorkerBackend(new EmbeddedWorkerBackend(host), external));
            }
            return defaultService;
        }
    }

    public static synchronized void shutdown() throws IOException {
        admissionClosed = true;
        if (defaultService != null) {
            try {
                defaultService.close();
            } finally {
                defaultService = null;
            }
        }
    }

    public static synchronized void startup() {
        admissionClosed = false;
    }
}

package com.codepilot1c.core.tools.workspace;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.runtime.agent.CancellationToken;

import java.io.File;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.infobase.InfobaseWorkflow;
import com.codepilot1c.core.edt.infobase.NativeInfobaseGateway;
import com.codepilot1c.core.edt.infobase.StoredConfigurationVerification.Expectations;
import com.codepilot1c.core.edt.runtime.EdtProjectResolver;
import com.codepilot1c.core.edt.runtime.EdtToolErrorCode;
import com.codepilot1c.core.edt.runtime.EdtToolException;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.logging.VibeLogger;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

/**
 * Updates an EDT project's associated infobase.
 */
@ToolMeta(
        name = "edt_update_infobase",
        category = "diagnostics",
        surfaceCategory = "smoke_runtime_recovery",
        mutating = true,
        tags = {"workspace", "edt"})
public class EdtUpdateInfobaseTool extends AbstractTool {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(EdtUpdateInfobaseTool.class);

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "project_name": {
                  "type": "string",
                  "description": "EDT project name"
                },
                "full_reload": {"type":"boolean","description":"Legacy update: native full reload, default false. Guarded main-only delivery requires explicit false and an already prepared base."},
                "expected_target_binding": {"type":"string","pattern":"^[a-f0-9]{64}$","description":"Approve exactly this native target for main-only incremental delivery. Requires full_reload=false, expected_generation_id, keep_connected=true, synchronous execution and allow_conflict_override=false."},
                "expected_generation_id": {"type":"string","minLength":1,"maxLength":4096,"description":"Approved database generation checkpoint required for guarded main-only delivery."},
                "allow_conflict_override": {"type":"boolean","description":"Must be false for a bound update. Calls without expected_target_binding retain the legacy conflict policy."},
                "expected_metadata": {
                  "type": "object",
                  "description": "Optional 1–32 distinct top-level FQNs to verify in the stored database configuration after update_infobase.",
                  "properties": {
                    "present": {"type":"array","maxItems":32,"uniqueItems":true,"items":{"type":"string"}},
                    "absent": {"type":"array","maxItems":32,"uniqueItems":true,"items":{"type":"string"}}
                  },
                  "minProperties": 1,
                  "additionalProperties": false
                },
                "keep_connected": {
                  "type": "boolean",
                  "description": "Keep infobase connected after EDT update (default: true)"
                },
                "dry_run": {
                  "type": "boolean",
                  "description": "Resolve project and infobase without updating"
                },
                "async": {
                  "type": "boolean",
                  "description": "Fire-and-forget; returns jobId to poll via update_infobase_status (default: false)"
                }
              },
              "required": ["project_name"]
            }
            """; //$NON-NLS-1$

    private final EdtProjectResolver projectResolver;
    private final EdtRuntimeService runtimeService;

    public EdtUpdateInfobaseTool() {
        this(new EdtProjectResolver(), new EdtRuntimeService());
    }

    public EdtUpdateInfobaseTool(EdtProjectResolver projectResolver, EdtRuntimeService runtimeService) {
        this.projectResolver = projectResolver;
        this.runtimeService = runtimeService;
    }

    @Override
    public String getDescription() {
        return "Update the project's associated infobase through native EDT. Legacy calls support full_reload and automatic full preparation after create/restore. A bound main-only delivery requires full_reload=false, expected_generation_id and a prepared native connection, and rejects full import or fallback. Results report the actual native entry and effective update_mode. Supply expected_metadata to require a platform readback before receipt success.";
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
    }

    @Override
    public boolean requiresConfirmation() {
        return true;
    }

    @Override
    public boolean isDestructive() {
        return true;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return doExecute(params, ToolExecutionContext.unscoped(), CancellationToken.none());
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params, ToolExecutionContext context,
            CancellationToken cancellation) {
        Map<String, Object> parameters = params.getRaw();
        String opId = LogSanitizer.newId("edt-update"); //$NON-NLS-1$
        File workspaceRoot = getWorkspaceRoot();
        String projectName = asString(parameters == null ? null : parameters.get("project_name")); //$NON-NLS-1$
        final Expectations expected;
        try {
            expected = parameters != null && parameters.containsKey("expected_metadata")
                    ? Expectations.parse(parameters.get("expected_metadata")) : null;
        } catch (IllegalArgumentException failure) {
            return CompletableFuture.completedFuture(ToolResult.failure(pretty(errorPayload(opId, projectName,
                    workspaceRoot, EdtToolErrorCode.INVALID_ARGUMENT, failure.getMessage()))));
        }
        if (parameters != null && parameters.containsKey("expected_target_binding")) {
            return guardedUpdate(parameters, opId, projectName, workspaceRoot, context, cancellation, expected);
        }
        // Lenient: callers reaching this tool through edt_diagnostics may ship
        // these as strings (the parent schema doesn't advertise their types).
        boolean keepConnected = asBoolean(parameters == null ? null : parameters.get("keep_connected"), true); //$NON-NLS-1$
        boolean dryRun = asBoolean(parameters == null ? null : parameters.get("dry_run"), false); //$NON-NLS-1$
        boolean fullReload = asBoolean(parameters == null ? null : parameters.get("full_reload"), false);
        boolean async = asBoolean(parameters == null ? null : parameters.get("async"), false); //$NON-NLS-1$

        if (async && dryRun) {
            // Dry-run is fast and deterministic; running it synchronously avoids
            // roundtripping through the background registry. Surface an explicit
            // flag so the caller knows the async request was intentionally ignored.
            LOG.info("[%s] edt_update_infobase async+dry_run: running sync (async_ignored)", opId); //$NON-NLS-1$
        } else if (async) {
            try {
                String jobId = BackgroundJobRegistry.getInstance().startJob(
                        "edt_update_infobase", //$NON-NLS-1$
                        () -> runUpdateAndRenderResult(opId, projectName, keepConnected, workspaceRoot, fullReload, expected));
                LOG.info("[%s] edt_update_infobase scheduled async job=%s", opId, jobId); //$NON-NLS-1$
                JsonObject accepted = basePayload(opId, "scheduled", projectName, false, workspaceRoot); //$NON-NLS-1$
                accepted.addProperty("async", true); //$NON-NLS-1$
                accepted.addProperty("job_id", jobId); //$NON-NLS-1$
                accepted.addProperty("state", BackgroundJobRegistry.JobState.RUNNING.name());
                accepted.addProperty("updated", false); //$NON-NLS-1$
                accepted.add("details", new JsonObject()); //$NON-NLS-1$
                UpdateInfobaseStatusTool.addPollCall(accepted, jobId);
                return CompletableFuture.completedFuture(
                        ToolResult.success(pretty(accepted), ToolResult.ToolResultType.CODE));
            } catch (RejectedExecutionException e) {
                LOG.warn("[%s] edt_update_infobase async rejected: %s", opId, e.getMessage()); //$NON-NLS-1$
                JsonObject rejected = basePayload(opId, "error", projectName, false, workspaceRoot); //$NON-NLS-1$
                rejected.addProperty("updated", false); //$NON-NLS-1$
                rejected.addProperty("error", "queue_saturated"); //$NON-NLS-1$ //$NON-NLS-2$
                rejected.addProperty("message", "Background job queue full; retry later"); //$NON-NLS-1$ //$NON-NLS-2$
                rejected.add("details", new JsonObject()); //$NON-NLS-1$
                return CompletableFuture.completedFuture(
                        ToolResult.failure(pretty(rejected)));
            }
        }

        final boolean asyncIgnored = async && dryRun;

        return CompletableFuture.supplyAsync(() -> {
            LOG.info("[%s] START edt_update_infobase", opId); //$NON-NLS-1$
            try {
                InfobaseReference infobase = projectResolver.resolveInfobase(projectName, workspaceRoot);
                JsonObject result = basePayload(opId, dryRun ? "dry_run" : "updated", projectName, dryRun, //$NON-NLS-1$ //$NON-NLS-2$
                        workspaceRoot);
                if (asyncIgnored) {
                    result.addProperty("async_ignored", true); //$NON-NLS-1$
                    result.addProperty("async_ignored_reason", //$NON-NLS-1$
                            "dry_run completes synchronously"); //$NON-NLS-1$
                }
                JsonObject details = new JsonObject();
                if (infobase != null && infobase.getConnectionString() != null) {
                    details.addProperty("infobase_connection",
                            infobase.getConnectionString().asConnectionString()); //$NON-NLS-1$
                }
                result.add("details", details); //$NON-NLS-1$
                if (dryRun) {
                    result.addProperty("updated", false); //$NON-NLS-1$
                    return ToolResult.success(pretty(result), ToolResult.ToolResultType.CODE);
                }

                boolean updated = updateWithMode(projectName, infobase, keepConnected, fullReload, expected, result);
                if (!updated) {
                    throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED,
                            "EDT update returned false for project: " + projectName); //$NON-NLS-1$
                }
                return ToolResult.success(pretty(result), ToolResult.ToolResultType.CODE);
            } catch (EdtToolException e) {
                return ToolResult.failure(pretty(errorPayload(opId, projectName, workspaceRoot, e.getCode(), e.getMessage())));
            } catch (Exception e) {
                return ToolResult.failure(pretty(errorPayload(opId, projectName, workspaceRoot,
                        EdtToolErrorCode.UPDATE_FAILED, e.getMessage())));
            }
        });
    }

    private CompletableFuture<ToolResult> guardedUpdate(Map<String, Object> parameters, String opId,
            String projectName, File workspaceRoot, ToolExecutionContext context, CancellationToken cancellation,
            Expectations expected) {
        Object approved = parameters.get("expected_target_binding");
        Object expectedGeneration = parameters.get("expected_generation_id");
        if (projectName == null || projectName.isBlank()
                || !(approved instanceof String binding) || !binding.matches("[a-f0-9]{64}")
                || !(expectedGeneration instanceof String generation) || generation.isBlank() || generation.length() > 4096
                || !Boolean.FALSE.equals(parameters.get("full_reload"))
                || !Boolean.FALSE.equals(parameters.get("allow_conflict_override"))
                || parameters.containsKey("async") && !Boolean.FALSE.equals(parameters.get("async"))
                || parameters.containsKey("dry_run") && !Boolean.FALSE.equals(parameters.get("dry_run"))
                || parameters.containsKey("keep_connected") && !Boolean.TRUE.equals(parameters.get("keep_connected"))
                || parameters.containsKey("command") && !"update_infobase".equals(parameters.get("command"))
                || parameters.containsKey("project") && !java.util.Objects.equals(projectName, parameters.get("project"))) {
            return CompletableFuture.completedFuture(guardedFailure(opId, projectName, EdtToolErrorCode.INVALID_ARGUMENT, null));
        }
        CancellationToken token = cancellation == null ? CancellationToken.none() : cancellation;
        return CompletableFuture.supplyAsync(() -> {
            NullProgressMonitor monitor = new NullProgressMonitor();
            try (var registration = token.onCancel(() -> monitor.setCanceled(true))) {
                if (monitor.isCanceled()) throw new org.eclipse.core.runtime.OperationCanceledException();
                if (!java.util.Objects.equals(projectName,
                        projectResolver.resolveTestRuntimeProjectName(projectName, workspaceRoot))) {
                    throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "Main configuration project required");
                }
                InfobaseReference infobase = projectResolver.resolveInfobase(projectName, workspaceRoot);
                var target = runtimeService.prepareConfigurationUpdate(projectName, infobase, (String) approved);
                if (context != null && context.projectPath() != null && !context.projectPath().isBlank()
                        && !target.projectPath().equals(java.nio.file.Path.of(context.projectPath()).toRealPath())) {
                    throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "The assigned physical project changed");
                }
                JsonObject result = new JsonObject();
                try (var operation = InfobaseWorkflow.useInfobase(projectName, infobase)) {
                    long updateStarted = System.nanoTime();
                    if (!runtimeService.updateConfiguration(target, (String) expectedGeneration, monitor) || monitor.isCanceled()) {
                        throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED, "Native configuration update did not complete");
                    }
                    result.addProperty("native_update_ms", java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - updateStarted));
                    attachVerification(result, projectName, infobase, expected, true, monitor);
                }
                result.addProperty("op_id", opId);
                result.addProperty("status", "updated");
                result.addProperty("project_name", projectName);
                result.addProperty("target_binding", target.binding());
                result.addProperty("engine", EdtRuntimeService.MAIN_CONFIGURATION_ENGINE);
                result.addProperty("update_mode", "incremental");
                result.addProperty("delivery_scope", "main_configuration");
                result.addProperty("generation_before", (String) expectedGeneration);
                result.addProperty("updated", true);
                return ToolResult.success(pretty(result), result);
            } catch (EdtToolException failure) {
                return guardedFailure(opId, projectName, failure.getCode(), failure.getMessage());
            } catch (Exception | LinkageError failure) {
                return guardedFailure(opId, projectName, EdtToolErrorCode.UPDATE_FAILED, null);
            }
        });
    }

    private static ToolResult guardedFailure(String opId, String projectName, EdtToolErrorCode code, String reason) {
        JsonObject result = new JsonObject();
        result.addProperty("op_id", opId);
        result.addProperty("status", "error");
        result.addProperty("project_name", projectName);
        result.addProperty("updated", false);
        result.addProperty("error_code", code.name());
        String message = LogSanitizer.redactSecrets(reason);
        if (message == null || message.isBlank()) {
            message = "The bound native configuration update was rejected or did not complete; verify its state before retrying";
        }
        result.addProperty("message", message);
        return ToolResult.failure(pretty(result));
    }

    /**
     * Runs the non-dry update synchronously and renders a pretty JSON payload.
     * Used by the background job path so the job result mirrors the regular
     * synchronous output.
     */
    private String runUpdateAndRenderResult(String opId, String projectName, boolean keepConnected,
            File workspaceRoot, boolean fullReload, Expectations expected) {
        LOG.info("[%s] START edt_update_infobase (async)", opId); //$NON-NLS-1$
        try {
            InfobaseReference infobase = projectResolver.resolveInfobase(projectName, workspaceRoot);
            JsonObject result = basePayload(opId, "updated", projectName, false, workspaceRoot); //$NON-NLS-1$
            JsonObject details = new JsonObject();
            if (infobase != null && infobase.getConnectionString() != null) {
                details.addProperty("infobase_connection", //$NON-NLS-1$
                        infobase.getConnectionString().asConnectionString());
            }
            result.add("details", details); //$NON-NLS-1$

            boolean updated = updateWithMode(projectName, infobase, keepConnected, fullReload, expected, result);
            if (!updated) {
                JsonObject error = errorPayload(opId, projectName, workspaceRoot,
                        EdtToolErrorCode.UPDATE_FAILED,
                        "EDT update returned false for project: " + projectName); //$NON-NLS-1$
                throw new IllegalStateException(pretty(error));
            }
            return pretty(result);
        } catch (EdtToolException e) {
            throw new IllegalStateException(pretty(errorPayload(opId, projectName, workspaceRoot, e.getCode(), e.getMessage())));
        } catch (Exception e) {
            throw new IllegalStateException(pretty(errorPayload(opId, projectName, workspaceRoot,
                    EdtToolErrorCode.UPDATE_FAILED, e.getMessage())));
        }
    }

    private boolean updateWithMode(String projectName, InfobaseReference infobase, boolean keepConnected,
            boolean fullReload, Expectations expected, JsonObject result) throws Exception {
        try (var operation = new InfobaseWorkflow(InfobaseWorkflow.resourceKeys(projectName, infobase), p -> {})) {
            boolean effectiveFullReload = fullReload || runtimeService.requiresFullReload(projectName);
            var monitor = new NullProgressMonitor();
            long updateStarted = System.nanoTime();
            boolean updated;
            if (expected != null) {
                if (infobase == null || infobase.getUuid() == null || infobase.getConnectionString() == null) {
                    throw new EdtToolException(EdtToolErrorCode.INFOBASE_NOT_FOUND, "A registered database is required for verification");
                }
                updated = runtimeService.updateBoundInfobase(projectName, infobase, keepConnected, monitor, effectiveFullReload);
            } else {
                updated = effectiveFullReload
                        ? runtimeService.updateInfobase(projectName, keepConnected, monitor, true)
                        : runtimeService.updateInfobase(projectName, keepConnected, monitor);
            }
            result.addProperty("native_update_ms", java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - updateStarted));
            if (updated) {
                attachVerification(result, projectName, infobase, expected, keepConnected, monitor);
            }
            result.addProperty("updated", updated);
            result.addProperty("update_mode", effectiveFullReload ? "full" : "incremental");
            return updated;
        }
    }

    private void attachVerification(JsonObject result, String projectName, InfobaseReference infobase,
            Expectations expected, boolean keepConnected, NullProgressMonitor monitor) {
        result.addProperty("metadata_verified", expected != null);
        if (expected == null) {
            return;
        }
        try {
            long started = System.nanoTime();
            String inventory = verifyStoredMetadata(projectName, infobase, expected, keepConnected, monitor);
            result.addProperty("metadata_verification_ms", java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            result.addProperty("verified_inventory_sha256", inventory);
            result.add("verified_metadata", new GsonBuilder().create().toJsonTree(expected));
        } catch (EdtToolException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new EdtToolException(EdtToolErrorCode.UPDATE_VERIFICATION_FAILED,
                    "Database metadata verification failed; inspect the target before retrying", failure);
        }
    }

    protected String verifyStoredMetadata(String projectName, InfobaseReference infobase, Expectations expected,
            boolean keepConnected, NullProgressMonitor monitor) throws Exception {
        return new NativeInfobaseGateway().verifyStoredMetadata(projectName, infobase, expected, keepConnected, monitor);
    }

    private static JsonObject basePayload(String opId, String status, String projectName, boolean dryRun,
            File workspaceRoot) {
        JsonObject result = new JsonObject();
        result.addProperty("op_id", opId); //$NON-NLS-1$
        result.addProperty("status", status); //$NON-NLS-1$
        result.addProperty("project_name", projectName); //$NON-NLS-1$
        result.addProperty("dry_run", dryRun); //$NON-NLS-1$
        result.addProperty("workspace_root", workspaceRoot == null ? "" : workspaceRoot.getAbsolutePath()); //$NON-NLS-1$ //$NON-NLS-2$
        return result;
    }

    private static JsonObject errorPayload(String opId, String projectName, File workspaceRoot,
            EdtToolErrorCode code, String message) {
        JsonObject result = basePayload(opId, "error", projectName, false, workspaceRoot); //$NON-NLS-1$
        result.addProperty("updated", false); //$NON-NLS-1$
        result.addProperty("error_code", code.name()); //$NON-NLS-1$
        result.addProperty("message", message == null ? "" : message); //$NON-NLS-1$ //$NON-NLS-2$
        result.add("details", new JsonObject()); //$NON-NLS-1$
        return result;
    }

    protected File getWorkspaceRoot() {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace() == null ? null : ResourcesPlugin.getWorkspace().getRoot();
        return root == null || root.getLocation() == null ? null : root.getLocation().toFile();
    }

    private static String pretty(JsonObject object) {
        return new GsonBuilder().setPrettyPrinting().create().toJson(object);
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    /**
     * Coerces a JSON-decoded value into a boolean. Accepts {@link Boolean},
     * canonical strings ({@code "true"}, {@code "false"}, case-insensitive,
     * with surrounding whitespace ignored), and {@link Number} (non-zero ->
     * true). Falls back to {@code defaultValue} on null/unrecognized input.
     */
    static boolean asBoolean(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean b) {
            return b.booleanValue();
        }
        if (value instanceof Number n) {
            return n.doubleValue() != 0d;
        }
        String s = String.valueOf(value).trim();
        if (s.isEmpty()) {
            return defaultValue;
        }
        if ("true".equalsIgnoreCase(s) || "1".equals(s)) { //$NON-NLS-1$ //$NON-NLS-2$
            return true;
        }
        if ("false".equalsIgnoreCase(s) || "0".equals(s)) { //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
        return defaultValue;
    }
}

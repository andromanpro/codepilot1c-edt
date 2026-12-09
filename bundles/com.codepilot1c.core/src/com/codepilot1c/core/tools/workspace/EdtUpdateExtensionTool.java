package com.codepilot1c.core.tools.workspace;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.core.runtime.NullProgressMonitor;
import com.codepilot1c.core.edt.runtime.EdtExtensionUpdateService;
import com.codepilot1c.core.edt.runtime.EdtExtensionUpdateService.Target;
import com.codepilot1c.core.edt.runtime.EdtToolErrorCode;
import com.codepilot1c.core.edt.runtime.EdtToolException;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

/** Full reload of exactly one extension using EDT, with background completion tracking. */
@ToolMeta(name = "edt_update_extension", category = "diagnostics", surfaceCategory = "smoke_runtime_recovery",
        mutating = true, tags = {"workspace", "edt", "extension"})
public class EdtUpdateExtensionTool extends AbstractTool {
    private static final Set<String> ACTIVE_INFOBASES = ConcurrentHashMap.newKeySet();
    private final EdtExtensionUpdateService service;
    private final BackgroundJobRegistry registry;
    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "extension_project": {"type": "string", "description": "Exact EDT configuration extension project name"},
                "base_project": {"type": "string", "description": "Optional expected parent; must match EDT's extension parent"},
                "expected_target_binding": {"type": "string", "pattern": "^[a-f0-9]{64}$", "description": "Optional approved target hash. A different current infobase is rejected before updating."},
                "dry_run": {"type": "boolean", "description": "Resolve and report target without loading it into the infobase"},
                "async": {"type": "boolean", "description": "Run in background and return job_id for update_infobase_status (default true)"},
                "keep_connected": {"type": "boolean", "description": "Keep EDT synchronization connected after full reload (default false)"},
                "allow_conflict_override": {"type": "boolean", "description": "Explicitly permit overriding conflicting infobase extension changes (default false)"}
              },
              "required": ["extension_project"],
              "additionalProperties": false
            }
            """;

    public EdtUpdateExtensionTool() {
        this(new EdtExtensionUpdateService(), BackgroundJobRegistry.getInstance());
    }

    public EdtUpdateExtensionTool(EdtExtensionUpdateService service, BackgroundJobRegistry registry) {
        this.service = service;
        this.registry = registry;
    }

    @Override public String getDescription() {
        return "Полностью обновляет выбранное расширение в штатной базе его проекта через EDT reloadInfobase. "
                + "По умолчанию в фоне: итог получать через update_infobase_status. dry_run проверяет область обновления.";
    }
    @Override public String getParameterSchema() {return SCHEMA;}
    @Override public boolean requiresConfirmation() {return true;}
    @Override public boolean isDestructive() {return true;}

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return doExecute(params, ToolExecutionContext.unscoped(), CancellationToken.none());
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params, ToolExecutionContext context,
            CancellationToken cancellation) {
        CancellationToken token = cancellation == null ? CancellationToken.none() : cancellation;
        return CompletableFuture.supplyAsync(() -> prepare(params.getRaw(), token));
    }

    private ToolResult prepare(Map<String, Object> params, CancellationToken cancellation) {
        String extension = text(params.get("extension_project"));
        String base = text(params.get("base_project"));
        if (cancellation.isCancelled()) {
            return failure(extension, base, EdtToolErrorCode.UPDATE_FAILED, "Extension reload cancelled before start");
        }
        Target target;
        try {
            target = service.resolve(extension, base);
            if (params.containsKey("expected_target_binding")) {
                Object expected = params.get("expected_target_binding");
                if (!(expected instanceof String value) || !value.matches("[a-f0-9]{64}")
                        || !value.equals(target.binding())) {
                    return failure(extension, base, EdtToolErrorCode.INVALID_ARGUMENT, "The approved infobase binding differs");
                }
            }
        } catch (EdtToolException e) {
            return failure(extension, base, e.getCode(), e.getMessage());
        } catch (Exception | LinkageError e) {
            return failure(extension, base, EdtToolErrorCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve the extension target using EDT services; see the EDT log");
        }
        boolean dryRun = flag(params, "dry_run", false);
        boolean async = flag(params, "async", true);
        boolean keepConnected = flag(params, "keep_connected", false);
        boolean allowOverride = flag(params, "allow_conflict_override", false);
        if (dryRun) {
            JsonObject payload = payload(target, "dry_run", false);
            payload.addProperty("dry_run", true);
            payload.addProperty("async_ignored", async);
            return success(payload);
        }
        // Serialize extension loads into the same infobase, including queued async work.
        if (!ACTIVE_INFOBASES.add(target.binding())) {
            return failure(extension, target.base().getName(), EdtToolErrorCode.UPDATE_FAILED,
                    "An extension update for this infobase is already in progress");
        }
        if (!async) {
            return apply(target, keepConnected, allowOverride, cancellation, progress -> { });
        }
        try {
            String id = registry.startJob("edt_update_extension", progress -> {
                ToolResult result = apply(target, keepConnected, allowOverride, cancellation, progress);
                if (!result.isSuccess()) {
                    // The registry must mark failed EDT work FAILED, never DONE with an error result.
                    throw new IllegalStateException(result.getErrorMessage());
                }
                return result.getContent();
            });
            JsonObject payload = payload(target, "scheduled", false);
            payload.addProperty("async", true);
            payload.addProperty("job_id", id);
            payload.addProperty("state", registry.getStatus(id).orElseThrow().getState().name());
            UpdateInfobaseStatusTool.addPollCall(payload, id);
            return success(payload);
        } catch (RuntimeException e) {
            ACTIVE_INFOBASES.remove(target.binding());
            return failure(extension, target.base().getName(), EdtToolErrorCode.UPDATE_FAILED,
                    "The background update could not be scheduled; retry later");
        }
    }

    private ToolResult apply(Target target, boolean keepConnected, boolean allowOverride, CancellationToken cancellation,
            java.util.function.Consumer<Map<String, Object>> progress) {
        var monitor = new NullProgressMonitor() {
            private String stage = "preparing_delivery";
            private double work;

            @Override
            public synchronized void setTaskName(String name) {
                if (name != null
                        && java.util.Set.of("checking_binding", "checking_adopted_forms", "reloading_extension")
                                .contains(name)) {
                    stage = name;
                    work = 0;
                    progress.accept(Map.of("stage", stage));
                }
            }

            @Override
            public void worked(int units) {
                internalWorked(units);
            }

            @Override
            public synchronized void internalWorked(double units) {
                if (units > 0 && Double.isFinite(units)) {
                    work += units;
                    progress.accept(Map.of("stage", stage, "native_work_units", work));
                }
            }
        };
        progress.accept(Map.of("stage", "preparing_delivery"));
        monitor.setCanceled(cancellation.isCancelled());
        try (var registration = cancellation.onCancel(() -> monitor.setCanceled(true))) {
            if (monitor.isCanceled()) {
                return failure(target.extension().getName(), target.base().getName(), EdtToolErrorCode.UPDATE_FAILED,
                        "Extension reload cancelled before native execution");
            }
            boolean updated = service.update(target, keepConnected, allowOverride, monitor);
            if (!updated || monitor.isCanceled()) {
                return failure(target.extension().getName(), target.base().getName(), EdtToolErrorCode.UPDATE_FAILED,
                        "EDT did not complete the extension reload (failed or cancelled)");
            }
            progress.accept(Map.of("stage", "extension_reloaded"));
            return success(payload(target, "updated", true));
        } catch (EdtToolException e) {
            return failure(target.extension().getName(), target.base().getName(), e.getCode(), e.getMessage());
        } catch (Exception | LinkageError e) {
            // EDT exceptions can contain connection strings and passwords; keep them out of MCP output.
            return failure(target.extension().getName(), target.base().getName(), EdtToolErrorCode.UPDATE_FAILED,
                    "EDT failed to reload the selected extension; see the EDT log");
        } finally {
            ACTIVE_INFOBASES.remove(target.binding());
        }
    }

    private static JsonObject payload(Target target, String status, boolean updated) {
        JsonObject result = new JsonObject();
        result.addProperty("status", status);
        result.addProperty("extension_project", target.extension().getName());
        result.addProperty("base_project", target.base().getName());
        result.addProperty("target_binding", target.binding());
        result.addProperty("engine", "EDT.reloadInfobase");
        result.addProperty("updated", updated);
        return result;
    }

    private static ToolResult failure(String extension, String base, EdtToolErrorCode code, String message) {
        JsonObject result = new JsonObject();
        result.addProperty("status", "error");
        result.addProperty("extension_project", extension);
        result.addProperty("base_project", base);
        result.addProperty("updated", false);
        result.addProperty("error_code", code.name());
        result.addProperty("message", message);
        return ToolResult.failure(pretty(result));
    }
    private static ToolResult success(JsonObject result) {
        return ToolResult.success(pretty(result), ToolResult.ToolResultType.CODE);
    }
    private static String pretty(JsonObject result) {return new GsonBuilder().setPrettyPrinting().create().toJson(result);}
    private static String text(Object value) {return value == null ? null : value.toString().trim();}
    private static boolean flag(Map<String, Object> params, String name, boolean defaultValue) {
        return EdtUpdateInfobaseTool.asBoolean(params.get(name), defaultValue);
    }
}

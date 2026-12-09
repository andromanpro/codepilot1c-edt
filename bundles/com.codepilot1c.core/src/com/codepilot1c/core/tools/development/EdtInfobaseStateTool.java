package com.codepilot1c.core.tools.development;

import java.util.concurrent.CompletableFuture;
import com.codepilot1c.core.edt.runtime.EdtDeliveryStateService;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.GsonBuilder;

@ToolMeta(name="edt_infobase_state", category="diagnostics", mutating=false, tags={"workspace", "edt"})
public final class EdtInfobaseStateTool extends AbstractTool {
    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(EdtInfobaseStateTool.class);
    private final EdtRuntimeService runtime;
    private final EdtDeliveryStateService delivery;

    public EdtInfobaseStateTool() { this(new EdtRuntimeService(), new EdtDeliveryStateService()); }

    public EdtInfobaseStateTool(EdtRuntimeService runtime, EdtDeliveryStateService delivery) {
        this.runtime = runtime;
        this.delivery = delivery;
    }

    @Override public String getDescription() {
        return "Read native project/infobase synchronization. delivery_identity=true also samples the selected"
                + " configuration or extension generation twice with equality, dirty, synchronization-info and flow state."
                + " Uses configured access and the native Designer agent. Source-revision and application-migration"
                + " verification remain separate. source_receipt=true checkpoints EDT-known resources by default and requires"
                + " delivery_identity=true. Explicit stream and manifest formats retain their filesystem verification.";
    }

    @Override public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                  "project":{"type":"string"},"delivery_identity":{"type":"boolean","default":false},
                  "source_receipt":{"type":"boolean","default":false},
                  "source_format":{"type":"string","enum":["source-stream-sha256-v1","source-manifest-sha256-v2","source-edt-sha256-v1"],"default":"source-edt-sha256-v1"},
                  "source_observation_strategy":{"type":"string","enum":["double_content_capture","native_bracketed_single_content_capture"],"description":"Defaults to native_bracketed_single_content_capture for the EDT format, double_content_capture for explicit filesystem formats."}
                },"required":["project"]}
                """;
    }

    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return doExecute(parameters, com.codepilot1c.core.tools.ToolExecutionContext.unscoped(),
                com.codepilot1c.runtime.agent.CancellationToken.none());
    }

    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters,
            com.codepilot1c.core.tools.ToolExecutionContext context, com.codepilot1c.runtime.agent.CancellationToken cancellation) {
        return CompletableFuture.supplyAsync(() -> {
            Object selection = parameters.getRaw().get("delivery_identity");
            if (selection != null && !(selection instanceof Boolean)) {
                return ToolResult.failure("delivery_identity must be boolean");
            }
            boolean includeIdentity = Boolean.TRUE.equals(selection);
            Object sourceReceipt = parameters.getRaw().get("source_receipt");
            if (sourceReceipt != null && !(sourceReceipt instanceof Boolean)
                    || Boolean.TRUE.equals(sourceReceipt) && !includeIdentity) {
                return ToolResult.failure("source_receipt requires delivery_identity=true and a boolean value");
            }
            Object strategy = parameters.getRaw().get("source_observation_strategy");
            Object format = parameters.getRaw().get("source_format");
            if (format != null && (!Boolean.TRUE.equals(sourceReceipt)
                    || !java.util.Set.of(com.codepilot1c.core.edt.development.SourceIdentity.STREAM,
                            com.codepilot1c.core.edt.development.SourceIdentity.MANIFEST,
                            com.codepilot1c.core.edt.development.SourceIdentity.EDT).contains(format))) {
                return ToolResult.failure("source_format requires source_receipt=true and a supported format");
            }
            if (strategy != null && (!Boolean.TRUE.equals(sourceReceipt)
                    || !(strategy instanceof String)
                    || !java.util.Set.of("double_content_capture", "native_bracketed_single_content_capture").contains(strategy))) {
                return ToolResult.failure("source_observation_strategy requires source_receipt=true and a supported strategy");
            }
            try {
                String project = (String) parameters.getRaw().get("project");
                Object result;
                if (Boolean.TRUE.equals(sourceReceipt)) {
                    var control = com.codepilot1c.core.edt.development.SourceReceipt.Control.forToken(cancellation == null
                                ? com.codepilot1c.runtime.agent.CancellationToken.none() : cancellation, "public-infobase-state")
                                .bounded(com.codepilot1c.core.edt.development.SourceReceipt.budget().captureTimeoutMs());
                    control = control.withFormat(format == null
                            ? com.codepilot1c.core.edt.development.SourceIdentity.EDT : (String) format);
                    boolean single = "native_bracketed_single_content_capture".equals(strategy)
                            || strategy == null && com.codepilot1c.core.edt.development.SourceIdentity.EDT.equals(control.format());
                    result = single
                            ? delivery.observeWithSourceCheckpoint(project, java.util.Set.of(), control)
                            : delivery.observeWithSources(project, java.util.Set.of(), control);
                } else {
                    result = includeIdentity ? delivery.observe(project) : runtime.synchronizationState(project);
                }
                return ToolResult.success(new GsonBuilder().serializeNulls().create().toJson(result));
            } catch (Exception | LinkageError failure) {
                LOG.warn("Native infobase state failed: %s", LogSanitizer.redactSecrets(failure.toString()));
                return ToolResult.failure(includeIdentity ? "native_delivery_identity_unavailable"
                        : "edt_infobase_state: " + failure.getMessage());
            }
        });
    }
}

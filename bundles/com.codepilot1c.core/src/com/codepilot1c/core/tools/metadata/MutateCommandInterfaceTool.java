package com.codepilot1c.core.tools.metadata;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.edt.cmi.CommandInterfaceLayout;
import com.codepilot1c.core.edt.cmi.EdtCommandInterfaceService;
import com.codepilot1c.core.edt.cmi.EdtCommandInterfaceService.MutateResult;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.metadata.SupportLockGuard;
import com.codepilot1c.core.edt.validation.MetadataRequestValidationService;
import com.codepilot1c.core.edt.validation.ValidationOperation;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.Gson;

/**
 * Changes the command interface ({@code CommandInterface.cmi}) of a subsystem or of the configuration
 * root through the EDT model and the validation-token flow: {@code prune_orphans} removes visibility entries
 * that name no command, {@code delete} removes the whole interface of a subsystem hidden from the command interface.
 */
@ToolMeta(name = "mutate_command_interface", category = "metadata", mutating = true,
        requiresValidationToken = true, tags = {"workspace", "edt"})
public class MutateCommandInterfaceTool extends AbstractTool {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(MutateCommandInterfaceTool.class);
    private static final Gson GSON = new Gson();

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "project": {"type": "string", "description": "EDT project containing the owner."},
                "owner_fqn": {"type": "string", "description": "Owner of the command interface: Configuration, MainSection, Subsystem.<Name> or a nested Subsystem.<Name>.Subsystem.<Child> (the Russian EDT form is accepted)."},
                "operations": {
                  "type": "array",
                  "minItems": 1,
                  "maxItems": 100,
                  "items": {
                    "type": "object",
                    "properties": {
                      "op": {"type": "string", "enum": ["prune_orphans", "delete", "set_visibility", "set_role_visibility", "place_commands", "order_commands"], "description": "Patch visibility, placement or order of existing commands through EDT. Cleanup operations must be in a separate batch. Entries outside the requested operation are preserved."},
                      "command": {"type": "string", "description": "Visibility operations: exact command FQN from inspect_command_interface.availableCommands."},
                      "visible": {"type": "boolean", "description": "Common flag for set_visibility, or this role's override for set_role_visibility. Other flags are preserved."},
                      "role": {"type": "string", "description": "set_role_visibility: exact FQN of an existing Role.<Name>."},
                      "group": {"type": "string", "description": "place_commands/order_commands: existing custom CommandGroup.<Name>."},
                      "commands": {"type": "array", "minItems": 1, "items": {"type": "string"}, "description": "Unique existing command FQNs. Placement moves only these commands; order places them first and preserves the unspecified tail."}
                    },
                    "required": ["op"]
                  },
                  "description": "Command interface operations. Use inspect_command_interface first to see the entries."
                },
                "preview_sha256": {"type": "string", "description": "previewSha256 returned by inspect_command_interface for this exact batch"},
                "validation_token": {"type": "string", "description": "Required unchanged token from edt_validate_request. Pass it with project alone to execute the stored validated plan."},
                "allow_supported_object_edit": {"type": "boolean", "description": "Явное согласие менять командный интерфейс объекта типовой конфигурации, находящегося на поддержке с замком (антипаттерн #70). По умолчанию false."}
              },
              "required": ["project", "validation_token"],
              "oneOf": [
                {"required": ["owner_fqn", "operations", "preview_sha256"]},
                {"maxProperties": 2}
              ]
            }
            """; //$NON-NLS-1$

    private final EdtCommandInterfaceService service;
    private final MetadataRequestValidationService validationService;

    public MutateCommandInterfaceTool() {
        this(new EdtCommandInterfaceService(), new MetadataRequestValidationService());
    }

    MutateCommandInterfaceTool(EdtCommandInterfaceService service, MetadataRequestValidationService validationService) {
        this.service = service;
        this.validationService = validationService;
    }

    @Override
    public String getDescription() {
        return "Меняет командный интерфейс подсистемы или конфигурации через модель EDT: " //$NON-NLS-1$
                + "set_visibility, set_role_visibility, place_commands и order_commands настраивают меню; prune_orphans и delete очищают интерфейс."; //$NON-NLS-1$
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
        return CompletableFuture.supplyAsync(() -> {
            Map<String, Object> parameters = params.getRaw();
            String opId = LogSanitizer.newId("mutate-cmi"); //$NON-NLS-1$
            long startedAt = System.currentTimeMillis();
            LOG.info("[%s] START mutate_command_interface", opId); //$NON-NLS-1$
            try {
                String projectName = params.requireString("project");
                String validationToken = params.requireString("validation_token");
                Map<String, Object> validatedPayload;
                if (parameters.size() == 2) {
                    validatedPayload = validationService.consumeToken(validationToken,
                            ValidationOperation.MUTATE_COMMAND_INTERFACE, projectName, null);
                } else {
                    String ownerFqn = params.requireString("owner_fqn");
                    List<Map<String, Object>> operations = CommandInterfaceLayout.parseOperations(parameters.get("operations"));
                    String preview = params.requireString("preview_sha256");
                    Map<String, Object> normalizedPayload = validationService.normalizeMutateCommandInterfacePayload(
                            projectName, ownerFqn, operations, preview, SupportLockGuard.isAllowed(parameters));
                    validatedPayload = validationService.consumeToken(validationToken,
                            ValidationOperation.MUTATE_COMMAND_INTERFACE, projectName, normalizedPayload);
                }

                MutateResult result = service.mutate(
                        projectName,
                        asRequiredString(validatedPayload, "owner_fqn"), //$NON-NLS-1$
                        CommandInterfaceLayout.parseOperations(validatedPayload.get("operations")), //$NON-NLS-1$
                        asRequiredString(validatedPayload, "preview_sha256"),
                        SupportLockGuard.isAllowed(validatedPayload));
                LOG.info("[%s] SUCCESS in %s owner=%s removed=%d", opId, //$NON-NLS-1$
                        LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                        result.ownerFqn(), Integer.valueOf(result.removed()));
                return ToolResult.success(GSON.toJson(result), ToolResult.ToolResultType.CODE);
            } catch (MetadataOperationException e) {
                LOG.warn("[%s] FAILED: %s (%s)", opId, e.getMessage(), e.getCode()); //$NON-NLS-1$
                return ToolResult.failure("[" + e.getCode() + "] " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            } catch (Exception e) {
                LOG.error("[" + opId + "] mutate_command_interface failed", e); //$NON-NLS-1$ //$NON-NLS-2$
                return ToolResult.failure("Ошибка mutate_command_interface: " + e.getMessage()); //$NON-NLS-1$
            }
        });
    }

    private String asRequiredString(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value == null) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_NAME,
                    "Required field missing in validated payload: " + key, false); //$NON-NLS-1$
        }
        return String.valueOf(value);
    }
}

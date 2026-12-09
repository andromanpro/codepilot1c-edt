// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.metadata;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.codepilot1c.core.edt.cmi.EdtCommandInterfaceService;
import com.codepilot1c.core.edt.validation.MetadataRequestValidationService;
import com.codepilot1c.core.edt.validation.ValidationOperation;
import com.codepilot1c.core.edt.validation.ValidationTokenStore;

public class MutateCommandInterfaceToolTest {
    @Test
    public void savedPlanUsesTheApprovedProjectAndCanOnlyBeAppliedOnce() {
        var tokens = new ValidationTokenStore();
        var validation = new MetadataRequestValidationService() {
            @Override
            public Map<String, Object> consumeToken(String token, ValidationOperation operation, String project,
                    Map<String, Object> payload) {
                return tokens.consumeToken(token, operation, project, payload);
            }
        };
        var operations = List.<Map<String, Object>>of(Map.of("op", "prune_orphans"));
        String revision = "a".repeat(64);
        var plan = validation.normalizeMutateCommandInterfacePayload("Base", "Subsystem.Purchases", operations, revision);
        String token = tokens.issueToken(ValidationOperation.MUTATE_COMMAND_INTERFACE, "Base", plan).token();
        var service = new RecordingService();
        var tool = new MutateCommandInterfaceTool(service, validation);

        assertFalse(tool.execute(Map.of("project", "Other", "validation_token", token)).join().isSuccess());
        assertFalse(tool.execute(Map.of("project", "Base", "owner_fqn", "Subsystem.Other",
                "validation_token", token)).join().isSuccess());
        assertEquals(0, service.calls);

        var request = Map.<String, Object>of("project", "Base", "validation_token", token);
        var result = tool.execute(request).join();
        assertTrue(result.getErrorMessage(), result.isSuccess());
        assertEquals(List.of("Base", "Subsystem.Purchases", operations, revision, false), service.arguments);
        assertFalse(tool.execute(request).join().isSuccess());
        assertEquals(1, service.calls);
    }

    private static final class RecordingService extends EdtCommandInterfaceService {
        private int calls;
        private List<Object> arguments;

        @Override
        public MutateResult mutate(String project, String owner, List<Map<String, Object>> operations,
                String expectedRevision, boolean allowSupportedObjectEdit) {
            calls++;
            arguments = List.of(project, owner, operations, expectedRevision, allowSupportedObjectEdit);
            return new MutateResult(project, owner, "CommandInterface", "", 1, 1, 0, false, true, List.of());
        }
    }
}

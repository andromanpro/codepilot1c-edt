// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.metadata;

import static org.junit.Assert.*;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import com.codepilot1c.core.edt.metadata.CreateMetadataRequest;
import com.codepilot1c.core.edt.metadata.EdtMetadataService;
import com.codepilot1c.core.edt.metadata.MetadataOperationResult;
import com.codepilot1c.core.edt.validation.MetadataRequestValidationService;
import com.codepilot1c.core.edt.validation.ValidationOperation;

public class CreateMetadataExpectedFqnTest {
    @Test public void extensionPrefixCannotMoveACreationOutsideItsAssignedFqn() {
        Service service = new Service();
        CreateMetadataTool tool = new CreateMetadataTool(service, new Validation());
        var result = tool.execute(Map.of("project", "fixture", "kind", "DataProcessor", "name", "Allowed",
                "validation_token", "fixture", "expected_fqn", "DataProcessor.Allowed")).join();
        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("assigned target"));
        assertEquals(0, service.creations);
    }

    @Test public void anExplicitMatchingTargetAndLegacyCallsRetainTheirBehavior() {
        Service service = new Service();
        CreateMetadataTool tool = new CreateMetadataTool(service, new Validation());
        assertTrue(tool.execute(Map.of("project", "fixture", "kind", "DataProcessor", "name", "Allowed",
                "validation_token", "fixture", "expected_fqn", "DataProcessor.ext_Allowed")).join().isSuccess());
        assertTrue(tool.execute(Map.of("project", "fixture", "kind", "DataProcessor", "name", "Allowed",
                "validation_token", "fixture")).join().isSuccess());
        assertEquals(2, service.creations);
    }

    private static final class Service extends EdtMetadataService {
        int creations;
        @Override public String applyExtensionNamePrefix(String project, String name) {
            return name.startsWith("ext_") ? name : "ext_" + name;
        }
        @Override public MetadataOperationResult createMetadata(CreateMetadataRequest request) {
            creations++;
            return new MetadataOperationResult(true, request.projectName(), "DataProcessor", request.name(),
                    "DataProcessor." + request.name(), "Created by the synthetic service");
        }
    }

    private static final class Validation extends MetadataRequestValidationService {
        @Override public Map<String, Object> normalizeCreatePayload(String project, String kind, String name,
                String synonym, String comment, Map<String, Object> properties) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("project", project);
            payload.put("kind", kind);
            payload.put("name", name);
            payload.put("synonym", synonym);
            payload.put("comment", comment);
            payload.put("properties", properties);
            return payload;
        }
        @Override public Map<String, Object> consumeToken(String token, ValidationOperation operation,
                String project, Map<String, Object> normalized) {
            return normalized;
        }
    }
}

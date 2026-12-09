package com.codepilot1c.core.tools.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.codepilot1c.core.edt.metadata.AddMetadataChildRequest;
import com.codepilot1c.core.edt.metadata.EdtMetadataService;
import com.codepilot1c.core.edt.metadata.MetadataOperationResult;
import com.codepilot1c.core.edt.metadata.TemplateArtifact;
import com.codepilot1c.core.edt.validation.MetadataRequestValidationService;
import com.codepilot1c.core.edt.validation.ValidationOperation;
import com.codepilot1c.core.tools.ToolResult;

/** Public tool normalization/routing fixtures. BM persistence is verified natively. */
public class AddMetadataChildTemplateRoutingTest {
    @Test
    public void publicToolPreservesSingleTextBinaryHtmlAndDcsTypes() {
        for (String type : List.of("text", "binary", "html", "dcs", "spreadsheet")) {
            CapturingService service = new CapturingService();
            Map<String, Object> parameters = parameters();
            parameters.put("name", "TemplateFixture");
            parameters.put("template_type", type);

            ToolResult result = new AddMetadataChildTool(service, new TokenFixture()).execute(parameters).join();

            assertTrue(result.getErrorMessage(), result.isSuccess());
            assertFalse(result.hasStructuredData());
            List<TemplateArtifact.Requested> requested = TemplateArtifact.requestedTemplates(service.request);
            assertEquals(1, requested.size());
            assertEquals(TemplateArtifact.resolveType(Map.of("template_type", type)), requested.get(0).type());
        }
    }

    @Test
    public void publicToolPreservesEachTypeInAMixedBatch() {
        CapturingService service = new CapturingService();
        Map<String, Object> parameters = parameters();
        parameters.put("properties", Map.of("children", List.of(
                Map.of("name", "TextFixture", "template_type", "text"),
                Map.of("name", "BinaryFixture", "template_type", "binary"),
                Map.of("name", "HtmlFixture", "template_type", "html"),
                Map.of("name", "DcsFixture", "template_type", "dcs"))));

        ToolResult result = new AddMetadataChildTool(service, new TokenFixture()).execute(parameters).join();

        assertTrue(result.getErrorMessage(), result.isSuccess());
        assertEquals(List.of(TemplateArtifact.TEXT, TemplateArtifact.BINARY, TemplateArtifact.HTML, TemplateArtifact.NONE),
                TemplateArtifact.requestedTemplates(service.request).stream()
                        .map(TemplateArtifact.Requested::artifact).toList());
    }

    @Test
    public void publicToolReportsCreatedAndExistingChildrenSeparately() {
        CapturingService service = new CapturingService();
        String created = "DataProcessor.TemplateFixture.Template.NewTemplate";
        String existing = "DataProcessor.TemplateFixture.Template.ExistingTemplate";
        service.outcomes = List.of(new MetadataOperationResult.ChildBatchItem(0, created, true, null),
                new MetadataOperationResult.ChildBatchItem(1, existing, false, "already_exists"));
        Map<String, Object> parameters = parameters();
        parameters.put("properties", Map.of("children", List.of(
                Map.of("name", "NewTemplate"), Map.of("name", "ExistingTemplate"))));

        ToolResult result = new AddMetadataChildTool(service, new TokenFixture()).execute(parameters).join();

        assertTrue(result.getErrorMessage(), result.isSuccess());
        assertTrue(result.getContent().contains("выполнена частично"));
        assertTrue(result.getContent().contains(existing));
        var summary = result.getStructuredData();
        assertEquals("partial_success", summary.get("status").getAsString());
        assertEquals(1, summary.get("created_count").getAsInt());
        assertEquals(1, summary.get("skipped_count").getAsInt());
        var skipped = summary.getAsJsonArray("items").get(1).getAsJsonObject();
        assertEquals(1, skipped.get("index").getAsInt());
        assertEquals(existing, skipped.get("fqn").getAsString());
        assertFalse(skipped.get("created").getAsBoolean());
        assertEquals("already_exists", skipped.get("reason").getAsString());
    }

    @Test
    public void publicToolRefusesUnknownAndUnsupportedPayloadTypes() {
        for (String type : List.of("unknown", "active_document", "geographical_schema", "graphical_schema", "add_in")) {
            CapturingService service = new CapturingService();
            Map<String, Object> parameters = parameters();
            parameters.put("name", "RefusedFixture");
            parameters.put("template_type", type);

            ToolResult result = new AddMetadataChildTool(service, new TokenFixture()).execute(parameters).join();

            assertFalse(result.isSuccess());
            assertEquals(0, service.acceptedCalls);
        }
    }

    private static Map<String, Object> parameters() {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("project", "TemplateFixture");
        parameters.put("parent_fqn", "DataProcessor.TemplateFixture");
        parameters.put("child_kind", "Template");
        parameters.put("validation_token", "template-token");
        return parameters;
    }

    private static final class CapturingService extends EdtMetadataService {
        private AddMetadataChildRequest request;
        private int acceptedCalls;
        private List<MetadataOperationResult.ChildBatchItem> outcomes = List.of();

        @Override
        public MetadataOperationResult addMetadataChild(AddMetadataChildRequest request) {
            request.validate();
            this.request = request;
            acceptedCalls++;
            return new MetadataOperationResult(true, request.projectName(), request.childKind().name(),
                    "TemplateFixture", "DataProcessor.TemplateFixture.Template.TemplateFixture",
                    "Routing fixture", outcomes);
        }
    }

    private static final class TokenFixture extends MetadataRequestValidationService {
        private Map<String, Object> payload;

        @Override
        public Map<String, Object> consumeToken(String token, ValidationOperation operation, String project) {
            assertEquals("template-token", token);
            assertEquals(ValidationOperation.ADD_METADATA_CHILD, operation);
            return payload;
        }

        @Override
        public Map<String, Object> normalizeAddChildPayload(String project, String parentFqn, String childKind,
                String name, String synonym, String comment, Map<String, Object> properties) {
            payload = super.normalizeAddChildPayload(project, parentFqn, childKind, name, synonym, comment, properties);
            return payload;
        }
    }
}

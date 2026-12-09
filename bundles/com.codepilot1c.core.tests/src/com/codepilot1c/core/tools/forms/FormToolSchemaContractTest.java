package com.codepilot1c.core.tools.forms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.codepilot1c.core.edt.forms.FormRecipeResult;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException;
import com.codepilot1c.core.edt.forms.HandlerStubReport;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.BmState;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.FailurePhase;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.RollbackStatus;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.SerializedModelState;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.validation.MetadataRequestValidationService;
import com.codepilot1c.core.edt.validation.ValidationOperation;
import com.codepilot1c.core.edt.validation.ValidationTokenStore;

public class FormToolSchemaContractTest {

    @Test
    public void applyFormRecipeRejectsChangesToTheValidatedRecipe() throws Exception {
        var tokens = ValidationTokenStore.getInstance();
        var validation = new MetadataRequestValidationService() {
            @Override
            public Map<String, Object> consumeToken(String token, ValidationOperation operation, String project) {
                return tokens.consumeToken(token, operation, project);
            }

            @Override
            public Map<String, Object> consumeToken(String token, ValidationOperation operation, String project,
                    Map<String, Object> payload) {
                return tokens.consumeToken(token, operation, project, payload);
            }
        };
        String project = "RecipeFixture";
        String form = "Catalog.Products.Form.ItemForm";
        var approved = validation.normalizeApplyFormRecipePayload(
                project, "update", form, null, null, null, null, null, "Approved", null, null,
                List.of(), List.of());
        String token = tokens.issueToken(ValidationOperation.APPLY_FORM_RECIPE, project, approved).token();

        var result = new ApplyFormRecipeTool(new com.codepilot1c.core.edt.forms.EdtFormService(), validation).execute(Map.of(
                "project", project, "form_fqn", form, "mode", "update", "synonym", "Changed",
                "validation_token", token)).join();

        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage(),
                result.getErrorMessage().contains("does not match the exact validated payload"));
        assertEquals(approved, tokens.consumeToken(token, ValidationOperation.APPLY_FORM_RECIPE, project, approved));
    }

    @Test
    public void applyFormRecipeSchemaGuidesAttributeCreationBeforeBindingFields() {
        JsonObject schema = JsonParser.parseString(new ApplyFormRecipeTool().getParameterSchema()).getAsJsonObject();
        String text = schema.toString();

        assertTrue(text.contains("Form attributes are data-bearing form реквизиты")); //$NON-NLS-1$
        assertTrue(text.contains("create/update/upsert/remove")); //$NON-NLS-1$
        assertTrue(text.contains("update requires an existing form and rejects missing attributes")); //$NON-NLS-1$
        assertTrue(text.contains("Use recipe mode=upsert to add an attribute to an existing form")); //$NON-NLS-1$
        assertTrue(text.contains("data_path")); //$NON-NLS-1$
        assertTrue(text.contains("inspect_form_layout")); //$NON-NLS-1$
        assertTrue(text.contains("validation_token")); //$NON-NLS-1$
        assertEquals("[\"project\",\"validation_token\"]", //$NON-NLS-1$
                schema.getAsJsonArray("required").toString()); //$NON-NLS-1$
    }

    @Test
    public void applyFormRecipeResultHasDeterministicStructuredStubOutcome() {
        FormRecipeResult result = new FormRecipeResult(
                "Project", //$NON-NLS-1$
                "Catalog.Products.Form.ItemForm", //$NON-NLS-1$
                1,
                2,
                3,
                4,
                List.of(),
                new HandlerStubReport(
                        List.of("FormOnOpen"), //$NON-NLS-1$
                        List.of("ItemOnChange"))); //$NON-NLS-1$

        JsonObject structured = ApplyFormRecipeTool.toStructuredResult(result);

        assertEquals(8, structured.size());
        assertEquals("Catalog.Products.Form.ItemForm", structured.get("form_fqn").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, structured.getAsJsonArray("handler_stubs_written").size()); //$NON-NLS-1$
        assertEquals(1, structured.getAsJsonArray("handler_stubs_skipped_existing").size()); //$NON-NLS-1$
        assertFalse(structured.get("complete").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void applyFormRecipePartialFailureHasDeterministicStructuredState() {
        FormRecipePartialFailureException failure = new FormRecipePartialFailureException(
                MetadataOperationCode.EDT_TRANSACTION_FAILED,
                "Cannot resolve form event", //$NON-NLS-1$
                false,
                "ExternalReport.Report.Form.Main", //$NON-NLS-1$
                true,
                1,
                2,
                3,
                4,
                List.of("FormOnOpen"), //$NON-NLS-1$
                List.of(),
                List.of(),
                FailurePhase.RESOLVE_EVENT,
                "FormOnOpen", //$NON-NLS-1$
                RollbackStatus.NOT_ATTEMPTED,
                BmState.INITIAL_COMMIT_REMAINS,
                SerializedModelState.INITIAL_EXPORT_VERIFIED,
                null);

        JsonObject structured = ApplyFormRecipeTool.toStructuredFailure(failure);

        assertEquals(20, structured.size());
        assertFalse(structured.get("complete").getAsBoolean()); //$NON-NLS-1$
        assertTrue(structured.get("partial").getAsBoolean()); //$NON-NLS-1$
        assertTrue(structured.get("external_project").getAsBoolean()); //$NON-NLS-1$
        assertEquals("RESOLVE_EVENT", structured.get("failure_phase").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("NOT_ATTEMPTED", structured.get("rollback_status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, structured.getAsJsonArray("handler_slots_without_written_stub").size()); //$NON-NLS-1$
    }

    @Test
    public void mutateFormModelSchemaSeparatesVisualItemsFromFormAttributes() {
        JsonObject schema = JsonParser.parseString(new MutateFormModelTool().getParameterSchema()).getAsJsonObject();
        String text = schema.toString();

        assertTrue(text.contains("Visual form items only")); //$NON-NLS-1$
        assertTrue(text.contains("data_path must reference an existing form attribute")); //$NON-NLS-1$
        assertTrue(text.contains("inspect_form_layout")); //$NON-NLS-1$
        assertTrue(text.contains("Do not guess SpreadsheetDocument")); //$NON-NLS-1$
        assertTrue(text.contains("\"required\":[\"project\",\"form_fqn\",\"operations\",\"validation_token\"]")); //$NON-NLS-1$
    }

    @Test
    public void mutateFormModelSchemaExposesEventHandlerOps() {
        JsonObject schema = JsonParser.parseString(new MutateFormModelTool().getParameterSchema()).getAsJsonObject();
        String text = schema.toString();

        assertTrue(text.contains("add_event_handler")); //$NON-NLS-1$
        assertTrue(text.contains("set_event_handler")); //$NON-NLS-1$
        assertTrue(text.contains("remove_event_handler")); //$NON-NLS-1$
        assertTrue(text.contains("handler_name")); //$NON-NLS-1$
        assertTrue(text.contains("call_type")); //$NON-NLS-1$
        assertTrue(text.contains("CHANGE_AND_VALIDATE")); //$NON-NLS-1$
        assertTrue(text.contains("Defaults to BEFORE")); //$NON-NLS-1$
    }

    @Test
    public void mutateFormModelSchemaExposesSetCommandOperation() {
        JsonObject schema = JsonParser.parseString(new MutateFormModelTool().getParameterSchema()).getAsJsonObject();
        JsonObject operation = schema.getAsJsonObject("properties").getAsJsonObject("operations")
                .getAsJsonObject("items").getAsJsonObject("properties");

        assertTrue(operation.getAsJsonObject("op").getAsJsonArray("enum").asList().stream()
                .anyMatch(value -> "set_command".equals(value.getAsString())));
        assertTrue(operation.getAsJsonObject("set").get("description").getAsString().contains("action"));
    }

    @Test
    public void formCommandPreviewRejectsBlankHandlerBeforeMutation() {
        MetadataRequestValidationService validation = new MetadataRequestValidationService();
        Map<String, Object> change = Map.of("op", "set_command", "name", "Run",
                "set", Map.of("action", " "));
        try {
            validation.normalizeUpdateFormModelPayload("Project", "Document.Order.Form.Main", List.of(change));
            fail("A blank form command handler must be rejected before issuing a token");
        } catch (MetadataOperationException error) {
            assertEquals(MetadataOperationCode.INVALID_METADATA_NAME, error.getCode());
        }
    }
}

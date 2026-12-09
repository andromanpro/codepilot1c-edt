// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import com.codepilot1c.core.tools.development.EdtUiRunTool;
import com.google.gson.JsonParser;

public class TestPilotActionContractTest {
    @Test public void referenceChoiceRequiresOneSelectorAndAllowsBoundedExactColumns() {
        var step = new java.util.LinkedHashMap<String, Object>(Map.of("action", "select_value", "element", "Order",
                "expected_form", "Document.Purchase.Form", "match", Map.of("Number", "001", "Date", "09.10.2023"),
                "expect", Map.of("fields", Map.of("Order", "Purchase 001")), "max_rows", 500));
        TestPilotActionContract.validateStep(step, 25);
        step.put("value", "001");
        assertThrows(IllegalArgumentException.class, () -> TestPilotActionContract.validateStep(step, 25));
        step.remove("value");
        step.put("max_rows", 5001);
        assertThrows(IllegalArgumentException.class, () -> TestPilotActionContract.validateStep(step, 25));
    }
    private static final String FORM = "Document.Purchase.Form.Object";

    private Map<String, Object> command() {
        return new LinkedHashMap<>(Map.of("action", "command", "element", "Save", "expected_form", FORM,
                "expect", Map.of("form", FORM)));
    }

    private Map<String, Object> request(List<Map<String, Object>> steps) {
        return new LinkedHashMap<>(Map.of("project", "P", "base_uuid", "11111111-1111-4111-8111-111111111111",
                "idempotency_key", "one", "driver", "testpilot", "steps", steps));
    }

    @Test public void dynamicCaptionsUseTheFullFormIdentity() {
        assertNotNull(UiRunService.validate(request(List.of(command()))));
    }

    @Test public void sameContractPublishesDriverActionsAndConditionalFieldNames() {
        var schema = TestPilotActionContract.stepsSchema();
        var items = schema.getAsJsonObject("items");
        assertEquals(TestPilotActionContract.actions().size(), items.getAsJsonObject("properties")
                .getAsJsonObject("action").getAsJsonArray("enum").size());
        assertEquals(TestPilotActionContract.actions().size() + 1, items.getAsJsonArray("allOf").size());
        assertFalse(items.get("additionalProperties").getAsBoolean());
        assertTrue(items.getAsJsonObject("properties").has("save_navigation_as"));
        assertTrue(items.getAsJsonObject("properties").has("areas"));
        var tool = JsonParser.parseString(new EdtUiRunTool().getParameterSchema()).getAsJsonObject();
        assertTrue(tool.getAsJsonObject("properties").has("driver"));
        assertTrue(tool.has("allOf"));
        assertEquals(schema, EdtUiRunTool.stepsSchema("testpilot"));
    }

    @Test public void savedLinkCanOnlyBeUsedAfterItsOriginalSavingStep() {
        var save = command();
        save.put("save_navigation_as", "saved");
        var open = Map.<String, Object>of("action", "open", "expected_form", FORM,
                "navigation_from", "saved", "expect", Map.of("form", FORM));
        assertNotNull(UiRunService.validate(request(List.of(save, open))));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(open, save))));
    }

    @Test public void duplicateSavedLinkCannotReplaceTheOriginalDocument() {
        var save = command();
        save.put("save_navigation_as", "saved");
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(save, save))));
    }

    @Test public void externalNavigationIsRejectedBeforePreparation() {
        var open = new LinkedHashMap<String, Object>(Map.of("action", "open", "expected_form", FORM,
                "navigation_link", "https://example.test", "expect", Map.of("form", FORM)));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(open))));
        open.put("navigation_link", "e1cib/data/Document.Purchase");
        assertNotNull(UiRunService.validate(request(List.of(open))));
        open.put("navigation_from", "saved");
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(open))));
    }

    @Test public void writesRequireTheirExplicitPostcondition() {
        var save = command();
        save.remove("expect");
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(save))));
    }

    @Test public void arbitraryCodeEndpointsAndDriverChangesAreNotStepFields() {
        for (String field : List.of("code", "endpoint", "driver", "python_path", "process_id")) {
            var save = command();
            save.put(field, "other");
            assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(save))));
        }
    }

    @Test public void missingIdentityAndUnknownDriversAreRejected() {
        var save = command();
        save.remove("expected_form");
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(save))));
        var input = request(List.of(command()));
        input.put("driver", "unknown");
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(input));
        input.put("driver", null);
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(input));
    }

    @Test public void screenshotsHaveUniqueNamesAndCannotBeTheOnlyAssertion() {
        var capture = Map.<String, Object>of("action", "capture", "expected_form", FORM, "capture_name", "calculated");
        assertNotNull(UiRunService.validate(request(List.of(capture, command()))));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(capture))));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(capture, capture, command()))));
    }

    @Test public void screenshotNamesCannotEscapeTheirOwnedEvidenceDirectory() {
        var capture = Map.<String, Object>of("action", "capture", "expected_form", FORM, "capture_name", "../outside");
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(capture, command()))));
    }

    @Test public void spreadsheetAssertionsUseExactCellsAndObservedTextBounds() {
        var sheet = new LinkedHashMap<String, Object>(Map.of("action", "sheet_assert", "expected_form", "CommonForm.Print",
                "element", "PrintSheet", "areas", Map.of("R4C8", "378,00", "R4C1", "Item"), "fits", List.of("R4C1")));
        assertNotNull(UiRunService.validate(request(List.of(sheet))));
        sheet.put("fits", List.of("R9C9"));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(sheet))));
        sheet.remove("fits");
        sheet.put("areas", Map.of("A1:B4", "unexpected range"));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(sheet))));
    }

    @Test public void tableReadExpectationMustDescribeItsReturnedColumns() {
        var read = new LinkedHashMap<String, Object>(Map.of("action", "table_read", "expected_form", FORM,
                "table", "Lines", "columns", List.of("Item"), "expect_rows", List.of(Map.of("Item", "A"))));
        assertNotNull(UiRunService.validate(request(List.of(read))));
        read.put("expect_rows", List.of(Map.of("Other", "A")));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(read))));
    }

    @Test public void waitConflictingIdentitiesAreRejected() {
        var wait = Map.<String, Object>of("action", "wait", "expected_form", FORM,
                "expect", Map.of("form", "Document.Foreign.Form.Object"));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(request(List.of(wait))));
    }

    @Test public void previousDirectActionsKeepTheirDefaultDriver() {
        var input = request(List.of(Map.of("action", "wait", "expected_window", "ERP", "expect", Map.of("window", "ERP"))));
        input.remove("driver");
        assertNotNull(UiRunService.validate(input));
        input.put("steps", List.of(command()));
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(input));
    }

    @Test public void directBatchCannotSelectAnotherDriverInsideItsStep() {
        var step = Map.<String, Object>of("action", "wait", "driver", "testpilot", "expected_window", "ERP",
                "expect", Map.of("window", "ERP"));
        var input = request(List.of(step));
        input.remove("driver");
        assertThrows(IllegalArgumentException.class, () -> UiRunService.validate(input));
    }
}

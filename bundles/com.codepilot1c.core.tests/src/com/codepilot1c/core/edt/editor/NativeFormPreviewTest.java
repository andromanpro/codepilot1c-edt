// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.editor;

import static org.junit.Assert.*;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.ManagedFormGroupType;
import com._1c.g5.v8.dt.form.model.ManagedFormFieldType;

public class NativeFormPreviewTest {
    @Test
    public void exactPageAndInputSamplesArePreparedOnThePreviewModel() {
        var factory = FormFactory.eINSTANCE;
        var form = factory.createForm();
        var pages = factory.createFormGroup();
        pages.setName("Pages");
        pages.setType(ManagedFormGroupType.PAGES);
        pages.setExtInfo(factory.createPagesGroupExtInfo());
        form.getItems().add(pages);
        var first = factory.createFormGroup();
        first.setName("First");
        first.setType(ManagedFormGroupType.PAGE);
        first.setExtInfo(factory.createPageGroupExtInfo());
        var requested = factory.createFormGroup();
        requested.setName("Details");
        requested.setType(ManagedFormGroupType.PAGE);
        requested.setExtInfo(factory.createPageGroupExtInfo());
        pages.getItems().add(first);
        pages.getItems().add(requested);
        var field = factory.createFormField();
        field.setName("Customer");
        field.setType(ManagedFormFieldType.INPUT_FIELD);
        var hints = factory.createInputFieldExtInfo();
        field.setExtInfo(hints);
        requested.getItems().add(field);

        NativeFormPreview.stagePreview(form, "Details", Map.of("Customer", "Sample Buyer"));
        assertSame(requested, pages.getItems().get(0));
        assertSame(first, pages.getItems().get(1));
        assertEquals("Sample Buyer", hints.getInputHint().get("ru"));
        assertThrows(IllegalArgumentException.class, () -> NativeFormPreview.stagePreview(form, "Absent", Map.of()));
        assertThrows(IllegalArgumentException.class, () ->
                NativeFormPreview.stagePreview(form, null, Map.of("Absent", "Sample")));
    }

    @Test
    public void normalEditorAndOffscreenArgumentsCannotBeMixed() {
        var args = new LinkedHashMap<String, Object>(Map.of("project", "Fixture", "form_fqn",
                "Catalog.Order.Form.Item", "variant", "VERSION8_5", "theme", "DARK",
                "sample_values", Map.of("Customer", "Sample Buyer")));
        assertTrue(NativeFormPreview.isOffscreenRequest(args));
        assertEquals("Sample Buyer", NativeFormPreview.Request.parse(args).sampleValues().get("Customer"));
        args.put("editor_id", "existing-editor");
        assertThrows(IllegalArgumentException.class, () -> NativeFormPreview.Request.parse(args));
        assertFalse(NativeFormPreview.isOffscreenRequest(Map.of("editor_id", "existing-editor", "mode", "list")));
        assertThrows(IllegalArgumentException.class, () ->
                NativeFormPreview.Request.parse(Map.of("project", "Fixture", "form_fqn", "CommonForm.Home", "width", 300.2)));
    }

    @Test
    public void darkPreviewRequiresThePlatform85Variant() {
        var error = assertThrows(IllegalArgumentException.class, () -> NativeFormPreview.Request.parse(
                Map.of("project", "Fixture", "form_fqn", "CommonForm.Home", "theme", "DARK")));
        assertEquals("Dark form previews require variant=VERSION8_5", error.getMessage());
    }
}

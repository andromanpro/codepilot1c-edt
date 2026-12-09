// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.*;

import org.eclipse.emf.ecore.EAttribute;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormFactory;

public class FormFieldGeometryTest {
    @Test
    public void keepsAnExplicitSizeAndLeavesOtherDimensionsToTheNewType() {
        var before = FormFactory.eINSTANCE.createTextDocFieldExtInfo();
        before.setWidth(72);
        var after = FormFactory.eINSTANCE.createHtmlFieldExtInfo();
        after.setWidth(50);
        after.setHeight(10);

        FormFieldGeometry.preserveExplicitSize(before, after);

        assertEquals(72, after.getWidth());
        assertEquals(10, after.getHeight());
    }

    @Test
    public void rejectsZeroBeforeWritingAndNamesTheAffectedProperty() {
        var field = FormFactory.eINSTANCE.createHtmlFieldExtInfo();
        field.setHeight(10);
        var height = (EAttribute) field.eClass().getEStructuralFeature("height");
        assertTrue(FormFieldGeometry.requiresPositiveSize(field, "height"));
        var failure = assertThrows(MetadataOperationException.class,
                () -> FormFieldGeometry.setSize(field, height, 0, "Группа#1/Поле#2.height"));
        assertTrue(failure.getMessage().contains("Группа#1/Поле#2.height"));
        assertEquals(10, field.getHeight());
        FormFieldGeometry.setSize(field, height, 35, "Группа#1/Поле#2.height");
        assertEquals(35, field.getHeight());
    }
}

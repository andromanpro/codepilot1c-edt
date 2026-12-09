// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormFactory;
import com.codepilot1c.core.edt.forms.InspectFormLayoutRequest.PropertyQuery;

public class FormPropertyReferenceTest {
    @Test
    public void findsNativeFieldPropertiesByRussianLabelAndCanonicalKey() {
        var field = FormFactory.eINSTANCE.createFormField();
        var detail = FormFactory.eINSTANCE.createHtmlFieldExtInfo();
        detail.setWidth(61);
        field.setExtInfo(detail);
        var labels = new Properties();
        labels.setProperty("HtmlFieldExtInfo|width", "Ширина");

        var byLabel = FormPropertyReference.inspect(field, new PropertyQuery(42, "ширин", 20), labels);
        var byKey = FormPropertyReference.inspect(field, new PropertyQuery(42, "width", 20), labels);
        var row = properties(byLabel).get(0);
        assertTrue(properties(byKey).contains(row));
        assertEquals("width", row.get("key"));
        assertEquals("Ширина", row.get("label_ru"));
        assertEquals(61, row.get("value"));
        assertEquals(true, row.get("model_is_set"));
        assertEquals(Map.of("op", "set_item", "item_id", 42), byLabel.get("edit_target"));
        detail.eUnset(detail.eClass().getEStructuralFeature("width"));
        assertEquals(false, properties(FormPropertyReference.inspect(field,
                new PropertyQuery(42, "ШИРИНА", 20), labels)).get(0).get("model_is_set"));
    }

    @Test
    public void limitsTheResultAndSeparatesTheFormRoot() {
        var root = FormFactory.eINSTANCE.createForm();
        var out = FormPropertyReference.inspect(root, new PropertyQuery(null, "", 1), new Properties());
        assertEquals(1, properties(out).size());
        assertEquals(true, out.get("truncated"));
        assertEquals(Map.of("op", "set_form_props"), out.get("edit_target"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> properties(Map<String, Object> output) {
        return (List<Map<String, Object>>) output.get("properties");
    }
}

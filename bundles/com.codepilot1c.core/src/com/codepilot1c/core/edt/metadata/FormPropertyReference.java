// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com.codepilot1c.core.edt.forms.InspectFormLayoutRequest.PropertyQuery;

final class FormPropertyReference {
    private FormPropertyReference() { }

    static Map<String, Object> inspect(EObject target, PropertyQuery query) {
        return inspect(target, query, Labels.RUSSIAN);
    }

    static Map<String, Object> inspect(EObject target, PropertyQuery query, Properties labels) {
        var entries = new LinkedHashMap<String, Map<String, Object>>();
        String filter = query.nameContains().strip().toLowerCase(Locale.ROOT);
        collect(target, filter, labels, entries);
        EObject detail = target instanceof FormField field ? field.getExtInfo()
                : target instanceof FormGroup group ? group.getExtInfo() : null;
        if (detail != null) collect(detail, filter, labels, entries);

        Map<String, Object> edit = new LinkedHashMap<>();
        edit.put("op", query.itemId() == null ? "set_form_props" : "set_item");
        if (query.itemId() != null) edit.put("item_id", query.itemId());
        var rows = new ArrayList<>(entries.values());
        return Map.of("target_class", target.eClass().getName(), "properties", rows.subList(0, Math.min(rows.size(), query.limit())),
                "total", rows.size(), "truncated", rows.size() > query.limit(), "mutation_tool", "mutate_form_model",
                "edit_target", edit, "validation_tool", "edt_validate_request");
    }

    private static void collect(EObject target, String filter, Properties labels,
            Map<String, Map<String, Object>> entries) {
        for (EAttribute attribute : target.eClass().getEAllAttributes()) {
            String key = attribute.getName();
            if (!attribute.isChangeable() || attribute.isDerived() || attribute.isTransient()
                    || attribute.isVolatile() || attribute.isMany() || attribute.isID() || "id".equals(key)
                    || entries.containsKey(key)) continue;

            String declaredBy = attribute.getEContainingClass().getName();
            String label = labels.getProperty(target.eClass().getName() + "|" + key,
                    labels.getProperty(declaredBy + "|" + key, "")).strip();
            if (!key.toLowerCase(Locale.ROOT).contains(filter) && !label.toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            Object value = target.eGet(attribute, false);
            var row = new LinkedHashMap<String, Object>();
            row.put("key", key);
            row.put("declared_by", declaredBy);
            row.put("value_type", attribute.getEAttributeType().getName());
            row.put("model_is_set", target.eIsSet(attribute));
            if (!label.isEmpty()) row.put("label_ru", label);
            if (attribute.getEAttributeType() instanceof EEnum enumeration) {
                row.put("values", enumeration.getELiterals().stream().map(EEnumLiteral::getLiteral).toList());
            }
            if (value instanceof Enumerator enumerator) value = enumerator.getLiteral();
            if (value instanceof String || value instanceof Number || value instanceof Boolean) row.put("value", value);
            entries.put(key, row);
        }
    }

    private static final class Labels {
        private static final Properties RUSSIAN = load();

        private static Properties load() {
            var labels = new Properties();
            var bundle = Platform.getBundle("com._1c.g5.v8.dt.form.ui");
            var resource = bundle == null ? null : bundle.getEntry("localization/FeatureNames_ru.properties");
            if (resource != null) {
                try (var stream = resource.openStream()) {
                    labels.load(stream);
                } catch (IOException | IllegalArgumentException failure) {
                    labels.clear();
                }
            }
            return labels;
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import java.util.Objects;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;

import com._1c.g5.v8.dt.form.model.FieldExtInfo;

/** Preserve explicit dimensions when EDT initializes a replacement field type. */
final class FormFieldGeometry {
    private static final Set<String> SIZED_TYPES = Set.of("HtmlFieldExtInfo", "TextDocFieldExtInfo",
            "SpreadSheetDocFieldExtInfo", "FormattedDocFieldExtInfo", "PDFDocumentFieldExtInfo",
            "ChartFieldExtInfo", "GanttChartFieldExtInfo", "DendrogramFieldExtInfo", "FlowchartFieldExtInfo",
            "GeographicalMapFieldExtInfo", "CalendarFieldExtInfo", "ProgressBarFieldExtInfo", "TrackBarFieldExtInfo");
    private static final Set<String> SIZE = Set.of("width", "height");

    private FormFieldGeometry() { }

    static void preserveExplicitSize(FieldExtInfo previous, FieldExtInfo next) {
        if (previous == null || !SIZED_TYPES.contains(next.eClass().getName())) return;
        for (String key : SIZE) {
            var from = previous.eClass().getEStructuralFeature(key);
            var to = next.eClass().getEStructuralFeature(key);
            if (from != null && to != null && to.isChangeable() && from.getEType() == to.getEType()
                    && previous.eIsSet(from) && isPositive(previous.eGet(from))) {
                next.eSet(to, previous.eGet(from));
            }
        }
    }

    static boolean requiresPositiveSize(FieldExtInfo detail, String key) {
        return SIZE.contains(key) && SIZED_TYPES.contains(detail.eClass().getName());
    }

    static void setSize(FieldExtInfo detail, EAttribute attribute, Object value, String address) {
        if (!isPositive(value)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    address + " requires a positive size; received " + value, false);
        }
        detail.eSet(attribute, value);
        Object observed = detail.eGet(attribute);
        if (!Objects.equals(value, observed)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    address + " did not persist in the EDT model; requested " + value + ", observed " + observed, false);
        }
    }

    private static boolean isPositive(Object value) {
        return value instanceof Number number && number.intValue() > 0;
    }
}

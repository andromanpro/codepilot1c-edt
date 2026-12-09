// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.forms;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.xml.XMLConstants;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.w3c.dom.Element;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.TooltipContainer;
import com._1c.g5.v8.dt.mcore.FontDef;
import com._1c.g5.v8.dt.mcore.NamedElement;

/** Verifies the saved appearance overrides that EDT can lose when rebuilding an adopted form. */
public final class AdoptedFormAppearanceVerification {
    private AdoptedFormAppearanceVerification() { }

    public static String findMismatch(IProject project, Form form) {
        var file = FormBindingDiagnostics.savedForm(project, form);
        if (file == null) {
            return null;
        }
        return findMismatch(file.getProjectRelativePath().toPortableString(),
                FormBindingDiagnostics.readContents(file), form);
    }

    static String findMismatch(String file, byte[] saved, Form form) {
        var nodes = form.eAllContents();
        Map<ItemKey, FormItem> modelItems = new HashMap<>();
        int visitedModelNodes = 0;
        while (nodes.hasNext()) {
            var node = nodes.next();
            FormBindingDiagnostics.requireBounded(++visitedModelNodes);
            if (node instanceof FormItem item && node instanceof NamedElement named) {
                modelItems.put(new ItemKey(Integer.toString(item.getId()), named.getName()), item);
            }
        }

        Element root = FormBindingDiagnostics.parseSavedForm(saved);
        var pending = new ArrayDeque<Element>();
        pending.add(root);
        int visitedSourceNodes = 0;
        while (!pending.isEmpty()) {
            var item = pending.removeFirst();
            FormBindingDiagnostics.requireBounded(++visitedSourceNodes);
            String name = FormBindingDiagnostics.childText(item, "name");
            String id = FormBindingDiagnostics.childText(item, "id");
            EObject modelItem = item == root ? form : modelItems.get(new ItemKey(id, name));
            String label = item == root ? "form" : name + " (id " + id + ")";
            String mismatch = compareAppearance(file, label, item, modelItem);
            if (mismatch != null) {
                return mismatch;
            }
            Element savedExtInfo = FormBindingDiagnostics.child(item, "extInfo");
            if (savedExtInfo != null) {
                Object extInfo = modelItem == null ? null : FormBindingDiagnostics.feature(modelItem, "extInfo");
                mismatch = compareAppearance(file, label, savedExtInfo, extInfo instanceof EObject object ? object : null);
                if (mismatch != null) {
                    return mismatch;
                }
            }
            for (var child = item.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element element && ("items".equals(element.getLocalName())
                        || "autoCommandBar".equals(element.getLocalName()) || "contextMenu".equals(element.getLocalName()))) {
                    pending.add(element);
                }
            }
        }
        return null;
    }

    private static String compareAppearance(String file, String item, Element saved, EObject model) {
        Map<String, String> tooltips = new LinkedHashMap<>();
        for (var child = saved.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (!(child instanceof Element property)) {
                continue;
            }
            if ("toolTip".equals(property.getLocalName())) {
                String language = FormBindingDiagnostics.childText(property, "key");
                Element value = FormBindingDiagnostics.child(property, "value");
                if (!language.isEmpty() && value != null) {
                    tooltips.put(language, value.getTextContent());
                }
                continue;
            }
            String type = property.getAttributeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type");
            if (!"FontDef".equals(type.substring(type.lastIndexOf(':') + 1))) {
                continue;
            }
            FontValue expected = FontValue.saved(property);
            Object current = model == null ? null : FormBindingDiagnostics.feature(model, property.getLocalName());
            FontValue actual = current instanceof FontDef font ? FontValue.model(font) : null;
            if (!expected.equals(actual)) {
                return file + ", " + item + ", " + property.getLocalName()
                        + ": saved " + expected + ", EDT model " + (actual == null ? "has no absolute font" : actual);
            }
        }
        if (!tooltips.isEmpty()) {
            Map<String, String> actual = model instanceof TooltipContainer itemModel
                    ? new LinkedHashMap<>(itemModel.getToolTip().map()) : Map.of();
            if (!tooltips.equals(actual)) {
                return file + ", " + item + ", toolTip: saved " + tooltips + ", EDT model " + actual;
            }
        }
        return null;
    }

    private record ItemKey(String id, String name) { }

    private record FontValue(String faceName, float height, int scale, boolean bold, boolean italic,
            boolean underline, boolean strikeout) {
        static FontValue saved(Element value) {
            String height = FormBindingDiagnostics.childText(value, "height");
            String scale = FormBindingDiagnostics.childText(value, "scale");
            return new FontValue(FormBindingDiagnostics.childText(value, "faceName"),
                    height.isEmpty() ? 0 : Float.parseFloat(height), scale.isEmpty() ? 100 : Integer.parseInt(scale),
                    flag(value, "bold"), flag(value, "italic"), flag(value, "underline"), flag(value, "strikeout"));
        }

        static FontValue model(FontDef value) {
            return new FontValue(value.getFaceName() == null ? "" : value.getFaceName(),
                    value.getHeight(), value.getScale(), value.isBold(), value.isItalic(),
                    value.isUnderline(), value.isStrikeout());
        }

        private static boolean flag(Element value, String name) {
            String text = FormBindingDiagnostics.childText(value, name);
            return "true".equals(text) || "1".equals(text);
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%s %s pt, scale %d, bold=%s italic=%s underline=%s strikeout=%s",
                    faceName, height, scale, bold, italic, underline, strikeout);
        }
    }
}

package com.codepilot1c.core.edt.dcs;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.XMLConstants;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;

/** Reads addressable appearance templates and their bindings without returning template contents. */
final class DcsLayoutProjection {
    private static final String SCHEMA = "http://v8.1c.ru/8.1/data-composition-system/schema";
    private static final String XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;

    private final List<DcsNodeItem> nodes = new ArrayList<>();
    private final Map<String, Integer> indexes = new HashMap<>();
    private final Set<String> templateNames = new HashSet<>();

    private DcsLayoutProjection() {
    }

    static List<DcsNodeItem> fromModel(DataCompositionSchema schema) {
        DcsLayoutProjection projection = new DcsLayoutProjection();
        for (var item : schema.getTemplates()) {
            var content = item.getTemplate();
            projection.template(item.getName(), content == null ? null : content.eClass().getName());
        }
        for (var item : schema.getFieldTemplates()) {
            projection.binding("field_template", item.getTemplate(),
                    item.getField() == null ? null : item.getField().getValue(), null, null);
        }
        schema.getGroupTemplates().forEach(item -> projection.group("group_template", item));
        schema.getGroupHeaderTemplates().forEach(item -> projection.group("group_header_template", item));
        for (var item : schema.getTotalFieldsTemplates()) {
            projection.binding("total_fields_template", item.getTemplate(), null,
                    group(item.getGroupName1(), fields(item.getGroupFields1()),
                            item.getTemplateType1() == null ? null : item.getTemplateType1().getLiteral()),
                    group(item.getGroupName2(), fields(item.getGroupFields2()),
                            item.getTemplateType2() == null ? null : item.getTemplateType2().getLiteral()));
        }
        return projection.nodes;
    }

    static List<DcsNodeItem> fromXml(Element root) {
        DcsLayoutProjection projection = new DcsLayoutProjection();
        List<Element> children = children(root, null);
        for (Element element : children) {
            if ("template".equals(element.getLocalName())) {
                Element content = children(element, "template").stream().findFirst().orElse(null);
                String type = content == null ? null : content.getAttributeNS(XSI, "type");
                projection.template(text(element, "name"), type == null ? null : type.substring(type.indexOf(':') + 1));
            }
        }
        for (Element element : children) {
            switch (element.getLocalName()) {
                case "fieldTemplate" -> projection.binding("field_template", text(element, "template"), text(element, "field"),
                        null, null);
                case "groupTemplate" -> projection.binding("group_template", text(element, "template"), null,
                        groupFromXml(element, ""), null);
                case "groupHeaderTemplate" -> projection.binding("group_header_template", text(element, "template"), null,
                        groupFromXml(element, ""), null);
                case "totalFieldsTemplate" -> projection.binding("total_fields_template", text(element, "template"), null,
                        groupFromXml(element, "1"), groupFromXml(element, "2"));
                default -> { }
            }
        }
        return projection.nodes;
    }

    private void template(String name, String type) {
        if (name != null) {
            templateNames.add(name);
        }
        nodes.add(new DcsNodeItem("template", name == null ? "" : name, "appearance template", null,
                new DcsNodeItem.Layout(next("template"), name, null, type, null, null, null)));
    }

    private void group(String kind, DataCompositionSchemaGroupTemplate item) {
        binding(kind, item.getTemplate(), null, group(item.getGroupName(), fields(item.getGroupFields()),
                item.getTemplateType() == null ? null : item.getTemplateType().getLiteral()), null);
    }

    private void binding(String kind, String templateName, String field, DcsNodeItem.Group group,
            DcsNodeItem.Group secondaryGroup) {
        String name = field == null ? (group == null ? null : group.name()) : field;
        if (name == null && group != null && !group.fields().isEmpty()) {
            name = String.join(", ", group.fields());
        }
        nodes.add(new DcsNodeItem(kind, name == null ? "" : name, "appearance template binding", null,
                new DcsNodeItem.Layout(next(kind), templateName, templateNames.contains(templateName), null,
                        field, group, secondaryGroup)));
    }

    private int next(String kind) {
        return indexes.merge(kind, 1, Integer::sum) - 1;
    }

    private static DcsNodeItem.Group groupFromXml(Element element, String suffix) {
        List<String> fields = children(element, "groupField" + suffix).stream().map(Element::getTextContent).toList();
        return group(text(element, "groupName" + suffix), fields, text(element, "templateType" + suffix));
    }

    private static DcsNodeItem.Group group(String name, List<String> fields, String type) {
        return new DcsNodeItem.Group(name == null || name.isBlank() ? null : name, fields, type);
    }

    private static List<String> fields(List<DataCompositionField> fields) {
        return fields.stream().map(DataCompositionField::getValue).toList();
    }

    private static String text(Element parent, String name) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && SCHEMA.equals(element.getNamespaceURI())
                    && name.equals(element.getLocalName())) {
                return element.getTextContent();
            }
        }
        return null;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && SCHEMA.equals(element.getNamespaceURI())
                    && (name == null || name.equals(element.getLocalName()))) {
                result.add(element);
            }
        }
        return result;
    }
}

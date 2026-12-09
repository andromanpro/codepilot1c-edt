package com.codepilot1c.core.edt.dcs;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.XMLConstants;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com._1c.g5.v8.dt.metadata.common.SpreadsheetDocumentCellLineType;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

/** Cell borders in conditional appearance of a saved platform DCS settings variant. */
public final class DcsBorderAppearance {
    private static final String SCHEMA = "http://v8.1c.ru/8.1/data-composition-system/schema";
    private static final String SETTINGS = "http://v8.1c.ru/8.1/data-composition-system/settings";
    private static final String CORE = "http://v8.1c.ru/8.1/data-composition-system/core";
    private static final String UI = "http://v8.1c.ru/8.1/data/ui";
    private static final String XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
    private static final String BORDER_RU = "СтильГраницы";
    private static final String BORDER_EN = "BorderStyle";
    private static final String CELL_LINE_ENUM = "SpreadsheetDocumentCellLineType";
    private static final Set<String> APPEARANCE_SUCCESSORS = Set.of(
            "outputParameters", "item", "additionalProperties", "itemsViewMode", "itemsUserSettingID",
            "itemsUserSettingPresentation", "viewMode", "userSettingID", "userSettingPresentation");

    private DcsBorderAppearance() {
    }

    public static Map<String, Object> normalizeMutation(String project, Map<String, Object> input) {
        Scope scope = scope(input);
        String revision = DcsRevision.parse(input.get(DcsRevision.ARGUMENT));
        if (revision == null) throw invalid("expected_revision is required for border appearance");

        Integer ruleIndex = index(input.get("rule_index"), "rule_index");
        Integer position = index(input.get("insert_position"), "insert_position");
        if (ruleIndex != null && position != null) {
            throw invalid("Use rule_index to edit an existing rule or insert_position to create one");
        }
        String parameter = input.get("border_parameter") == null
                ? BORDER_RU : required(input.get("border_parameter"), "border_parameter");
        if (!parameter.equals(BORDER_RU) && !parameter.equals(BORDER_EN)) {
            throw invalid("border_parameter must be СтильГраницы or BorderStyle");
        }
        Line line = input.get("border_line") == null ? null : line(input.get("border_line"));
        Map<String, Object> sides = new LinkedHashMap<>();
        if (input.get("border_sides") != null) {
            if (!(input.get("border_sides") instanceof Map<?, ?> map)) throw invalid("border_sides must be an object");
            for (var entry : map.entrySet()) {
                Side side = Side.byKey(entry.getKey());
                sides.put(side.key, line(entry.getValue()).payload());
            }
        }
        if (line == null && sides.isEmpty()) throw invalid("Supply border_line, border_sides or both");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("project", required(project, "project"));
        payload.put("owner_fqn", required(input.get("owner_fqn"), "owner_fqn"));
        payload.put("variant_name", scope.variant());
        payload.put("group_path", scope.groups());
        payload.put("border_parameter", parameter);
        payload.put(DcsRevision.ARGUMENT, revision);
        if (ruleIndex != null) payload.put("rule_index", ruleIndex);
        if (position != null) payload.put("insert_position", position);
        if (line != null) payload.put("border_line", line.payload());
        if (!sides.isEmpty()) payload.put("border_sides", sides);
        return payload;
    }

    static Map<String, Object> list(Document document, Map<String, Object> input, String revision) {
        Scope scope = scope(input);
        Element container = child(holder(document, scope), SETTINGS, "conditionalAppearance");
        List<Element> elements = container == null ? List.of() : children(container, SETTINGS, "item");
        Integer offset = index(input.get("offset"), "offset");
        Integer limit = index(input.get("limit"), "limit");
        if (limit != null && (limit == 0 || limit > 1000)) throw invalid("limit must be between 1 and 1000");
        int start = Math.min(offset == null ? 0 : offset, elements.size());
        int end = Math.min(start + (limit == null ? 100 : limit), elements.size());
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = start; i < end; i++) result.add(projectRule(elements.get(i), i));
        return Map.of("variant_name", scope.variant(), "group_path", scope.groups(), "revision", revision,
                "total", elements.size(), "offset", start, "has_more", end < elements.size(), "rules", result);
    }

    static Map<String, Object> upsert(Document document, Map<String, Object> input) {
        Scope scope = scope(input);
        Element settings = holder(document, scope);
        Integer requested = index(input.get("rule_index"), "rule_index");
        Integer position = index(input.get("insert_position"), "insert_position");
        Element container = child(settings, SETTINGS, "conditionalAppearance");
        List<Element> siblings = container == null ? List.of() : children(container, SETTINGS, "item");
        int ruleIndex = requested != null ? requested : position != null ? position : siblings.size();
        if (requested != null && ruleIndex >= siblings.size() || ruleIndex > siblings.size()) {
            throw invalid("Conditional appearance index is out of range for " + siblings.size() + " rules");
        }

        Element rule;
        if (requested == null) {
            if (container == null) {
                container = newElement(settings, SETTINGS, "dcsset:conditionalAppearance");
                insertBeforeSuccessor(settings, container, APPEARANCE_SUCCESSORS);
            }
            rule = newElement(container, SETTINGS, "dcsset:item");
            append(rule, SETTINGS, "dcsset:selection");
            append(rule, SETTINGS, "dcsset:filter");
            container.insertBefore(rule, ruleIndex == siblings.size() ? null : siblings.get(ruleIndex));
        } else {
            rule = siblings.get(ruleIndex);
        }

        Element appearance = child(rule, SETTINGS, "appearance");
        if (appearance == null) {
            appearance = newElement(rule, SETTINGS, "dcsset:appearance");
            insertBeforeFirstOther(rule, appearance, Set.of("use", "selection", "filter"));
        }
        Element border = findParameter(appearance, List.of(BORDER_EN, BORDER_RU));
        if (border == null) {
            border = parameter(appearance, (String) input.get("border_parameter"));
            setLine(border, new Line(0, "None", false, null));
        }
        if (input.get("border_line") != null) setLine(border, line(input.get("border_line")));
        if (input.get("border_sides") instanceof Map<?, ?> sides) {
            String parent = parameterName(border);
            boolean russian = BORDER_RU.equals(parent);
            for (var entry : sides.entrySet()) {
                Side side = Side.byKey(entry.getKey());
                Element value = findParameter(border, side.names());
                if (value == null) value = parameter(border, russian ? side.russianName() : side.englishName());
                setLine(value, line(entry.getValue()));
            }
        }
        return projectRule(rule, ruleIndex);
    }

    private static Map<String, Object> projectRule(Element rule, int index) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rule_index", index);
        Element filter = child(rule, SETTINGS, "filter");
        result.put("has_filter", filter != null && !children(filter, SETTINGS, "item").isEmpty());
        Element appearance = child(rule, SETTINGS, "appearance");
        if (appearance == null) return result;
        Element border = findParameter(appearance, List.of(BORDER_EN, BORDER_RU));
        if (border == null) return result;
        result.put("border_parameter", parameterName(border));
        Line line = readLine(border);
        if (line != null) result.put("border_line", line.payload());
        Map<String, Object> sides = new LinkedHashMap<>();
        for (Side side : Side.values()) {
            Element item = findParameter(border, side.names());
            Line sideLine = item == null ? null : readLine(item);
            if (sideLine != null) sides.put(side.key, sideLine.payload());
        }
        if (!sides.isEmpty()) result.put("border_sides", sides);
        return result;
    }

    private static Element holder(Document document, Scope scope) {
        Element root = document.getDocumentElement();
        if (!SCHEMA.equals(root.getNamespaceURI())) throw invalid("A saved platform DCS schema is required");
        List<Element> matches = children(root, SCHEMA, "settingsVariant").stream()
                .filter(variant -> scope.variant().equals(text(child(variant, SETTINGS, "name"))))
                .toList();
        if (matches.size() != 1) throw invalid("Expected one settings variant named " + scope.variant());
        Element current = child(matches.get(0), SETTINGS, "settings");
        if (current == null) throw invalid("Settings are missing from variant " + scope.variant());
        for (int index : scope.groups()) {
            List<Element> items = children(current, SETTINGS, "item");
            if (index >= items.size()) throw invalid("group_path index " + index + " is out of range");
            current = items.get(index);
            if (!hasType(current, SETTINGS, "StructureItemGroup")) {
                throw invalid("group_path must resolve to a structure grouping");
            }
        }
        return current;
    }

    private record Scope(String variant, List<Integer> groups) {
    }

    private static Scope scope(Map<String, Object> input) {
        List<Integer> groups = new ArrayList<>();
        if (input.get("group_path") != null) {
            if (!(input.get("group_path") instanceof List<?> values)) throw invalid("group_path must be an array");
            for (Object value : values) {
                Integer index = index(value, "group_path");
                if (index == null) throw invalid("group_path requires non-negative integer positions");
                groups.add(index);
            }
        }
        return new Scope(required(input.get("variant_name"), "variant_name"), groups);
    }

    private record Line(int width, String style, boolean gap, Boolean use) {
        private Map<String, Object> payload() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("width", width);
            result.put("style", style);
            result.put("gap", gap);
            if (use != null) result.put("use", use);
            return result;
        }
    }

    private static Line line(Object input) {
        if (!(input instanceof Map<?, ?> values) || !Set.of("width", "style", "gap", "use").containsAll(values.keySet())) {
            throw invalid("A line requires width and style, with optional gap and use");
        }
        Integer width = index(values.get("width"), "line.width");
        String style = required(values.get("style"), "line.style");
        if (width == null || SpreadsheetDocumentCellLineType.get(style) == null) {
            throw invalid("Use a non-negative line width and a SpreadsheetDocumentCellLineType literal, such as Solid");
        }
        Boolean gap = booleanValue(values.get("gap"), "line.gap");
        return new Line(width, style, Boolean.TRUE.equals(gap), booleanValue(values.get("use"), "line.use"));
    }

    private static Line readLine(Element parameter) {
        Element value = child(parameter, CORE, "value");
        if (value == null) return null;
        Element style = child(value, UI, "style");
        if (!hasType(value, UI, "Line") || style == null || !hasType(style, UI, CELL_LINE_ENUM)) {
            throw invalid("Existing border value has an unsupported line or style type");
        }
        try {
            int width = Integer.parseInt(value.getAttribute("width"));
            Element use = child(parameter, CORE, "use");
            return new Line(width, style.getTextContent(), Boolean.parseBoolean(value.getAttribute("gap")),
                    use == null ? null : Boolean.parseBoolean(use.getTextContent()));
        } catch (NumberFormatException error) {
            throw invalid("Existing border width is not an integer");
        }
    }

    private static void setLine(Element parameter, Line line) {
        readLine(parameter);
        Element previous = child(parameter, CORE, "value");
        Element value = newElement(parameter, CORE, "dcscor:value");
        value.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:v8ui", UI);
        value.setAttributeNS(XSI, "xsi:type", "v8ui:Line");
        value.setAttribute("width", String.valueOf(line.width()));
        value.setAttribute("gap", String.valueOf(line.gap()));
        Element style = append(value, UI, "v8ui:style");
        style.setAttributeNS(XSI, "xsi:type", "v8ui:" + CELL_LINE_ENUM);
        style.setTextContent(line.style());
        if (previous == null) {
            insertBeforeFirstOther(parameter, value, Set.of("use", "parameter"));
        } else {
            parameter.replaceChild(value, previous);
        }
        if (line.use() != null) {
            Element use = child(parameter, CORE, "use");
            if (Boolean.TRUE.equals(line.use())) {
                if (use != null) parameter.removeChild(use);
            } else {
                if (use == null) {
                    use = newElement(parameter, CORE, "dcscor:use");
                    parameter.insertBefore(use, parameter.getFirstChild());
                }
                use.setTextContent("false");
            }
        }
    }

    private static Element parameter(Element parent, String name) {
        Element item = append(parent, CORE, "dcscor:item");
        item.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:dcsset", SETTINGS);
        item.setAttributeNS(XSI, "xsi:type", "dcsset:SettingsParameterValue");
        append(item, CORE, "dcscor:parameter").setTextContent(name);
        return item;
    }

    private enum Side {
        LEFT("left", "Left", "Слева"), RIGHT("right", "Right", "Справа"),
        TOP("top", "Top", "Сверху"), BOTTOM("bottom", "Bottom", "Снизу");

        private final String key;
        private final String english;
        private final String russian;

        Side(String key, String english, String russian) {
            this.key = key;
            this.english = english;
            this.russian = russian;
        }

        private static Side byKey(Object key) {
            for (Side side : values()) if (side.key.equals(key)) return side;
            throw invalid("border_sides keys are left, right, top, bottom");
        }

        private String englishName() { return BORDER_EN + "." + english; }
        private String russianName() { return BORDER_RU + "." + russian; }
        private List<String> names() { return List.of(englishName(), russianName()); }
    }

    private static Element findParameter(Element parent, List<String> names) {
        List<Element> matches = children(parent, CORE, "item").stream()
                .filter(item -> names.contains(parameterName(item))).toList();
        if (matches.size() > 1) throw invalid("Ambiguous duplicate border parameter " + names);
        return matches.isEmpty() ? null : matches.get(0);
    }

    private static String parameterName(Element parameter) {
        return text(child(parameter, CORE, "parameter"));
    }

    private static Element child(Element parent, String namespace, String name) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && namespace.equals(element.getNamespaceURI())
                    && name.equals(element.getLocalName())) return element;
        }
        return null;
    }

    private static List<Element> children(Element parent, String namespace, String name) {
        List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && namespace.equals(element.getNamespaceURI())
                    && name.equals(element.getLocalName())) result.add(element);
        }
        return result;
    }

    private static boolean hasType(Element element, String namespace, String name) {
        String qualified = element.getAttributeNS(XSI, "type");
        int separator = qualified.indexOf(':');
        String prefix = separator < 0 ? null : qualified.substring(0, separator);
        return name.equals(qualified.substring(separator + 1)) && namespace.equals(element.lookupNamespaceURI(prefix));
    }

    private static Element append(Element parent, String namespace, String name) {
        return (Element) parent.appendChild(newElement(parent, namespace, name));
    }

    private static Element newElement(Element parent, String namespace, String name) {
        return parent.getOwnerDocument().createElementNS(namespace, name);
    }

    private static void insertBeforeSuccessor(Element parent, Element item, Set<String> names) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && SETTINGS.equals(element.getNamespaceURI())
                    && names.contains(element.getLocalName())) {
                parent.insertBefore(item, node);
                return;
            }
        }
        parent.appendChild(item);
    }

    private static void insertBeforeFirstOther(Element parent, Element item, Set<String> predecessors) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && !predecessors.contains(element.getLocalName())) {
                parent.insertBefore(item, node);
                return;
            }
        }
        parent.appendChild(item);
    }

    private static String text(Element element) {
        return element == null ? "" : element.getTextContent();
    }

    private static String required(Object value, String name) {
        if (value instanceof String text && !text.isBlank()) return text.strip();
        throw invalid(name + " is required");
    }

    private static Boolean booleanValue(Object value, String name) {
        if (value == null || value instanceof Boolean) return (Boolean) value;
        throw invalid(name + " must be boolean");
    }

    private static Integer index(Object value, String name) {
        if (value == null) return null;
        if (value instanceof Number number) {
            try {
                int index = new BigDecimal(number.toString()).intValueExact();
                if (index >= 0) return index;
            } catch (NumberFormatException | ArithmeticException ignored) {
                // Invalid, fractional or overflowing input is refused.
            }
        }
        throw invalid(name + " must be a non-negative integer");
    }

    private static MetadataOperationException invalid(String message) {
        return new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE, message, false);
    }
}

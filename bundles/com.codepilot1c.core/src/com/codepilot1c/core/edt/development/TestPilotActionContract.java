// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The public TestPilot adapter exposes only these semantic actions. */
public final class TestPilotActionContract {
    private record Action(Set<String> required, Set<String> optional) { }

    private static final Set<String> COMMON = Set.of(
            "action", "expected_window", "expected_form", "expect", "wait_timeout_ms");
    private static final Map<String, Action> ACTIONS = Map.ofEntries(
            Map.entry("open", new Action(Set.of("expect"), Set.of("navigation_link", "navigation_from", "denial_message_prefix"))),
            Map.entry("close", new Action(Set.of("expect"), Set.of())),
            Map.entry("input", new Action(Set.of("element", "value", "expect"), Set.of())),
            Map.entry("select_value", new Action(Set.of("element", "expect"),
                    Set.of("value", "match", "data_type", "choice_table", "max_rows"))),
            Map.entry("activate", new Action(Set.of("element", "expect"), Set.of())),
            Map.entry("command", new Action(Set.of("element", "expect"), Set.of("save_navigation_as"))),
            Map.entry("wait", new Action(Set.of("expect"), Set.of())),
            Map.entry("table_add", new Action(Set.of("table", "cells", "expect"), Set.of())),
            Map.entry("table_read", new Action(Set.of("table", "columns"),
                    Set.of("max_rows", "expect_count", "expect_rows"))),
            Map.entry("table_select", new Action(Set.of("table", "match", "expect"), Set.of("max_rows", "expect_count"))),
            Map.entry("sheet_assert", new Action(Set.of("element", "areas"), Set.of("fits"))),
            Map.entry("capture", new Action(Set.of("capture_name"), Set.of())));

    private static final JsonObject PROPERTIES = JsonParser.parseString("""
        {"action":{"type":"string"},
         "expected_window":{"type":"string","maxLength":1024},
         "expected_form":{"type":"string","minLength":1,"maxLength":512},
         "element":{"type":"string","minLength":1,"maxLength":128},
         "table":{"type":"string","minLength":1,"maxLength":128},
         "value":{"type":"string","maxLength":4096},
         "match":{"type":"object","minProperties":1,"maxProperties":8,
                  "propertyNames":{"minLength":1,"maxLength":128},
                  "additionalProperties":{"type":"string","maxLength":4096}},
         "data_type":{"type":"string","minLength":1,"maxLength":128},
         "choice_table":{"type":"string","minLength":1,"maxLength":128},
         "navigation_link":{"type":"string","maxLength":2048,"pattern":"^e1cib/(list|app|data)/[^\\\\s\\\\u0000-\\\\u001f]+$"},
         "navigation_from":{"type":"string","pattern":"^[A-Za-z][A-Za-z0-9_]{0,31}$"},
         "denial_message_prefix":{"type":"string","minLength":1,"maxLength":512},
         "save_navigation_as":{"type":"string","pattern":"^[A-Za-z][A-Za-z0-9_]{0,31}$"},
         "capture_name":{"type":"string","pattern":"^[A-Za-z][A-Za-z0-9_]{0,31}$"},
         "cells":{"type":"object","minProperties":1,"maxProperties":8,
                  "propertyNames":{"minLength":1,"maxLength":128},"additionalProperties":{"type":"string","maxLength":4096}},
         "columns":{"type":"array","minItems":1,"maxItems":8,"uniqueItems":true,
                    "items":{"type":"string","minLength":1,"maxLength":128}},
         "max_rows":{"type":"integer","minimum":1,"maximum":5000},
         "expect_count":{"type":"integer","minimum":0,"maximum":1000},
         "expect_rows":{"type":"array","maxItems":50,"items":{"type":"object","minProperties":1,"maxProperties":8,"additionalProperties":{"type":"string","maxLength":4096}}},
         "areas":{"type":"object","minProperties":1,"maxProperties":32,
                  "propertyNames":{"pattern":"^R[1-9][0-9]{0,5}C[1-9][0-9]{0,4}$"},"additionalProperties":{"type":"string","maxLength":4096}},
         "fits":{"type":"array","maxItems":32,"uniqueItems":true,"items":{"type":"string","pattern":"^R[1-9][0-9]{0,5}C[1-9][0-9]{0,4}$"}},
         "wait_timeout_ms":{"type":"integer","minimum":0,"maximum":300000},
         "expect":{"type":"object","additionalProperties":false,"minProperties":1,
             "properties":{"window":{"type":"string","maxLength":1024},"form":{"type":"string","minLength":1,"maxLength":512},
                 "fields":{"type":"object","minProperties":1,"maxProperties":16,"propertyNames":{"minLength":1,"maxLength":128},"additionalProperties":{"type":"string","maxLength":4096}},
                 "elements":{"type":"object","minProperties":1,"maxProperties":16,"propertyNames":{"minLength":1,"maxLength":128},
                     "additionalProperties":{"type":"object","additionalProperties":false,"minProperties":1,
                         "properties":{"visible":{"type":"boolean"},"enabled":{"type":"boolean"},"readonly":{"type":"boolean"}}}}}}
        }
        """).getAsJsonObject();

    private TestPilotActionContract() { }

    public static String driver(Map<String, Object> request) {
        Object value = request.getOrDefault("driver", "direct");
        if (!(value instanceof String) || !Set.of("direct", "testpilot").contains(value)) {
            throw new IllegalArgumentException("driver must be direct or testpilot");
        }
        return (String) value;
    }

    public static JsonObject stepsSchema() {
        JsonObject items = new JsonObject();
        items.addProperty("type", "object");
        items.addProperty("additionalProperties", false);
        JsonObject properties = PROPERTIES.deepCopy();
        JsonArray names = new JsonArray();
        ACTIONS.keySet().stream().sorted().forEach(names::add);
        properties.getAsJsonObject("action").add("enum", names);
        items.add("properties", properties);
        items.add("required", JsonParser.parseString("[\"action\"]"));
        JsonArray conditions = new JsonArray();
        conditions.add(JsonParser.parseString("{\"anyOf\":[{\"required\":[\"expected_window\"]},{\"required\":[\"expected_form\"]}]}"));
        ACTIONS.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            Set<String> fields = new HashSet<>(COMMON);
            fields.addAll(entry.getValue().required());
            fields.addAll(entry.getValue().optional());
            JsonArray allowed = new JsonArray();
            fields.stream().sorted().forEach(allowed::add);
            JsonObject propertyNames = new JsonObject();
            propertyNames.add("enum", allowed);
            JsonObject selected = new JsonObject();
            selected.add("propertyNames", propertyNames);
            JsonArray required = new JsonArray();
            entry.getValue().required().stream().sorted().forEach(required::add);
            selected.add("required", required);
            if (entry.getKey().equals("open")) {
                selected.add("oneOf", JsonParser.parseString("[{\"required\":[\"navigation_link\"]},{\"required\":[\"navigation_from\"]}]"));
            }
            if (entry.getKey().equals("select_value")) {
                selected.add("oneOf", JsonParser.parseString("[{\"required\":[\"value\"]},{\"required\":[\"match\"]}]"));
            } else if (Set.of("table_read", "table_select").contains(entry.getKey())) {
                selected.add("properties", JsonParser.parseString("{\"max_rows\":{\"maximum\":50}}"));
            }
            JsonObject condition = new JsonObject();
            JsonObject action = new JsonObject();
            action.addProperty("const", entry.getKey());
            JsonObject match = new JsonObject();
            match.add("action", action);
            JsonObject when = new JsonObject();
            when.add("properties", match);
            condition.add("if", when);
            condition.add("then", selected);
            conditions.add(condition);
        });
        items.add("allOf", conditions);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "array");
        schema.addProperty("minItems", 1);
        schema.addProperty("maxItems", 16);
        schema.add("items", items);
        return schema;
    }

    public static Set<String> actions() {
        return ACTIONS.keySet();
    }

    public static void validateBatch(Map<String, Object> request) {
        Set<String> fields = Set.of("driver", "action", "snapshot_id", "expected_window", "expected_form",
                "steps", "response_mode", "operation_timeout_s");
        if (!fields.containsAll(request.keySet()) || !"batch".equals(request.get("action"))) {
            throw new IllegalArgumentException("Unsupported TestPilot batch field");
        }
        text(request.get("snapshot_id"), "snapshot_id", 1, 256);
        identity(request);
        DirectClientTiming.validate(request);
        if (request.containsKey("response_mode") && !Set.of("full", "summary").contains(request.get("response_mode"))) {
            throw new IllegalArgumentException("Unknown response_mode");
        }
        if (!(request.get("steps") instanceof List<?> steps) || steps.isEmpty() || steps.size() > 16) {
            throw new IllegalArgumentException("TestPilot batch requires 1..16 explicit steps");
        }
        Set<String> captures = new HashSet<>();
        Set<String> links = new HashSet<>();
        for (Object value : steps) {
            Map<String, Object> step = object(value, "step");
            validateStep(step, DirectClientTiming.seconds(request));
            if (step.containsKey("capture_name") && !captures.add((String) step.get("capture_name"))) {
                throw new IllegalArgumentException("Duplicate capture_name");
            }
            if (step.containsKey("navigation_from") && !links.contains(step.get("navigation_from"))) {
                throw new IllegalArgumentException("navigation_from requires a previous saved document link");
            }
            if (step.containsKey("save_navigation_as") && !links.add((String) step.get("save_navigation_as"))) {
                throw new IllegalArgumentException("Duplicate saved document link");
            }
        }
    }

    public static void validateAction(Map<String, Object> request) {
        if ("batch".equals(request.get("action"))) {
            validateBatch(request);
            return;
        }
        text(request.get("snapshot_id"), "snapshot_id", 1, 256);
        DirectClientTiming.validate(request);
        if (request.containsKey("response_mode") && !Set.of("full", "summary").contains(request.get("response_mode"))) {
            throw new IllegalArgumentException("Unknown response_mode");
        }
        Map<String, Object> step = new LinkedHashMap<>(request);
        step.keySet().removeAll(Set.of("driver", "snapshot_id", "response_mode", "operation_timeout_s"));
        validateStep(step, DirectClientTiming.seconds(request));
        if (step.containsKey("navigation_from")) {
            throw new IllegalArgumentException("navigation_from belongs to its original batch");
        }
    }

    public static void validateStep(Map<String, Object> step, int seconds) {
        String actionName = text(step.get("action"), "action", 1, 32);
        Action action = ACTIONS.get(actionName);
        if (action == null) throw new IllegalArgumentException("Unsupported TestPilot action");
        Set<String> allowed = new HashSet<>(COMMON);
        allowed.addAll(action.required());
        allowed.addAll(action.optional());
        if (!allowed.containsAll(step.keySet()) || !step.keySet().containsAll(action.required())) {
            throw new IllegalArgumentException("TestPilot action fields differ from the contract");
        }
        identity(step);
        if (step.containsKey("wait_timeout_ms")) {
            DirectClientTiming.integer(step, "wait_timeout_ms", 0, 0, seconds * 1000);
        }
        for (String name : List.of("element", "table")) if (step.containsKey(name)) text(step.get(name), name, 1, 128);
        if (step.containsKey("value")) text(step.get("value"), "value", 0, 4096);
        if (actionName.equals("select_value")) {
            if (step.containsKey("value") == step.containsKey("match")) {
                throw new IllegalArgumentException("Choose value or exact match columns");
            }
            if (step.containsKey("value")) text(step.get("value"), "value", 1, 4096);
            if (step.containsKey("match")) textMap(step.get("match"), "match", 8);
            for (String name : List.of("data_type", "choice_table"))
                if (step.containsKey(name)) text(step.get(name), name, 1, 128);
        }
        if (actionName.equals("table_select")) {
            var match = textMap(step.get("match"), "match", 8);
            if (match.values().stream().map(String.class::cast).anyMatch(value -> value.contains("*") || value.contains("?")))
                throw new IllegalArgumentException("Table selection requires literal matching values");
        }
        for (String name : List.of("navigation_from", "save_navigation_as", "capture_name")) {
            if (step.containsKey(name) && !text(step.get(name), name, 1, 32).matches("[A-Za-z][A-Za-z0-9_]{0,31}")) {
                throw new IllegalArgumentException("Invalid " + name);
            }
        }
        if (actionName.equals("open")) {
            if (step.containsKey("navigation_link") == step.containsKey("navigation_from")) {
                throw new IllegalArgumentException("Choose navigation_link or navigation_from");
            }
            if (step.containsKey("navigation_link") && !text(step.get("navigation_link"), "navigation_link", 1, 2048)
                    .matches("e1cib/(list|app|data)/[^\\s\\x00-\\x1f]+")) {
                throw new IllegalArgumentException("Use an in-base navigation link");
            }
            if (step.containsKey("denial_message_prefix")) {
                text(step.get("denial_message_prefix"), "denial_message_prefix", 1, 512);
                if (!object(step.get("expect"), "expect").equals(Map.of("form", "ErrorWindow")))
                    throw new IllegalArgumentException("A denial requires the exact ErrorWindow expectation");
            }
        }
        if (step.containsKey("cells")) textMap(step.get("cells"), "cells", 8);
        if (step.containsKey("expect")) validateExpectation(step.get("expect"));
        if (actionName.equals("wait")) {
            Map<String, Object> expect = object(step.get("expect"), "expect");
            if (step.containsKey("expected_window") && expect.containsKey("window")
                    && !step.get("expected_window").equals(expect.get("window"))
                    || step.containsKey("expected_form") && expect.containsKey("form")
                    && !step.get("expected_form").equals(expect.get("form"))) {
                throw new IllegalArgumentException("Wait identity conditions conflict");
            }
        }
        if (step.containsKey("columns")) strings(step.get("columns"), "columns", 1, 8, 128);
        if (step.containsKey("max_rows")) DirectClientTiming.integer(step, "max_rows", 50, 1,
                actionName.equals("select_value") ? 5000 : 50);
        if (step.containsKey("expect_count")) DirectClientTiming.integer(step, "expect_count", 0, 0, 1000);
        if (step.containsKey("expect_rows")) {
            if (!(step.get("expect_rows") instanceof List<?> rows) || rows.size() > 50) {
                throw new IllegalArgumentException("expect_rows requires up to50 rows");
            }
            Set<?> columns = new HashSet<>((List<?>) step.get("columns"));
            for (Object row : rows) if (!textMap(row, "expect_rows", 8).keySet().equals(columns)) {
                throw new IllegalArgumentException("Expected row keys must match columns");
            }
        }
        if (step.containsKey("areas")) {
            Map<String, Object> areas = textMap(step.get("areas"), "areas", 32);
            if (areas.keySet().stream().anyMatch(name -> !name.matches("R[1-9][0-9]{0,5}C[1-9][0-9]{0,4}"))) {
                throw new IllegalArgumentException("Use exact single-cell areas");
            }
            if (step.containsKey("fits") && !areas.keySet().containsAll(strings(step.get("fits"), "fits", 0, 32, 32))) {
                throw new IllegalArgumentException("fits must name asserted areas");
            }
        }
    }

    public static boolean hasAssertion(Map<String, Object> step) {
        return step.containsKey("expect") || "sheet_assert".equals(step.get("action"))
                || step.containsKey("expect_count") || step.containsKey("expect_rows");
    }

    private static void identity(Map<String, Object> value) {
        if (!value.containsKey("expected_window") && !value.containsKey("expected_form")) {
            throw new IllegalArgumentException("Exact expected_window or expected_form required");
        }
        if (value.containsKey("expected_window")) text(value.get("expected_window"), "expected_window", 0, 1024);
        if (value.containsKey("expected_form")) text(value.get("expected_form"), "expected_form", 1, 512);
    }

    private static void validateExpectation(Object value) {
        Map<String, Object> expect = object(value, "expect");
        if (expect.isEmpty() || !Set.of("window", "form", "fields", "elements").containsAll(expect.keySet())) {
            throw new IllegalArgumentException("Unknown or empty TestPilot expectation");
        }
        if (expect.containsKey("window")) text(expect.get("window"), "window", 0, 1024);
        if (expect.containsKey("form")) text(expect.get("form"), "form", 1, 512);
        if (expect.containsKey("fields")) textMap(expect.get("fields"), "fields", 16);
        if (expect.containsKey("elements")) {
            Map<String, Object> elements = object(expect.get("elements"), "elements");
            if (elements.isEmpty() || elements.size() > 16) throw new IllegalArgumentException("Invalid element expectations");
            for (var entry : elements.entrySet()) {
                text(entry.getKey(), "element", 1, 128);
                Map<String, Object> flags = object(entry.getValue(), "element flags");
                if (flags.isEmpty() || !Set.of("visible", "enabled", "readonly").containsAll(flags.keySet())
                        || flags.values().stream().anyMatch(flag -> !(flag instanceof Boolean))) {
                    throw new IllegalArgumentException("Element expectations require boolean states");
                }
            }
        }
    }

    private static String text(Object value, String name, int minimum, int maximum) {
        if (!(value instanceof String text) || text.length() < minimum || text.length() > maximum) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        return text;
    }

    private static Map<String, Object> object(Object value, String name) {
        if (!(value instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(key -> !(key instanceof String))) {
            throw new IllegalArgumentException(name + " must be an object");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> result.put((String) key, item));
        return result;
    }

    private static Map<String, Object> textMap(Object value, String name, int maximum) {
        Map<String, Object> values = object(value, name);
        if (values.isEmpty() || values.size() > maximum) throw new IllegalArgumentException("Invalid " + name);
        values.forEach((key, item) -> { text(key, name + " key", 1, 128); text(item, name, 0, 4096); });
        return values;
    }

    private static List<String> strings(Object value, String name, int minimum, int maximum, int length) {
        if (!(value instanceof List<?> list) || list.size() < minimum || list.size() > maximum) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) result.add(text(item, name, 1, length));
        if (new HashSet<>(result).size() != result.size()) throw new IllegalArgumentException("Duplicate " + name);
        return result;
    }
}

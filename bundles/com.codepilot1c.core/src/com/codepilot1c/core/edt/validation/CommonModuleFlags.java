// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.validation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codepilot1c.core.edt.metadata.MetadataKind;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

/** Combinations in 1C standard 469, including ordinary application support. */
final class CommonModuleFlags {
    private static final String TYPE = "commonModuleType";
    private static final String SERVER = "server";
    private static final String MANAGED = "clientManagedApplication";
    private static final String ORDINARY = "clientOrdinaryApplication";
    private static final String EXTERNAL = "externalConnection";
    private static final String SERVER_CALL = "serverCall";
    private static final List<String> FLAGS = List.of(SERVER, MANAGED, ORDINARY, EXTERNAL, SERVER_CALL);
    private static final List<Preset> PRESETS = List.of(
            new Preset("server", Set.of(SERVER, ORDINARY, EXTERNAL)),
            new Preset("client", Set.of(MANAGED, ORDINARY)),
            new Preset("client_server", Set.of(SERVER, MANAGED, ORDINARY, EXTERNAL)),
            new Preset("server_call", Set.of(SERVER, SERVER_CALL)));

    private record Preset(String name, Set<String> enabled) {
        List<String> changes(Map<String, Object> values) {
            List<String> changes = new ArrayList<>();
            for (String flag : FLAGS) {
                boolean actual = Boolean.TRUE.equals(values.get(flag));
                boolean expected = enabled.contains(flag);
                if (actual != expected) {
                    changes.add(flag + "=" + expected);
                }
            }
            return changes;
        }
    }

    private CommonModuleFlags() { }

    static Map<String, Object> normalize(MetadataKind kind, Map<String, Object> properties) {
        if (properties == null || properties.isEmpty()) {
            return properties;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (var entry : properties.entrySet()) {
            String name = canonicalName(entry.getKey());
            if (values.containsKey(name) && kind == MetadataKind.COMMON_MODULE) {
                throw invalid("Duplicate common module property: " + name);
            }
            values.put(name, entry.getValue());
        }
        if (kind != MetadataKind.COMMON_MODULE) {
            if (values.containsKey(TYPE)) {
                throw invalid(TYPE + " applies only to CommonModule");
            }
            return properties;
        }
        if (!values.containsKey(TYPE)) {
            return values;
        }
        Object selected = values.remove(TYPE);
        Preset preset = PRESETS.stream().filter(item -> item.name().equals(selected)).findFirst()
                .orElseThrow(() -> invalid(TYPE + " must be server, client, client_server or server_call"));
        for (String flag : FLAGS) {
            boolean expected = preset.enabled().contains(flag);
            if (values.containsKey(flag) && !Boolean.valueOf(expected).equals(values.get(flag))) {
                throw invalid("Type " + preset.name() + " requires " + flag + "=" + expected);
            }
            values.put(flag, expected);
        }
        return values;
    }

    static List<String> check(Map<String, Object> values) {
        if (values == null || FLAGS.stream().noneMatch(values::containsKey)) {
            return List.of("Предупреждение std469. Укажите commonModuleType или флаги общего модуля.");
        }
        List<String> nonBoolean = FLAGS.stream().filter(values::containsKey)
                .filter(key -> !(values.get(key) instanceof Boolean)).toList();
        if (!nonBoolean.isEmpty()) {
            return List.of("Предупреждение std469. Для проверки передайте логические флаги: " + nonBoolean);
        }
        int minimum = FLAGS.size();
        List<String> alternatives = new ArrayList<>();
        for (Preset preset : PRESETS) {
            List<String> changes = preset.changes(values);
            if (changes.isEmpty()) {
                return List.of("std469. Флаги соответствуют типу " + preset.name());
            }
            if (changes.size() < minimum) {
                alternatives.clear();
                minimum = changes.size();
            }
            if (changes.size() == minimum) {
                alternatives.add(preset.name() + " (" + String.join(", ", changes) + ")");
            }
        }
        return List.of("Предупреждение std469. Для стандартного типа: " + String.join(" или ", alternatives));
    }

    private static String canonicalName(String key) {
        if (TYPE.equalsIgnoreCase(key)) {
            return TYPE;
        }
        return FLAGS.stream().filter(flag -> flag.equalsIgnoreCase(key)).findFirst().orElse(key);
    }

    private static MetadataOperationException invalid(String message) {
        return new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE, message, false);
    }
}

package com.codepilot1c.core.edt.forms;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import com.codepilot1c.core.edt.metadata.MetadataNameValidator;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

/** Parsed request to update an existing managed form command. */
public record FormCommandUpdate(String name, Integer id, Map<String, Object> properties) {

    public static boolean matches(String operation) {
        return switch (operation.replace("_", "").replace("-", "").replace(" ", "").toLowerCase(Locale.ROOT)) {
            case "setcommand", "setformcommand", "setcommandprops" -> true;
            default -> false;
        };
    }

    public static FormCommandUpdate parse(Map<String, Object> operation) {
        String name = null;
        for (String key : new String[] {"command_name", "item_name", "name"}) {
            Object value = get(operation, key);
            if (value instanceof String text && !text.isBlank()) {
                name = text.strip();
                break;
            }
        }
        Object rawId = get(operation, "command_id");
        Integer id = rawId == null ? null : parseId(rawId);
        if (name == null && id == null) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "set_command requires a command name or command_id", false);
        }

        Map<String, Object> properties = new LinkedHashMap<>();
        addProperties(properties, operation.get("properties"));
        addProperties(properties, operation.get("set"));
        if (properties.isEmpty()) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "set_command requires a non-empty 'set' or 'properties' map", false);
        }
        properties.forEach((key, value) -> {
            if ("action".equalsIgnoreCase(key)) {
                handlerName(value);
            }
        });
        return new FormCommandUpdate(name, id, properties);
    }

    public static String handlerName(Object value) {
        if (value instanceof String text && MetadataNameValidator.isValidName(text.strip())) {
            return text.strip();
        }
        throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_NAME,
                "set_command action must be a valid BSL handler name", false);
    }

    private static Object get(Map<String, Object> operation, String name) {
        for (var entry : operation.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Integer parseId(Object value) {
        try {
            return new BigDecimal(value.toString().strip()).intValueExact();
        } catch (NumberFormatException | ArithmeticException error) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "set_command command_id must be an integer", false);
        }
    }

    private static void addProperties(Map<String, Object> properties, Object value) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, property) -> {
                if (key instanceof String name && !name.isBlank()) {
                    properties.put(name, property);
                }
            });
        } else if (value != null) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "set_command properties must be an object", false);
        }
    }
}

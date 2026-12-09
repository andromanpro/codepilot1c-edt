/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.metadata;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.core.naming.ISymbolicNameService;
import com._1c.g5.v8.dt.form.model.FormChoiceListDesTimeValue;
import com._1c.g5.v8.dt.mcore.BooleanValue;
import com._1c.g5.v8.dt.mcore.DateValue;
import com._1c.g5.v8.dt.mcore.FixedArrayValue;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.NullValue;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.ReferenceValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.UndefinedValue;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.mcore.util.Date;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.wiring.ServiceAccess;

/** Converts fill values without coercing a JSON string to a different 1C type. */
public final class TypedMetadataValue {
    private static final McoreFactory VALUES = McoreFactory.eINSTANCE;
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss"); //$NON-NLS-1$

    private TypedMetadataValue() {
    }

    record ResolvedReference(EObject object, String typeName) {
    }

    static Value forFillValue(Object raw, TypeDescription type, Function<String, ResolvedReference> resolveReference) {
        return decode(raw, type, resolveReference, false);
    }

    static Value forChoiceParameter(Object raw, Function<String, ResolvedReference> resolveReference) {
        return decode(raw, null, resolveReference, true);
    }

    private static Value decode(Object raw, TypeDescription type,
            Function<String, ResolvedReference> resolveReference, boolean choiceParameter) {
        if (!(raw instanceof Map<?, ?> spec) || !(spec.get("kind") instanceof String kind)) { //$NON-NLS-1$
            throw invalid("Pass a typed object with a kind"); //$NON-NLS-1$
        }
        Set<String> expectedKeys = switch (kind) {
            case "undefined", "null" -> Set.of("kind"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "ref" -> Set.of("kind", "ref"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "fixedArray" -> Set.of("kind", "values"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "string", "number", "boolean", "date" -> Set.of("kind", "value"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            default -> throw invalid("Use string, number, boolean, date, undefined, null or ref"); //$NON-NLS-1$
        };
        if (!spec.keySet().equals(expectedKeys)) {
            throw invalid("Expected keys " + expectedKeys + " for " + kind); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if ("fixedArray".equals(kind)) { //$NON-NLS-1$
            if (!choiceParameter || !(spec.get("values") instanceof List<?> items)) { //$NON-NLS-1$
                throw invalid("Only choice parameters support fixedArray with a values list"); //$NON-NLS-1$
            }
            FixedArrayValue array = VALUES.createFixedArrayValue();
            for (Object item : items) {
                array.getValues().add(forChoiceParameter(item, resolveReference));
            }
            return array;
        }
        if ("undefined".equals(kind)) { //$NON-NLS-1$
            return VALUES.createUndefinedValue();
        }
        if ("ref".equals(kind)) { //$NON-NLS-1$
            String fqn = string(spec.get("ref")); //$NON-NLS-1$
            ResolvedReference resolved = resolveReference.apply(fqn);
            if (resolved == null || resolved.object().eIsProxy()) {
                throw invalid("Unresolved reference: " + fqn); //$NON-NLS-1$
            }
            if (!choiceParameter) {
                requireCompatible(type, resolved.typeName());
            }
            ReferenceValue value = VALUES.createReferenceValue();
            value.setValue(resolved.object());
            return value;
        }
        if (!choiceParameter) {
            requireCompatible(type, kind);
        }
        Object rawValue = spec.get("value"); //$NON-NLS-1$
        return switch (kind) {
            case "string" -> newString(rawValue); //$NON-NLS-1$
            case "number" -> newNumber(rawValue); //$NON-NLS-1$
            case "boolean" -> newBoolean(rawValue); //$NON-NLS-1$
            case "date" -> newDate(rawValue); //$NON-NLS-1$
            case "null" -> VALUES.createNullValue(); //$NON-NLS-1$
            default -> throw invalid("Unsupported value kind: " + kind); //$NON-NLS-1$
        };
    }

    private static void requireCompatible(TypeDescription type, String name) {
        if (type == null || name == null || McoreUtil.flatTypes(type).stream()
                .map(McoreUtil::getTypeName).noneMatch(name::equalsIgnoreCase)) {
            throw invalid("Value of type " + name + " is not permitted by the member type"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static String string(Object raw) {
        if (raw instanceof String value) {
            return value;
        }
        throw invalid("Expected a JSON string"); //$NON-NLS-1$
    }

    private static StringValue newString(Object raw) {
        StringValue value = VALUES.createStringValue();
        value.setValue(string(raw));
        return value;
    }

    private static NumberValue newNumber(Object raw) {
        if (!(raw instanceof Number) && !(raw instanceof String)) {
            throw invalid("Expected an exact decimal string or a JSON number"); //$NON-NLS-1$
        }
        try {
            NumberValue value = VALUES.createNumberValue();
            value.setValue(new BigDecimal(raw.toString()));
            return value;
        } catch (NumberFormatException invalidNumber) {
            throw invalid("Not a finite decimal"); //$NON-NLS-1$
        }
    }

    private static BooleanValue newBoolean(Object raw) {
        if (!(raw instanceof Boolean flag)) {
            throw invalid("Expected a JSON boolean"); //$NON-NLS-1$
        }
        BooleanValue value = VALUES.createBooleanValue();
        value.setValue(flag);
        return value;
    }

    private static DateValue newDate(Object raw) {
        String text = string(raw);
        try {
            LocalDateTime parsed = text.indexOf('T') < 0 ? LocalDate.parse(text).atStartOfDay()
                    : LocalDateTime.parse(text);
            if (parsed.getYear() < 1 || parsed.getYear() > 9999 || parsed.getNano() != 0) {
                throw invalid("Use an ISO local date or local date and time with whole seconds"); //$NON-NLS-1$
            }
            DateValue value = VALUES.createDateValue();
            value.setValue(new Date(parsed.getYear(), parsed.getMonthValue(), parsed.getDayOfMonth(),
                    parsed.getHour(), parsed.getMinute(), parsed.getSecond()));
            return value;
        } catch (DateTimeParseException invalidDate) {
            throw invalid("Use an ISO local date or local date and time with whole seconds"); //$NON-NLS-1$
        }
    }

    /** Returns the accepted write format where EDT exposes a usable stored value. */
    public static Map<String, Object> describe(Value stored) {
        while (stored instanceof FormChoiceListDesTimeValue wrapper) {
            stored = wrapper.getValue();
        }
        if (stored instanceof FixedArrayValue array) {
            return Map.of("kind", "fixedArray", "values", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    array.getValues().stream().map(TypedMetadataValue::describe).toList());
        }
        if (stored instanceof StringValue value) {
            return scalar("string", value.getValue() == null ? "" : value.getValue()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (stored instanceof NumberValue value && value.getValue() != null) {
            return scalar("number", value.getValue().toString()); //$NON-NLS-1$
        }
        if (stored instanceof BooleanValue value) {
            return scalar("boolean", value.isValue()); //$NON-NLS-1$
        }
        if (stored instanceof DateValue value && value.getValue() != null) {
            Date date = value.getValue();
            return scalar("date", LocalDateTime.of(date.getYear(), date.getMonth(), date.getDay(), //$NON-NLS-1$
                    date.getHour(), date.getMinute(), date.getSecond()).format(DATE_TIME));
        }
        if (stored instanceof UndefinedValue) {
            return Map.of("kind", "undefined"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (stored instanceof NullValue) {
            return Map.of("kind", "null"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (stored instanceof ReferenceValue value && value.getValue() != null && !value.getValue().eIsProxy()) {
            try {
                ISymbolicNameService names = ServiceAccess.get(ISymbolicNameService.class);
                if (names != null) {
                    String address = names.generateSymbolicName(
                            value.getValue(), value, McorePackage.Literals.REFERENCE_VALUE__VALUE);
                    if (address != null && !address.isBlank()) {
                        return Map.of("kind", "ref", "ref", address); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    }
                }
            } catch (RuntimeException unavailable) {
                // The ordinary metadata tree is still available while reference names are unindexed.
            }
        }
        return Map.of();
    }

    private static Map<String, Object> scalar(String kind, Object value) {
        return Map.of("kind", kind, "value", value); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static MetadataOperationException invalid(String message) {
        return new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE, message, false);
    }
}

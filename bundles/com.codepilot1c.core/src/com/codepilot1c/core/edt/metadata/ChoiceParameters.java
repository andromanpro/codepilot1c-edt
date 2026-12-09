/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.core.naming.ISymbolicNameService;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.DataPath;
import com._1c.g5.v8.dt.form.model.FormChoiceParameterLink;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.md.FieldsSourceUtil;
import com._1c.g5.v8.dt.mcore.DerivedField;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.FixedArrayValue;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.metadata.common.ChoiceParameter;
import com._1c.g5.v8.dt.metadata.common.ChoiceParameterLink;
import com._1c.g5.v8.dt.metadata.common.CommonFactory;
import com._1c.g5.v8.dt.metadata.common.CommonPackage;
import com._1c.g5.v8.dt.metadata.common.LinkedValueChangeMode;
import com._1c.g5.wiring.ServiceAccess;

/** Parses explicit replacement lists for native metadata and form choice properties. */
public final class ChoiceParameters {
    private ChoiceParameters() {
    }

    static List<ChoiceParameter> parameters(Object raw,
            Function<String, TypedMetadataValue.ResolvedReference> resolver, boolean form) {
        List<ChoiceParameter> result = new ArrayList<>();
        for (Object item : list(raw, "choiceParameters")) { //$NON-NLS-1$
            Map<?, ?> patch = entry(item, "name", "value"); //$NON-NLS-1$ //$NON-NLS-2$
            ChoiceParameter parameter = CommonFactory.eINSTANCE.createChoiceParameter();
            parameter.setName(text(patch, "name")); //$NON-NLS-1$
            Value value = TypedMetadataValue.forChoiceParameter(patch.get("value"), resolver); //$NON-NLS-1$
            parameter.setValue(form ? wrapFormValue(value) : value);
            result.add(parameter);
        }
        return result;
    }

    static List<ChoiceParameterLink> metadataLinks(EObject member, Object raw) {
        List<ChoiceParameterLink> result = new ArrayList<>();
        List<?> patches = list(raw, "choiceParameterLinks"); //$NON-NLS-1$
        if (patches.isEmpty()) {
            return result;
        }
        var fields = FieldsSourceUtil.INSTANCE.getAllFieldsOf(member);
        for (Object item : patches) {
            Map<?, ?> patch = entry(item, "name", "field", "changeMode"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String address = text(patch, "field"); //$NON-NLS-1$
            Field field = fields.stream()
                    .filter(candidate -> !(candidate instanceof DerivedField derived) || derived.getSource() != member)
                    .filter(candidate -> address.equalsIgnoreCase(fieldAddress(candidate, member))).findFirst()
                    .orElseThrow(() -> invalid("Field not available for choice links: " + address)); //$NON-NLS-1$
            URI uri = EcoreUtil.getURI(field);
            if (uri == null || uri.isRelative()) {
                throw invalid("EDT did not provide a persistent identity for " + address); //$NON-NLS-1$
            }
            Field proxy = McoreFactory.eINSTANCE.createField();
            ((InternalEObject) proxy).eSetProxyURI(uri);
            ChoiceParameterLink link = CommonFactory.eINSTANCE.createChoiceParameterLink();
            link.setName(text(patch, "name")); //$NON-NLS-1$
            link.setField(proxy);
            link.setChangeMode(mode(patch));
            result.add(link);
        }
        return result;
    }

    static List<FormChoiceParameterLink> formLinks(Object raw, Function<DataPath, AbstractDataPath> resolvePath) {
        List<FormChoiceParameterLink> result = new ArrayList<>();
        for (Object item : list(raw, "choiceParameterLinks")) { //$NON-NLS-1$
            Map<?, ?> patch = entry(item, "name", "dataPath", "changeMode"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String requested = text(patch, "dataPath"); //$NON-NLS-1$
            DataPath path = FormFactory.eINSTANCE.createDataPath();
            path.getSegments().addAll(Arrays.asList(requested.split("\\.", -1))); //$NON-NLS-1$
            AbstractDataPath canonical = path.getSegments().stream().anyMatch(String::isBlank) ? null : resolvePath.apply(path);
            if (canonical == null || canonical.getSegments().size() != path.getSegments().size()) {
                throw invalid("Form DataPath does not resolve: " + requested); //$NON-NLS-1$
            }
            FormChoiceParameterLink link = FormFactory.eINSTANCE.createFormChoiceParameterLink();
            link.setName(text(patch, "name")); //$NON-NLS-1$
            link.setDatapath(EcoreUtil.copy(canonical));
            link.setChangeMode(mode(patch));
            result.add(link);
        }
        return result;
    }

    public static List<Map<String, Object>> describe(List<?> list) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof ChoiceParameter parameter) {
                result.add(Map.of("name", parameter.getName(), "value", TypedMetadataValue.describe(parameter.getValue()))); //$NON-NLS-1$ //$NON-NLS-2$
            } else if (item instanceof ChoiceParameterLink link) {
                String address = fieldAddress(link.getField(), link);
                result.add(Map.of("name", link.getName(), "field", address, "changeMode", link.getChangeMode().getName())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            } else if (item instanceof FormChoiceParameterLink link) {
                String path = link.getDatapath() == null ? "" : String.join(".", link.getDatapath().getSegments()); //$NON-NLS-1$ //$NON-NLS-2$
                result.add(Map.of("name", link.getName(), "dataPath", path, "changeMode", link.getChangeMode().getName())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        return result;
    }

    private static String fieldAddress(Field field, EObject context) {
        if (field == null) {
            return ""; //$NON-NLS-1$
        }
        ISymbolicNameService names = ServiceAccess.get(ISymbolicNameService.class);
        String address = names == null ? null
                : names.generateSymbolicName(field, context, CommonPackage.Literals.CHOICE_PARAMETER_LINK__FIELD);
        return address == null ? "" : address; //$NON-NLS-1$
    }

    private static Value wrapFormValue(Value value) {
        if (value instanceof FixedArrayValue array) {
            List<Value> elements = new ArrayList<>(array.getValues());
            array.getValues().clear();
            elements.stream().map(ChoiceParameters::wrapFormValue).forEach(array.getValues()::add);
        }
        var wrapper = FormFactory.eINSTANCE.createFormChoiceListDesTimeValue();
        wrapper.setValue(value);
        return wrapper;
    }

    private static LinkedValueChangeMode mode(Map<?, ?> patch) {
        String value = text(patch, "changeMode"); //$NON-NLS-1$
        LinkedValueChangeMode mode = LinkedValueChangeMode.get(value);
        if (mode == null) {
            throw invalid("Use Clear or DontChange for changeMode"); //$NON-NLS-1$
        }
        return mode;
    }

    private static List<?> list(Object raw, String property) {
        if (raw instanceof List<?> items) {
            return items;
        }
        throw invalid("Expected a list for " + property); //$NON-NLS-1$
    }

    private static Map<?, ?> entry(Object item, String... keys) {
        if (item instanceof Map<?, ?> patch && patch.keySet().equals(Set.of(keys))) {
            return patch;
        }
        throw invalid("Expected an entry with " + String.join(", ", keys)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String text(Map<?, ?> patch, String field) {
        if (patch.get(field) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw invalid("Expected a non-empty string for " + field); //$NON-NLS-1$
    }

    private static MetadataOperationException invalid(String message) {
        return new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE, message, false);
    }
}

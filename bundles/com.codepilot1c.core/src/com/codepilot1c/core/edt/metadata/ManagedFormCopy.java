// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.Form;
import com.codepilot1c.core.edt.infobase.InfobasePaths;
import com.google.gson.Gson;

/** Plans which references must change when a managed form is copied to another owner. */
final class ManagedFormCopy {
    private ManagedFormCopy() { }

    record Finding(String property, String reference) { }

    record Plan(Map<EObject, EObject> replacements, List<Finding> unresolved, int remappedReferences) { }

    static Plan plan(EObject form, EObject sourceOwner, EObject targetOwner) {
        var replacements = new IdentityHashMap<EObject, EObject>();
        if (sourceOwner == targetOwner) return new Plan(replacements, List.of(), 0);

        EObject sourceTypes = scalarReference(sourceOwner, "producedTypes");
        if (sourceOwner.eClass() == targetOwner.eClass()) {
            replacements.put(sourceOwner, targetOwner);
            var targets = new HashMap<String, EObject>();
            var collisions = new java.util.HashSet<String>();
            targetOwner.eAllContents().forEachRemaining(object -> {
                String path = ownedPath(targetOwner, object);
                if (path != null && targets.putIfAbsent(path, object) != null) collisions.add(path);
            });
            sourceOwner.eAllContents().forEachRemaining(object -> {
                String path = ownedPath(sourceOwner, object);
                EObject counterpart = collisions.contains(path) ? null : targets.get(path);
                if (counterpart != null && counterpart.eClass() == object.eClass()) replacements.put(object, counterpart);
            });
            var matchedOwners = new IdentityHashMap<>(replacements);
            matchedOwners.forEach((source, target) -> matchProducedTypes(source, target, replacements));
        }

        var unresolved = new ArrayList<Finding>();
        int remapped = 0;
        var formObjects = new ArrayList<EObject>();
        EObject sourceMetadata = scalarReference(form, "mdForm");
        List<String> ownerAttributes = form instanceof Form managed ? managed.getAttributes().stream()
                .filter(attribute -> attribute.getValueType() != null && attribute.getValueType().getTypes().stream()
                        .anyMatch(type -> partOf(sourceTypes, type) || replacements.containsKey(type)))
                .map(attribute -> attribute.getName()).toList() : List.of();
        formObjects.add(form);
        form.eAllContents().forEachRemaining(formObjects::add);
        for (EObject object : formObjects) {
            if (isDataPathResolution(object.eContainmentFeature())) continue;
            if (object instanceof AbstractDataPath path && !ownerAttributes.isEmpty()) {
                checkOwnerPath(path, ownerAttributes, sourceOwner, replacements, unresolved);
            }
            var mainTable = object.eClass().getEStructuralFeature("mainTable");
            if ("DynamicListExtInfo".equals(object.eClass().getName()) && mainTable != null && object.eIsSet(mainTable)) {
                unresolved.add(new Finding(display(object) + ".mainTable", "Dynamic list needs a target table and query"));
            }
            for (EReference reference : object.eClass().getEAllReferences()) {
                if (reference.isContainment() || reference.isContainer() || !copyReference(reference)
                        || !object.eIsSet(reference)) continue;
                Object value = object.eGet(reference);
                for (Object element : value instanceof List<?> list ? list : value == null ? List.of() : List.of(value)) {
                    if (!(element instanceof EObject target) || partOf(form, target)) continue;
                    if (replacements.containsKey(target)) {
                        remapped++;
                    } else if (target != sourceMetadata && (target.eIsProxy()
                            || partOf(sourceOwner, target) || partOf(sourceTypes, target))) {
                        unresolved.add(new Finding(display(object) + "." + reference.getName(), display(target)));
                    }
                }
            }
        }
        return new Plan(replacements, List.copyOf(unresolved), remapped);
    }

    static EObject copy(EObject source, Plan plan) {
        if (!plan.unresolved().isEmpty()) throw new IllegalArgumentException("Form copy contains unresolved references");
        var copier = new EcoreUtil.Copier(false, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void copyReference(EReference reference, EObject original, EObject destination) {
                if (ManagedFormCopy.copyReference(reference)) super.copyReference(reference, original, destination);
            }

            @Override
            protected void copyContainment(EReference reference, EObject original, EObject destination) {
                if (!isDataPathResolution(reference)) super.copyContainment(reference, original, destination);
            }

            @Override
            public EObject get(Object original) {
                EObject local = super.get(original);
                return local != null ? local : plan.replacements().get(original);
            }
        };
        EObject result = copier.copy(source);
        copier.copyReferences();
        return result;
    }

    static String formRevision(EObject form) {
        var objects = new ArrayList<EObject>();
        objects.add(form);
        form.eAllContents().forEachRemaining(objects::add);
        var order = new IdentityHashMap<EObject, Integer>();
        for (int i = 0; i < objects.size(); i++) order.put(objects.get(i), i);
        var fields = new ArrayList<Object>();
        for (EObject object : objects) {
            fields.add(object.eClass().getName());
            for (var feature : object.eClass().getEAllStructuralFeatures()) {
                if (feature.isDerived() || feature.isTransient() || feature.isVolatile()
                        || feature instanceof EReference reference && (reference.isContainer() || !copyReference(reference))
                        || !object.eIsSet(feature)) continue;
                Object value = object.eGet(feature, false);
                List<?> members = value instanceof List<?> list ? list : value == null ? List.of() : List.of(value);
                fields.add(feature.getName());
                if (feature instanceof EAttribute attribute) {
                    var type = attribute.getEAttributeType();
                    fields.add(members.stream().map(member -> type.getEPackage().getEFactoryInstance()
                            .convertToString(type, member)).toList());
                } else {
                    fields.add(members.stream().map(member -> {
                        if (!(member instanceof EObject target)) return String.valueOf(member);
                        Integer position = order.get(target);
                        if (position != null) return "form:" + position;
                        if (!target.eIsProxy() && target instanceof IBmObject bm && bm.bmGetEngine() != null
                                && bm.bmIsTop() && bm.bmGetFqn() != null) {
                            return bm.bmGetFqn();
                        }
                        return display(target) + ":" + EcoreUtil.getURI(target);
                    }).toList());
                }
            }
        }
        return InfobasePaths.hash(new Gson().toJson(fields));
    }

    static String hash(byte[] data) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static boolean copyReference(EReference reference) {
        return reference.isChangeable() && !reference.isDerived() && !reference.isTransient() && !reference.isVolatile()
                && !isDataPathResolution(reference)
                && !"mdForm".equals(reference.getName()) && !"module".equals(reference.getName());
    }

    private static boolean isDataPathResolution(EReference feature) {
        // The serialized data path is its segments. EDT rebuilds the resolved objects in the target model.
        return feature != null && "objects".equals(feature.getName())
                && "AbstractDataPath".equals(feature.getEContainingClass().getName());
    }

    private static void matchProducedTypes(EObject source, EObject target, Map<EObject, EObject> replacements) {
        EObject sourceTypes = scalarReference(source, "producedTypes");
        EObject targetTypes = scalarReference(target, "producedTypes");
        if (sourceTypes == null || targetTypes == null || sourceTypes.eClass() != targetTypes.eClass()) return;
        replacements.put(sourceTypes, targetTypes);
        for (EReference feature : sourceTypes.eClass().getEAllReferences()) {
            EObject sourceType = scalarReference(sourceTypes, feature.getName());
            EObject targetType = scalarReference(targetTypes, feature.getName());
            if (sourceType == null || targetType == null || sourceType.eClass() != targetType.eClass()) continue;
            replacements.put(sourceType, targetType);
            EObject sourceValue = scalarReference(sourceType, "type");
            EObject targetValue = scalarReference(targetType, "type");
            if (sourceValue != null && targetValue != null && sourceValue.eClass() == targetValue.eClass()) {
                replacements.put(sourceValue, targetValue);
            }
        }
    }

    private static void checkOwnerPath(AbstractDataPath path, List<String> ownerAttributes, EObject sourceOwner,
            Map<EObject, EObject> replacements, List<Finding> unresolved) {
        String text = String.join(".", path.getSegments());
        String[] parts = text.split("\\.");
        if (parts.length < 2 || ownerAttributes.stream().noneMatch(parts[0]::equalsIgnoreCase)) return;
        EObject owner = sourceOwner;
        for (int index = 1; index < parts.length; index++) {
            String name = parts[index];
            owner = owner.eContents().stream().filter(member -> {
                var feature = member.eContainmentFeature();
                var nameFeature = member.eClass().getEStructuralFeature("name");
                return feature != null && ("attributes".equals(feature.getName()) || "tabularSections".equals(feature.getName()))
                        && nameFeature != null && member.eGet(nameFeature, false) instanceof String identifier
                        && name.equalsIgnoreCase(identifier);
            }).findFirst().orElse(null);
            if (owner == null) return;
            if (!replacements.containsKey(owner)) {
                unresolved.add(new Finding(display(path.eContainer()) + "." + path.eContainmentFeature().getName(), text));
                return;
            }
        }
    }

    private static EObject scalarReference(EObject owner, String name) {
        if (owner == null || !(owner.eClass().getEStructuralFeature(name) instanceof EReference reference)
                || reference.isMany()) return null;
        return owner.eGet(reference) instanceof EObject value ? value : null;
    }

    private static boolean partOf(EObject container, EObject member) {
        if (container == null) return false;
        for (EObject current = member; current != null; current = current.eContainer()) {
            if (current == container) return true;
        }
        return false;
    }

    private static String ownedPath(EObject root, EObject value) {
        var parts = new ArrayDeque<String>();
        for (EObject current = value; current != root && current != null; current = current.eContainer()) {
            var containment = current.eContainmentFeature();
            String name = display(current);
            var nameFeature = current.eClass().getEStructuralFeature("name");
            if (containment == null || (containment.isMany()
                    && (nameFeature == null || !(current.eGet(nameFeature, false) instanceof String identifier)
                            || identifier.isBlank()))) return null;
            parts.addFirst(containment.getName() + "/" + name.toLowerCase(Locale.ROOT));
        }
        return String.join("/", parts);
    }

    private static String display(EObject object) {
        var nameFeature = object.eClass().getEStructuralFeature("name");
        Object name = nameFeature == null ? null : object.eGet(nameFeature, false);
        return object.eClass().getName() + (name == null ? "" : " " + name);
    }
}

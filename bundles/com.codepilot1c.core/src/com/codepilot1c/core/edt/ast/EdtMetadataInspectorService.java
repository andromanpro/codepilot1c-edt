package com.codepilot1c.core.edt.ast;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Picture;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.metadata.mdclass.AutoRegistrationChanges;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlanContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.mcore.PictureRef;
import com.codepilot1c.core.edt.BmObjectHelper;
import com.codepilot1c.core.edt.metadata.ConfigurationRootResolver;
import com.codepilot1c.core.edt.metadata.ChoiceParameters;
import com.codepilot1c.core.edt.metadata.MetadataConfigurationCollections;
import com.codepilot1c.core.edt.metadata.MetadataKind;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.metadata.StandardPictures;
import com.codepilot1c.core.edt.metadata.TypedMetadataValue;

/**
 * Metadata inspection service using EDT configuration model and EMF reflection.
 */
public class EdtMetadataInspectorService {

    private static final int EXCHANGE_PLAN_CONTENT_LIMIT = 200;

    private final EdtServiceGateway gateway;
    private final ProjectReadinessChecker readinessChecker;

    public EdtMetadataInspectorService(EdtServiceGateway gateway, ProjectReadinessChecker readinessChecker) {
        this.gateway = gateway;
        this.readinessChecker = readinessChecker;
    }

    public MetadataDetailsResult getMetadataDetails(MetadataDetailsRequest req) {
        req.validate();
        return executeRead(req.getProjectName(), () -> doGetMetadataDetails(req));
    }

    MetadataDetailsResult doGetMetadataDetails(MetadataDetailsRequest req) {
        IProject project = gateway.resolveProject(req.getProjectName());
        readinessChecker.ensureReady(project);

        IConfigurationProvider provider = gateway.getConfigurationProvider();
        Configuration config = provider.getConfiguration(project);
        if (config == null) {
            throw new EdtAstException(EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE,
                    "Configuration is unavailable for project", false); //$NON-NLS-1$
        }

        List<MetadataNode> nodes = new ArrayList<>();
        for (String fqn : req.getObjectFqns()) {
            MdObject obj = findMdObjectByFqn(config, fqn);
            if (obj == null) {
                MetadataNode missing = new MetadataNode()
                        .setType("MdObject") //$NON-NLS-1$
                        .setName(fqn)
                        .setPath(fqn)
                        .setFormatStyle(MetadataNode.FormatStyle.SIMPLE_VALUE)
                        .putProperty("exists", Boolean.FALSE) //$NON-NLS-1$
                        .putProperty("message", "Object not found"); //$NON-NLS-1$ //$NON-NLS-2$
                nodes.add(missing);
                continue;
            }
            nodes.add(inspectEObject(obj, fqn, req, 0));
        }

        return new MetadataDetailsResult(req.getProjectName(), "edt_emf", nodes); //$NON-NLS-1$
    }

    private <T> T executeRead(String projectName, ReadOnlyTask<T> task) {
        IProject project = gateway.resolveProject(projectName);
        if (project == null) {
            return task.execute();
        }
        try {
            return gateway.getBmModelManager().executeReadOnlyTask(project, tx -> task.execute());
        } catch (EdtAstException e) {
            if (e.getCode() == EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE) {
                return task.execute();
            }
            throw e;
        } catch (RuntimeException e) {
            throw new EdtAstException(
                    EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE,
                    "Failed to execute metadata inspection read transaction: " + e.getMessage(), //$NON-NLS-1$
                    true,
                    e);
        }
    }

    private MetadataNode inspectEObject(EObject object, String path, MetadataDetailsRequest request, int depth) {
        MetadataNode node = new MetadataNode()
                .setType(object.eClass().getName())
                .setName(getObjectName(object))
                .setPath(path);

        for (EStructuralFeature feature : object.eClass().getEAllStructuralFeatures()) {
            if (feature.isDerived() || feature.isTransient() || feature.isVolatile()) {
                continue;
            }
            if (request.isCompactExchangePlanContent() && object instanceof ExchangePlan plan
                    && feature == MdClassPackage.Literals.EXCHANGE_PLAN__CONTENT) {
                addCompactExchangePlanContent(node, plan, path);
                continue;
            }
            Object value = object.eGet(feature);
            if (value == null) {
                continue;
            }
            if (object instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor
                    && "color".equals(feature.getName()) //$NON-NLS-1$
                    && value instanceof com._1c.g5.v8.dt.mcore.ColorDef rgb) {
                node.putProperty("color", Map.of("red", rgb.getRed(), "green", rgb.getGreen(), "blue", rgb.getBlue())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                continue;
            }

            if (feature instanceof EReference ref && ref.isContainment()) {
                if (object instanceof Subsystem && feature == MdClassPackage.Literals.SUBSYSTEM__PICTURE
                        && value instanceof PictureRef wrapper) {
                    Picture reference = (Picture) wrapper.eGet(McorePackage.Literals.PICTURE_REF__PICTURE, false);
                    String address = StandardPictures.describe(reference);
                    if (address == null && wrapper.getPicture() instanceof CommonPicture picture) {
                        address = "CommonPicture." + picture.getName(); //$NON-NLS-1$
                    }
                    if (address != null) {
                        node.putProperty(feature.getName(), address);
                        continue;
                    }
                }
                if (request.isFull() && value instanceof List<?> items
                        && ("choiceParameters".equals(feature.getName()) //$NON-NLS-1$
                            || "choiceParameterLinks".equals(feature.getName()))) { //$NON-NLS-1$
                    node.putProperty(feature.getName(), ChoiceParameters.describe(items));
                }
                if (request.isFull() && "fillValue".equals(feature.getName()) && value instanceof Value stored) { //$NON-NLS-1$
                    Map<String, Object> description = TypedMetadataValue.describe(stored);
                    if (!description.isEmpty()) {
                        node.putProperty(feature.getName(), description);
                    }
                }
                if (isStringMapContainment(ref) && value instanceof Collection<?> collection) {
                    Map<String, String> localized = extractStringMapEntries(collection);
                    if (!localized.isEmpty()) {
                        node.putProperty(feature.getName(), localized);
                    }
                    continue;
                }
                if (!request.isFull() || depth >= 2) {
                    continue;
                }
                if (ref.isMany() && value instanceof Collection<?> collection) {
                    for (Object item : collection) {
                        if (item instanceof EObject child) {
                            node.addChild(inspectEObject(child, path + "." + feature.getName(), request, depth + 1)); //$NON-NLS-1$
                        }
                    }
                } else if (value instanceof EObject child) {
                    node.addChild(inspectEObject(child, path + "." + feature.getName(), request, depth + 1)); //$NON-NLS-1$
                }
                continue;
            }

            if (value instanceof Collection<?> collection) {
                node.putProperty(feature.getName(), formatCollectionValue(collection));
            } else {
                node.putProperty(feature.getName(), formatScalarValue(value));
            }
        }

        if (request.isFull() && object instanceof com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob job) {
            var schedule = job.getSchedule();
            if (schedule != null && !schedule.eIsProxy()) {
                node.addChild(inspectEObject(schedule, path + ".Schedule", request, depth + 1));
            }
        }
        node.setFormatStyle(EObjectInspector.chooseFormatStyle(node));
        return node;
    }

    private void addCompactExchangePlanContent(MetadataNode node, ExchangePlan plan, String path) {
        List<ExchangePlanContentItem> content = plan.getContent();
        int total = content.size();
        int returned = Math.min(total, EXCHANGE_PLAN_CONTENT_LIMIT);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", total); //$NON-NLS-1$
        summary.put("returned", returned); //$NON-NLS-1$
        summary.put("truncated", returned < total); //$NON-NLS-1$
        node.putProperty("exchangePlanContent", summary); //$NON-NLS-1$
        for (int index = 0; index < returned; index++) {
            ExchangePlanContentItem item = content.get(index);
            MdObject participant = item.getMdObject();
            String referenceStatus = "resolved"; //$NON-NLS-1$
            String participantName = null;
            if (participant == null) {
                referenceStatus = "missing"; //$NON-NLS-1$
            } else if (participant.eIsProxy()) {
                referenceStatus = "unresolved"; //$NON-NLS-1$
            } else {
                participantName = formatEObjectReference(participant);
            }
            AutoRegistrationChanges autoRecord = item.getAutoRecord();
            node.addChild(new MetadataNode()
                    .setType(item.eClass().getName())
                    .setName(participantName == null ? "-" : participantName) //$NON-NLS-1$
                    .setPath(path + ".content[" + index + "]") //$NON-NLS-1$ //$NON-NLS-2$
                    .setFormatStyle(MetadataNode.FormatStyle.REFERENCE)
                    .putProperty("autoRecord", //$NON-NLS-1$
                            (autoRecord == null ? AutoRegistrationChanges.DENY : autoRecord).getLiteral())
                    .putProperty("referenceStatus", referenceStatus)); //$NON-NLS-1$
        }
    }

    private String getObjectName(EObject object) {
        try {
            EStructuralFeature nameFeature = object.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
            if (nameFeature != null) {
                Object value = object.eGet(nameFeature);
                if (value != null && !String.valueOf(value).isBlank()) {
                    return String.valueOf(value);
                }
            }
        } catch (Exception e) {
            // Ignore and fallback to class name.
        }
        return object.eClass().getName();
    }

    private static final String[] CHILD_CLASS_SUFFIXES = {
            "Attribute", "TabularSection", "Command", "Form", "Template", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "Dimension", "Resource", "Requisite", "EnumValue", "URLTemplate", "Method", "Operation" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
    };

    private MdObject findMdObjectByFqn(Configuration config, String fqn) {
        Configuration root = ConfigurationRootResolver.resolve(config, fqn);
        if (root != null) {
            return root;
        }
        String[] parts = fqn.split("\\.", -1); //$NON-NLS-1$
        if (parts.length < 2 || parts.length % 2 != 0 || parts[parts.length - 1].isBlank()) {
            return null;
        }
        MdObject current = findTopLevelObject(config, parts[0], parts[1]);
        if (current == null) {
            return null;
        }
        // Walk nested marker/name pairs, e.g. Document.Foo.Attribute.Bar or Catalog.X.Form.ListForm.
        for (int i = 2; i + 1 < parts.length; i += 2) {
            current = findChildObject(current, parts[i], parts[i + 1]);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    /**
     * Resolves a top-level metadata object by its {@code <Type>.<Name>} prefix.
     *
     * <p>Uses the typed {@code Configuration} accessors via {@link MetadataConfigurationCollections}
     * rather than a reflective {@code eGet} walk: the top-level mdclass collections are derived
     * features, so reflection that skips derived references sees nothing for them (that regression
     * made Task/Document/... report {@code exists=false}). Covers every metadata kind, not just the
     * previous ~9.</p>
     */
    private MdObject findTopLevelObject(Configuration config, String type, String name) {
        MetadataKind kind;
        try {
            kind = MetadataKind.fromString(type);
        } catch (MetadataOperationException e) {
            return null;
        }
        for (MdObject candidate : MetadataConfigurationCollections.topLevelForKind(config, kind)) {
            if (candidate != null && name.equalsIgnoreCase(candidate.getName())) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Resolves a nested child object (attribute, tabular section, form, command, template, ...) of
     * the given parent by a {@code <Marker>.<Name>} pair, so FQNs like
     * {@code Document.Задача.Attribute.Описание} return the child requisite rather than the owner.
     */
    private MdObject findChildObject(MdObject parent, String marker, String childName) {
        String normalizedMarker = normalizeToken(marker);
        MdObject subsystem = MetadataConfigurationCollections.findNestedSubsystem(parent, normalizedMarker, childName);
        if (subsystem != null) {
            return subsystem;
        }
        for (EReference reference : parent.eClass().getEAllReferences()) {
            if (!reference.isContainment() || !reference.isMany()) {
                continue;
            }
            Object raw = parent.eGet(reference);
            if (!(raw instanceof Collection<?> collection)) {
                continue;
            }
            for (Object element : collection) {
                if (!(element instanceof MdObject child) || !childName.equalsIgnoreCase(child.getName())) {
                    continue;
                }
                if (markerMatchesChild(normalizedMarker, reference, child)) {
                    return child;
                }
            }
        }
        return null;
    }

    private boolean markerMatchesChild(String marker, EReference reference, MdObject child) {
        if (marker.isEmpty()) {
            return true;
        }
        String refName = normalizeToken(reference.getName());
        if (marker.equals(refName) || marker.equals(singularizeToken(refName))) {
            return true;
        }
        String className = child.eClass().getName();
        if (marker.equals(normalizeToken(className))) {
            return true;
        }
        for (String suffix : CHILD_CLASS_SUFFIXES) {
            if (className.endsWith(suffix) && marker.equals(normalizeToken(suffix))) {
                return true;
            }
        }
        return false;
    }

    private String normalizeToken(String value) {
        if (value == null) {
            return ""; //$NON-NLS-1$
        }
        String lowered = value.trim().toLowerCase(Locale.ROOT).replace('ё', 'е');
        StringBuilder sb = new StringBuilder(lowered.length());
        for (int i = 0; i < lowered.length(); i++) {
            char ch = lowered.charAt(i);
            if (ch == '_' || ch == '-' || ch == '.' || Character.isWhitespace(ch)) {
                continue;
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    private String singularizeToken(String value) {
        if (value == null || value.isBlank()) {
            return ""; //$NON-NLS-1$
        }
        if (value.endsWith("ies")) { //$NON-NLS-1$
            return value.substring(0, value.length() - 3) + "y"; //$NON-NLS-1$
        }
        if (value.endsWith("s") && !value.endsWith("ss")) { //$NON-NLS-1$ //$NON-NLS-2$
            return value.substring(0, value.length() - 1);
        }
        return value;
    }

    private Object formatCollectionValue(Collection<?> collection) {
        if (collection == null || collection.isEmpty()) {
            return List.of();
        }
        List<Object> formatted = new ArrayList<>();
        for (Object entry : collection) {
            formatted.add(formatScalarValue(entry));
        }
        return formatted;
    }

    private Object formatScalarValue(Object value) {
        if (value == null) {
            return ""; //$NON-NLS-1$
        }
        if (value instanceof EObject eObject) {
            return formatEObjectReference(eObject);
        }
        return String.valueOf(value);
    }

    private String formatEObjectReference(EObject object) {
        if (object == null) {
            return ""; //$NON-NLS-1$
        }
        String fqn = resolveFqn(object);
        if (fqn != null && !fqn.isBlank()) {
            return fqn;
        }
        EStructuralFeature nameFeature = object.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        if (nameFeature != null) {
            Object rawName = object.eGet(nameFeature);
            if (rawName != null) {
                String name = String.valueOf(rawName).trim();
                if (!name.isBlank()) {
                    return object.eClass().getName() + "." + name; //$NON-NLS-1$
                }
            }
        }
        return object.eClass().getName();
    }

    private String resolveFqn(EObject object) {
        if (!(object instanceof IBmObject bmObject)) {
            return null;
        }
        String fqn = BmObjectHelper.safeTopFqn(bmObject);
        return fqn.isBlank() ? null : fqn;
    }

    private boolean isStringMapContainment(EReference reference) {
        if (reference == null || !reference.isContainment() || !reference.isMany()) {
            return false;
        }
        var entryType = reference.getEReferenceType();
        if (entryType == null) {
            return false;
        }
        EStructuralFeature keyFeature = entryType.getEStructuralFeature("key"); //$NON-NLS-1$
        EStructuralFeature valueFeature = entryType.getEStructuralFeature("value"); //$NON-NLS-1$
        if (!(keyFeature instanceof EAttribute keyAttr) || !(valueFeature instanceof EAttribute valueAttr)) {
            return false;
        }
        return isStringDataType(keyAttr.getEAttributeType()) && isStringDataType(valueAttr.getEAttributeType());
    }

    private boolean isStringDataType(EDataType dataType) {
        if (dataType == null) {
            return false;
        }
        Class<?> instanceClass = dataType.getInstanceClass();
        if (instanceClass == String.class) {
            return true;
        }
        String className = dataType.getInstanceClassName();
        return "java.lang.String".equals(className); //$NON-NLS-1$
    }

    private Map<String, String> extractStringMapEntries(Collection<?> collection) {
        Map<String, String> map = new LinkedHashMap<>();
        for (Object item : collection) {
            if (!(item instanceof EObject entry)) {
                continue;
            }
            EStructuralFeature keyFeature = entry.eClass().getEStructuralFeature("key"); //$NON-NLS-1$
            EStructuralFeature valueFeature = entry.eClass().getEStructuralFeature("value"); //$NON-NLS-1$
            if (keyFeature == null || valueFeature == null) {
                continue;
            }
            Object rawKey = entry.eGet(keyFeature);
            Object rawValue = entry.eGet(valueFeature);
            if (rawKey == null || rawValue == null) {
                continue;
            }
            String key = String.valueOf(rawKey).trim();
            String value = String.valueOf(rawValue);
            if (!key.isBlank() && !value.isBlank()) {
                map.put(key, value);
            }
        }
        return map;
    }

    @FunctionalInterface
    private interface ReadOnlyTask<T> {
        T execute();
    }
}

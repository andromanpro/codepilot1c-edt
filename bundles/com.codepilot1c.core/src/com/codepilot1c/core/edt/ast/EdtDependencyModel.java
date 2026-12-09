// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.ast;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmCrossReference;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeSet;
import com.codepilot1c.core.edt.BmObjectHelper;
import com.codepilot1c.core.edt.ast.MetadataDependencyGraph.Direction;
import com.codepilot1c.core.edt.ast.MetadataDependencyGraph.Edge;
import com.codepilot1c.core.edt.ast.MetadataDependencyGraph.Options;
import com.codepilot1c.core.edt.metadata.MetadataConfigurationCollections;
import com.codepilot1c.core.edt.metadata.MetadataKind;

/** Reads project-owned metadata and its produced types inside one BM transaction. */
final class EdtDependencyModel {
    private final IBmTransaction transaction;
    private final IProgressMonitor monitor;
    private final Options options;
    private final long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
    private final Map<String, MdObject> owners = new LinkedHashMap<>();
    private final Map<Long, String> typeOwners = new LinkedHashMap<>();
    private final Set<String> partial = new LinkedHashSet<>();
    private int workUntilPoll = 0;

    EdtDependencyModel(Configuration configuration, IBmTransaction transaction, IProgressMonitor monitor,
            Options options) {
        this.transaction = transaction;
        this.monitor = monitor;
        this.options = options;
        indexOwners(configuration);
    }

    private void indexOwners(Configuration configuration) {
        for (MetadataKind kind : MetadataKind.values()) {
            // Configuration holds derived references to the BM top objects, not containment children.
            for (MdObject object : MetadataConfigurationCollections.topLevelForKind(configuration, kind)) {
                if (stopped()) return;
                if (!(object instanceof IBmObject bm)) continue;
                String fqn = objectAddress(bm);
                if (fqn == null || owners.putIfAbsent(fqn, object) != null) continue;
                for (IBmObject type : producedTypes(object)) typeOwners.put(type.bmGetId(), fqn);
            }
        }
    }

    MetadataDependencyGraph.Result graph(MdObject requested) {
        String root = objectAddress((IBmObject) requested);
        if (root == null) {
            throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT, "A top-level metadata object is required", false);
        }
        owners.putIfAbsent(root, requested);
        return MetadataDependencyGraph.walk(root, options, this::neighbors, partial);
    }

    private boolean stopped() {
        if (monitor != null && monitor.isCanceled()) throw new OperationCanceledException();
        if (++workUntilPoll < 16 && !partial.contains("time_budget")) return false;
        workUntilPoll = 0;
        if (System.nanoTime() - deadline < 0) return false;
        partial.add("time_budget");
        return true;
    }

    private Set<Edge> neighbors(String fqn) {
        var result = new LinkedHashSet<Edge>();
        MdObject object = owners.get(fqn);
        if (object == null || stopped()) return result;
        visit(fqn, (IBmObject) object, result);
        var children = object.eAllContents();
        while (children.hasNext() && !stopped() && result.size() <= options.maxEdges()) {
            EObject child = children.next();
            if (syntheticChildren(child.eContainingFeature())
                    || child instanceof IBmObject bm && bm.bmIsTop() && !fqn.equals(objectAddress(bm))) {
                children.prune();
            } else if (child instanceof IBmObject linked && !(child instanceof TypeItem)) {
                visit(fqn, linked, result);
            }
        }
        if (options.direction() != Direction.OUT) {
            for (IBmObject type : producedTypes(object)) incoming(fqn, type, true, result);
        }
        if (result.size() > options.maxEdges()) partial.add("edge_limit");
        return result;
    }

    private void visit(String fqn, IBmObject object, Set<Edge> edges) {
        if (options.direction() != Direction.OUT) incoming(fqn, object, false, edges);
        if (options.direction() == Direction.IN) return;
        for (EReference feature : object.eClass().getEAllReferences()) {
            if (stopped() || edges.size() > options.maxEdges()) break;
            if (!authoredReference(feature)) continue;
            try {
                Object value = object.eGet(feature);
                if (value instanceof Iterable<?> values) {
                    for (Object target : values) {
                        if (stopped() || edges.size() > options.maxEdges()) break;
                        addOutgoing(fqn, target, feature, edges);
                    }
                } else {
                    addOutgoing(fqn, value, feature, edges);
                }
            } catch (OperationCanceledException cancelled) {
                throw cancelled;
            } catch (RuntimeException unavailable) {
                partial.add("model_reference_unavailable");
            }
        }
    }

    private void incoming(String fqn, IBmObject target, boolean producedType, Set<Edge> edges) {
        if (stopped() || edges.size() > options.maxEdges()) return;
        Collection<IBmCrossReference> references;
        try {
            // Produced types use the BM reverse index, as in the regular reference search.
            if (producedType) {
                var engine = target.bmGetEngine();
                references = engine == null ? null : engine.getBackReferences(target);
            } else {
                references = EdtReferenceService.readBackReferences(transaction, target);
            }
        } catch (OperationCanceledException cancelled) {
            throw cancelled;
        } catch (RuntimeException unavailable) {
            references = null;
        }
        if (references == null) {
            partial.add("metadata_index_unavailable");
            return;
        }
        for (IBmCrossReference reference : references) {
            if (stopped() || edges.size() > options.maxEdges()) break;
            if (!(reference.getFeature() instanceof EReference feature) || !authoredReference(feature)) continue;
            IBmObject source = reference.getObject();
            if (source == null && reference.getNamespace() == transaction.getNamespace()) {
                partial.add("model_reference_unavailable");
            } else if (!(source instanceof TypeItem) && authoredSource(source)) {
                String from = objectAddress(source);
                if (from != null && owners.containsKey(from) && (producedType || !from.equals(fqn))) {
                    edges.add(new Edge(from, fqn, feature.getName()));
                }
            }
        }
    }

    private void addOutgoing(String fqn, Object value, EReference feature, Set<Edge> edges) {
        if (!(value instanceof IBmObject target)) return;
        if (target.eIsProxy()) {
            partial.add("model_reference_unavailable");
            return;
        }
        if (!belongs(target)) return;
        String to = target instanceof TypeItem ? typeOwners.get(target.bmGetId()) : objectAddress(target);
        if (to != null && owners.containsKey(to) && (target instanceof TypeItem || !fqn.equals(to))) {
            edges.add(new Edge(fqn, to, feature.getName()));
        }
    }

    private static boolean authoredSource(IBmObject source) {
        for (EObject object = source; object != null && !(object instanceof Configuration); object = object.eContainer()) {
            if (syntheticChildren(object.eContainingFeature())) return false;
            if (object instanceof IBmObject bm && bm.bmIsTop()) return true;
        }
        return false;
    }

    private static boolean syntheticChildren(EStructuralFeature feature) {
        // Generated field views contain implicit references to their owning metadata.
        return feature == McorePackage.Literals.FIELD_SOURCE__FIELDS
                || EdtReferenceService.isDerivedReferenceContainer(feature);
    }

    private static boolean authoredReference(EReference feature) {
        return !feature.isContainment() && !feature.isContainer() && !feature.isDerived() && !feature.isTransient()
                && !feature.isVolatile();
    }

    private boolean belongs(IBmObject object) {
        return object != null && !object.eIsProxy() && object.bmGetNamespace() == transaction.getNamespace();
    }

    private String objectAddress(IBmObject object) {
        if (!belongs(object)) return null;
        var top = BmObjectHelper.safeTopObject(object);
        if (!(top instanceof MdObject) || top instanceof Configuration) {
            if (top == null || top instanceof Configuration) return null;
            // A form can have a separate top-level BM model under its owning metadata object.
        }
        String fqn = BmObjectHelper.safeTopFqn(object);
        int first = fqn.indexOf('.');
        if (first < 0 || first == fqn.length() - 1) return null;
        int nested = fqn.indexOf('.', first + 1);
        return nested < 0 ? fqn : fqn.substring(0, nested);
    }

    private static List<IBmObject> producedTypes(MdObject object) {
        var types = MdClassUtil.getProducedTypes(object);
        if (types == null) return List.of();
        var result = new ArrayList<IBmObject>();
        for (EObject entry : types.eContents()) {
            TypeItem type = entry instanceof MdType item ? item.getType()
                    : entry instanceof MdTypeSet set ? set.getTypeSet() : null;
            if (type instanceof IBmObject bm && !bm.eIsProxy()) result.add(bm);
        }
        return result;
    }
}

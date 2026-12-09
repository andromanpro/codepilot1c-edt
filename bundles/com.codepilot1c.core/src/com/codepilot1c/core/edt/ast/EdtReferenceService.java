package com.codepilot1c.core.edt.ast;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.ui.editor.findrefs.IReferenceFinder;

import com._1c.g5.v8.bm.core.IBmCrossReference;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeSet;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;
import com.codepilot1c.core.edt.BmObjectHelper;
import com.codepilot1c.core.edt.metadata.EdtMetadataService;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

/**
 * Reference search service using EDT BM and Xtext reference finder.
 */
@SuppressWarnings("restriction")
public class EdtReferenceService {

    private static final URI BSL_URI = URI.createURI("/nopr/module.bsl"); //$NON-NLS-1$
    private static final Set<String> DERIVED_CONTAINERS = Set.of(
            "producedTypes", "formContext", "dbViewDefs", "standardCommands"); //$NON-NLS-1$

    private final EdtServiceGateway gateway;
    private final ProjectReadinessChecker readinessChecker;

    public EdtReferenceService(EdtServiceGateway gateway, ProjectReadinessChecker readinessChecker) {
        this.gateway = gateway;
        this.readinessChecker = readinessChecker;
    }

    public ReferenceSearchResult findReferences(FindReferencesRequest req) {
        var scope = referenceScope(req);
        CollectorTask task = new CollectorTask(scope.configuration(), req.getObjectFqn(), req.getLimit());
        scope.model().executeReadonlyTask(task, true);
        return new ReferenceSearchResult(req.getObjectFqn(), "edt_bm", task.references,
                task.truncated, task.bslSearchCompleted, task.metadataIndexAvailable);
    }

    public MetadataDependencyGraph.Result dependencyGraph(FindReferencesRequest req, MetadataDependencyGraph.Options options) {
        var scope = referenceScope(req);
        if (req.getObjectFqn().split("\\.", -1).length != 2) {
            throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT, "Graph requires a top-level object FQN", false);
        }
        return scope.model().executeReadonlyTask(new AbstractBmTask<MetadataDependencyGraph.Result>("Metadata dependencies") {
            @Override public MetadataDependencyGraph.Result execute(com._1c.g5.v8.bm.core.IBmTransaction transaction,
                    org.eclipse.core.runtime.IProgressMonitor monitor) {
                Configuration configuration = transaction.toTransactionObject(scope.configuration());
                if (configuration == null) {
                    throw new EdtAstException(EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE,
                            "Configuration is unavailable in the dependency graph transaction", false);
                }
                MdObject root = resolveTarget(configuration, req.getObjectFqn());
                return new EdtDependencyModel(configuration, transaction, monitor, options).graph(root);
            }
        }, true);
    }

    private record ReferenceScope(Configuration configuration, IBmModel model) {}

    private ReferenceScope referenceScope(FindReferencesRequest req) {
        req.validate();
        IProject project = gateway.resolveProject(req.getProjectName());
        readinessChecker.ensureReady(project);

        IConfigurationProvider configProvider = gateway.getConfigurationProvider();
        Configuration configuration = configProvider.getConfiguration(project);
        if (configuration == null) {
            throw new EdtAstException(EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE,
                    "Configuration provider returned null configuration", false); //$NON-NLS-1$
        }

        IBmModelManager modelManager = gateway.getBmModelManager();
        IBmModel bmModel = modelManager.getModel(project);
        if (bmModel == null) {
            throw new EdtAstException(EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE,
                    "BM model is unavailable", false); //$NON-NLS-1$
        }

        return new ReferenceScope(configuration, bmModel);
    }

    static Collection<IBmCrossReference> readBackReferences(com._1c.g5.v8.bm.core.IBmTransaction transaction,
            IBmObject target) {
        try {
            var references = transaction.getReferences(EcoreUtil.getURI(target));
            if (references != null) return references;
        } catch (OperationCanceledException cancelled) {
            throw cancelled;
        } catch (RuntimeException unavailable) {
            // Some supported SDK bindings expose reverse references only through the engine.
        }
        IBmEngine engine = target.bmGetEngine();
        return engine == null ? null : engine.getBackReferences(target);
    }

    static boolean isDerivedReferenceContainer(EStructuralFeature feature) {
        return feature != null && DERIVED_CONTAINERS.contains(feature.getName());
    }

    static MdObject resolveTarget(Configuration configuration, String fqn) {
        try {
            MdObject target = new EdtMetadataService().resolveReferenceTarget(configuration, fqn);
            if (target != null) {
                return target;
            }
        } catch (MetadataOperationException e) {
            throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT, e.getMessage(), false, e);
        }
        throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT,
                "Exact metadata target not found or unsupported: " + fqn, false);
    }

    static String bslReferencePath(IFile sourceFile) {
        return sourceFile.getFullPath().toPortableString();
    }

    private record ReferenceKey(String category, String path, int line, String snippet) {}

    private class CollectorTask extends AbstractBmTask<Void> {

        private final Configuration configuration;
        private final String objectFqn;
        private MdObject target;
        private final int limit;
        private final List<ReferenceSearchResult.ReferenceItem> references = new ArrayList<>();
        private final Set<ReferenceKey> dedup = new HashSet<>();
        private final Map<String, List<String>> fileLinesCache = new HashMap<>();
        private boolean truncated;
        private boolean bslSearchCompleted;
        private boolean metadataIndexAvailable = true;

        CollectorTask(Configuration configuration, String objectFqn, int limit) {
            super("Find references: " + objectFqn); //$NON-NLS-1$
            this.configuration = configuration;
            this.objectFqn = objectFqn;
            this.limit = limit;
        }

        @Override
        public Void execute(com._1c.g5.v8.bm.core.IBmTransaction transaction,
                org.eclipse.core.runtime.IProgressMonitor progressMonitor) {
            Configuration current = transaction.toTransactionObject(configuration);
            if (current == null) {
                throw new EdtAstException(EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE,
                        "Configuration is unavailable in the reference search transaction", false);
            }
            target = resolveTarget(current, objectFqn);
            collectBackReferences(transaction);
            if (!truncated) {
                collectProducedTypeReferences();
            }
            if (!truncated) {
                collectBslReferences();
            }
            return null;
        }

        private void collectBackReferences(com._1c.g5.v8.bm.core.IBmTransaction transaction) {
            collectMetadataReferences(readBackReferences(transaction, (IBmObject) target), false);
        }

        private void collectProducedTypeReferences() {
            MdTypes producedTypes = MdClassUtil.getProducedTypes(target);
            IBmEngine engine = ((IBmObject) target).bmGetEngine();
            if (producedTypes == null) {
                return;
            }
            for (EObject type : producedTypes.eContents()) {
                TypeItem item = null;
                if (type instanceof MdType entry) {
                    item = entry.getType();
                } else if (type instanceof MdTypeSet entry) {
                    item = entry.getTypeSet();
                }
                if (item instanceof IBmObject indexedType) {
                    collectMetadataReferences(engine == null ? null : engine.getBackReferences(indexedType), true);
                    if (truncated) {
                        return;
                    }
                }
            }
        }

        private void collectMetadataReferences(Collection<IBmCrossReference> refs, boolean producedType) {
            if (refs == null) {
                metadataIndexAvailable = false;
                return;
            }
            for (IBmCrossReference ref : refs) {
                if (truncated) {
                    break;
                }
                IBmObject source = ref.getObject();
                if (source == null) {
                    continue;
                }
                EStructuralFeature feature = ref.getFeature();
                String featureName = feature != null ? feature.getName() : "reference"; //$NON-NLS-1$
                String path = resolveSourcePath(source);
                if (path != null) {
                    add("Metadata", path, 0, producedType ? "Type: " + featureName : featureName); //$NON-NLS-1$
                }
            }
        }

        private String resolveSourcePath(IBmObject object) {
            String topFqn = BmObjectHelper.safeTopFqn(object);
            if (topFqn.isBlank()) {
                return object.eClass().getName();
            }
            Deque<String> path = new ArrayDeque<>();
            Set<EObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            for (EObject node = object; node != null && visited.add(node); node = node.eContainer()) {
                EStructuralFeature feature = node.eContainingFeature();
                if (feature == null || (node instanceof IBmObject bm && bm.bmIsTop())) {
                    break;
                }
                String containment = feature.getName();
                if (DERIVED_CONTAINERS.contains(containment)) {
                    return null;
                }
                String name = segmentName(node);
                if (name != null && !name.isBlank()) {
                    path.addFirst(name);
                }
                path.addFirst(containment);
            }
            return path.isEmpty() ? topFqn : topFqn + "." + String.join(".", path); //$NON-NLS-1$
        }

        private String segmentName(EObject node) {
            if (node instanceof NamedElement named) {
                return named.getName();
            }
            if (node instanceof MdObject metadata) {
                return metadata.getName();
            }
            EStructuralFeature name = node.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
            return name != null && node.eGet(name, false) instanceof String text ? text : null;
        }

        private void collectBslReferences() {
            try {
                IResourceServiceProvider rsp = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(BSL_URI);
                if (rsp == null) {
                    return;
                }
                IReferenceFinder finder = rsp.get(IReferenceFinder.class);
                if (finder == null) {
                    return;
                }

                List<URI> uris = List.of(EcoreUtil.getURI(target));
                NullProgressMonitor monitor = new NullProgressMonitor();
                try {
                    finder.findAllReferences(uris, null, reference -> {
                        collectBslReference(reference);
                        if (truncated) {
                            monitor.setCanceled(true);
                        }
                    }, monitor);
                    bslSearchCompleted = !truncated;
                } catch (OperationCanceledException e) {
                    if (!truncated) {
                        throw e;
                    }
                }
            } catch (Exception e) {
                throw new EdtAstException(EdtAstErrorCode.INTERNAL_ERROR,
                        "Failed to collect BSL references: " + e.getMessage(), false, e); //$NON-NLS-1$
            }
        }

        private void collectBslReference(IReferenceDescription refDesc) {
            if (truncated) {
                return;
            }
            URI sourceUri = refDesc.getSourceEObjectUri();
            if (sourceUri == null) {
                return;
            }
            IFile sourceFile = resolveWorkspaceFile(sourceUri.trimFragment());
            if (sourceFile == null || !sourceFile.exists()) {
                return;
            }
            int line = extractLineNumberFromSourceUri(sourceUri, sourceFile.getProject());
            if (line <= 0) {
                line = 1;
            }
            String snippet = extractSnippet(sourceFile, line);
            if (snippet == null || snippet.isBlank()) {
                snippet = "reference"; //$NON-NLS-1$
            }
            String path = bslReferencePath(sourceFile);
            add("BSL", path, line, snippet); //$NON-NLS-1$
        }

        private int extractLineNumberFromSourceUri(URI sourceUri, IProject sourceProject) {
            try {
                org.eclipse.emf.ecore.resource.ResourceSet set =
                        gateway.getResourceSetProvider().get(sourceProject);
                if (set == null) {
                    return 0;
                }
                org.eclipse.emf.ecore.resource.Resource resource = set.getResource(sourceUri.trimFragment(), true);
                if (resource == null) {
                    return 0;
                }
                EObject object = resource.getEObject(sourceUri.fragment());
                if (object == null) {
                    return 0;
                }
                org.eclipse.xtext.nodemodel.INode node =
                        org.eclipse.xtext.nodemodel.util.NodeModelUtils.findActualNodeFor(object);
                return node != null ? node.getStartLine() : 0;
            } catch (Exception e) {
                return 0;
            }
        }

        private IFile resolveWorkspaceFile(URI resourceUri) {
            if (resourceUri == null) {
                return null;
            }
            IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
            if (resourceUri.isPlatformResource()) {
                String platformPath = resourceUri.toPlatformString(true);
                if (platformPath != null && !platformPath.isBlank()) {
                    IFile file = root.getFile(new Path(platformPath));
                    if (file != null && file.exists()) {
                        return file;
                    }
                }
            }

            String rawPath = resourceUri.path();
            if (rawPath == null || rawPath.isBlank()) {
                return null;
            }
            String normalized = rawPath.replace('\\', '/');
            String[] segments = normalized.split("/"); //$NON-NLS-1$
            for (int i = 0; i < segments.length - 1; i++) {
                String segment = segments[i];
                if (segment == null || segment.isBlank()) {
                    continue;
                }
                IProject candidateProject = root.getProject(segment);
                if (candidateProject == null || !candidateProject.exists()) {
                    continue;
                }
                int next = i + 1;
                if (next >= segments.length) {
                    continue;
                }
                StringBuilder relative = new StringBuilder();
                for (int j = next; j < segments.length; j++) {
                    if (segments[j] == null || segments[j].isBlank()) {
                        continue;
                    }
                    if (!relative.isEmpty()) {
                        relative.append('/'); //$NON-NLS-1$
                    }
                    relative.append(segments[j]);
                }
                if (relative.isEmpty()) {
                    continue;
                }
                IFile file = candidateProject.getFile(relative.toString());
                if (file != null && file.exists()) {
                    return file;
                }
            }
            return null;
        }

        private String extractSnippet(IFile sourceFile, int line) {
            if (sourceFile == null || !sourceFile.exists() || line < 1) {
                return ""; //$NON-NLS-1$
            }
            String cacheKey = sourceFile.getFullPath().toString();
            List<String> lines = fileLinesCache.get(cacheKey);
            if (lines == null) {
                lines = readFileLines(sourceFile);
                fileLinesCache.put(cacheKey, lines);
            }
            if (line > lines.size()) {
                return ""; //$NON-NLS-1$
            }
            String raw = lines.get(line - 1);
            if (raw == null) {
                return ""; //$NON-NLS-1$
            }
            String trimmed = raw.trim();
            if (trimmed.isBlank()) {
                return ""; //$NON-NLS-1$
            }
            return trimmed.length() > 240 ? trimmed.substring(0, 240) : trimmed;
        }

        private List<String> readFileLines(IFile sourceFile) {
            try (InputStream in = sourceFile.getContents()) {
                String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return List.of(content.split("\\R", -1)); //$NON-NLS-1$
            } catch (Exception e) {
                return List.of();
            }
        }

        private void add(String category, String path, int line, String snippet) {
            if (!dedup.add(new ReferenceKey(category, path, line, snippet))) {
                return;
            }
            if (references.size() >= limit) {
                truncated = true;
                return;
            }
            references.add(new ReferenceSearchResult.ReferenceItem(category, path, line, snippet));
        }
    }
}

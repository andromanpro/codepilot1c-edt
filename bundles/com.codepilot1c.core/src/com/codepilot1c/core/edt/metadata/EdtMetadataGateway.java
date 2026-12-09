package com.codepilot1c.core.edt.metadata;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleException;
import org.osgi.framework.InvalidSyntaxException;

import com._1c.g5.v8.bm.integration.IBmPlatformGlobalEditingContext;
import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;
import com._1c.g5.v8.dt.core.filesystem.IQualifiedNameFilePathConverter;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProjectManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProjectManager;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.form.service.FormItemInformationService;
import com._1c.g5.v8.dt.form.service.item.IFormItemManagementService;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.platform.version.Version;
import com.codepilot1c.core.internal.VibeCorePlugin;

/**
 * Access to EDT runtime services.
 */
public class EdtMetadataGateway {

    private volatile FormItemInformationServiceCache formItemInformationServiceCache;

    private record FormItemInformationServiceCache(
            Object injector,
            FormItemInformationService service
    ) {
    }

    public IProject resolveProject(String projectName) {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        if (workspace == null || projectName == null || projectName.isBlank()) {
            return null;
        }
        return workspace.getRoot().getProject(projectName);
    }

    public IConfigurationProvider getConfigurationProvider() {
        VibeCorePlugin plugin = requirePlugin();
        IConfigurationProvider service = plugin.getConfigurationProvider();
        if (service == null) {
            throw serviceUnavailable("IConfigurationProvider"); //$NON-NLS-1$
        }
        return service;
    }

    public IBmModelManager getBmModelManager() {
        VibeCorePlugin plugin = requirePlugin();
        IBmModelManager service = plugin.getBmModelManager();
        if (service == null) {
            throw serviceUnavailable("IBmModelManager"); //$NON-NLS-1$
        }
        return service;
    }

    public IDtProjectManager getDtProjectManager() {
        VibeCorePlugin plugin = requirePlugin();
        IDtProjectManager service = plugin.getDtProjectManager();
        if (service == null) {
            throw serviceUnavailable("IDtProjectManager"); //$NON-NLS-1$
        }
        return service;
    }

    public IV8ProjectManager getV8ProjectManager() {
        VibeCorePlugin plugin = requirePlugin();
        IV8ProjectManager service = plugin.getV8ProjectManager();
        if (service == null) {
            throw serviceUnavailable("IV8ProjectManager"); //$NON-NLS-1$
        }
        return service;
    }

    public IExtensionProjectManager getExtensionProjectManager() {
        VibeCorePlugin plugin = requirePlugin();
        IExtensionProjectManager service = plugin.getExtensionProjectManager();
        if (service == null) {
            throw serviceUnavailable("IExtensionProjectManager"); //$NON-NLS-1$
        }
        return service;
    }

    public IExternalObjectProjectManager getExternalObjectProjectManager() {
        VibeCorePlugin plugin = requirePlugin();
        IExternalObjectProjectManager service = plugin.getExternalObjectProjectManager();
        if (service == null) {
            throw serviceUnavailable("IExternalObjectProjectManager"); //$NON-NLS-1$
        }
        return service;
    }

    public IModelObjectAdopter getModelObjectAdopter() {
        VibeCorePlugin plugin = requirePlugin();
        IModelObjectAdopter service = plugin.getModelObjectAdopter();
        if (service == null) {
            throw serviceUnavailable("IModelObjectAdopter"); //$NON-NLS-1$
        }
        return service;
    }

    public IMdAdoptedPropertyAccess getMdAdoptedPropertyAccess() {
        VibeCorePlugin plugin = requirePlugin();
        IMdAdoptedPropertyAccess service = plugin.getMdAdoptedPropertyAccess();
        if (service == null) {
            throw serviceUnavailable("IMdAdoptedPropertyAccess"); //$NON-NLS-1$
        }
        return service;
    }

    public IDerivedDataManagerProvider getDerivedDataManagerProvider() {
        VibeCorePlugin plugin = requirePlugin();
        IDerivedDataManagerProvider service = plugin.getDerivedDataManagerProvider();
        if (service == null) {
            throw serviceUnavailable("IDerivedDataManagerProvider"); //$NON-NLS-1$
        }
        return service;
    }

    public ITopObjectFqnGenerator getTopObjectFqnGenerator() {
        VibeCorePlugin plugin = requirePlugin();
        ITopObjectFqnGenerator service = plugin.getTopObjectFqnGenerator();
        if (service == null) {
            throw serviceUnavailable("ITopObjectFqnGenerator"); //$NON-NLS-1$
        }
        return service;
    }

    public IQualifiedNameFilePathConverter getQualifiedNameFilePathConverter() {
        Object injector = EdtPluginInjectorLocator.pluginInjector(
                "com._1c.g5.v8.dt.core", "com._1c.g5.v8.dt.internal.core.V8CorePlugin"); //$NON-NLS-1$ //$NON-NLS-2$
        return EdtPluginInjectorLocator.service(injector, IQualifiedNameFilePathConverter.class);
    }

    IResourceLookup getResourceLookup() {
        Object injector = EdtPluginInjectorLocator.pluginInjector(
                "com._1c.g5.v8.dt.core", "com._1c.g5.v8.dt.internal.core.V8CorePlugin"); //$NON-NLS-1$ //$NON-NLS-2$
        return EdtPluginInjectorLocator.service(injector, IResourceLookup.class);
    }

    public BmAwareResourceSetProvider getResourceSetProvider() {
        VibeCorePlugin plugin = requirePlugin();
        BmAwareResourceSetProvider service = plugin.getResourceSetProvider();
        if (service == null) {
            throw serviceUnavailable("BmAwareResourceSetProvider"); //$NON-NLS-1$
        }
        return service;
    }

    /**
     * Returns the form item information service assembled by the EDT form
     * plug-in injector. The service has Guice-injected runtime-version support
     * and keeps EDT's per-version event/type caches between calls.
     */
    public FormItemInformationService getFormItemInformationService() {
        Object injector = EdtPluginInjectorLocator.formInjector();
        FormItemInformationServiceCache cached = formItemInformationServiceCache;
        if (cached != null && cached.injector() == injector) {
            return cached.service();
        }
        synchronized (this) {
            cached = formItemInformationServiceCache;
            if (cached != null && cached.injector() == injector) {
                return cached.service();
            }
            FormItemInformationService service =
                    EdtPluginInjectorLocator.service(injector, FormItemInformationService.class);
            formItemInformationServiceCache = new FormItemInformationServiceCache(injector, service);
            return service;
        }
    }

    IFormItemManagementService getFormItemManagementService() {
        try {
            return EdtPluginInjectorLocator.service(
                    EdtPluginInjectorLocator.formInjector(), IFormItemManagementService.class);
        } catch (MetadataOperationException failure) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Native EDT form item service is unavailable; no manual fallback was applied", false, failure);
        }
    }

    <T extends EObject> T createFormModelObject(EClass type, EObject owner, Version version) {
        Bundle bundle = Platform.getBundle("com._1c.g5.v8.dt.form");
        if (bundle == null) {
            throw serviceUnavailable("EDT form bundle");
        }
        try {
            if (bundle.getState() != Bundle.ACTIVE) {
                bundle.start(Bundle.START_TRANSIENT);
            }
            var context = bundle.getBundleContext();
            var references = context.getServiceReferences(IModelObjectFactory.class,
                    "(service.name=FormModelObjectFactory)");
            if (references.isEmpty()) {
                throw serviceUnavailable("EDT FormModelObjectFactory");
            }
            var reference = references.iterator().next();
            IModelObjectFactory factory = context.getService(reference);
            try {
                if (factory == null) {
                    throw serviceUnavailable("EDT FormModelObjectFactory");
                }
                return factory.create(type, owner, version);
            } finally {
                context.ungetService(reference);
            }
        } catch (BundleException | InvalidSyntaxException failure) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve EDT form initialization", false, failure);
        }
    }

    public Version resolvePlatformVersion(IProject project) {
        try {
            IV8ProjectManager v8ProjectManager = getV8ProjectManager();
            if (project != null) {
                IV8Project v8Project = v8ProjectManager.getProject(project);
                if (v8Project != null && v8Project.getVersion() != null) {
                    return v8Project.getVersion();
                }
            }
            for (IV8Project candidate : v8ProjectManager.getProjects(IV8Project.class)) {
                if (candidate != null && candidate.getVersion() != null) {
                    return candidate.getVersion();
                }
            }
        } catch (RuntimeException e) {
            // Fall back to latest when V8 project manager is not available.
        }
        return Version.LATEST;
    }

    public IBmPlatformGlobalEditingContext getGlobalEditingContext() {
        IBmPlatformGlobalEditingContext service = getBmModelManager().getGlobalEditingContext();
        if (service == null) {
            throw serviceUnavailable("IBmPlatformGlobalEditingContext"); //$NON-NLS-1$
        }
        return service;
    }

    public void ensureValidationRuntimeAvailable() {
        // Validation requires access to project/configuration/readiness services.
        getConfigurationProvider();
        getDtProjectManager();
        getDerivedDataManagerProvider();
    }

    public void ensureMutationRuntimeAvailable() {
        // Mutation requires BM transaction services in addition to validation baseline.
        ensureValidationRuntimeAvailable();
        getBmModelManager();
        getGlobalEditingContext();
    }

    public void ensureWorkspaceRuntimeAvailable() {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        if (workspace == null || workspace.getRoot() == null) {
            throw serviceUnavailable("ResourcesPlugin workspace"); //$NON-NLS-1$
        }
    }

    /**
     * Verifies that every named global 1C:EDT service the semantic surface depends on is
     * published.
     *
     * <p>These are the services 1C:EDT registers once its managed initialization has activated
     * the {@code com._1c.g5.wiring.serviceProvider} bundles, independently of any project. The
     * project-bound mutation runtime is deliberately excluded - see
     * {@link #ensureMutationRuntimeAvailable()}.</p>
     *
     * @throws MetadataOperationException naming the first missing service
     */
    public void ensureEdtServicesAvailable() {
        getConfigurationProvider();
        getDtProjectManager();
        getDerivedDataManagerProvider();
        getBmModelManager();
        getV8ProjectManager();
    }

    /**
     * Exercises a real, no-write 1C:EDT metadata capability.
     *
     * <p>A non-null service reference only proves the OSGi registration happened; this call also
     * proves the service answers. Enumeration is the smallest read that touches the project and
     * configuration model without opening a transaction or writing anything, and it is correct on
     * an empty workspace, where both collections are simply empty.</p>
     *
     * @throws MetadataOperationException when the capability is unavailable
     */
    public void ensureMetadataReadCapability() {
        try {
            getDtProjectManager().getDtProjects();
            getV8ProjectManager().getProjects(IV8Project.class);
        } catch (MetadataOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage()
                    : e.getClass().getSimpleName();
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "EDT metadata read capability is unavailable: " + detail, true, e); //$NON-NLS-1$
        }
    }

    public void ensureExtensionRuntimeAvailable() {
        ensureValidationRuntimeAvailable();
        getV8ProjectManager();
        getExtensionProjectManager();
        getModelObjectAdopter();
        getMdAdoptedPropertyAccess();
    }

    public void ensureExternalObjectRuntimeAvailable() {
        ensureValidationRuntimeAvailable();
        getV8ProjectManager();
        getExternalObjectProjectManager();
    }

    public boolean isEdtAvailable() {
        try {
            ensureMutationRuntimeAvailable();
            return true;
        } catch (MetadataOperationException e) {
            return false;
        }
    }

    private VibeCorePlugin requirePlugin() {
        VibeCorePlugin plugin = VibeCorePlugin.getDefault();
        if (plugin == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "VibeCorePlugin is not initialized", false); //$NON-NLS-1$
        }
        return plugin;
    }

    private MetadataOperationException serviceUnavailable(String serviceName) {
        return new MetadataOperationException(
                MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                serviceName + " is unavailable in EDT runtime", false); //$NON-NLS-1$
    }
}

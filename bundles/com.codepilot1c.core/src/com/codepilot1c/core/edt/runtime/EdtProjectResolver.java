package com.codepilot1c.core.edt.runtime;

import java.io.File;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;

/**
 * Resolves project/runtime launch inputs from EDT workspace state.
 */
public class EdtProjectResolver {

    private final EdtRuntimeService runtimeService;
    private final EdtLaunchConfigurationService launchConfigurationService;
    private final EdtMetadataGateway metadataGateway;

    public EdtProjectResolver() {
        this(new EdtRuntimeService(), new EdtLaunchConfigurationService());
    }

    EdtProjectResolver(EdtRuntimeService runtimeService,
            EdtLaunchConfigurationService launchConfigurationService) {
        this(runtimeService, launchConfigurationService, new EdtMetadataGateway());
    }

    EdtProjectResolver(EdtRuntimeService runtimeService,
            EdtLaunchConfigurationService launchConfigurationService, EdtMetadataGateway metadataGateway) {
        this.runtimeService = runtimeService;
        this.launchConfigurationService = launchConfigurationService;
        this.metadataGateway = metadataGateway;
    }

    /** Resolve the native owner of a test infobase without changing the caller's project scope. */
    public String resolveTestRuntimeProjectName(String projectName, File workspaceRoot) {
        if (projectName == null || projectName.isBlank() || workspaceRoot == null) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "project_name and workspace are required");
        }
        IProject project = metadataGateway.resolveProject(projectName);
        requireOpenTestProject(project);
        var manager = metadataGateway.getV8ProjectManager();
        IV8Project model = manager.getProject(projectName);
        if (model == null) {
            model = manager.getProjects(IV8Project.class).stream()
                    .filter(candidate -> candidate != null && candidate.getProject() != null
                            && projectName.equals(candidate.getProject().getName()))
                    .findFirst().orElse(null);
        }
        if (model == null) {
            throw new EdtToolException(EdtToolErrorCode.EDT_NOT_READY, "The EDT project model is unavailable");
        }
        IProject owner;
        if (model instanceof IExtensionProject extension) {
            owner = extension.getParentProject();
        } else if (model instanceof IExternalObjectProject external) {
            owner = external.getParentProject();
        } else {
            return projectName;
        }
        requireOpenTestProject(owner);
        if (projectName.equals(owner.getName())) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "A child EDT project cannot be its own parent");
        }
        return owner.getName();
    }

    private static void requireOpenTestProject(IProject project) {
        if (project == null || !project.exists()) {
            throw new EdtToolException(EdtToolErrorCode.PROJECT_NOT_FOUND, "The EDT test project or its parent was not found");
        }
        if (!project.isOpen()) {
            throw new EdtToolException(EdtToolErrorCode.EDT_NOT_READY, "The EDT test project or its parent is closed");
        }
    }

    public EdtResolvedLaunchInputs resolveLaunchInputs(String projectName, File workspaceRoot) {
        InfobaseReference infobase = resolveInfobase(projectName, workspaceRoot);
        var launchConfiguration = resolveRuntimeClientConfiguration(projectName, workspaceRoot);
        if (launchConfiguration == null) {
            throw new EdtToolException(EdtToolErrorCode.LAUNCH_CONFIG_NOT_FOUND,
                    "EDT launch configuration not found for project: " + projectName); //$NON-NLS-1$
        }
        if (!launchConfiguration.runtimeInstallationUseAuto()
                && (launchConfiguration.runtimeVersion() == null || launchConfiguration.runtimeVersion().isBlank())) {
            throw new EdtToolException(EdtToolErrorCode.RUNTIME_VERSION_NOT_FOUND,
                    "EDT launch configuration does not define runtime version"); //$NON-NLS-1$
        }

        EdtRuntimeService.AccessSettings accessSettings = runtimeService.resolveAccessSettings(infobase);
        String runtimeVersion = launchConfiguration.runtimeInstallationUseAuto()
                ? null
                : launchConfiguration.runtimeVersion();
        try {
            return new EdtResolvedLaunchInputs(
                    workspaceRoot,
                    projectName,
                    infobase,
                    launchConfiguration,
                    runtimeVersion,
                    launchConfiguration.runtimeInstallationUseAuto(),
                    runtimeService.resolveThickClientInfo(infobase, runtimeVersion),
                    accessSettings);
        } catch (IllegalStateException e) {
            throw new EdtToolException(EdtToolErrorCode.RUNTIME_NOT_RESOLVED,
                    "Failed to resolve EDT runtime: " + e.getMessage(), e); //$NON-NLS-1$
        }
    }

    public InfobaseReference resolveInfobase(String projectName, File workspaceRoot) {
        requireProject(projectName, workspaceRoot);
        try {
            return runtimeService.resolveDefaultInfobase(projectName);
        } catch (IllegalStateException e) {
            throw mapInfobaseFailure(projectName, e);
        }
    }

    public EdtLaunchConfigurationService.LaunchConfigurationSettings resolveRuntimeClientConfiguration(
            String projectName, File workspaceRoot) {
        try {
            return launchConfigurationService.resolveRuntimeClientConfiguration(projectName, workspaceRoot);
        } catch (Exception e) {
            throw new EdtToolException(EdtToolErrorCode.LAUNCH_CONFIG_NOT_FOUND,
                    "Failed to read EDT launch configuration: " + e.getMessage(), e);
        }
    }

    private void requireProject(String projectName, File workspaceRoot) {
        if (projectName == null || projectName.isBlank()) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "project_name is required"); //$NON-NLS-1$
        }
        if (workspaceRoot == null) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "workspace root is unavailable"); //$NON-NLS-1$
        }
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace() == null ? null : ResourcesPlugin.getWorkspace().getRoot();
        IProject project = root == null ? null : root.getProject(projectName);
        if (project == null || !project.exists()) {
            throw new EdtToolException(EdtToolErrorCode.PROJECT_NOT_FOUND,
                    "EDT project not found: " + projectName); //$NON-NLS-1$
        }
    }

    private EdtToolException mapInfobaseFailure(String projectName, IllegalStateException e) {
        String message = e.getMessage();
        if (message != null && message.startsWith("Infobase association not found")) { //$NON-NLS-1$
            return new EdtToolException(EdtToolErrorCode.INFOBASE_ASSOCIATION_NOT_FOUND,
                    "Infobase association not found for project: " + projectName, e); //$NON-NLS-1$
        }
        if (message != null && message.startsWith("Infobase reference not found")) { //$NON-NLS-1$
            return new EdtToolException(EdtToolErrorCode.INFOBASE_NOT_FOUND,
                    "Infobase reference not found for project: " + projectName, e); //$NON-NLS-1$
        }
        return new EdtToolException(EdtToolErrorCode.INFOBASE_NOT_FOUND,
                "Failed to resolve EDT infobase: " + message, e); //$NON-NLS-1$
    }
}

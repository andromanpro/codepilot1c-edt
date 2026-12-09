package com.codepilot1c.core.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;

/** Removes only the Eclipse project registration. Source files are never deleted. */
public class WorkspaceProjectRemovalService {
    private static final long ADMISSION_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long NATIVE_REMOVAL_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    private final LongSupplier nanoTime;
    private final Predicate<IProject> nativeProjectRegistered;

    public record Result(String status, String projectName, String location, boolean registered,
            boolean open, boolean canRemove, List<String> blockers, boolean sourceFilesPreserved) { }

    public WorkspaceProjectRemovalService() {
        this(System::nanoTime, project -> new EdtMetadataGateway().getV8ProjectManager()
                .getProjects(IV8Project.class).stream().anyMatch(nativeProject -> project.equals(nativeProject.getProject())));
    }

    WorkspaceProjectRemovalService(LongSupplier nanoTime, Predicate<IProject> nativeProjectRegistered) {
        this.nanoTime = nanoTime;
        this.nativeProjectRegistered = nativeProjectRegistered;
    }

    public Result remove(String name, boolean dryRun, String expectedLocation) throws CoreException {
        return remove(ResourcesPlugin.getWorkspace(), name, dryRun, expectedLocation);
    }

    public Result remove(IWorkspace workspace, String name, boolean dryRun, String expectedLocation)
            throws CoreException {
        if (workspace == null || name == null || name.isBlank()
                || !workspace.validateName(name, IResource.PROJECT).isOK()) {
            throw new IllegalArgumentException("An exact valid workspace project name is required");
        }
        long started = nanoTime.getAsLong();
        IProject project = workspace.getRoot().getProject(name);
        Result before = inspect(project);
        if (dryRun || !before.registered()) {
            return before;
        }
        if (expectedLocation == null || expectedLocation.isBlank()
                || !Path.of(before.location()).equals(Path.of(expectedLocation).toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("expected_location must match the location returned by dry_run");
        }
        if (!before.canRemove()) {
            throw new IllegalStateException("Project removal blocked: " + String.join("; ", before.blockers()));
        }
        var admission = new NullProgressMonitor() {
            private volatile boolean mutationStarted;

            @Override public boolean isCanceled() {
                return super.isCanceled()
                        || !mutationStarted && nanoTime.getAsLong() - started >= ADMISSION_TIMEOUT_NANOS;
            }

            void startMutation() {
                if (isCanceled()) {
                    throw new OperationCanceledException();
                }
                mutationStarted = true;
            }

            boolean mutationStarted() {
                return mutationStarted;
            }
        };
        try {
            workspace.run(monitor -> {
                Result current = inspect(project);
                if (!current.registered() || !current.canRemove()
                        || !before.location().equals(current.location())) {
                    throw new IllegalStateException("Project changed after inspection; repeat dry_run");
                }
                // Expire an unstarted request even if the scheduling rule became available at the deadline.
                admission.startMutation();
                // Native removal updates Eclipse and EDT listeners and retains the project files.
                project.delete(false, false, monitor);
            }, workspace.getRoot(), IWorkspace.AVOID_UPDATE, admission);
        } catch (OperationCanceledException cancelled) {
            if (admission.mutationStarted()) {
                throw cancelled;
            }
            throw new IllegalStateException("Workspace admission cancelled before project removal; repeat dry_run",
                    cancelled);
        }
        // EDT handles the Eclipse deletion in an asynchronous lifecycle job. Wait outside the workspace rule.
        awaitNativeRemoval(project);
        boolean retained = Files.isRegularFile(Path.of(before.location(), ".project"));
        if (project.exists() || !retained) {
            throw new IllegalStateException("Project removal postcondition failed: registration or source state differs");
        }
        return new Result("removed", name, before.location(), false, false, false, List.of(), true);
    }

    private void awaitNativeRemoval(IProject project) {
        long started = nanoTime.getAsLong();
        while (nativeProjectRegistered.test(project)) {
            if (nanoTime.getAsLong() - started >= NATIVE_REMOVAL_TIMEOUT_NANOS) {
                throw new IllegalStateException("Eclipse unregistered the project, but EDT still reports it after removal");
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Eclipse unregistered the project, but waiting for EDT was interrupted",
                        interrupted);
            }
        }
    }

    protected Result inspect(IProject project) throws CoreException {
        if (!project.exists()) {
            return new Result("not_found", project.getName(), "", false, false, false, List.of(), true);
        }
        if (project.getLocation() == null) {
            throw new IllegalStateException("Project has no local location; removal is not supported");
        }
        String location = project.getLocation().toFile().toPath().toAbsolutePath().normalize().toString();
        TreeSet<String> blockers = new TreeSet<>();
        for (IProject referring : project.getReferencingProjects()) {
            if (referring.exists()) {
                blockers.add("Referenced by project: " + referring.getName());
            }
        }
        blockers.addAll(additionalBlockers(project));
        if (!Files.isRegularFile(Path.of(location, ".project"))) {
            blockers.add("Source .project file is unavailable");
        }
        return new Result("preview", project.getName(), location, true, project.isOpen(),
                blockers.isEmpty(), List.copyOf(blockers), true);
    }

    /** Runtime checks are injectable so tests can drive the real removal algorithm headlessly. */
    protected List<String> additionalBlockers(IProject project) throws CoreException {
        List<String> blockers = new ArrayList<>();
        for (IExtensionProject extension : new EdtMetadataGateway().getV8ProjectManager()
                .getProjects(IExtensionProject.class)) {
            if (project.equals(extension.getParentProject()) && extension.getProject().exists()) {
                blockers.add("Base configuration of extension: " + extension.getProject().getName());
            }
        }
        blockers.addAll(unsavedEditors(java.util.Set.of(project.getName()), false));
        return blockers;
    }

    static List<String> unsavedEditors(java.util.Set<String> projects, boolean includeProjectName) {
        List<String> blockers = new ArrayList<>();
        if (PlatformUI.isWorkbenchRunning()) {
            PlatformUI.getWorkbench().getDisplay().syncExec(() -> {
                for (var window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
                    for (var page : window.getPages()) {
                        for (IEditorPart editor : page.getDirtyEditors()) {
                            IFile file = editor.getEditorInput().getAdapter(IFile.class);
                            if (file != null && projects.contains(file.getProject().getName())) {
                                String owner = includeProjectName ? file.getProject().getName() + ": " : "";
                                blockers.add("Unsaved editor: " + owner + editor.getTitle());
                            }
                        }
                    }
                }
            });
        }
        return blockers;
    }
}

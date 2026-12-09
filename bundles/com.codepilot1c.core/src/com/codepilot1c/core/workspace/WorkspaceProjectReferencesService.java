package com.codepilot1c.core.workspace;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.google.gson.Gson;

/** Inspects project references and adds one static reference through the Eclipse owner API. */
public class WorkspaceProjectReferencesService {

    public record State(String projectName, String location, List<String> staticReferences,
            List<String> dynamicReferences, List<String> effectiveReferences, String stateSha256) { }

    public record AddResult(State before, State after, String referencedProject, boolean dryRun,
            boolean changed, boolean alreadyPresent, List<String> plannedStaticReferences) { }

    public State inspect(String projectName) throws CoreException {
        return inspect(ResourcesPlugin.getWorkspace(), projectName);
    }

    public State inspect(IWorkspace workspace, String projectName) throws CoreException {
        return state(requireProject(workspace, projectName));
    }

    public AddResult add(String projectName, String referencedProject, boolean dryRun,
            String expectedStateSha256) throws CoreException {
        return add(ResourcesPlugin.getWorkspace(), projectName, referencedProject, dryRun, expectedStateSha256);
    }

    public AddResult add(IWorkspace workspace, String projectName, String referencedProject, boolean dryRun,
            String expectedStateSha256) throws CoreException {
        IProject project = requireProject(workspace, projectName);
        IProject dependency = requireProject(workspace, referencedProject);
        ensureAcyclic(project, dependency);
        State before = state(project);
        boolean present = before.effectiveReferences().contains(referencedProject);
        List<String> planned = plannedReferences(before, referencedProject, present);
        if (dryRun) {
            return new AddResult(before, before, referencedProject, true, false, present, planned);
        }
        if (expectedStateSha256 == null || expectedStateSha256.isBlank()) {
            throw new IllegalArgumentException("expected_state_sha256 from inspect or dry-run add is required");
        }

        AtomicReference<AddResult> result = new AtomicReference<>();
        workspace.run(monitor -> {
            IProject currentProject = requireProject(workspace, projectName);
            IProject currentDependency = requireProject(workspace, referencedProject);
            State current = state(currentProject);
            ensureAcyclic(currentProject, currentDependency);
            if (current.effectiveReferences().contains(referencedProject)) {
                result.set(new AddResult(current, current, referencedProject, false, false, true,
                        current.staticReferences()));
                return;
            }
            if (!expectedStateSha256.equals(current.stateSha256())) {
                throw new IllegalStateException("Project references changed; repeat inspect and dry-run add");
            }
            IProjectDescription description = currentProject.getDescription();
            List<IProject> references = new ArrayList<>(Arrays.asList(description.getReferencedProjects()));
            references.add(currentDependency);
            description.setReferencedProjects(references.toArray(IProject[]::new));
            currentProject.setDescription(description, monitor);

            State after = state(currentProject);
            List<String> expectedReferences = plannedReferences(current, referencedProject, false);
            if (!after.staticReferences().equals(expectedReferences)) {
                throw new IllegalStateException("Project reference postcondition failed; inspect before retrying");
            }
            result.set(new AddResult(current, after, referencedProject, false, true, false, expectedReferences));
        }, workspace.getRoot(), IWorkspace.AVOID_UPDATE, new NullProgressMonitor());
        return result.get();
    }

    private IProject requireProject(IWorkspace workspace, String name) {
        if (workspace == null || name == null || name.isBlank()
                || !workspace.validateName(name, IResource.PROJECT).isOK()) {
            throw new IllegalArgumentException("An exact valid workspace project name is required");
        }
        IProject project = workspace.getRoot().getProject(name);
        if (project == null || project.getWorkspace() != workspace || !name.equals(project.getName())
                || !project.exists() || !project.isOpen()) {
            throw new IllegalArgumentException("Existing open project in this workspace is required: " + name);
        }
        return project;
    }

    private State state(IProject project) throws CoreException {
        IProjectDescription description = project.getDescription();
        List<String> staticReferences = names(description.getReferencedProjects());
        List<String> dynamicReferences = names(description.getDynamicReferences()).stream().sorted().toList();
        List<String> effectiveReferences = names(project.getReferencedProjects()).stream().sorted().toList();
        String location = project.getLocation() == null ? "" : project.getLocation().toOSString();
        String json = new Gson().toJson(List.of(project.getName(), location,
                staticReferences, dynamicReferences, effectiveReferences));
        return new State(project.getName(), location, staticReferences, dynamicReferences,
                effectiveReferences, sha256(json));
    }

    private List<String> names(IProject[] projects) {
        return Arrays.stream(projects).map(IProject::getName).toList();
    }

    private List<String> plannedReferences(State state, String dependency, boolean present) {
        if (present) {
            return state.staticReferences();
        }
        List<String> references = new ArrayList<>(state.staticReferences());
        references.add(dependency);
        return List.copyOf(references);
    }

    private void ensureAcyclic(IProject project, IProject dependency) throws CoreException {
        ArrayDeque<IProject> pending = new ArrayDeque<>();
        Set<IProject> visited = new HashSet<>();
        pending.add(dependency);
        while (!pending.isEmpty()) {
            IProject current = pending.removeFirst();
            if (project.equals(current)) {
                throw new IllegalArgumentException("Project reference would create a self-reference or cycle");
            }
            if (visited.add(current) && current.exists()) {
                pending.addAll(Arrays.asList(current.getReferencedProjects()));
            }
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}

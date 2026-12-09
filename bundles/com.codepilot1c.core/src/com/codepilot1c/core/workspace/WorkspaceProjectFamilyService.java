// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.Manifest;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.codepilot1c.core.edt.infobase.InfobaseWorkflow;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry;
import com.google.gson.Gson;

/** Opens a requested family and closes other projects through Eclipse, keeping registrations. */
public final class WorkspaceProjectFamilyService {
    private static final Gson JSON = new Gson();

    record Project(boolean open, List<String> dependencies, String location) { }

    public record Plan(List<String> roots, List<String> selected, List<String> openOrder,
            List<String> closeOrder, List<String> blockers, String planSha256) { }

    public record Result(Plan plan, boolean applied) { }

    public Result switchFamily(List<String> roots, boolean dryRun, String expectedPlanSha256)
            throws CoreException, IOException {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        Plan initial = preview(workspace, roots);
        if (dryRun) {
            return new Result(initial, false);
        }
        if (!initial.planSha256().equals(expectedPlanSha256)) {
            throw new IllegalStateException("Workspace changed; repeat the project family preview");
        }
        if (!initial.blockers().isEmpty()) {
            throw new IllegalStateException(String.join("; ", initial.blockers()));
        }

        // Acquire the same project keys as native infobase operations. Workspace scheduling below
        // serializes resource mutations and rechecks the dependency and open-state snapshot.
        var keys = new TreeSet<String>();
        initial.openOrder().forEach(name -> keys.add("project:" + name));
        initial.closeOrder().forEach(name -> keys.add("project:" + name));
        try (var lease = new InfobaseWorkflow(List.copyOf(keys), progress -> { })) {
            var dirty = WorkspaceProjectRemovalService.unsavedEditors(Set.copyOf(initial.closeOrder()), true);
            if (!dirty.isEmpty()) {
                throw new IllegalStateException(String.join("; ", dirty));
            }
            workspace.run(monitor -> {
                Plan current;
                try {
                    current = plan(roots, snapshot(workspace), List.of());
                } catch (IOException changed) {
                    throw new IllegalStateException("Cannot re-read project dependencies", changed);
                }
                List<String> blockers = activeBlockers(current);
                if (!blockers.isEmpty()) {
                    throw new IllegalStateException(String.join("; ", blockers));
                }
                if (!initial.planSha256().equals(current.planSha256())) {
                    throw new IllegalStateException("Workspace changed; repeat the project family preview");
                }
                apply(workspace, current);
            }, workspace.getRoot(), IWorkspace.AVOID_UPDATE, new NullProgressMonitor());
        }
        return new Result(initial, true);
    }

    private Plan preview(IWorkspace workspace, List<String> roots) throws IOException, CoreException {
        var projects = snapshot(workspace);
        Plan before = plan(roots, projects, List.of());
        var blockers = new ArrayList<>(activeBlockers(before));
        blockers.addAll(WorkspaceProjectRemovalService.unsavedEditors(Set.copyOf(before.closeOrder()), true));
        return plan(roots, projects, blockers.stream().sorted().toList());
    }

    private static List<String> activeBlockers(Plan plan) {
        if (plan.openOrder().isEmpty() && plan.closeOrder().isEmpty()) {
            return List.of();
        }
        var result = new ArrayList<String>();
        if (BackgroundJobRegistry.getInstance().hasActiveJobs()) {
            result.add("A background EDT operation is active; wait for its result before switching");
        }
        List<String> leased = InfobaseWorkflow.projectsOwnedByAnotherThread(plan.closeOrder());
        if (!leased.isEmpty()) {
            result.add("Projects in use by another infobase operation: " + leased);
        }
        return result;
    }

    private static Map<String, Project> snapshot(IWorkspace workspace) throws IOException, CoreException {
        var projects = new TreeMap<String, Project>();
        for (IProject project : workspace.getRoot().getProjects()) {
            if (project.getLocation() == null) {
                throw new IllegalStateException("Project has no local location: " + project.getName());
            }
            Path location = project.getLocation().toFile().toPath();
            var dependencies = new TreeSet<String>();
            var description = project.isOpen() ? project.getDescription()
                    : workspace.loadProjectDescription(project.getLocation().append(".project"));
            for (IProject reference : description.getReferencedProjects()) {
                dependencies.add(reference.getName());
            }
            for (IProject reference : description.getDynamicReferences()) {
                dependencies.add(reference.getName());
            }
            Path manifest = location.resolve("DT-INF/PROJECT.PMF");
            if (Files.exists(manifest)) {
                try (var input = Files.newInputStream(manifest)) {
                    String base = new Manifest(input).getMainAttributes().getValue("Base-Project");
                    if (base != null && !base.isBlank()) {
                        dependencies.add(base.strip());
                    }
                }
            }
            projects.put(project.getName(), new Project(project.isOpen(), List.copyOf(dependencies),
                    location.toAbsolutePath().normalize().toString()));
        }
        return projects;
    }

    static Plan plan(List<String> roots, Map<String, Project> projects, List<String> blockers) {
        if (roots.isEmpty() || roots.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Select at least one exact project name");
        }
        List<String> requested = List.copyOf(new TreeSet<>(roots));
        var selected = new LinkedHashSet<String>();
        for (String root : requested) {
            visit(root, projects, new LinkedHashSet<>(), selected, null);
        }
        var open = selected.stream().filter(name -> !projects.get(name).open()).toList();
        var closing = new TreeSet<String>();
        projects.forEach((name, project) -> {
            if (project.open() && !selected.contains(name)) {
                closing.add(name);
            }
        });
        var closeDependenciesFirst = new LinkedHashSet<String>();
        for (String project : closing) {
            visit(project, projects, new LinkedHashSet<>(), closeDependenciesFirst, closing);
        }
        var close = new ArrayList<>(closeDependenciesFirst);
        Collections.reverse(close);
        String hash = fingerprint(requested, projects);
        return new Plan(requested, List.copyOf(selected), open, List.copyOf(close), blockers, hash);
    }

    private static void visit(String project, Map<String, Project> projects, Set<String> visiting,
            Set<String> ordered, Set<String> limit) {
        if (ordered.contains(project) || (limit != null && !limit.contains(project))) {
            return;
        }
        Project node = projects.get(project);
        if (node == null) {
            throw new IllegalStateException("Required project is not registered: " + project);
        }
        if (!visiting.add(project)) {
            throw new IllegalStateException("Project dependency cycle: " + visiting + " -> " + project);
        }
        for (String dependency : node.dependencies()) {
            visit(dependency, projects, visiting, ordered, limit);
        }
        visiting.remove(project);
        ordered.add(project);
    }

    private static String fingerprint(List<String> requested, Map<String, Project> projects) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(JSON.toJson(List.of(requested,
                    new TreeMap<>(projects))).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void apply(IWorkspace workspace, Plan plan) throws CoreException {
        var root = workspace.getRoot();
        // Remember each mutation before dispatch so an exception after an actual change can be rolled back.
        var undo = new ArrayList<RunnableWithCoreException>();
        try {
            for (String name : plan.closeOrder()) {
                IProject project = root.getProject(name);
                undo.add(() -> {
                    if (!project.isOpen()) project.open(new NullProgressMonitor());
                });
                project.close(new NullProgressMonitor());
            }
            for (String name : plan.openOrder()) {
                IProject project = root.getProject(name);
                undo.add(() -> {
                    if (project.isOpen()) project.close(new NullProgressMonitor());
                });
                project.open(new NullProgressMonitor());
            }
            if (plan.selected().stream().anyMatch(name -> !root.getProject(name).isOpen())
                    || plan.closeOrder().stream().anyMatch(name -> root.getProject(name).isOpen())) {
                throw new IllegalStateException("The final Eclipse project state differs from the preview");
            }
        } catch (CoreException | RuntimeException error) {
            boolean restored = true;
            for (int index = undo.size() - 1; index >= 0; index--) {
                try {
                    undo.get(index).run();
                } catch (CoreException | RuntimeException rollback) {
                    error.addSuppressed(rollback);
                    restored = false;
                }
            }
            if (!restored) {
                throw new IllegalStateException("Project switch failed and rollback was incomplete. Run preview again.",
                        error);
            }
            throw error;
        }
    }

    @FunctionalInterface
    private interface RunnableWithCoreException {
        void run() throws CoreException;
    }
}

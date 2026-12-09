// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.internal;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.core.lifecycle.ProjectStopType;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStopRequest;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com._1c.g5.wiring.ServiceAccess;
import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.tools.AgentWorkerTool;

/** Runs EDT's project shutdown before the headless application's services disappear. */
final class HeadlessWorkspaceShutdown implements Runnable {

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(HeadlessWorkspaceShutdown.class);
    // EDT 2026.2.2 has no public job family for restoring infobase synchronization.
    private static final String INFOBASE_SYNC_JOB =
            "com._1c.g5.v8.dt.internal.platform.services.core.infobases.sync.InfobaseSynchronizationManager"
            + "$ProjectSynchronizationStateUpdateScheduler$SynchronizationStateUpdateJob";
    private static final long SYNCHRONIZATION_WAIT_SECONDS = 10;

    private final Runnable workerShutdown;
    private final Runnable awaitSynchronization;
    private final Supplier<IProject[]> projects;
    private final Supplier<IWorkspaceOrchestrator> orchestrator;

    HeadlessWorkspaceShutdown() {
        this(() -> {
            try {
                AgentWorkerTool.shutdown();
            } catch (java.io.IOException e) {
                throw new IllegalStateException("Failed to stop embedded worker before workspace shutdown", e);
            }
        }, HeadlessWorkspaceShutdown::awaitInfobaseSynchronization,
                () -> ResourcesPlugin.getWorkspace().getRoot().getProjects(),
                () -> ServiceAccess.get(IWorkspaceOrchestrator.class));
    }

    HeadlessWorkspaceShutdown(Runnable workerShutdown, Runnable awaitSynchronization, Supplier<IProject[]> projects,
            Supplier<IWorkspaceOrchestrator> orchestrator) {
        this.workerShutdown = workerShutdown;
        this.awaitSynchronization = awaitSynchronization;
        this.projects = projects;
        this.orchestrator = orchestrator;
    }

    @Override
    public void run() {
        workerShutdown.run();
        awaitSynchronization.run();
        var requests = Arrays.stream(projects.get())
                .map(project -> new WorkspaceProjectStopRequest(project, ProjectStopType.IDE_SHUTDOWN))
                .toList();
        // EDT orders dependent projects and releases their native synchronization/Designer
        // sessions. IDE_SHUTDOWN retains the projects and application associations for restart.
        orchestrator.get().stopWorkspaceProjects(requests, new NullProgressMonitor());
    }

    private static void awaitInfobaseSynchronization() {
        awaitSynchronizationJobs(Job.getJobManager(), INFOBASE_SYNC_JOB,
                TimeUnit.SECONDS.toNanos(SYNCHRONIZATION_WAIT_SECONDS));
    }

    static void awaitSynchronizationJobs(IJobManager manager, String jobClassName, long waitNanos) {
        long deadline = System.nanoTime() + waitNanos;
        try {
            while (true) {
                Job current = manager.currentJob();
                var pending = Arrays.stream(manager.find(null))
                        .filter(job -> jobClassName.equals(job.getClass().getName()))
                        .filter(job -> job.getState() != Job.NONE && job != current)
                        .findFirst();
                if (pending.isEmpty()) {
                    return;
                }
                long remaining = deadline - System.nanoTime();
                // Stopping the project before this job releases its opening session can
                // leave the Designer agent alive after the EDT framework has exited.
                LOG.debug("Waiting for native infobase synchronization before closing headless workspace");
                if (remaining <= 0 || !pending.get().join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)),
                        new NullProgressMonitor())) {
                    LOG.warn("Infobase synchronization is still active at headless shutdown");
                    return;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LOG.warn("Waiting for infobase synchronization at headless shutdown was interrupted");
        }
    }
}

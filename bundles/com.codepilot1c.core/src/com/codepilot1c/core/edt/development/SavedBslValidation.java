// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.jobs.Job;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com.codepilot1c.core.edt.editor.EdtEditorService;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.internal.VibeCorePlugin;

/** Schedules the active EDT checks for one saved module and verifies the source after completion. */
public final class SavedBslValidation {
    record Revision(String sha256, long stamp, long localTimestamp) {}

    interface Target {
        Revision capture(long deadline) throws Exception;
        void schedule(long deadline) throws Exception;
        boolean await(long waitMs) throws InterruptedException;
    }

    public record Result(String status, String project, String path, String expected_sha256,
            String source_sha256, String final_sha256, boolean scheduled, long elapsed_ms) {}

    private SavedBslValidation() {}

    public static Result run(String projectName, String path, String expectedSha256, int waitMs) throws Exception {
        long started = System.nanoTime();
        String relative = path.replace('\\', '/');
        if (!relative.startsWith("src/") || !relative.toLowerCase(Locale.ROOT).endsWith(".bsl")
                || relative.indexOf(':') >= 0
                || List.of(relative.split("/", -1)).stream().anyMatch(Set.of("", ".", "..")::contains)) {
            throw new IllegalArgumentException("Use an exact project-relative src/... .bsl path");
        }
        var gateway = new EdtMetadataGateway();
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !project.isAccessible()) {
            throw new IllegalArgumentException("Open EDT project required: " + projectName);
        }
        IFile file = project.getFile(new Path(relative));
        if (!file.isAccessible() || file.isLinked(IResource.CHECK_ANCESTORS)) {
            throw new IllegalArgumentException("Select a saved BSL file in the assigned project");
        }
        return verify(projectName, relative, expectedSha256, waitMs, started, new NativeTarget(project, file, gateway));
    }

    static Result verify(String project, String path, String expected, int waitMs, long started, Target target)
            throws Exception {
        if (!expected.matches("[0-9a-fA-F]{64}") || waitMs < 1) {
            throw new IllegalArgumentException("Expected SHA-256 and a positive validation wait are required");
        }
        expected = expected.toLowerCase(Locale.ROOT);
        long deadline = started + TimeUnit.MILLISECONDS.toNanos(waitMs);
        Revision before = null;
        Revision after = null;
        boolean scheduled = false;
        String status;
        try {
            before = target.capture(deadline);
            if (!before.sha256().equals(expected)) {
                status = "stale_source";
            } else {
                remainingMillis(deadline);
                target.schedule(deadline);
                scheduled = true;
                if (target.await(remainingMillis(deadline))) {
                    after = target.capture(deadline);
                    remainingMillis(deadline);
                    status = before.equals(after) ? "completed" : "source_changed";
                } else {
                    status = "timed_out";
                }
            }
        } catch (BudgetElapsed e) {
            status = "timed_out";
        } catch (SourceChanged e) {
            status = "source_changed";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            status = "interrupted";
        }
        return new Result(status, project, path, expected, before == null ? null : before.sha256(),
                after == null ? null : after.sha256(), scheduled,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    private static long remainingMillis(long deadline) throws BudgetElapsed {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new BudgetElapsed();
        }
        return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining));
    }

    private static final class BudgetElapsed extends Exception {}
    private static final class SourceChanged extends Exception {}

    private static void awaitWorkspaceBuild(long deadline) throws BudgetElapsed, InterruptedException {
        remainingMillis(deadline);
        var progress = new NullProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return super.isCanceled() || System.nanoTime() >= deadline;
            }
        };
        try {
            Job.getJobManager().join(ResourcesPlugin.FAMILY_AUTO_BUILD, progress);
            Job.getJobManager().join(ResourcesPlugin.FAMILY_MANUAL_BUILD, progress);
        } catch (OperationCanceledException e) {
            throw new BudgetElapsed();
        }
        remainingMillis(deadline);
    }

    private static final class NativeTarget implements Target {
        private final IProject project;
        private final IFile file;
        private final EdtMetadataGateway gateway;
        private IDerivedDataManager derived;

        NativeTarget(IProject project, IFile file, EdtMetadataGateway gateway) {
            this.project = project;
            this.file = file;
            this.gateway = gateway;
        }

        @Override
        public Revision capture(long deadline) throws Exception {
            remainingMillis(deadline);
            String path = file.getFullPath().toPortableString();
            var sources = EdtEditorService.getInstance().readSources(project.getName(), path).get("sources");
            if (sources instanceof java.util.Map<?, ?> files && files.get(path) instanceof java.util.Map<?, ?> editor
                    && Boolean.TRUE.equals(editor.get("dirty"))) {
                throw new IllegalArgumentException("Save the selected module before validating it");
            }
            long stamp = file.getModificationStamp();
            long timestamp = file.getLocalTimeStamp();
            if (stamp == IResource.NULL_STAMP || !file.isSynchronized(IResource.DEPTH_ZERO)) {
                throw new SourceChanged();
            }
            var digest = MessageDigest.getInstance("SHA-256");
            try (InputStream content = file.getContents()) {
                byte[] buffer = new byte[65536];
                int size;
                while ((size = content.read(buffer)) != -1) {
                    remainingMillis(deadline);
                    digest.update(buffer, 0, size);
                }
            }
            if (stamp != file.getModificationStamp() || timestamp != file.getLocalTimeStamp()
                    || !file.isSynchronized(IResource.DEPTH_ZERO)) {
                throw new SourceChanged();
            }
            return new Revision(HexFormat.of().formatHex(digest.digest()), stamp, timestamp);
        }

        @Override
        public void schedule(long deadline) throws Exception {
            VibeCorePlugin plugin = VibeCorePlugin.getDefault();
            if (plugin == null || plugin.getCheckScheduler() == null || plugin.getCheckRepository() == null) {
                throw new IllegalStateException("EDT check scheduler is unavailable");
            }
            if (plugin.getCheckRepository().isMassiveCheckProcessDisabled(project)) {
                throw new IllegalStateException("EDT checks are disabled for the selected project");
            }
            var dtProject = gateway.getDtProjectManager().getDtProject(project);
            if (dtProject == null || !gateway.getV8ProjectManager().isServiceContextActive(project)) {
                throw new IllegalStateException("The selected EDT project is still loading");
            }
            derived = gateway.getDerivedDataManagerProvider().get(dtProject);
            if (derived == null) {
                throw new IllegalStateException("EDT validation pipeline is unavailable");
            }
            // The workspace builder publishes the changed module to Xtext before EDT can check it.
            awaitWorkspaceBuild(deadline);
            plugin.getCheckScheduler().scheduleValidation(project, Set.of(),
                    List.of(file.getFullPath().toPortableString()), new NullProgressMonitor());
        }

        @Override
        public boolean await(long waitMs) throws InterruptedException {
            return derived.waitAllComputations(waitMs) && derived.isAllComputed();
        }
    }
}

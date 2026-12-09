/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.tools.file;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;

/** Host-owned first creations for one attempt. Subsequent writes use the existing tools. */
public final class InitialFileCreationTracker {
    private final Set<Path> pending = new HashSet<>();

    public InitialFileCreationTracker(Set<Path> initiallyAbsent) {
        for (Path file : initiallyAbsent) pending.add(file.toAbsolutePath().normalize());
    }

    public synchronized boolean requiresCreation(Path file) {
        return pending.contains(file.toAbsolutePath().normalize());
    }

    /** Records an artifact observed absent before a successful host-owned native metadata operation. */
    public synchronized boolean recordNativeCreation(Path expected, IFile file) {
        if (!file.exists() || file.getLocation() == null) return false;
        Path assigned = expected.toAbsolutePath().normalize();
        if (!assigned.equals(file.getLocation().toFile().toPath().toAbsolutePath().normalize())) return false;
        return pending.remove(assigned);
    }

    /** Returns null after this attempt has already created the assigned file. */
    public synchronized OutputStream openIfPending(Path file) throws IOException {
        Path assigned = file.toAbsolutePath().normalize();
        if (!pending.contains(assigned)) return null;
        OutputStream output = Files.newOutputStream(assigned,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        // The open created our file. Retain ownership even if writing or closing later fails.
        pending.remove(assigned);
        return output;
    }

    /** Called by file tools only after their existing creation and artifact gates. */
    public boolean createFileIfPending(IFile file, byte[] content) throws CoreException {
        Path location = file.getLocation().toFile().toPath().toAbsolutePath().normalize();
        if (!requiresCreation(location)) return false;
        boolean[] created = {false};
        IWorkspace workspace = file.getWorkspace();
        IWorkspaceRunnable create = monitor -> {
            IStatus validPath = workspace.validatePath(file.getFullPath().toString(), IResource.FILE);
            if (!validPath.isOK()) throw new CoreException(validPath);
            if (!file.getProject().isAccessible() || !file.getParent().isAccessible() || file.getParent().isVirtual()) {
                throw failure("The assigned file's workspace parent is unavailable", null);
            }
            IOException writeFailure = null;
            try (OutputStream output = openIfPending(location)) {
                if (output == null) return;
                created[0] = true;
                output.write(content);
            } catch (IOException failed) {
                writeFailure = failed;
                throw failure("The assigned file could not be created exclusively", failed);
            } finally {
                if (created[0]) {
                    try {
                        file.refreshLocal(IResource.DEPTH_ZERO, monitor);
                        if (!file.exists()) throw failure("The created file is unavailable in the workspace", null);
                    } catch (CoreException refreshFailure) {
                        if (writeFailure == null) throw refreshFailure;
                        writeFailure.addSuppressed(refreshFailure);
                    }
                }
            }
        };
        workspace.run(create, file.getProject(), IWorkspace.AVOID_UPDATE, new NullProgressMonitor());
        return created[0];
    }

    private static CoreException failure(String message, Throwable cause) {
        return new CoreException(new Status(IStatus.ERROR, "com.codepilot1c.core", message, cause));
    }
}

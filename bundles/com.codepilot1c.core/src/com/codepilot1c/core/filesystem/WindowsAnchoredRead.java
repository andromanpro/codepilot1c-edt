// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.filesystem;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.sun.jna.Pointer;

/** Bounded read through a retained chain of Windows directory and file handles. */
final class WindowsAnchoredRead {
    private record Entry(Path path, Pointer handle, Object key) { }

    private WindowsAnchoredRead() { }

    static AnchoredUnixRead.Result read(Path root, Path relative, long maximum,
            SecureDirectoryMutation.MutationHook hook) throws IOException {
        List<Entry> opened = new ArrayList<>();
        Throwable failure = null;
        SecureDirectoryMutation.MutationHook effective = hook == null ? operation -> { } : hook;
        try {
            BasicFileAttributes expectedRoot = WindowsNativeFiles.visibleAttributes(root);
            effective.beforeMutation("unix-read-before-open:root");
            Pointer parent = WindowsNativeFiles.openRoot(root);
            opened.add(new Entry(root, parent, expectedRoot.fileKey()));
            effective.beforeMutation("unix-read-after-open:root");
            validate(opened);
            Path logical = root;
            for (int index = 0; index < relative.getNameCount(); index++) {
                String name = relative.getName(index).toString();
                WindowsNativeFiles.requireName(name);
                logical = logical.resolve(name);
                BasicFileAttributes expected = null;
                try {
                    expected = WindowsNativeFiles.visibleAttributes(logical);
                } catch (NoSuchFileException missing) {
                    // Absence is corroborated against the retained parent after the hook.
                }
                String boundary = index + ":" + name;
                effective.beforeMutation("unix-read-before-open:" + boundary);
                Pointer child;
                try {
                    child = WindowsNativeFiles.open(parent, name, 1, WindowsNativeFiles.OPEN,
                            index < relative.getNameCount() - 1);
                } catch (NoSuchFileException missing) {
                    validate(opened);
                    if (expected != null) throw missing;
                    try {
                        WindowsNativeFiles.visibleAttributes(logical);
                    } catch (NoSuchFileException stillMissing) {
                        return new AnchoredUnixRead.Result(false, null);
                    }
                    throw new AccessDeniedException(logical.toString(), null, "Read entry changed while opening");
                }
                opened.add(new Entry(logical, child, expected == null ? null : expected.fileKey()));
                effective.beforeMutation("unix-read-after-open:" + boundary);
                validate(opened);
                parent = child;
            }
            Entry file = opened.get(opened.size() - 1);
            requireSingleLink(file);
            if (WindowsNativeFiles.attributes(file.handle()).size() > maximum)
                throw new AnchoredUnixRead.ReadLimitExceededException(maximum);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            // The descriptor chain owns the native handle. The channel is not closed separately.
            WindowsFileChannel channel = new WindowsFileChannel(file.handle(), true, false);
            ByteBuffer buffer = ByteBuffer.allocate(8192);
            int count;
            while ((count = channel.read(buffer)) >= 0) {
                if ((long) bytes.size() + count > maximum)
                    throw new AnchoredUnixRead.ReadLimitExceededException(maximum);
                bytes.write(buffer.array(), 0, count);
                buffer.clear();
            }
            requireSingleLink(file);
            validate(opened);
            return new AnchoredUnixRead.Result(true, bytes.toByteArray());
        } catch (IOException | RuntimeException | Error error) {
            failure = error;
            throw error;
        } finally {
            IOException closeFailure = null;
            for (int index = opened.size() - 1; index >= 0; index--) {
                try {
                    WindowsNativeFiles.close(opened.get(index).handle());
                } catch (IOException error) {
                    if (closeFailure == null) closeFailure = error;
                    else closeFailure.addSuppressed(error);
                }
            }
            if (closeFailure != null) {
                if (failure != null) failure.addSuppressed(closeFailure);
                else throw closeFailure;
            }
        }
    }

    private static void requireSingleLink(Entry file) throws IOException {
        if (WindowsNativeFiles.linkCount(file.handle()) != 1)
            throw new AccessDeniedException(file.path().toString(), null, "Read file must have exactly one hard link");
    }

    private static void validate(List<Entry> entries) throws IOException {
        for (Entry entry : entries) {
            BasicFileAttributes current = WindowsNativeFiles.visibleAttributes(entry.path());
            BasicFileAttributes anchored = WindowsNativeFiles.attributes(entry.handle());
            if (current.isSymbolicLink() || anchored.isSymbolicLink() || entry.key() == null
                    || !Objects.equals(entry.key(), current.fileKey()) || !Objects.equals(entry.key(), anchored.fileKey()))
                throw new AccessDeniedException(entry.path().toString(), null,
                        "Anchored descriptor is not the expected current entry; path identity changed");
        }
    }
}

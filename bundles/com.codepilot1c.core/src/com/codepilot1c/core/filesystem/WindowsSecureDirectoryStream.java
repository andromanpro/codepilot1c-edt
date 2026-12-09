// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.filesystem;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.ClosedDirectoryStreamException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.ProviderMismatchException;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileTime;
import java.util.Iterator;
import java.util.Set;

import com.sun.jna.Pointer;

/** SecureDirectoryStream adapter backed by relative NT directory handles on Windows x64. */
final class WindowsSecureDirectoryStream implements SecureDirectoryStream<Path> {
    private final Pointer handle;
    private final Path logicalPath;
    private boolean closed;
    private boolean iterated;

    WindowsSecureDirectoryStream(Path root) throws IOException {
        this(WindowsNativeFiles.openRoot(root), root);
    }

    private WindowsSecureDirectoryStream(Pointer handle, Path logicalPath) {
        this.handle = handle;
        this.logicalPath = logicalPath;
    }

    private void requireOpen() {
        if (closed) throw new ClosedDirectoryStreamException();
    }

    private String name(Path path) {
        if (path.isAbsolute()) throw new IllegalArgumentException("One relative Windows name is required");
        String name = path.toString();
        WindowsNativeFiles.requireName(name);
        return name;
    }

    @Override public synchronized SecureDirectoryStream<Path> newDirectoryStream(Path path, LinkOption... options) throws IOException {
        requireOpen();
        String name = name(path);
        return new WindowsSecureDirectoryStream(WindowsNativeFiles.open(handle, name, 1, WindowsNativeFiles.OPEN, true),
                logicalPath.resolve(name));
    }

    synchronized SecureDirectoryStream<Path> createDirectoryStream(Path path) throws IOException {
        requireOpen();
        String name = name(path);
        return new WindowsSecureDirectoryStream(WindowsNativeFiles.open(handle, name, 1, WindowsNativeFiles.OPEN_IF, true),
                logicalPath.resolve(name));
    }

    @Override public synchronized SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
            FileAttribute<?>... attributes) throws IOException {
        requireOpen();
        if (attributes.length != 0) throw new UnsupportedOperationException("Initial native file attributes are unsupported");
        Set<OpenOption> supported = Set.of(StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        if (!supported.containsAll(options)) throw new UnsupportedOperationException("Unsupported anchored file option");
        boolean writable = options.contains(StandardOpenOption.WRITE);
        boolean readable = options.contains(StandardOpenOption.READ) || !writable;
        int disposition = WindowsNativeFiles.OPEN;
        if (writable && options.contains(StandardOpenOption.CREATE_NEW)) disposition = WindowsNativeFiles.CREATE;
        else if (writable && options.contains(StandardOpenOption.CREATE)) disposition = WindowsNativeFiles.OPEN_IF;
        Pointer file = WindowsNativeFiles.open(handle, name(path), (readable ? 1 : 0) | (writable ? 2 : 0), disposition, false);
        WindowsFileChannel channel = null;
        try {
            channel = new WindowsFileChannel(file, readable, writable);
            if (writable && options.contains(StandardOpenOption.TRUNCATE_EXISTING)) channel.truncate(0);
            return channel;
        } catch (IOException | RuntimeException failure) {
            try {
                if (channel == null) WindowsNativeFiles.close(file);
                else channel.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    @Override public synchronized void deleteFile(Path path) throws IOException {
        delete(path, false);
    }

    @Override public synchronized void deleteDirectory(Path path) throws IOException {
        delete(path, true);
    }

    private void delete(Path path, boolean directory) throws IOException {
        requireOpen();
        Pointer entry = WindowsNativeFiles.open(handle, name(path), WindowsNativeFiles.DELETE, WindowsNativeFiles.OPEN, directory);
        try {
            WindowsNativeFiles.delete(entry);
        } finally {
            WindowsNativeFiles.close(entry);
        }
    }

    @Override public synchronized void move(Path source, SecureDirectoryStream<Path> targetDirectory, Path target) throws IOException {
        requireOpen();
        if (!(targetDirectory instanceof WindowsSecureDirectoryStream destination)) throw new ProviderMismatchException();
        // GSD publishes within the same directory. Other directories need a separately ordered two-handle lock.
        if (destination != this) throw new UnsupportedOperationException("Anchored native moves require the same directory");
        String targetName = name(target);
        Pointer entry = WindowsNativeFiles.open(handle, name(source), WindowsNativeFiles.DELETE, WindowsNativeFiles.OPEN, false);
        try {
            WindowsNativeFiles.rename(entry, handle, targetName);
        } finally {
            WindowsNativeFiles.close(entry);
        }
    }

    @Override public <V extends FileAttributeView> V getFileAttributeView(Class<V> type) {
        return view(null, type);
    }

    @Override public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
        return view(name(path), type);
    }

    private <V extends FileAttributeView> V view(String child, Class<V> type) {
        if (type != BasicFileAttributeView.class) return null;
        BasicFileAttributeView view = new BasicFileAttributeView() {
            @Override public String name() { return "basic"; }
            @Override public BasicFileAttributes readAttributes() throws IOException {
                synchronized (WindowsSecureDirectoryStream.this) {
                    requireOpen();
                    if (child == null) return WindowsNativeFiles.attributes(handle);
                    Pointer entry = WindowsNativeFiles.open(handle, child, 0, WindowsNativeFiles.OPEN, null);
                    try {
                        return WindowsNativeFiles.attributes(entry);
                    } finally {
                        WindowsNativeFiles.close(entry);
                    }
                }
            }
            @Override public void setTimes(FileTime modified, FileTime accessed, FileTime created) {
                throw new UnsupportedOperationException("Anchored timestamp changes are unsupported");
            }
        };
        return type.cast(view);
    }

    @Override public synchronized Iterator<Path> iterator() {
        requireOpen();
        if (iterated) throw new IllegalStateException("Directory iterator already obtained");
        iterated = true;
        try {
            return WindowsNativeFiles.names(handle).stream().map(logicalPath::resolve).toList().iterator();
        } catch (IOException failure) {
            throw new DirectoryIteratorException(failure);
        }
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            WindowsNativeFiles.close(handle);
        }
    }
}

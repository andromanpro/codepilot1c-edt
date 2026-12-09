// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.filesystem;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.NonReadableChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

/** Lockable and durable file channel for a file opened relative to a native directory handle. */
final class WindowsFileChannel extends FileChannel {
    private static final Object LOCK_MONITOR = new Object();
    private static final Map<Object, List<NativeLock>> LOCKS = new HashMap<>();
    private final Pointer handle;
    private final Object key;
    private final boolean readable;
    private final boolean writable;

    WindowsFileChannel(Pointer handle, boolean readable, boolean writable) throws IOException {
        this.handle = handle;
        this.key = WindowsNativeFiles.attributes(handle).fileKey();
        this.readable = readable;
        this.writable = writable;
    }

    private void requireOpen() throws ClosedChannelException {
        if (!isOpen()) throw new ClosedChannelException();
    }

    @Override public synchronized int read(ByteBuffer target) throws IOException {
        requireOpen();
        if (!readable) throw new NonReadableChannelException();
        if (!target.hasRemaining()) return 0;
        int requested = Math.min(target.remaining(), 65536);
        try (Memory data = new Memory(requested); Memory returned = new Memory(4)) {
            if (!WindowsNativeFiles.Api.KERNEL.ReadFile(handle, data, requested, returned, null)) throw nativeFailure();
            int count = returned.getInt(0);
            if (count == 0) return -1;
            target.put(data.getByteArray(0, count));
            return count;
        }
    }

    @Override public synchronized int write(ByteBuffer source) throws IOException {
        requireOpen();
        if (!writable) throw new NonWritableChannelException();
        if (!source.hasRemaining()) return 0;
        int requested = Math.min(source.remaining(), 65536);
        byte[] bytes = new byte[requested];
        source.duplicate().get(bytes);
        try (Memory data = new Memory(requested); Memory returned = new Memory(4)) {
            data.write(0, bytes, 0, requested);
            if (!WindowsNativeFiles.Api.KERNEL.WriteFile(handle, data, requested, returned, null)) throw nativeFailure();
            int count = returned.getInt(0);
            if (count <= 0 || count > requested) throw new IOException("Invalid native write result");
            source.position(source.position() + count);
            return count;
        }
    }

    @Override public long read(ByteBuffer[] targets, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, targets.length);
        long total = 0;
        for (int index = offset; index < offset + length; index++) {
            int count = read(targets[index]);
            if (count < 0) return total == 0 ? -1 : total;
            total += count;
            if (targets[index].hasRemaining()) break;
        }
        return total;
    }

    @Override public long write(ByteBuffer[] sources, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, sources.length);
        long total = 0;
        for (int index = offset; index < offset + length; index++) {
            total += write(sources[index]);
            if (sources[index].hasRemaining()) break;
        }
        return total;
    }

    @Override public synchronized long position() throws IOException {
        requireOpen();
        try (Memory result = new Memory(8)) {
            if (!WindowsNativeFiles.Api.KERNEL.SetFilePointerEx(handle, 0, result, 1)) throw nativeFailure();
            return result.getLong(0);
        }
    }

    @Override public synchronized FileChannel position(long position) throws IOException {
        requireOpen();
        if (position < 0) throw new IllegalArgumentException("Negative file position");
        if (!WindowsNativeFiles.Api.KERNEL.SetFilePointerEx(handle, position, null, 0)) throw nativeFailure();
        return this;
    }

    @Override public synchronized long size() throws IOException {
        requireOpen();
        try (Memory result = new Memory(8)) {
            if (!WindowsNativeFiles.Api.KERNEL.GetFileSizeEx(handle, result)) throw nativeFailure();
            return result.getLong(0);
        }
    }

    @Override public synchronized FileChannel truncate(long size) throws IOException {
        requireOpen();
        if (!writable) throw new NonWritableChannelException();
        if (size < 0) throw new IllegalArgumentException("Negative file size");
        if (size >= size()) return this;
        try (Memory information = new Memory(8)) {
            information.setLong(0, size);
            if (!WindowsNativeFiles.Api.KERNEL.SetFileInformationByHandle(handle, 6, information, 8)) throw nativeFailure();
        }
        if (position() > size) position(size);
        return this;
    }

    @Override public synchronized void force(boolean metadata) throws IOException {
        requireOpen();
        if (writable && !WindowsNativeFiles.Api.KERNEL.FlushFileBuffers(handle)) throw nativeFailure();
    }

    @Override public synchronized int read(ByteBuffer target, long position) throws IOException {
        long previous = position();
        position(position);
        try { return read(target); } finally { position(previous); }
    }

    @Override public synchronized int write(ByteBuffer source, long position) throws IOException {
        long previous = position();
        position(position);
        try { return write(source); } finally { position(previous); }
    }

    @Override public long transferTo(long position, long count, WritableByteChannel target) throws IOException {
        requireRange(position, count);
        ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(count, 65536));
        long total = 0;
        while (total < count) {
            buffer.clear().limit((int) Math.min(buffer.capacity(), count - total));
            if (read(buffer, position + total) < 0) break;
            buffer.flip();
            while (buffer.hasRemaining()) {
                int written = target.write(buffer);
                if (written == 0) return total;
                total += written;
            }
        }
        return total;
    }

    @Override public long transferFrom(ReadableByteChannel source, long position, long count) throws IOException {
        requireRange(position, count);
        ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(count, 65536));
        long total = 0;
        while (total < count) {
            buffer.clear().limit((int) Math.min(buffer.capacity(), count - total));
            if (source.read(buffer) <= 0) break;
            buffer.flip();
            while (buffer.hasRemaining()) total += write(buffer, position + total);
        }
        return total;
    }

    @Override public MappedByteBuffer map(MapMode mode, long position, long size) {
        throw new UnsupportedOperationException("Anchored GSD channels use bounded stream IO");
    }

    @Override public FileLock lock(long position, long size, boolean shared) throws IOException {
        NativeLock lock = reserve(position, size, shared);
        try {
            while (!acquire(lock)) {
                requireOpen();
                try { Thread.sleep(10); } catch (InterruptedException interrupted) {
                    close();
                    Thread.currentThread().interrupt();
                    throw new ClosedByInterruptException();
                }
            }
            return lock;
        } catch (IOException | RuntimeException failure) {
            remove(lock);
            throw failure;
        }
    }

    @Override public FileLock tryLock(long position, long size, boolean shared) throws IOException {
        NativeLock lock = reserve(position, size, shared);
        try {
            if (acquire(lock)) return lock;
            remove(lock);
            return null;
        } catch (IOException | RuntimeException failure) {
            remove(lock);
            throw failure;
        }
    }

    private NativeLock reserve(long position, long size, boolean shared) throws IOException {
        requireOpen(); requireRange(position, size);
        if (shared && !readable) throw new NonReadableChannelException();
        if (!shared && !writable) throw new NonWritableChannelException();
        NativeLock lock = new NativeLock(position, size, shared);
        synchronized (LOCK_MONITOR) {
            List<NativeLock> current = LOCKS.computeIfAbsent(key, ignored -> new ArrayList<>());
            if (current.stream().anyMatch(previous -> previous.overlaps(position, size))) throw new OverlappingFileLockException();
            current.add(lock);
        }
        return lock;
    }

    private synchronized boolean acquire(NativeLock lock) throws IOException {
        requireOpen();
        try (Memory overlap = overlap(lock.position())) {
            boolean acquired = WindowsNativeFiles.Api.KERNEL.LockFileEx(handle, 1 | (lock.isShared() ? 0 : 2), 0,
                    (int) lock.size(), (int) (lock.size() >>> 32), overlap);
            if (acquired) { lock.valid = true; return true; }
            int error = Native.getLastError();
            if (error == 33) return false;
            throw WindowsNativeFiles.error(Path.of("."), error);
        }
    }

    private void remove(NativeLock lock) {
        synchronized (LOCK_MONITOR) {
            lock.valid = false;
            List<NativeLock> current = LOCKS.get(key);
            if (current != null) {
                current.remove(lock);
                if (current.isEmpty()) LOCKS.remove(key);
            }
        }
    }

    private static Memory overlap(long position) {
        Memory result = new Memory(32);
        result.clear(); result.setInt(16, (int) position); result.setInt(20, (int) (position >>> 32));
        return result;
    }

    private static void requireRange(long position, long size) {
        if (position < 0 || size < 0 || position > Long.MAX_VALUE - size)
            throw new IllegalArgumentException("Invalid file range");
    }

    private static IOException nativeFailure() {
        return WindowsNativeFiles.error(Path.of("."), Native.getLastError());
    }

    @Override protected synchronized void implCloseChannel() throws IOException {
        try { WindowsNativeFiles.close(handle); } finally {
            synchronized (LOCK_MONITOR) {
                List<NativeLock> current = LOCKS.get(key);
                if (current != null) {
                    current.removeIf(lock -> lock.channel() == this);
                    if (current.isEmpty()) LOCKS.remove(key);
                }
            }
        }
    }

    private final class NativeLock extends FileLock {
        private volatile boolean valid;
        NativeLock(long position, long size, boolean shared) { super(WindowsFileChannel.this, position, size, shared); }
        @Override public boolean isValid() { return valid && isOpen(); }
        @Override public void release() throws IOException {
            synchronized (WindowsFileChannel.this) {
                if (valid && isOpen()) {
                    try (Memory overlap = overlap(position())) {
                        if (!WindowsNativeFiles.Api.KERNEL.UnlockFileEx(handle, 0, (int) size(), (int) (size() >>> 32), overlap))
                            throw nativeFailure();
                    }
                }
                remove(this);
            }
        }
    }
}

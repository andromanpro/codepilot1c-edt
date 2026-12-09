// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.filesystem;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;

/** Native Windows handle operations. Child names are resolved relative to an open directory. */
final class WindowsNativeFiles {
    static final int READ_ATTRIBUTES = 0x80;
    static final int SYNCHRONIZE = 0x100000;
    static final int DELETE = 0x10000;
    static final int OPEN = 1;
    static final int CREATE = 2;
    static final int OPEN_IF = 3;

    interface Kernel extends StdCallLibrary {
        Pointer CreateFileW(WString path, int access, int share, Pointer security, int creation, int flags, Pointer template);
        boolean CloseHandle(Pointer handle);
        boolean GetFileInformationByHandle(Pointer handle, Pointer information);
        boolean GetFileInformationByHandleEx(Pointer handle, int type, Pointer information, int length);
        boolean ReadFile(Pointer handle, Pointer buffer, int length, Pointer returned, Pointer overlapped);
        boolean WriteFile(Pointer handle, Pointer buffer, int length, Pointer returned, Pointer overlapped);
        boolean FlushFileBuffers(Pointer handle);
        boolean GetFileSizeEx(Pointer handle, Pointer size);
        boolean SetFilePointerEx(Pointer handle, long distance, Pointer position, int method);
        boolean SetFileInformationByHandle(Pointer handle, int type, Pointer information, int length);
        boolean LockFileEx(Pointer handle, int flags, int reserved, int low, int high, Pointer overlapped);
        boolean UnlockFileEx(Pointer handle, int reserved, int low, int high, Pointer overlapped);
    }

    interface Nt extends StdCallLibrary {
        int NtCreateFile(Pointer output, int access, Pointer attributes, Pointer status, Pointer allocation,
                int fileAttributes, int share, int disposition, int options, Pointer ea, int eaLength);
        int NtSetInformationFile(Pointer handle, Pointer status, Pointer information, int length, int type);
        int NtQueryDirectoryFile(Pointer handle, Pointer event, Pointer apc, Pointer context, Pointer status,
                Pointer information, int length, int type, boolean single, Pointer name, boolean restart);
        int RtlNtStatusToDosError(int status);
    }

    static final class Api {
        static final Kernel KERNEL = Native.load("kernel32", Kernel.class);
        static final Nt NT = Native.load("ntdll", Nt.class);
    }

    record Key(long volume, long low, long high) { }

    private WindowsNativeFiles() { }

    static boolean available() {
        try {
            if (!System.getProperty("os.name", "").startsWith("Windows") || Native.POINTER_SIZE != 8) return false;
            return Api.KERNEL != null && Api.NT != null;
        } catch (LinkageError | RuntimeException unavailable) {
            return false;
        }
    }

    static Pointer openRoot(Path path) throws IOException {
        if (!available() || !"file".equals(path.getFileSystem().provider().getScheme()))
            throw new SecureDirectoryCapabilityException(path, "Native Windows directory handles unavailable");
        Pointer handle = Api.KERNEL.CreateFileW(new WString(path.toAbsolutePath().toString()),
                1 | READ_ATTRIBUTES | SYNCHRONIZE, 3, null, 3, 0x02200000, null);
        if (handle == null || Pointer.nativeValue(handle) == -1L) throw error(path, Native.getLastError());
        return checked(handle, path, true);
    }

    static Pointer open(Pointer directory, String name, int access, int disposition, Boolean folder) throws IOException {
        requireName(name);
        byte[] encoded = name.getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
        if (encoded.length > 65532) throw new IllegalArgumentException("Windows relative name is too long");
        try (Memory text = new Memory(encoded.length + 2L); Memory unicode = new Memory(16);
                Memory attributes = new Memory(48); Memory output = new Memory(8); Memory status = new Memory(16)) {
            text.clear(); text.write(0, encoded, 0, encoded.length);
            unicode.clear(); unicode.setShort(0, (short) encoded.length); unicode.setShort(2, (short) (encoded.length + 2));
            unicode.setPointer(8, text);
            attributes.clear(); attributes.setInt(0, 48); attributes.setPointer(8, directory);
            attributes.setPointer(16, unicode); attributes.setInt(24, 0x1040); // CASE_INSENSITIVE | DONT_REPARSE
            output.clear(); status.clear();
            int result = Api.NT.NtCreateFile(output, access | READ_ATTRIBUTES | SYNCHRONIZE, attributes, status,
                    null, 0, Boolean.TRUE.equals(folder) ? 3 : 7, disposition, 0x200020 | (folder == null ? 0 : folder ? 1 : 0x40), null, 0);
            if (result < 0) throw error(Path.of(name), Api.NT.RtlNtStatusToDosError(result));
            return checked(output.getPointer(0), Path.of(name), folder);
        }
    }

    private static Pointer checked(Pointer handle, Path name, Boolean directory) throws IOException {
        try {
            BasicFileAttributes attributes = attributes(handle);
            if (attributes.isSymbolicLink())
                throw new AccessDeniedException(name.toString(), null, "symbolic links are not allowed");
            if (directory != null && attributes.isDirectory() != directory
                    || Boolean.FALSE.equals(directory) && !attributes.isRegularFile())
                throw new AccessDeniedException(name.toString(), null, "anchored resource changed type");
            return handle;
        } catch (IOException | RuntimeException failure) {
            close(handle);
            throw failure;
        }
    }

    static BasicFileAttributes visibleAttributes(Path path) throws IOException {
        Pointer handle = Api.KERNEL.CreateFileW(new WString(path.toAbsolutePath().toString()),
                READ_ATTRIBUTES, 7, null, 3, 0x02200000, null);
        if (handle == null || Pointer.nativeValue(handle) == -1L) throw error(path, Native.getLastError());
        try { return attributes(handle); } finally { close(handle); }
    }

    static long linkCount(Pointer handle) throws IOException {
        try (Memory data = new Memory(52)) {
            if (!Api.KERNEL.GetFileInformationByHandle(handle, data)) throw error(Path.of("."), Native.getLastError());
            return Integer.toUnsignedLong(data.getInt(40));
        }
    }

    static BasicFileAttributes attributes(Pointer handle) throws IOException {
        try (Memory data = new Memory(52)) {
            if (!Api.KERNEL.GetFileInformationByHandle(handle, data)) throw error(Path.of("."), Native.getLastError());
            int flags = data.getInt(0);
            long size = unsignedPair(data, 32, 36);
            Key key = identity(handle);
            FileTime created = time(unsignedPair(data, 8, 4));
            FileTime accessed = time(unsignedPair(data, 16, 12));
            FileTime modified = time(unsignedPair(data, 24, 20));
            return new BasicFileAttributes() {
                @Override public FileTime lastModifiedTime() { return modified; }
                @Override public FileTime lastAccessTime() { return accessed; }
                @Override public FileTime creationTime() { return created; }
                @Override public boolean isDirectory() { return (flags & 0x10) != 0 && !isSymbolicLink(); }
                @Override public boolean isRegularFile() { return !isDirectory() && !isSymbolicLink(); }
                @Override public boolean isSymbolicLink() { return (flags & 0x400) != 0; }
                @Override public boolean isOther() { return false; }
                @Override public long size() { return size; }
                @Override public Object fileKey() { return key; }
            };
        }
    }

    private static Key identity(Pointer handle) throws IOException {
        // FILE_ID_INFO preserves the full 128-bit identifier, including on ReFS.
        try (Memory information = new Memory(24)) {
            if (!Api.KERNEL.GetFileInformationByHandleEx(handle, 18, information, 24)) {
                throw error(Path.of("."), Native.getLastError());
            }
            Key key = new Key(information.getLong(0), information.getLong(8), information.getLong(16));
            if (key.low() == 0 && key.high() == 0) throw new IOException("Stable Windows file identity unavailable");
            return key;
        }
    }

    private static long unsignedPair(Memory data, int high, int low) {
        return Integer.toUnsignedLong(data.getInt(high)) << 32 | Integer.toUnsignedLong(data.getInt(low));
    }

    private static FileTime time(long ticks) {
        long epoch = ticks - 116444736000000000L;
        return FileTime.from(Instant.ofEpochSecond(Math.floorDiv(epoch, 10_000_000L),
                Math.floorMod(epoch, 10_000_000L) * 100));
    }

    static List<String> names(Pointer directory) throws IOException {
        List<String> names = new ArrayList<>();
        try (Memory buffer = new Memory(65536); Memory status = new Memory(16)) {
            boolean restart = true;
            while (true) {
                status.clear();
                int result = Api.NT.NtQueryDirectoryFile(directory, null, null, null, status, buffer,
                        (int) buffer.size(), 12, false, null, restart);
                if (result == 0x80000006) return List.copyOf(names);
                if (result < 0) throw error(Path.of("."), Api.NT.RtlNtStatusToDosError(result));
                restart = false;
                long bytes = status.getLong(8);
                int offset = 0;
                do {
                    int length = buffer.getInt(offset + 8L);
                    if (length < 0 || (length & 1) != 0 || offset + 12L + length > bytes)
                        throw new IOException("Invalid native directory entry");
                    String name = new String(buffer.getByteArray(offset + 12L, length), java.nio.charset.StandardCharsets.UTF_16LE);
                    if (!name.equals(".") && !name.equals("..")) { requireName(name); names.add(name); }
                    int next = buffer.getInt(offset);
                    if (next == 0) break;
                    if (next < 12 || offset + (long) next >= bytes) throw new IOException("Invalid native directory offset");
                    offset += next;
                } while (true);
            }
        }
    }

    static void rename(Pointer source, Pointer targetDirectory, String target) throws IOException {
        requireName(target);
        byte[] name = target.getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
        try (Memory information = new Memory(24L + name.length); Memory status = new Memory(16)) {
            information.clear(); information.setByte(0, (byte) 1); information.setPointer(8, targetDirectory);
            information.setInt(16, name.length); information.write(20, name, 0, name.length);
            int result = Api.NT.NtSetInformationFile(source, status, information, (int) information.size(), 10);
            if (result < 0) throw error(Path.of(target), Api.NT.RtlNtStatusToDosError(result));
        }
    }

    static void delete(Pointer handle) throws IOException {
        try (Memory information = new Memory(1); Memory status = new Memory(16)) {
            information.setByte(0, (byte) 1);
            int result = Api.NT.NtSetInformationFile(handle, status, information, 1, 13);
            if (result < 0) throw error(Path.of("."), Api.NT.RtlNtStatusToDosError(result));
        }
    }

    static void requireName(String name) {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || name.indexOf(0) >= 0)
            throw new IllegalArgumentException("One relative Windows name is required");
    }

    static void close(Pointer handle) throws IOException {
        if (!Api.KERNEL.CloseHandle(handle)) throw error(Path.of("."), Native.getLastError());
    }

    static IOException error(Path path, int code) {
        return switch (code) {
            case 2, 3 -> new NoSuchFileException(path.toString());
            case 5, 32, 33 -> new AccessDeniedException(path.toString(), null, "Windows error " + code);
            case 80, 183 -> new FileAlreadyExistsException(path.toString());
            default -> new IOException("Windows error " + code + " for " + path);
        };
    }
}

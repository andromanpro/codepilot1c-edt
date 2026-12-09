// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;

/** NTFS metadata checkpoint. Each file is queried while its handle excludes a concurrent writer. */
final class WindowsSourceFileState {
    record State(int volume, long fileId, long size, long modified, long changed, int links, long usn) {
        State(int volume, long fileId, long size, long modified, long changed, int links) {
            this(volume, fileId, size, modified, changed, links, 0);
        }
    }

    public interface Kernel extends StdCallLibrary {
        Pointer CreateFileW(WString path, int access, int share, Pointer security, int creation, int flags, Pointer template);
        boolean GetFileInformationByHandle(Pointer handle, Pointer information);
        boolean GetFileInformationByHandleEx(Pointer handle, int type, Pointer information, int bytes);
        boolean GetVolumeInformationW(WString root, Pointer label, int labelSize, int[] serial,
                int[] componentLength, int[] flags, Pointer fileSystem, int fileSystemSize);
        int GetDriveTypeW(WString root);
        boolean DeviceIoControl(Pointer handle, int code, Pointer input, int inputBytes,
                Pointer output, int outputBytes, int[] returned, Pointer overlapped);
        boolean CloseHandle(Pointer handle);
    }

    private static final class Library {
        static final Kernel API = Native.load("kernel32", Kernel.class);
    }

    private WindowsSourceFileState() { }

    static Map<String, State> capture(Path location, SourceReceipt.Control control) throws Exception {
        if (!System.getProperty("os.name", "").startsWith("Windows")) throw new IOException("NTFS checkpoint unavailable");
        Path root = location.toRealPath();
        Kernel api = Library.API;
        try (Memory fileSystem = new Memory(64)) {
            if (api.GetDriveTypeW(new WString(root.getRoot().toString())) != 3
                    || !api.GetVolumeInformationW(new WString(root.getRoot().toString()), null, 0,
                            new int[1], new int[1], new int[1], fileSystem, 32)
                    || !"NTFS".equals(fileSystem.getWideString(0))) throw new IOException("Verified local NTFS required");
        }
        var budget = SourceReceipt.budget();
        Map<String, State> result = new LinkedHashMap<>();
        long bytes = 0;
        try (Memory request = new Memory(4); Memory record = new Memory(4096)) {
            for (Path path : SourceReceipt.checkpointFiles(root, budget, control)) {
                control.check();
                State state = read(path, api, request, record);
                if (state.size() < 0 || state.size() > budget.maxFileBytes() || state.size() > budget.maxBytes() - bytes)
                    throw new IOException("Source size limit exceeded");
                bytes = Math.addExact(bytes, state.size());
                result.put(root.relativize(path).toString().replace('\\', '/'), state);
            }
        }
        if (!root.equals(location.toRealPath())) throw new IOException("Source root changed");
        return Map.copyOf(result);
    }

    static State read(Path path) throws IOException {
        try (Memory request = new Memory(4); Memory record = new Memory(4096)) {
            return read(path, Library.API, request, record);
        }
    }

    private static State read(Path path, Kernel api, Memory request, Memory record) throws IOException {
        String file = path.toAbsolutePath().toString();
        if (!file.startsWith("\\\\?\\")) file = "\\\\?\\" + file;
        Pointer handle = api.CreateFileW(new WString(file), 0x80000000,
                1 | 4, null, 3, 0x00200000, null);
        if (handle == null || Pointer.nativeValue(handle) == -1L)
            throw new IOException("Source metadata handle unavailable: " + Native.getLastError());
        try (Memory basic = new Memory(40); Memory information = new Memory(52)) {
            if (!api.GetFileInformationByHandleEx(handle, 0, basic, 40)
                    || !api.GetFileInformationByHandle(handle, information))
                throw new IOException("Source metadata query failed: " + Native.getLastError());
            int attributes = information.getInt(0);
            if ((attributes & (0x400 | 0x10)) != 0) throw new IOException("Regular unlinked source required");
            long size = Integer.toUnsignedLong(information.getInt(32)) << 32
                    | Integer.toUnsignedLong(information.getInt(36));
            long fileId = Integer.toUnsignedLong(information.getInt(44)) << 32
                    | Integer.toUnsignedLong(information.getInt(48));
            request.setShort(0, (short) 2);
            request.setShort(2, (short) 3);
            int[] returned = {0};
            // FSCTL_READ_FILE_USN_DATA returns the file's latest journal sequence, without reading its content.
            if (!api.DeviceIoControl(handle, 0x000900EB, request, 4, record, (int) record.size(), returned, null))
                throw new IOException("Source USN query failed: " + Native.getLastError());
            return new State(information.getInt(28), fileId, size, basic.getLong(16), basic.getLong(24),
                    information.getInt(40), usn(record, returned[0]));
        } finally {
            api.CloseHandle(handle);
        }
    }

    static long usn(Memory record, int returned) throws IOException {
        if (returned < 8 || returned > record.size()) throw new IOException("Unverified source USN record");
        int length = record.getInt(0);
        int major = Short.toUnsignedInt(record.getShort(4));
        int minimum = major == 2 ? 60 : 76;
        if ((major != 2 && major != 3) || returned < minimum || length < minimum || length > returned)
            throw new IOException("Unverified source USN record");
        long usn = record.getLong(major == 2 ? 24 : 40);
        if (usn <= 0) throw new IOException("Active source USN tracking required");
        return usn;
    }
}

package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class NtfsSourceIdentityRegressionTest {
    public interface Kernel extends StdCallLibrary {
        Pointer CreateFileW(WString path, int access, int share, Pointer security, int creation, int flags, Pointer template);
        boolean GetFileInformationByHandleEx(Pointer handle, int type, Pointer data, int bytes);
        boolean SetFileInformationByHandle(Pointer handle, int type, Pointer data, int bytes);
        boolean CloseHandle(Pointer handle);
    }

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void restoredWriteAndChangeTimeCannotReuseAStaleLeaf() throws Exception {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = temporary.getRoot().toPath().toRealPath();
        Path file = root.resolve("src/A.bsl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "AAAA");
        Kernel api = Native.load("kernel32", Kernel.class);
        var entry = new IndexedSourceCheckpoint.Entry();
        var control = SourceReceipt.Control.none("restored-basic-info").withFormat(SourceIdentity.MANIFEST);
        VerifiedSourceCheckpoint.Observer observer = (location, owner) -> new VerifiedSourceCheckpoint.Observation(
                location.toRealPath(), WindowsSourceFileState.capture(location, owner), Map.of("src/A.bsl", "stale-native"));
        var first = entry.capture(root, Set.of(), control, () -> { }, observer);
        try (Memory original = new Memory(40)) {
            Pointer handle = open(api, file, 0x80000000);
            try {
                assertTrue(api.GetFileInformationByHandleEx(handle, 0, original, 40));
            } finally { api.CloseHandle(handle); }
            Files.writeString(file, "BBBB");
            handle = open(api, file, 0x100);
            try {
                assertTrue(api.SetFileInformationByHandle(handle, 0, original, 40));
            } finally { api.CloseHandle(handle); }
        }
        var next = entry.capture(root, Set.of(), control, () -> { }, observer);
        assertEquals(true, next.full().get("complete"));
        assertNotEquals("Fresh source identity must detect content despite restored metadata",
                SourceIdentity.receipt(first.full()), SourceIdentity.receipt(next.full()));
        assertEquals(4L, next.metrics().get("read_bytes"));
    }

    private static Pointer open(Kernel api, Path path, int access) {
        Pointer handle = api.CreateFileW(new WString(path.toString()), access, 7, null, 3, 128, null);
        assertNotNull(handle);
        assertNotEquals(-1L, Pointer.nativeValue(handle));
        return handle;
    }
}

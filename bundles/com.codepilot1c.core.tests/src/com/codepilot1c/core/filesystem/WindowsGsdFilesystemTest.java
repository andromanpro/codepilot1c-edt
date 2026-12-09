// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.filesystem;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.gsd.GsdStateStore;

public class WindowsGsdFilesystemTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path project() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = temporary.newFolder().toPath();
        Files.createDirectories(root.resolve(GsdStateStore.GSD_DIR_NAME));
        return root;
    }

    @Test public void normalStoreLoadsAndCreatesProjectionsOnWindows() throws Exception {
        Path root = project();
        GsdStateStore store = new GsdStateStore(root);
        assertNotNull(store.load());
        assertTrue(Files.isRegularFile(root.resolve(GsdStateStore.GSD_DIR_NAME).resolve("STATE.md")));
    }

    @Test public void freshWindowsProjectCreatesItsOwnedGsdDirectoriesThroughNativeHandles() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = temporary.newFolder().toPath();
        GsdStateStore store = new GsdStateStore(root);
        var initial = store.load();
        var saved = store.save(initial);
        assertEquals(initial.revision() + 1, saved.revision());
        assertEquals(saved, store.load());
        assertTrue(Files.isRegularFile(root.resolve(GsdStateStore.GSD_DIR_NAME).resolve(GsdStateStore.STATE_JSON)));
        assertTrue(Files.isRegularFile(root.resolve(GsdStateStore.GSD_DIR_NAME).resolve("STATE.md")));
    }

    @Test public void windowsBootstrapReusesItsExistingParentDirectory() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = temporary.newFolder().toPath();
        Path parent = Files.createDirectory(root.resolve(".codepilot1c"));
        Path sentinel = Files.writeString(parent.resolve("existing"), "preserved");
        assertNotNull(new GsdStateStore(root).load());
        assertEquals("preserved", Files.readString(sentinel));
        assertTrue(Files.isDirectory(parent.resolve("gsd")));
    }

    @Test public void nativeWriteReplaceMoveAndLockUseTheBoundDirectory() throws Exception {
        Path root = project();
        Path directory = root.resolve(GsdStateStore.GSD_DIR_NAME);
        assertTrue(SecureDirectoryMutation.supportsSecureDirectoryStreams(root));
        try (var bound = SecureDirectoryMutation.open(SecureDirectoryMutation.bindRoot(root), directory, null)) {
            bound.atomicWrite("entry", "old".getBytes(StandardCharsets.UTF_8), "first");
            bound.atomicWrite("entry", "new".getBytes(StandardCharsets.UTF_8), "replace");
            assertArrayEquals("new".getBytes(StandardCharsets.UTF_8), bound.readAllBytes("entry"));
            bound.move("entry", "renamed", "move");
            assertFalse(bound.exists("entry"));
            assertTrue(bound.exists("renamed"));
            try (var channel = bound.openFileChannel("lock", Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE), "lock");
                    var lock = channel.tryLock()) {
                assertNotNull(lock);
                assertTrue(lock.isValid());
                try (var ordinary = java.nio.channels.FileChannel.open(directory.resolve("lock"), StandardOpenOption.WRITE)) {
                    assertNull("The native lock must be enforced by Windows for another file handle", ordinary.tryLock());
                }
                try (var second = bound.openFileChannel("lock", Set.of(StandardOpenOption.WRITE), "second-lock")) {
                    assertThrows(java.nio.channels.OverlappingFileLockException.class, second::tryLock);
                }
            }
        }
    }

    @Test public void readOnlyPathEnforcesByteLimitAndStableAbsence() throws Exception {
        Path root = project();
        Path relative = Path.of(GsdStateStore.GSD_DIR_NAME).resolve("entry");
        Files.writeString(root.resolve(relative), "hello");
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), AnchoredUnixRead.read(root, relative, 5, null).bytes());
        assertThrows(AnchoredUnixRead.ReadLimitExceededException.class, () -> AnchoredUnixRead.read(root, relative, 4, null));
        assertFalse(AnchoredUnixRead.read(root, relative.resolveSibling("missing"), 10, null).exists());
    }

    @Test public void hardLinkedStateIsRejectedByTheReadOnlyPath() throws Exception {
        Path root = project();
        Path relative = Path.of(GsdStateStore.GSD_DIR_NAME).resolve("entry");
        Files.writeString(root.resolve(relative), "private");
        Files.createLink(root.resolve("alias"), root.resolve(relative));
        assertThrows(java.nio.file.AccessDeniedException.class, () -> AnchoredUnixRead.read(root, relative, 100, null));
    }

    @Test public void nativeReadFailureDoesNotRecoverOrOverwriteTheBackup() throws Exception {
        Path root = project();
        GsdStateStore store = new GsdStateStore(root);
        store.save(store.save(store.load()));
        Path directory = root.resolve(GsdStateStore.GSD_DIR_NAME);
        Path primary = directory.resolve(GsdStateStore.STATE_JSON);
        Path backup = directory.resolve(GsdStateStore.STATE_BAK);
        byte[] primaryBefore = Files.readAllBytes(primary);
        byte[] backupBefore = Files.readAllBytes(backup);
        try (var channel = java.nio.channels.FileChannel.open(primary, StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            var failure = assertThrows(java.io.IOException.class, store::load);
            assertFalse(failure instanceof com.codepilot1c.core.gsd.GsdCorruptException);
        }
        assertArrayEquals(primaryBefore, Files.readAllBytes(primary));
        assertArrayEquals(backupBefore, Files.readAllBytes(backup));
        assertFalse(Files.exists(directory.resolve(GsdStateStore.STATE_CORRUPT)));
    }

    public interface ReparseControl extends com.sun.jna.win32.StdCallLibrary {
        boolean DeviceIoControl(com.sun.jna.Pointer file, int code, com.sun.jna.Pointer input, int inputLength,
                com.sun.jna.Pointer output, int outputLength, com.sun.jna.Pointer returned, com.sun.jna.Pointer overlapped);
    }

    @Test public void retargetingAnOpenDirectoryAsAJunctionCannotRedirectAnAnchoredCreate() throws Exception {
        Path root = project();
        Path directory = Files.createDirectory(root.resolve("guarded"));
        Path outside = Files.createDirectory(root.resolve("outside"));
        Path sentinel = Files.writeString(outside.resolve("sentinel"), "unchanged");
        ReparseControl control = com.sun.jna.Native.load("kernel32", ReparseControl.class);
        byte[] substitute = ("\\??\\" + outside.toAbsolutePath()).getBytes(StandardCharsets.UTF_16LE);
        byte[] printable = outside.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_16LE);
        try (var stream = new WindowsSecureDirectoryStream(directory);
                var information = new com.sun.jna.Memory(20L + substitute.length + printable.length);
                var returned = new com.sun.jna.Memory(4)) {
            var handle = WindowsNativeFiles.Api.KERNEL.CreateFileW(new com.sun.jna.WString(directory.toString()),
                    0x40000000, 7, null, 3, 0x02200000, null);
            assertNotEquals(-1L, com.sun.jna.Pointer.nativeValue(handle));
            boolean installed = false;
            try {
                information.clear();
                information.setInt(0, 0xA0000003);
                information.setShort(4, (short) (information.size() - 8));
                information.setShort(10, (short) substitute.length);
                information.setShort(12, (short) (substitute.length + 2));
                information.setShort(14, (short) printable.length);
                information.write(16, substitute, 0, substitute.length);
                information.write(18L + substitute.length, printable, 0, printable.length);
                installed = control.DeviceIoControl(handle, 0x900A4, information, (int) information.size(), null, 0, returned, null);
                assertTrue("Installing the controlled junction failed with Windows error " + com.sun.jna.Native.getLastError(), installed);
                assertThrows(java.io.IOException.class, () -> stream.newByteChannel(Path.of("escaped"),
                        Set.of(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW)));
                assertThrows(java.io.IOException.class, () -> {
                    try (var rejected = stream.createDirectoryStream(Path.of("escaped-directory"))) { }
                });
                assertFalse(Files.exists(outside.resolve("escaped")));
                assertFalse(Files.exists(outside.resolve("escaped-directory")));
                assertEquals("unchanged", Files.readString(sentinel));
            } finally {
                try {
                    if (installed) {
                        information.clear();
                        information.setInt(0, 0xA0000003);
                        assertTrue("Removing the controlled junction failed", control.DeviceIoControl(
                                handle, 0x900AC, information, 8, null, 0, returned, null));
                    }
                } finally {
                    WindowsNativeFiles.close(handle);
                }
            }
        }
    }
}

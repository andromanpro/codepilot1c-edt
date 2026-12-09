/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.tools.file;

import static org.junit.Assert.*;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class InitialFileCreationTrackerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void twoIndependentTrackersHaveOnePhysicalWinner() throws Exception {
        Path output = temporary.newFolder().toPath().resolve("Code.md");
        var first = new InitialFileCreationTracker(Set.of(output));
        var second = new InitialFileCreationTracker(Set.of(output));
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var firstAttempt = CompletableFuture.supplyAsync(() -> race(first, output, "first", ready, start), pool);
            var secondAttempt = CompletableFuture.supplyAsync(() -> race(second, output, "second", ready, start), pool);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            String one = firstAttempt.get(5, TimeUnit.SECONDS);
            String two = secondAttempt.get(5, TimeUnit.SECONDS);
            assertEquals(1, (one.equals("exists") ? 1 : 0) + (two.equals("exists") ? 1 : 0));
            String winner = one.equals("exists") ? two : one;
            assertEquals(winner, Files.readString(output));
            assertEquals(one.equals("exists"), first.requiresCreation(output));
            assertEquals(two.equals("exists"), second.requiresCreation(output));
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }

    @Test public void ownershipIsRecordedBeforeAnInterruptedWriteCanBeRetried() throws Exception {
        Path output = temporary.newFolder().toPath().resolve("Code.md");
        var tracker = new InitialFileCreationTracker(Set.of(output));
        assertThrows(IOException.class, () -> {
            try (OutputStream stream = tracker.openIfPending(output)) {
                assertNotNull(stream);
                assertFalse(tracker.requiresCreation(output));
                stream.write("partial".getBytes(StandardCharsets.UTF_8));
                throw new IOException("Synthetic failure after successful open and partial write");
            }
        });
        assertEquals("partial", Files.readString(output));
        assertFalse(tracker.requiresCreation(output));
        assertNull(tracker.openIfPending(output));
    }

    @Test public void unassignedPathCannotBeCreatedByTheTracker() throws Exception {
        Path directory = temporary.newFolder().toPath();
        Path assigned = directory.resolve("Code.md");
        Path other = directory.resolve("other.txt");
        var tracker = new InitialFileCreationTracker(Set.of(assigned));
        assertNull(tracker.openIfPending(other));
        assertFalse(Files.exists(other));
        assertTrue(tracker.requiresCreation(assigned));
    }

    @Test public void legacyContextConstructorsHaveNoFirstCreationTracker() {
        var capability = com.codepilot1c.core.agent.profiles.AgentCapability.MUTATING;
        var legacy = new com.codepilot1c.core.tools.ToolExecutionContext("code", capability, 0);
        var scoped = new com.codepilot1c.core.tools.ToolExecutionContext("code", capability, 0, "project", "session");
        assertNull(legacy.initialFileCreation());
        assertNull(scoped.initialFileCreation());
        assertEquals("project", scoped.projectPath());
        assertEquals("session", scoped.sessionId());
    }

    private static String race(InitialFileCreationTracker tracker, Path output, String text,
            CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        try {
            if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("Both contenders must enter the boundary");
            try (OutputStream stream = tracker.openIfPending(output)) {
                if (stream == null) throw new AssertionError("Each independent tracker starts pending");
                stream.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return text;
        } catch (FileAlreadyExistsException expected) {
            return "exists";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } catch (IOException failed) {
            throw new AssertionError(failed);
        }
    }
}

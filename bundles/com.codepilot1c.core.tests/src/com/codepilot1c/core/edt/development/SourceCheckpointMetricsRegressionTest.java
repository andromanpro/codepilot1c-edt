package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SourceCheckpointMetricsRegressionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path root() throws Exception {
        Path root = temporary.newFolder().toPath().toRealPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/A.bsl"), "source");
        return root;
    }

    private VerifiedSourceCheckpoint.Observation state(Path root, long version) {
        return new VerifiedSourceCheckpoint.Observation(root,
                Map.of("src/A.bsl", new WindowsSourceFileState.State(1, 1, 6, 100, version, 1)),
                Map.of("src/A.bsl", "native"));
    }

    @Test public void rejectedWorkspaceEditorPublishesIncompleteV1() throws Exception {
        verifyWorkspaceEditor(false);
    }

    @Test public void rejectedWorkspaceEditorPublishesIncompleteV2() throws Exception {
        verifyWorkspaceEditor(true);
    }

    private void verifyWorkspaceEditor(boolean indexed) throws Exception {
        Path root = root();
        var events = new ArrayList<Map<String, Object>>();
        var dirty = new AtomicBoolean();
        var control = new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "editor-metrics", events::add);
        SourceReceipt.ContentCapture capture = SourceReceipt::capturePair;
        if (indexed) {
            var entry = new IndexedSourceCheckpoint.Entry();
            control = control.withFormat(SourceIdentity.MANIFEST);
            capture = (location, excluded, active, checkpoint) -> entry.capture(location, excluded, active,
                    checkpoint, (path, owner) -> state(path, 1));
        }
        var result = SourceReceipt.workspaceCheckpointCapture(root, Set.of(), control,
                () -> dirty.set(true), dirty::get, () -> root, capture);
        assertEquals(false, result.full().get("complete"));
        assertEquals("incomplete", result.metrics().get("status"));
        assertEquals(1, events.size());
        assertEquals("incomplete", events.get(0).get("status"));
    }

    @Test public void rejectedV1MetadataFencePublishesIncomplete() throws Exception {
        Path root = root();
        var events = new ArrayList<Map<String, Object>>();
        var count = new AtomicInteger();
        var result = new VerifiedSourceCheckpoint.Entry().capture(root, Set.of(),
                new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "fence-metrics", events::add),
                () -> { }, (path, owner) -> state(path, count.incrementAndGet()));
        assertEquals(false, result.full().get("complete"));
        assertEquals(1, events.size());
        assertEquals("incomplete", events.get(0).get("status"));
    }

    @Test public void unavailableV1ClosingFencePublishesIncomplete() throws Exception {
        Path root = root();
        var events = new ArrayList<Map<String, Object>>();
        var count = new AtomicInteger();
        var result = new VerifiedSourceCheckpoint.Entry().capture(root, Set.of(),
                new SourceReceipt.Control(() -> false, Long.MAX_VALUE, "closing-metrics", events::add),
                () -> { }, (path, owner) -> {
                    if (count.incrementAndGet() == 2) throw new IOException("closing unavailable");
                    return state(path, 1);
                });
        assertEquals(false, result.full().get("complete"));
        assertEquals(1, events.size());
        assertEquals("incomplete", events.get(0).get("status"));
    }
}

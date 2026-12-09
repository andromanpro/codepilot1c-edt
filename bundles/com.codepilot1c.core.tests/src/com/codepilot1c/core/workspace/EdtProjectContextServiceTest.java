package com.codepilot1c.core.workspace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.Test;

import com.codepilot1c.core.workspace.EdtProjectContextService.ContextException;

public class EdtProjectContextServiceTest {
    private final FakeGateway gateway = new FakeGateway();
    private final EdtProjectContextService service = new EdtProjectContextService(gateway);

    @Test
    public void rejectsTheWholeReplacementIfAnyProjectIsMissing() {
        ContextException failure = assertThrows(ContextException.class,
                () -> service.execute("target", "set", List.of("new", "missing"), false, true));

        assertEquals("PROJECT_NOT_READY", failure.code);
        assertEquals(List.of("original"), gateway.persistent);
        assertEquals(0, gateway.writes);
        assertEquals(0, gateway.builds);
    }

    @Test
    public void previewApplyRepeatAndClearKeepTheContextCacheConsistent() {
        assertEquals("dry_run", service.execute("target", "set", List.of("new"), true, false).status());
        assertEquals(0, gateway.writes);
        assertTrue(service.execute("target", "set", List.of("new"), false, false).settingsChanged());
        assertFalse(service.execute("target", "set", List.of("new"), false, false).settingsChanged());
        assertEquals(1, gateway.writes);
        var cleared = service.execute("target", "set", List.of(), false, true);
        assertEquals(List.of(), cleared.after().persistentContexts());
        assertTrue(cleared.after().cacheMatchesPersistent());
        assertEquals(1, gateway.builds);
    }

    @Test
    public void failedReadbackRestoresThePreviousContext() {
        gateway.ignoreFirstWrite = true;
        ContextException failure = assertThrows(ContextException.class,
                () -> service.execute("target", "set", List.of("new"), false, true));

        assertEquals("READBACK_MISMATCH", failure.code);
        assertEquals(List.of("original"), gateway.persistent);
        assertEquals(2, gateway.writes);
        assertEquals(0, gateway.builds);
    }

    @Test
    public void buildFailureReportsThatSettingsWereSaved() {
        gateway.failBuild = true;
        ContextException failure = assertThrows(ContextException.class,
                () -> service.execute("target", "set", List.of("new"), false, true));

        assertEquals("PROJECT_BUILD_FAILED", failure.code);
        assertEquals(List.of("new"), gateway.persistent);
        assertEquals(1, gateway.writes);
    }

    private static final class FakeGateway implements EdtProjectContextService.Gateway {
        private List<String> persistent = List.of("original");
        private int writes;
        private int builds;
        private boolean ignoreFirstWrite;
        private boolean failBuild;

        @Override
        public void validateProject(String project) {
            if ("missing".equals(project)) {
                throw new ContextException("PROJECT_NOT_READY", project);
            }
        }

        @Override
        public List<String> readPersistent(String project) {
            return persistent;
        }

        @Override
        public List<String> readEffective(String project) {
            return persistent;
        }

        @Override
        public void write(String project, Set<String> names) {
            writes++;
            if (!ignoreFirstWrite || writes != 1) {
                persistent = List.copyOf(names);
            }
        }

        @Override
        public void build(String project) {
            builds++;
            if (failBuild) {
                throw new IllegalStateException("build failed");
            }
        }

        @Override
        public String pluginVersion() {
            return "1.1.31";
        }
    }
}

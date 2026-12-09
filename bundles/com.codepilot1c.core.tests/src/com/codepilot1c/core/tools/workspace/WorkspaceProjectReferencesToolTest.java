package com.codepilot1c.core.tools.workspace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.workspace.WorkspaceProjectReferencesService;
import com.google.gson.JsonParser;

public class WorkspaceProjectReferencesToolTest {

    @Test
    public void inspectReturnsThePublishedStateKeys() throws Exception {
        FakeService service = new FakeService();
        var result = new WorkspaceProjectReferencesTool(service).doExecute(new ToolParameters(
                Map.of("action", "inspect", "project_name", "Oracle"))).get();
        assertTrue(result.isSuccess());
        var json = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertEquals("Oracle", json.get("project_name").getAsString());
        assertEquals("/workspace/Oracle", json.get("location").getAsString());
        assertEquals(service.before.stateSha256(), json.get("state_sha256").getAsString());
        assertTrue(json.has("static_references"));
        assertTrue(json.has("dynamic_references"));
        assertTrue(json.has("effective_references"));
    }

    @Test
    public void addDefaultsToDryRunAndReturnsTheBeforeDigestAtTopLevel() throws Exception {
        FakeService service = new FakeService();
        var result = new WorkspaceProjectReferencesTool(service).doExecute(new ToolParameters(
                Map.of("action", "add", "project_name", "Oracle", "referenced_project", "YAX"))).get();
        assertTrue(result.isSuccess());
        assertTrue(service.dryRun);
        assertNull(service.expected);
        var json = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertEquals(service.before.stateSha256(), json.get("state_sha256").getAsString());
        assertEquals("YAX", json.get("planned_static_references").getAsJsonArray().get(0).getAsString());
        assertFalse(json.get("changed").getAsBoolean());
    }

    @Test
    public void applyPassesTheExpectedDigestAndReturnsTheAfterDigest() throws Exception {
        FakeService service = new FakeService();
        var result = new WorkspaceProjectReferencesTool(service).doExecute(new ToolParameters(Map.of(
                "action", "add", "project_name", "Oracle", "referenced_project", "YAX",
                "dry_run", false, "expected_state_sha256", service.before.stateSha256()))).get();
        assertTrue(result.isSuccess());
        assertFalse(service.dryRun);
        assertEquals(service.before.stateSha256(), service.expected);
        var json = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertEquals(service.after.stateSha256(), json.get("state_sha256").getAsString());
        assertTrue(json.get("changed").getAsBoolean());
    }

    @Test
    public void unsupportedActionsArgumentsAndBooleanCoercionFailBeforeTheService() throws Exception {
        FakeService service = new FakeService();
        WorkspaceProjectReferencesTool tool = new WorkspaceProjectReferencesTool(service);
        for (Map<String, Object> arguments : List.<Map<String, Object>>of(
                Map.of("action", "remove", "project_name", "Oracle"),
                Map.of("action", "add", "project_name", "Oracle", "referenced_project", "YAX", "dry_run", "false"),
                Map.of("action", "inspect", "project_name", "Oracle", "replace", List.of()))) {
            assertFalse(tool.doExecute(new ToolParameters(arguments)).get().isSuccess());
        }
        assertEquals(0, service.calls);
        var schema = JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject();
        assertFalse(schema.get("additionalProperties").getAsBoolean());
    }

    private static final class FakeService extends WorkspaceProjectReferencesService {
        final State before = new State("Oracle", "/workspace/Oracle", List.of(), List.of(), List.of(), "a".repeat(64));
        final State after = new State("Oracle", "/workspace/Oracle", List.of("YAX"), List.of(),
                List.of("YAX"), "b".repeat(64));
        int calls;
        boolean dryRun;
        String expected;

        @Override
        public State inspect(String project) {
            calls++;
            assertEquals("Oracle", project);
            return before;
        }

        @Override
        public AddResult add(String project, String dependency, boolean dryRun, String expected) {
            calls++;
            assertEquals("Oracle", project);
            assertEquals("YAX", dependency);
            this.dryRun = dryRun;
            this.expected = expected;
            return new AddResult(before, dryRun ? before : after, dependency,
                    dryRun, !dryRun, false, List.of("YAX"));
        }
    }
}

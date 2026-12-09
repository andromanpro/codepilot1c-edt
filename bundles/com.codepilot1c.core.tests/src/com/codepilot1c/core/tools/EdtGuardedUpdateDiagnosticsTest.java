package com.codepilot1c.core.tools;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.runtime.EdtProjectResolver;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.edt.runtime.EdtToolErrorCode;
import com.codepilot1c.core.edt.runtime.EdtToolException;
import com.codepilot1c.core.tools.workspace.EdtUpdateInfobaseTool;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Public guarded-update diagnostic presentation with a runtime seam and no native SDK update. */
public class EdtGuardedUpdateDiagnosticsTest {
    @Test
    public void guardedNoDeltaReasonReachesThePublicError() throws Exception {
        assertGuardedReason("No added or modified native objects were captured; explicit preparation is required");
    }

    @Test
    public void guardedPreparationReasonReachesThePublicError() throws Exception {
        assertGuardedReason("Explicit native preparation is required");
    }

    @Test
    public void guardedGenerationReasonReachesThePublicError() throws Exception {
        assertGuardedReason("The approved database generation changed or is unavailable");
    }

    @Test
    public void guardedBaselineReasonReachesThePublicError() throws Exception {
        assertGuardedReason("The native baseline dump information is unavailable");
    }

    @Test
    public void guardedRuntimeCapabilityReasonReachesThePublicError() throws Exception {
        assertGuardedReason("The actual native runtime does not support incremental dump");
    }

    @Test
    public void guardedKnownReasonRedactsSecretsWithoutAppendingItsCause() throws Exception {
        GuardedFixture fixture = new GuardedFixture();
        String password = "synthetic-password-value";
        String apiKey = "synthetic_api_key_value";
        String authorization = "syntheticAuthorizationValue123";
        String bearer = "syntheticBearerValue1234567890";
        String reason = "Explicit native preparation is required password=" + password
                + " api_key=" + apiKey + " Authorization=" + authorization + " Bearer " + bearer;
        fixture.runtime.failure = new EdtToolException(EdtToolErrorCode.EDT_NOT_READY, reason,
                new IllegalStateException("unrecognized-cause-sentinel"));
        JsonObject error = fixture.failure(fixture.arguments());
        String message = error.get("message").getAsString();
        assertEquals(com.codepilot1c.core.logging.LogSanitizer.redactSecrets(reason), message);
        assertTrue(message.contains("Explicit native preparation is required"));
        for (String secret : new String[] {password, apiKey, authorization, bearer, "unrecognized-cause-sentinel"}) {
            assertFalse(message.contains(secret));
        }
        assertTrue(message.contains("[REDACTED]"));
        assertEquals("EDT_NOT_READY", error.get("error_code").getAsString());
        assertEquals(0, fixture.runtime.completedUpdates);
    }

    @Test
    public void guardedNullAndBlankKnownReasonsRetainTheGenericFallback() throws Exception {
        for (String reason : new String[] {null, " \n\t"}) {
            GuardedFixture fixture = new GuardedFixture();
            fixture.runtime.failure = new EdtToolException(EdtToolErrorCode.EDT_NOT_READY, reason);
            JsonObject error = fixture.failure(fixture.arguments());
            assertEquals(GuardedFixture.GENERIC, error.get("message").getAsString());
            assertEquals("EDT_NOT_READY", error.get("error_code").getAsString());
            assertEquals(0, fixture.runtime.completedUpdates);
        }
    }

    @Test
    public void guardedUnknownFailuresRetainGenericMessageAndStableCode() throws Exception {
        for (boolean linkage : new boolean[] {false, true}) {
            GuardedFixture fixture = new GuardedFixture();
            String detail = "unrecognized-internal-detail-sentinel password=synthetic-private-value";
            if (linkage) fixture.runtime.linkageFailure = new LinkageError(detail);
            else fixture.runtime.failure = new IllegalStateException(detail);
            JsonObject error = fixture.failure(fixture.arguments());
            assertEquals(GuardedFixture.GENERIC, error.get("message").getAsString());
            assertFalse(error.toString().contains("unrecognized-internal-detail-sentinel"));
            assertFalse(error.toString().contains("synthetic-private-value"));
            assertEquals("UPDATE_FAILED", error.get("error_code").getAsString());
            assertEquals(0, fixture.runtime.completedUpdates);
        }
    }

    @Test
    public void guardedArgumentGatesStillRejectBeforeTheRuntimeSeam() throws Exception {
        GuardedFixture fixture = new GuardedFixture();
        Map<String, Object> arguments = fixture.arguments();
        arguments.put("full_reload", true);
        JsonObject error = fixture.failure(arguments);
        assertEquals("INVALID_ARGUMENT", error.get("error_code").getAsString());
        assertEquals(GuardedFixture.GENERIC, error.get("message").getAsString());
        assertEquals(0, fixture.runtime.preparations);
        assertEquals(0, fixture.runtime.updateCalls);
    }

    @Test
    public void guardedTargetMismatchStillStopsBeforeUpdate() throws Exception {
        GuardedFixture fixture = new GuardedFixture();
        Map<String, Object> arguments = fixture.arguments();
        arguments.put("expected_target_binding", "c".repeat(64));
        JsonObject error = fixture.failure(arguments);
        assertEquals("INVALID_ARGUMENT", error.get("error_code").getAsString());
        assertEquals(1, fixture.runtime.preparations);
        assertEquals(0, fixture.runtime.updateCalls);
        assertEquals(0, fixture.runtime.completedUpdates);
    }

    @Test
    public void guardedGenerationMismatchRetainsItsCodeAndDoesNotCompleteUpdate() throws Exception {
        GuardedFixture fixture = new GuardedFixture();
        Map<String, Object> arguments = fixture.arguments();
        arguments.put("expected_generation_id", "different-generation");
        JsonObject error = fixture.failure(arguments);
        assertEquals("EDT_NOT_READY", error.get("error_code").getAsString());
        assertEquals(1, fixture.runtime.preparations);
        assertEquals(1, fixture.runtime.updateCalls);
        assertEquals(0, fixture.runtime.completedUpdates);
    }

    @Test
    public void guardedSuccessStillPassesTheExactTargetAndGeneration() throws Exception {
        GuardedFixture fixture = new GuardedFixture();
        ToolResult result = fixture.tool.execute(fixture.arguments()).join();
        assertTrue(result.isSuccess());
        JsonObject json = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertTrue(json.get("updated").getAsBoolean());
        assertEquals(GuardedFixture.BINDING, json.get("target_binding").getAsString());
        assertEquals(GuardedFixture.GENERATION, json.get("generation_before").getAsString());
        assertEquals("incremental", json.get("update_mode").getAsString());
        assertEquals("main_configuration", json.get("delivery_scope").getAsString());
        assertEquals(1, fixture.runtime.completedUpdates);
    }

    private static void assertGuardedReason(String reason) throws Exception {
        GuardedFixture fixture = new GuardedFixture();
        fixture.runtime.failure = new EdtToolException(EdtToolErrorCode.EDT_NOT_READY, reason);
        JsonObject error = fixture.failure(fixture.arguments());
        assertEquals(reason, error.get("message").getAsString());
        assertEquals("EDT_NOT_READY", error.get("error_code").getAsString());
        assertEquals(1, fixture.runtime.preparations);
        assertEquals(1, fixture.runtime.updateCalls);
        assertEquals(0, fixture.runtime.completedUpdates);
    }

    /** Actual public tool execution with a bounded runtime seam and no native SDK update. */
    private static final class GuardedFixture {
        static final String BINDING = "b".repeat(64);
        static final String GENERATION = "approved-generation";
        static final String GENERIC =
                "The bound native configuration update was rejected or did not complete; verify its state before retrying";
        final File workspace;
        final GuardedRuntimeService runtime;
        final EdtUpdateInfobaseTool tool;

        GuardedFixture() throws Exception {
            workspace = Files.createTempDirectory("guarded-update-diagnostic").toRealPath().toFile();
            runtime = new GuardedRuntimeService(workspace);
            tool = new TestEdtUpdateInfobaseTool(new StubProjectResolver() {
                @Override
                public String resolveTestRuntimeProjectName(String projectName, File ignored) {
                    return projectName;
                }
            }, runtime, workspace);
        }

        Map<String, Object> arguments() {
            return new java.util.HashMap<>(Map.of(
                    "project_name", "Demo",
                    "expected_target_binding", BINDING,
                    "expected_generation_id", GENERATION,
                    "full_reload", false,
                    "async", false,
                    "dry_run", false,
                    "keep_connected", true,
                    "allow_conflict_override", false));
        }

        JsonObject failure(Map<String, Object> arguments) {
            ToolResult result = tool.execute(arguments).join();
            assertFalse(result.isSuccess());
            JsonObject json = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
            assertEquals("error", json.get("status").getAsString());
            assertFalse(json.get("updated").getAsBoolean());
            return json;
        }
    }

    private static final class GuardedRuntimeService extends EdtRuntimeService {
        final File workspace;
        RuntimeException failure;
        LinkageError linkageFailure;
        int preparations;
        int updateCalls;
        int completedUpdates;

        GuardedRuntimeService(File workspace) {
            this.workspace = workspace;
        }

        @Override
        public ConfigurationUpdateTarget prepareConfigurationUpdate(String projectName, InfobaseReference infobase,
                String expectedBinding) {
            preparations++;
            assertEquals("Demo", projectName);
            if (!GuardedFixture.BINDING.equals(expectedBinding)) {
                throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                        "The approved configuration update target differs");
            }
            return new ConfigurationUpdateTarget(null, infobase, expectedBinding,
                    new java.util.UUID(0, 1), workspace.toPath());
        }

        @Override
        public boolean updateConfiguration(ConfigurationUpdateTarget target, String expectedGeneration,
                org.eclipse.core.runtime.IProgressMonitor monitor) {
            updateCalls++;
            assertEquals(GuardedFixture.BINDING, target.binding());
            if (!GuardedFixture.GENERATION.equals(expectedGeneration)) {
                throw new EdtToolException(EdtToolErrorCode.EDT_NOT_READY,
                        "The approved database generation changed or is unavailable");
            }
            if (failure != null) throw failure;
            if (linkageFailure != null) throw linkageFailure;
            completedUpdates++;
            return true;
        }
    }

    private static final class TestEdtUpdateInfobaseTool extends EdtUpdateInfobaseTool {
        private final File workspaceRoot;

        TestEdtUpdateInfobaseTool(EdtProjectResolver resolver, EdtRuntimeService runtime, File workspaceRoot) {
            super(resolver, runtime);
            this.workspaceRoot = workspaceRoot;
        }

        @Override
        protected File getWorkspaceRoot() {
            return workspaceRoot;
        }
    }

    private static class StubProjectResolver extends EdtProjectResolver {
        @Override
        public InfobaseReference resolveInfobase(String projectName, File workspaceRoot) {
            return null;
        }
    }
}

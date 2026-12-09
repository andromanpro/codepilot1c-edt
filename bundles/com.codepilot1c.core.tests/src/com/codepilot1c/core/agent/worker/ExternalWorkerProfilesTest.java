/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class ExternalWorkerProfilesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void dshProfileStagesItsFourVerifiedAssetsAndKeepsSubscriptionRouting() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        fixture.dshProfile();
        ExternalWorkerProfiles.Profile profile = ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "glm-5.3-flash");
        assertEquals("dsh", profile.controller().get("kind").getAsString());
        assertEquals("direct", profile.controller().get("network_route").getAsString());
        assertEquals("subscription", profile.controller().get("billing").getAsString());
        assertEquals("high", profile.controller().get("reasoning_effort").getAsString());
        assertArrayEquals(Files.readAllBytes(fixture.main), Files.readAllBytes(profile.script()));
        for (String name : List.of("binding_script", "headless_script", "sdk_manifest")) {
            assertTrue(Files.isRegularFile(Path.of(profile.controller().get(name).getAsString())));
        }
        List<String> command = profile.command(fixture.root.resolve("bootstrap.json"));
        assertEquals("-B", command.get(1));
        assertEquals(profile.script().toString(), command.get(2));
        assertEquals("--bootstrap", command.get(3));
        assertFalse(profile.controller().has("capability"));
    }

    @Test public void dshRejectsUnexpectedEnvironmentAndWrongModelBeforeAssetStaging() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        fixture.dshProfile();
        fixture.entry.addProperty("api_key_file", "forbidden"); fixture.save();
        assertThrows(WorkerExternalSessions.ProtocolException.class,
                () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "glm-5.3-flash"));
        assertFalse(Files.exists(fixture.state));
        fixture.entry.remove("api_key_file"); fixture.save();
        assertEquals("EXTERNAL_WORKER_MODEL_UNAVAILABLE", assertThrows(WorkerExternalSessions.ProtocolException.class,
                () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "glm-5.3")).code());
        assertFalse(Files.exists(fixture.state));
    }

    @Test public void dshDoesNotReuseAModifiedStagedHeadlessController() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        fixture.dshProfile();
        ExternalWorkerProfiles.Profile profile = ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "glm-5.3-flash");
        Files.writeString(Path.of(profile.controller().get("headless_script").getAsString()), "tampered staged hook");
        assertEquals("EXTERNAL_WORKER_PROFILE_CHANGED", assertThrows(WorkerExternalSessions.ProtocolException.class,
                () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "glm-5.3-flash")).code());
    }

    @Test public void absentExternalProfileDoesNotCreateControllerAssets() throws Exception {
        Path providers = temporary.newFolder().toPath();
        Path state = providers.resolve("state");
        assertEquals("EXTERNAL_WORKER_PROFILE_UNAVAILABLE", assertThrows(WorkerExternalSessions.ProtocolException.class,
                () -> ExternalWorkerProfiles.load(providers, state, "codex", "approved-model")).code());
        assertFalse(Files.exists(state));
    }

    @Test public void explicitVerifiedPairStagesTogetherWithoutCheckoutReferences() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        ExternalWorkerProfiles.Profile profile = fixture.load();
        assertNotEquals(fixture.main, profile.script());
        assertArrayEquals(Files.readAllBytes(fixture.main), Files.readAllBytes(profile.script()));
        assertArrayEquals(Files.readAllBytes(fixture.helper), Files.readAllBytes(profile.script().resolveSibling("codex_appserver.py")));
        assertEquals(fixture.state.toRealPath(), profile.script().getParent().getParent().getParent());
        Path bootstrap = fixture.root.resolve("bootstrap.json");
        List<String> command = profile.command(bootstrap);
        assertEquals("--bootstrap", command.get(command.size() - 2));
        assertEquals(bootstrap.toString(), command.get(command.size() - 1));
        assertFalse(profile.controller().has("launcher"));
    }

    @Test public void modifiedSourceOrStagedAssetNeverReusesTheApprovedHash() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        ExternalWorkerProfiles.Profile profile = fixture.load();
        Files.writeString(profile.script(), "changed staged code");
        assertEquals("EXTERNAL_WORKER_PROFILE_CHANGED", assertThrows(WorkerExternalSessions.ProtocolException.class, fixture::load).code());
        Files.writeString(fixture.main, "changed source code");
        assertEquals("EXTERNAL_WORKER_PROFILE_CHANGED", assertThrows(WorkerExternalSessions.ProtocolException.class, fixture::load).code());
    }

    @Test public void unassignedModelAndUnknownHostConfigurationAreRejectedBeforeStaging() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        assertEquals("EXTERNAL_WORKER_MODEL_UNAVAILABLE", assertThrows(WorkerExternalSessions.ProtocolException.class,
                () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "other-model")).code());
        assertFalse(Files.exists(fixture.state));
        fixture.entry.addProperty("env", "untrusted field");
        fixture.save();
        assertEquals("EXTERNAL_WORKER_PROFILE_UNAVAILABLE", assertThrows(WorkerExternalSessions.ProtocolException.class, fixture::load).code());
    }

    @Test public void runtimeJarIsStreamedStagedPinnedAndLaunchedWithBoundedJvm() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        fixture.runtimeProfile();
        ExternalWorkerProfiles.Profile profile = ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "deepseek/deepseek-v4.1-flash");
        assertEquals("runtime-agent", profile.controller().get("kind").getAsString());
        assertArrayEquals(Files.readAllBytes(fixture.main), Files.readAllBytes(profile.script()));
        assertNotEquals(fixture.main, profile.script());
        List<String> command = profile.command(fixture.root.resolve("bootstrap.json"));
        assertEquals(List.of("-Xmx512m", "-XX:ActiveProcessorCount=2", "-jar", profile.script().toString(), "agent", "worker", "--bootstrap"), command.subList(1, 8));
        Files.writeString(profile.script(), "tampered runtime");
        assertEquals("EXTERNAL_WORKER_PROFILE_CHANGED", assertThrows(WorkerExternalSessions.ProtocolException.class,
                () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "deepseek/deepseek-v4.1-flash")).code());
    }

    @Test public void runtimeRejectsKeysNonLoopbackRecorderAndOversizedJar() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        fixture.runtimeProfile();
        fixture.entry.addProperty("api_key_file", "forbidden"); fixture.save();
        assertThrows(WorkerExternalSessions.ProtocolException.class, () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "deepseek/deepseek-v4.1-flash"));
        assertFalse(Files.exists(fixture.state));
        fixture.entry.remove("api_key_file"); fixture.entry.addProperty("recorder_endpoint", "http://example.invalid:8888/v1"); fixture.save();
        assertThrows(WorkerExternalSessions.ProtocolException.class, () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "deepseek/deepseek-v4.1-flash"));
        fixture.entry.addProperty("recorder_endpoint", "http://127.0.0.1:8888/v1"); fixture.save();
        try (var file = new java.io.RandomAccessFile(fixture.main.toFile(), "rw")) { file.setLength(ExternalWorkerProfiles.MAX_RUNTIME_JAR_BYTES + 1); }
        assertThrows(WorkerExternalSessions.ProtocolException.class, () -> ExternalWorkerProfiles.load(fixture.providers, fixture.state, "codex", "deepseek/deepseek-v4.1-flash"));
    }

    static final class Fixture {
        final Path root;
        final Path providers;
        final Path state;
        final Path main;
        final Path helper;
        final JsonObject entry = new JsonObject();
        final JsonObject document = new JsonObject();
        Fixture(Path root) throws Exception {
            this.root = root;
            providers = Files.createDirectories(root.resolve("providers"));
            state = root.resolve("external-workers");
            main = root.resolve("source-controller.py");
            helper = root.resolve("source-helper.py");
            Files.writeString(main, "# synthetic controller; never executed by these tests\n");
            Files.writeString(helper, "# synthetic helper; never executed by these tests\n");
            Path java = Path.of(System.getProperty("java.home"), "bin", "java.exe");
            if (!Files.exists(java)) java = Path.of(System.getProperty("java.home"), "bin", "java");
            JsonArray launcher = new JsonArray();
            launcher.add(java.toString());
            JsonArray models = new JsonArray();
            models.add("approved-model");
            entry.addProperty("controller", "codex-app-server");
            entry.add("launcher", launcher);
            entry.add("models", models);
            entry.addProperty("codex_executable", java.toString());
            entry.addProperty("codex_home", root.toString());
            entry.addProperty("reasoning_effort", "low");
            entry.addProperty("network_route", "system-proxy");
            entry.addProperty("proxy_uri", "http://127.0.0.1:10809");
            entry.addProperty("controller_script", main.toString());
            entry.addProperty("controller_sha256", HexFormat.of().formatHex(WorkerExternalSessions.digest(Files.readAllBytes(main))));
            entry.addProperty("helper_script", helper.toString());
            entry.addProperty("helper_sha256", HexFormat.of().formatHex(WorkerExternalSessions.digest(Files.readAllBytes(helper))));
            document.addProperty("schema_version", 1);
            JsonObject definitions = new JsonObject();
            definitions.add("codex", entry);
            document.add("providers", definitions);
            save();
        }
        void save() throws Exception { Files.writeString(providers.resolve("external-workers.json"), document.toString()); }
        void dshProfile() throws Exception {
            JsonArray launcher = entry.getAsJsonArray("launcher").deepCopy();
            String executable = launcher.get(0).getAsString();
            launcher.add("-B");
            entry.keySet().clear();
            entry.addProperty("controller", "dsh"); entry.add("launcher", launcher);
            JsonArray models = new JsonArray(); models.add("glm-5.3-flash"); entry.add("models", models);
            entry.addProperty("node_executable", executable); entry.addProperty("dsh_executable", executable);
            entry.addProperty("dsh_home", root.toString()); entry.addProperty("hermes_home", root.toString());
            entry.addProperty("project", "controlled-fixture"); entry.addProperty("reasoning_effort", "high");
            entry.addProperty("network_route", "direct"); entry.addProperty("billing", "subscription");
            for (String name : List.of("controller", "binding", "headless")) {
                Path path = name.equals("controller") ? main : helper;
                entry.addProperty(name + "_script", path.toString());
                entry.addProperty(name + "_sha256", HexFormat.of().formatHex(WorkerExternalSessions.digest(Files.readAllBytes(path))));
            }
            entry.addProperty("sdk_manifest", helper.toString());
            entry.addProperty("sdk_manifest_sha256", HexFormat.of().formatHex(WorkerExternalSessions.digest(Files.readAllBytes(helper))));
            save();
        }
        void runtimeProfile() throws Exception {
            JsonArray launcher = entry.getAsJsonArray("launcher").deepCopy();
            entry.keySet().clear();
            entry.addProperty("controller", "runtime-agent"); entry.add("launcher", launcher);
            JsonArray models = new JsonArray(); models.add("deepseek/deepseek-v4.1-flash"); entry.add("models", models);
            entry.addProperty("runtime_jar", main.toString());
            entry.addProperty("runtime_sha256", HexFormat.of().formatHex(WorkerExternalSessions.digest(Files.readAllBytes(main))));
            entry.addProperty("recorder_endpoint", "http://127.0.0.1:8888/v1");
            entry.addProperty("reasoning_effort", "none"); entry.addProperty("max_output_tokens", 2048);
            entry.addProperty("network_route", "system-proxy"); entry.addProperty("proxy_uri", "http://127.0.0.1:10809");
            save();
        }
        ExternalWorkerProfiles.Profile load() throws Exception {
            return ExternalWorkerProfiles.load(providers, state, "codex", "approved-model");
        }
    }
}

/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.cli.command;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.runtime.agent.JobScopedMcpToolRuntime;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class WorkerJobBootstrapTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void explicitBootstrapHasPrivateCredentialAndNoProviderKey() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        try (WorkerJobBootstrap bootstrap = fixture.open(); var provider = bootstrap.providerConfiguration(); var mcp = bootstrap.mcpConfiguration()) {
            assertFalse(provider.hasApiKey());
            assertFalse(bootstrap.toString().contains(fixture.capability));
            assertFalse(mcp.toString().contains(fixture.capability));
            assertFalse(bootstrap.safeText("prefix " + fixture.capability));
            assertFalse(bootstrap.safeText(fixture.capability.toUpperCase()));
            assertTrue(bootstrap.safeText("Safe diagnostic"));
        }
    }

    @Test public void unknownCredentialFieldsAreRejectedAtBothLevels() throws Exception {
        for (String name : java.util.List.of("api_key", "api_key_file", "env", "provider_api_key")) {
            Fixture fixture = new Fixture(temporary.newFolder().toPath());
            fixture.value.addProperty(name, "forbidden"); fixture.save();
            assertThrows(IllegalStateException.class, fixture::open);
            fixture.value.remove(name); fixture.controller.addProperty(name, "forbidden"); fixture.save();
            assertThrows(IllegalStateException.class, fixture::open);
        }
    }

    @Test public void rejectsJarTamperWrongExecutingJarAndRemoteRecorder() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        Files.writeString(fixture.jar, "tampered");
        assertThrows(IllegalStateException.class, fixture::open);
        fixture = new Fixture(temporary.newFolder().toPath());
        Fixture wrong = fixture;
        assertThrows(IllegalStateException.class, () -> WorkerJobBootstrap.read(wrong.bootstrap, wrong.bootstrap));
        fixture.controller.addProperty("recorder_endpoint", "http://example.invalid:8888/v1"); fixture.save();
        assertThrows(IllegalStateException.class, fixture::open);
    }

    @Test public void rejectsUnsupportedBoundsAndOutputOutsideWorkingDirectory() throws Exception {
        Fixture fixture = new Fixture(temporary.newFolder().toPath());
        fixture.value.addProperty("max_steps", "10"); fixture.save();
        assertThrows(IllegalStateException.class, fixture::open);
        fixture.value.addProperty("max_steps", 10); fixture.controller.addProperty("output_directory", temporary.newFolder().toPath().toString()); fixture.save();
        assertThrows(IllegalStateException.class, fixture::open);
    }

    static final class Fixture {
        final Path root, jar, bootstrap, output;
        final String capability = "c".repeat(64), job = UUID.randomUUID().toString(), lease = UUID.randomUUID().toString();
        final JsonObject value = new JsonObject(), controller = new JsonObject(), catalog = new JsonObject();
        String rawCatalog, catalogHash;
        Fixture(Path root) throws Exception {
            this.root = root; jar = root.resolve("runtime.jar"); Files.writeString(jar, "synthetic jar bytes");
            output = Files.createDirectory(root.resolve("controller")); bootstrap = root.resolve("bootstrap.json");
            long deadline = System.currentTimeMillis() + 10000;
            value.addProperty("schema_version", 1); value.addProperty("protocol_version", 1);
            value.addProperty("endpoint", "http://127.0.0.1:8766/worker/" + job + "/" + lease + "/mcp");
            value.addProperty("capability", capability); value.addProperty("job_id", job); value.addProperty("lease_id", lease);
            value.addProperty("attempt", 1); value.addProperty("specification_sha256", "a".repeat(64));
            value.addProperty("max_steps", 10); value.addProperty("timeout_ms", 10000); value.addProperty("deadline_epoch_ms", deadline);
            catalog.addProperty("protocol_version", 1); catalog.addProperty("job_id", job); catalog.addProperty("lease_id", lease);
            catalog.addProperty("attempt", 1); catalog.addProperty("specification_sha256", "a".repeat(64));
            catalog.addProperty("max_steps", 10); catalog.addProperty("timeout_ms", 10000); catalog.addProperty("deadline_epoch_ms", deadline);
            catalog.add("prepared_messages", JsonParser.parseString("[{\"role\":\"SYSTEM\",\"content\":\"Host system\"},{\"role\":\"USER\",\"content\":\"Host task\"}]"));
            catalog.add("tools", JsonParser.parseString("[{\"name\":\"native\",\"description\":\"Native\",\"input_schema\":{\"type\":\"object\"},\"annotations\":null,\"returns_control\":false}]"));
            rawCatalog = new com.google.gson.Gson().toJson(catalog); catalogHash = JobScopedMcpToolRuntime.hash(rawCatalog);
            value.addProperty("catalog_sha256", catalogHash);
            controller.addProperty("kind", "runtime-agent"); controller.addProperty("provider_id", "deepseek");
            controller.addProperty("model", "deepseek/deepseek-v4.1-flash"); controller.addProperty("reasoning_effort", "none");
            controller.addProperty("max_output_tokens", 2048); controller.addProperty("network_route", "system-proxy");
            controller.addProperty("proxy_uri", "http://127.0.0.1:10809"); controller.addProperty("recorder_endpoint", "http://127.0.0.1:8888/v1");
            controller.addProperty("runtime_jar", jar.toString()); controller.addProperty("runtime_sha256", JobScopedMcpToolRuntime.hash("synthetic jar bytes"));
            controller.addProperty("profile_manifest_sha256", "b".repeat(64));
            controller.addProperty("working_directory", root.toString()); controller.addProperty("output_directory", output.toString());
            value.add("controller", controller); save();
        }
        void save() throws Exception {
            Files.writeString(bootstrap, value.toString());
            try { Files.setPosixFilePermissions(bootstrap, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")); }
            catch (UnsupportedOperationException windows) { /* The host owns Windows ACL restriction. */ }
        }
        WorkerJobBootstrap open() { return WorkerJobBootstrap.read(bootstrap, jar); }
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.skills.SkillCatalog;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class WorkerSkillAccessTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void normalWorkerEntryReadsPinnedKnowledgeAndRecordsItsUse() throws Exception {
        Fixture fixture = new Fixture();
        var runtime = fixture.base.tools(fixture.specification, ignored -> { });
        JsonObject request = new JsonObject();
        request.addProperty("name", "worker-fixture");
        var read = runtime.execute("skill", request, CancellationToken.none()).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(read.message(), read.error());
        assertTrue(read.data().toString().contains("original knowledge"));
        assertEquals(1, runtime.verification().getAsJsonArray("knowledge_reads").size());
        JsonObject proof = runtime.verification().getAsJsonArray("knowledge_reads").get(0).getAsJsonObject();
        assertEquals(fixture.material.sha256(), proof.get("sha256").getAsString());
        assertTrue(proof.get("read_bytes").getAsInt() > 0);
        assertEquals(0, fixture.base.dispatches.get());
        assertEquals("UNKNOWN_TOOL", runtime.execute("write_file", request, CancellationToken.none()).toCompletableFuture().get().code());
    }

    @Test public void workerRetainsApprovedBytesAndRejectsUnassignedResources() throws Exception {
        Fixture fixture = new Fixture();
        var runtime = fixture.base.tools(fixture.specification, ignored -> { });
        byte[] original = Files.readAllBytes(fixture.skillFile);
        Files.writeString(fixture.skillFile, fixture.material.text().replace(
                "original knowledge", "updated knowledge"));
        assertThrows(IllegalArgumentException.class,
                () -> fixture.base.tools(fixture.specification, ignored -> { }));
        JsonObject updatedSpec = fixture.specification.deepCopy();
        var catalog = new SkillCatalog(fixture.base.root, temporary.newFolder().toPath());
        var updated = catalog.readMaterial("worker-fixture", "SKILL.md", true);
        updatedSpec.getAsJsonObject("assignment").getAsJsonArray("knowledge").get(0).getAsJsonObject()
                .addProperty("sha256", updated.sha256());
        var updatedRuntime = fixture.base.tools(updatedSpec, ignored -> { });
        Files.write(fixture.skillFile, original);
        fixture.base.tools(fixture.specification, ignored -> { });
        assertThrows(IllegalArgumentException.class,
                () -> fixture.base.tools(updatedSpec, ignored -> { }));
        JsonObject request = new JsonObject();
        request.addProperty("name", "worker-fixture");
        var read = runtime.execute("skill", request, CancellationToken.none()).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(read.error());
        assertTrue(read.data().toString().contains("original knowledge"));
        var readUpdated = updatedRuntime.execute("skill", request, CancellationToken.none())
                .toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(readUpdated.error());
        assertTrue(readUpdated.data().toString().contains("updated knowledge"));
        assertNotEquals(read.data(), readUpdated.data());
        request.addProperty("resource", "references/unassigned.md");
        assertTrue(runtime.execute("skill", request, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(1, runtime.verification().getAsJsonArray("knowledge_reads").size());
    }

    @Test public void alteredOrMissingKnowledgePreventsWorkerPreparation() throws Exception {
        Fixture fixture = new Fixture();
        fixture.specification.getAsJsonObject("assignment").getAsJsonArray("knowledge").get(0).getAsJsonObject()
                .addProperty("sha256", "0".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.specification));
        fixture.specification.getAsJsonObject("assignment").remove("knowledge");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.specification));
    }

    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture base = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final Path skillFile;
        final SkillCatalog.Material material;
        final JsonObject specification = base.spec("skill-access");

        Fixture() throws Exception {
            Path directory = Files.createDirectories(base.root.resolve(".codepilot1c/skills/worker-fixture"));
            skillFile = Files.writeString(directory.resolve("SKILL.md"),
                    "---\nname: worker-fixture\ndescription: test knowledge\n---\noriginal knowledge");
            material = new SkillCatalog(base.root, temporary.newFolder().toPath()).readMaterial("worker-fixture", "SKILL.md", true);
            JsonArray allowed = new JsonArray();
            allowed.add("skill");
            allowed.add("ask_architect");
            specification.add("allowed_tools", allowed);
            JsonObject pinned = new JsonObject();
            pinned.addProperty("name", material.name());
            pinned.addProperty("resource", material.resource());
            pinned.addProperty("sha256", material.sha256());
            JsonArray knowledge = new JsonArray();
            knowledge.add(pinned);
            specification.getAsJsonObject("assignment").add("knowledge", knowledge);
        }
    }
}

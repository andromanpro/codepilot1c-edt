// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.skills;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.tools.SkillTool;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class SkillMaterialTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void bundledBspIsReadFromTheArtifactWithPinnedProvenance() throws Exception {
        SkillCatalog catalog = new SkillCatalog(temporary.newFolder().toPath(), temporary.newFolder().toPath());
        var root = catalog.readMaterial("bsp", "SKILL.md", true);
        assertEquals("BUNDLED", root.sourceType());
        assertEquals("bsp-edt-20261115-1", root.provenance().get("bundle_version").getAsString());
        var printing = catalog.readMaterial("bsp", "references/print-reports.md", true);
        assertTrue(printing.text().contains("УправлениеПечатью"));
        assertEquals("aa43038b18844e19085df3e63ee08a8e7b94a361", printing.provenance().get("commit").getAsString());
        assertTrue(root.text().contains("ask_architect"));
    }

    @Test public void localResourceTraversalAndAliasesAreRejected() throws Exception {
        Path project = temporary.newFolder().toPath();
        Path home = temporary.newFolder().toPath();
        Path skill = Files.createDirectories(project.resolve(".codepilot1c/skills/local"));
        Files.writeString(skill.resolve("SKILL.md"), "---\nname: local\ndescription: local\n---\nbody");
        Path outside = Files.writeString(project.resolve("outside.md"), "private");
        SkillCatalog catalog = new SkillCatalog(project, home);
        for (String resource : new String[] {"../outside.md", "nested/../../outside.md", "C:/outside.md", "nested\\outside.md"}) {
            assertThrows(IllegalArgumentException.class, () -> catalog.readMaterial("local", resource, true));
        }
        Files.createSymbolicLink(skill.resolve("alias.md"), outside);
        assertThrows(java.io.IOException.class, () -> catalog.readMaterial("local", "alias.md", true));
        Files.createLink(skill.resolve("hardlink.md"), outside);
        assertThrows(java.io.IOException.class, () -> catalog.readMaterial("local", "hardlink.md", true));
    }

    @Test public void frozenToolReadsOnlyAssignedBytesAndRecordsTheActualRange() throws Exception {
        JsonObject provenance = new JsonObject();
        provenance.addProperty("version", "fixture-1");
        String text = "first\nsecond\nthird";
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var material = new SkillCatalog.Material("local", "SKILL.md", "PROJECT", text, hash, provenance);
        SkillTool tool = SkillTool.frozen(List.of(material));
        var first = tool.execute(Map.of("name", "local", "line_count", 1)).join();
        assertTrue(first.getErrorMessage(), first.isSuccess());
        assertEquals("first", first.getStructuredString("text"));
        assertEquals(2, first.getStructuredData().get("next_line").getAsInt());
        assertEquals(hash, first.getStructuredString("sha256"));
        assertTrue(tool.execute(Map.of("name", "local", "start_line", 2, "line_count", 2)).join().isSuccess());
        assertFalse(tool.execute(Map.of("name", "local", "resource", "other.md")).join().isSuccess());
        assertFalse(tool.execute(Map.of("name", "local", "line_count", 201)).join().isSuccess());
        assertFalse(tool.execute(Map.of("name", "local", "start_line", 1.5)).join().isSuccess());
        assertEquals(2, tool.readReceipts().size());
        assertFalse(tool.readReceipts().get(0).getAsJsonObject().has("text"));
    }

    @Test public void chatToolUsesTheCapturedProjectInsteadOfTheProcessWorkingDirectory() throws Exception {
        Path project = temporary.newFolder().toPath();
        Path directory = Files.createDirectories(project.resolve(".codepilot1c/skills/captured-fixture"));
        Files.writeString(directory.resolve("SKILL.md"), "---\nname: captured-fixture\ndescription: captured\n---\ncaptured project body");
        var context = new com.codepilot1c.core.tools.ToolExecutionContext("explore",
                com.codepilot1c.core.agent.profiles.AgentCapability.READ_ONLY, 0, project.toString(), "fixture");
        var result = new SkillTool().execute(Map.of("name", "captured-fixture"), context).join();
        assertTrue(result.getErrorMessage(), result.isSuccess());
        assertTrue(result.getStructuredString("text").contains("captured project body"));
        assertEquals("PROJECT", result.getStructuredString("source_type"));
    }

    @Test public void frozenBspDefaultsToItsPinnedSectionAndPublishesThatSection() throws Exception {
        SkillCatalog catalog = new SkillCatalog(temporary.newFolder().toPath(), temporary.newFolder().toPath());
        var printing = catalog.readMaterial("bsp", "references/print-reports.md", true);
        SkillTool tool = SkillTool.frozen(List.of(printing));
        var result = tool.execute(Map.of("name", "bsp", "start_line", 69, "line_count", 15)).join();
        assertTrue(result.getErrorMessage(), result.isSuccess());
        assertEquals(printing.resource(), result.getStructuredString("resource"));
        assertEquals(printing.sha256(), result.getStructuredString("sha256"));
        var properties = JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject().getAsJsonObject("properties");
        assertEquals("[\"bsp\"]", properties.getAsJsonObject("name").get("enum").toString());
        assertEquals("[\"references/print-reports.md\"]", properties.getAsJsonObject("resource").get("enum").toString());
        assertFalse(tool.execute(Map.of("name", "bsp", "resource", "SKILL.md")).join().isSuccess());
        assertEquals(1, tool.readReceipts().size());
    }

    @Test public void frozenSkillRequiresAnExplicitChoiceUnlessItsIndexIsPinned() throws Exception {
        SkillCatalog catalog = new SkillCatalog(temporary.newFolder().toPath(), temporary.newFolder().toPath());
        var index = catalog.readMaterial("bsp", "SKILL.md", true);
        var printing = catalog.readMaterial("bsp", "references/print-reports.md", true);
        var alternate = new SkillCatalog.Material("bsp", "references/alternate.md",
                printing.sourceType(), printing.text(), printing.sha256(), printing.provenance());
        SkillTool withoutIndex = SkillTool.frozen(List.of(printing, alternate));
        var ambiguous = withoutIndex.execute(Map.of("name", "bsp")).join();
        assertFalse(ambiguous.isSuccess());
        assertTrue(ambiguous.getErrorMessage().contains("Specify a resource"));
        assertTrue(withoutIndex.execute(Map.of("name", "bsp", "resource", printing.resource())).join().isSuccess());
        SkillTool withIndex = SkillTool.frozen(List.of(index, printing));
        assertEquals(index.resource(), withIndex.execute(Map.of("name", "bsp")).join().getStructuredString("resource"));
    }
}

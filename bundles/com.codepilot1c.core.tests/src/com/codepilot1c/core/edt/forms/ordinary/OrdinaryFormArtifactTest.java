// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.forms.ordinary;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class OrdinaryFormArtifactTest {
    private static final String MODULE = "Function Calculate() Export\r\n    Return 1;\r\nEndFunction\r\n";

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void keepsTheExactProposalAcrossReopenAndPreservesUnrelatedEditsWhenReapplied() throws Exception {
        var storage = temporary.getRoot().toPath();
        var target = new OrdinaryFormDrafts.Target("file:/fixture", "src/Forms/Edit/Form.oform");
        var patch = new OrdinaryFormDrafts.Patch("replace_module_text", null, "Return 1", "Return 2");
        var draft = new OrdinaryFormDrafts(storage).create(target, "a".repeat(64), patch);

        var later = new OrdinaryFormArtifact(fixture("27", MODULE));
        later.setTitle("en", "Edited elsewhere");
        var reopened = new OrdinaryFormDrafts(storage).read(draft.id(), target);
        assertEquals(draft, reopened);
        reopened.patch().apply(later);
        var saved = new OrdinaryFormArtifact(later.bytes());
        assertEquals("Edited elsewhere", saved.titles().get("en"));
        assertEquals(MODULE.replace("Return 1", "Return 2"), saved.module());
    }

    @Test
    public void conflictingModuleChangeCannotConsumeDraftOrChangeCurrentBytes() throws Exception {
        var store = new OrdinaryFormDrafts(temporary.getRoot().toPath());
        var target = new OrdinaryFormDrafts.Target("file:/fixture", "src/Forms/Edit/Form.oform");
        var patch = new OrdinaryFormDrafts.Patch("replace_module_text", null, "Return 1", "Return 2");
        var draft = store.create(target, "a".repeat(64), patch);
        byte[] current = fixture("27", MODULE.replace("Return 1", "Return 3"));
        var later = new OrdinaryFormArtifact(current);

        assertThrows(IllegalArgumentException.class, () -> store.read(draft.id(),
                new OrdinaryFormDrafts.Target("file:/different-project", target.path())));
        assertThrows(IllegalArgumentException.class, () -> store.read(draft.id(), target).patch().apply(later));
        assertArrayEquals(current, later.bytes());
        assertEquals(draft, store.read(draft.id(), target));
    }

    @Test
    public void editsOneTranslationWithoutChangingModuleOrOpaqueEntry() {
        byte[] fixture = fixture("27", MODULE);
        var edited = new OrdinaryFormArtifact(fixture);
        edited.setTitle("ru", "Новая \"форма\"");
        var reopened = new OrdinaryFormArtifact(edited.bytes());
        assertEquals(Map.of("ru", "Новая \"форма\"", "en", "Old form"), reopened.titles());
        assertEquals(MODULE, reopened.module());
        assertEntryUnchanged("module", fixture, edited.bytes());
        assertEntryUnchanged("opaque", fixture, edited.bytes());
    }

    @Test
    public void editsOneModuleFragmentAndPreservesLayoutBytes() {
        byte[] fixture = fixture("27", MODULE);
        var edited = new OrdinaryFormArtifact(fixture);
        edited.replaceModuleText("Return 1", "Return 2");
        assertEquals(MODULE.replace("Return 1", "Return 2"), new OrdinaryFormArtifact(edited.bytes()).module());
        assertEntryUnchanged("form", fixture, edited.bytes());
        assertEntryUnchanged("opaque", fixture, edited.bytes());
    }

    @Test
    public void failedEditsKeepTheContainerBytes() {
        byte[] fixture = fixture("24", MODULE + MODULE);
        var editable = new OrdinaryFormArtifact(fixture);
        assertThrows(IllegalArgumentException.class, () -> editable.setTitle("ru", "Другая форма"));
        assertThrows(IllegalArgumentException.class, () -> editable.replaceModuleText("Return 1", "Return 2"));
        assertArrayEquals(fixture, editable.bytes());
    }

    private static byte[] fixture(String version, String module) {
        var container = V8Container.empty();
        container.add(V8Container.Entry.of("form", text("{" + version
                + ",{16,{{1,2,{\"ru\",\"Форма\"},{\"en\",\"Old form\"}},4},0,500,350}}")));
        container.add(V8Container.Entry.of("module", text(module)));
        container.add(V8Container.Entry.of("opaque", new byte[] {0, 3, -7, 28}));
        return container.write();
    }

    private static byte[] text(String value) {
        return ("\ufeff" + value).getBytes(StandardCharsets.UTF_8);
    }

    private static void assertEntryUnchanged(String name, byte[] original, byte[] edited) {
        assertArrayEquals(V8Container.read(original).find(name).getData(), V8Container.read(edited).find(name).getData());
    }
}

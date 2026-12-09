// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.forms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com.codepilot1c.core.edt.forms.FormBindingDiagnostics.BindingKey;
import com.codepilot1c.core.edt.forms.FormBindingDiagnostics.Finding;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

public class FormBindingDiagnosticsTest {
    private static final String FILE = "src/Documents/Fixture/Forms/Edit/Form.form";
    private static final BindingKey COLUMN = new BindingKey("12", "OwnColumn", "dataPath");
    private static final BindingKey PAGE = new BindingKey("13", "Page", "titleDataPath");

    @Test
    public void comparesSavedColumnAndPageBindingWithCanonicalModelPaths() {
        var saved = readForm("Object.Lines.Code");
        var model = Map.of(COLUMN, "Object.Lines.Code", PAGE, "Объект.Title",
                new BindingKey("1", "ParentColumn", "dataPath"), "Object.Other");
        assertEquals("Object.Lines.Code", saved.get(COLUMN));
        assertEquals("Object.Title", saved.get(PAGE));
        var result = FormBindingDiagnostics.compare(FILE, saved, model,
                path -> path.replace("Объект.", "Object."));
        assertEquals(2, result.savedBindings());
        assertEquals(3, result.modelBindings());
        assertEquals(List.of(), result.findings());
        assertFalse(result.truncated());
    }

    @Test
    public void reportsPathDroppedByTheModelAndAnUnresolvableSource() {
        var saved = readForm("Object.Lines.Unknown");
        var result = FormBindingDiagnostics.compare(FILE, saved, Map.of(PAGE, "Object.Title"),
                path -> path.endsWith("Unknown") ? null : path);
        assertEquals(List.of(new Finding(COLUMN, "missing_from_model", "Object.Lines.Unknown", null),
                new Finding(COLUMN, "unresolved_source_path", "Object.Lines.Unknown", null)), result.findings());
    }

    @Test
    public void reportsDifferentValidTargetsOnTheSameColumn() {
        var result = FormBindingDiagnostics.compare(FILE, readForm("Object.Lines.Code"),
                Map.of(COLUMN, "Object.Lines.Total", PAGE, "Object.Title"), path -> path);
        assertEquals(List.of(new Finding(COLUMN, "source_model_mismatch", "Object.Lines.Code",
                "Object.Lines.Total")), result.findings());
    }

    @Test
    public void refusesAFileOutsideTheManagedFormFormat() {
        assertThrows(MetadataOperationException.class, () ->
                FormBindingDiagnostics.readSaved("<Form/>".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void reportsAnAbsoluteFontLostFromAnAdoptedFieldAndAcceptsItsRestoration() {
        var form = FormFactory.eINSTANCE.createForm();
        var field = FormFactory.eINSTANCE.createFormField();
        field.setId(19);
        field.setName("Amount");
        var info = FormFactory.eINSTANCE.createInputFieldExtInfo();
        field.setExtInfo(info);
        form.getItems().add(field);
        var font = McoreFactory.eINSTANCE.createFontDef();
        font.setFaceName("Courier New");
        font.setHeight(18.0f);
        info.setFont(font);
        var source = """
                <form:Form xmlns:form="http://g5.1c.ru/v8/dt/form"
                    xmlns:core="http://g5.1c.ru/v8/dt/mcore"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                  <items><name>Amount</name><id>19</id>
                    <extInfo>
                      <font xsi:type="core:FontDef">
                        <faceName>Consolas</faceName><height>27.0</height><underline>true</underline>
                      </font>
                    </extInfo>
                  </items>
                </form:Form>
                """.getBytes(StandardCharsets.UTF_8);
        assertTrue(AdoptedFormAppearanceVerification.findMismatch(FILE, source, form)
                .contains("saved Consolas 27.0 pt"));
        font.setFaceName("Consolas");
        font.setHeight(27.0f);
        font.setUnderline(true);
        assertNull(AdoptedFormAppearanceVerification.findMismatch(FILE, source, form));
    }

    @Test
    public void detectsAnInheritedTooltipThatReplacedTheSavedTranslationInTheModel() {
        var form = FormFactory.eINSTANCE.createForm();
        var field = FormFactory.eINSTANCE.createFormField();
        field.setId(19);
        field.setName("Amount");
        field.getToolTip().put("ru", "Основная форма");
        field.getToolTip().put("en", "Amount");
        form.getItems().add(field);
        var source = """
                <form:Form xmlns:form="http://g5.1c.ru/v8/dt/form">
                  <items><name>Amount</name><id>19</id>
                    <toolTip><key>ru</key><value>Расширение</value></toolTip>
                    <toolTip><key>en</key><value>Amount</value></toolTip>
                  </items>
                </form:Form>
                """.getBytes(StandardCharsets.UTF_8);
        assertTrue(AdoptedFormAppearanceVerification.findMismatch(FILE, source, form)
                .contains("toolTip: saved {ru=Расширение, en=Amount}, EDT model {ru=Основная форма, en=Amount}"));
        field.getToolTip().put("ru", "Расширение");
        assertNull(AdoptedFormAppearanceVerification.findMismatch(FILE, source, form));
    }

    private static Map<BindingKey, String> readForm(String column) {
        return FormBindingDiagnostics.readSaved("""
                <form:Form xmlns:form="http://g5.1c.ru/v8/dt/form">
                  <items><name>Lines</name><id>11</id>
                    <items><name>OwnColumn</name><id>12</id>
                      <dataPath><segments>%s</segments></dataPath>
                    </items>
                  </items>
                  <items><name>Page</name><id>13</id>
                    <extInfo><titleDataPath><segments>Object.Title</segments></titleDataPath></extInfo>
                  </items>
                </form:Form>
                """.formatted(column).getBytes(StandardCharsets.UTF_8));
    }
}

package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormChildrenGroup;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.ManagedFormGroupType;
import com._1c.g5.v8.dt.form.model.UsualGroupExtInfo;

public class FormGroupPropertiesTest {
    @Test
    public void ordinaryGroupPropertiesReachTheExistingExtensionInfo() throws Exception {
        FormGroup group = ordinaryGroup();
        apply(group, "group", "HORIZONTAL");
        apply(group, "showTitle", false);
        apply(group, "collapsed", true);
        UsualGroupExtInfo info = (UsualGroupExtInfo) group.getExtInfo();
        assertEquals(FormChildrenGroup.HORIZONTAL, info.getGroup());
        assertFalse(info.isShowTitle());
        assertTrue(info.isCollapsed());
    }

    @Test
    public void invalidOrientationPreservesThePreviousValue() throws Exception {
        FormGroup group = ordinaryGroup();
        assertRejected(group, "group", "INVALID_ORIENTATION");
        assertEquals(FormChildrenGroup.VERTICAL, ((UsualGroupExtInfo) group.getExtInfo()).getGroup());
    }

    @Test
    public void unknownPropertyDoesNotCreateOrReplaceExtensionInfo() throws Exception {
        FormGroup group = ordinaryGroup();
        Object original = group.getExtInfo();
        assertRejected(group, "unknownFixtureProperty", true);
        assertEquals(original, group.getExtInfo());
    }

    @Test
    public void readsAllTooltipTranslationsWhenTextsAreRequested() {
        var service = new EdtMetadataService();
        var field = FormFactory.eINSTANCE.createFormField();
        assertFalse(service.collectScalarProperties(field, true).containsKey("toolTip"));
        field.getToolTip().put("ru", "Артикул из карточки");
        field.getToolTip().put("en", "Item code");
        assertEquals(Map.of("ru", "Артикул из карточки", "en", "Item code"),
                service.collectScalarProperties(field, true).get("toolTip"));
        assertFalse(service.collectScalarProperties(field, false).containsKey("toolTip"));
    }

    @Test
    public void overridesAnInheritedTooltipAndLeavesOtherTranslationsIntact() throws Exception {
        var field = FormFactory.eINSTANCE.createFormField();
        field.setAdopted(Boolean.TRUE);
        field.getToolTip().put("ru", "Подсказка исходной формы");
        field.getToolTip().put("en", "Base tooltip");
        apply(field, "ToolTip", Map.of("ru", "Подсказка расширения"));
        assertEquals("Подсказка расширения", field.getToolTip().get("ru"));
        assertEquals("Base tooltip", field.getToolTip().get("en"));
        assertEquals(Boolean.TRUE, field.getUserChangedProperties().get("toolTip"));
        assertEquals(Boolean.FALSE, field.getUnchanged());
    }

    @Test
    public void writesATooltipOnAnOwnedVisualItem() throws Exception {
        var field = FormFactory.eINSTANCE.createFormField();
        field.setAdopted(Boolean.FALSE);
        apply(field, "toolTip", Map.of("ru", "Подсказка собственного элемента"));
        assertEquals("Подсказка собственного элемента", field.getToolTip().get("ru"));
    }

    @Test
    public void replacesExclusionsUsingLocalAndCanonicalNamesWithoutPartialChanges() {
        var factory = FormFactory.eINSTANCE;
        var table = factory.createTable();
        var add = factory.createFormStandardCommand();
        add.setName("Add");
        add.setNameRu("Добавить");
        var delete = factory.createFormStandardCommand();
        delete.setName("Delete");
        table.getCommands().addAll(List.of(add, delete));

        EdtMetadataService.replaceExcludedCommands(table, List.of("Delete", "Добавить", "ADD"));
        assertEquals(List.of(add, delete), table.getExcludedCommands());
        assertThrows(MetadataOperationException.class,
                () -> EdtMetadataService.replaceExcludedCommands(table, List.of("Add", "Unknown")));
        assertEquals(List.of(add, delete), table.getExcludedCommands());
        EdtMetadataService.replaceExcludedCommands(table, List.of());
        assertTrue(table.getExcludedCommands().isEmpty());
    }

    @Test
    public void automaticallyGroupedGeneratedRootsUseLoadableVerticalGrouping() {
        var form = FormFactory.eINSTANCE.createForm();
        for (var value : List.of(FormChildrenGroup.AUTO, FormChildrenGroup.AUTO_SCREEN_TYPE_SENSITIVE)) {
            form.setGroup(value);
            EdtMetadataService.normalizeGeneratedFormRootGrouping(form);
            assertEquals(FormChildrenGroup.VERTICAL, form.getGroup());
        }
        for (var value : List.of(FormChildrenGroup.VERTICAL, FormChildrenGroup.HORIZONTAL,
                FormChildrenGroup.HORIZONTAL_IF_POSSIBLE, FormChildrenGroup.ALWAYS_HORIZONTAL)) {
            form.setGroup(value);
            EdtMetadataService.normalizeGeneratedFormRootGrouping(form);
            assertEquals(value, form.getGroup());
        }
    }

    @Test
    public void rejectsExplicitAutomaticRootGroupingWithoutChangingTheCurrentValue() throws Exception {
        var form = FormFactory.eINSTANCE.createForm();
        form.setGroup(FormChildrenGroup.VERTICAL);
        for (var value : List.of(FormChildrenGroup.AUTO, FormChildrenGroup.AUTO_SCREEN_TYPE_SENSITIVE)) {
            assertRejected(form, "Group", value.getName());
            assertEquals(FormChildrenGroup.VERTICAL, form.getGroup());
        }
        apply(form, "group", "HORIZONTAL");
        assertEquals(FormChildrenGroup.HORIZONTAL, form.getGroup());
    }

    @Test
    public void readsAndWritesAnAbsoluteInputFieldFont() throws Exception {
        var field = FormFactory.eINSTANCE.createFormField();
        var info = FormFactory.eINSTANCE.createInputFieldExtInfo();
        field.setExtInfo(info);
        field.setAdopted(Boolean.TRUE);
        apply(field, "font", Map.of("faceName", "Courier New", "height", 18.5, "bold", true, "italic", true));
        var properties = new java.util.LinkedHashMap<String, Object>();
        new EdtMetadataService().collectFormAppearanceProperties(info, properties);
        assertEquals(Map.of("faceName", "Courier New", "height", 18.5f, "bold", true, "italic", true,
                "underline", false, "strikeout", false, "scale", 100), properties.get("font"));
        assertEquals(Boolean.TRUE, field.getUserChangedProperties().get("font"));
        var previous = info.getFont();
        assertRejected(field, "font", Map.of("faceName", "Courier New", "height", 0));
        assertRejected(field, "font", Map.of("faceName", "Courier New", "height", 18, "bold", "yes"));
        assertRejected(field, "font", Map.of("faceName", "Courier New", "height", 18, "scale", 1.5));
        assertEquals(previous, info.getFont());
        apply(field, "font", null);
        assertFalse(info.eIsSet(com._1c.g5.v8.dt.form.model.FormPackage.Literals.INPUT_FIELD_EXT_INFO__FONT));
    }

    private FormGroup ordinaryGroup() {
        FormGroup group = FormFactory.eINSTANCE.createFormGroup();
        group.setType(ManagedFormGroupType.USUAL_GROUP);
        UsualGroupExtInfo info = FormFactory.eINSTANCE.createUsualGroupExtInfo();
        info.setGroup(FormChildrenGroup.VERTICAL);
        group.setExtInfo(info);
        return group;
    }

    private void assertRejected(EObject group, String name, Object value) throws Exception {
        try {
            apply(group, name, value);
            org.junit.Assert.fail("Invalid group property must be rejected");
        } catch (InvocationTargetException rejected) {
            assertTrue(rejected.getCause() instanceof MetadataOperationException);
        }
    }

    private void apply(EObject group, String name, Object value) throws Exception {
        Method method = EdtMetadataService.class.getDeclaredMethod(
                "applySimpleFeatureValue", org.eclipse.emf.ecore.EObject.class, String.class, Object.class);
        method.setAccessible(true);
        method.invoke(new EdtMetadataService(), group, name, value);
    }
}

package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmPlatformTransaction;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.ReferenceValue;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.BasicFeature;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.FullTextSearchUsing;
import com._1c.g5.v8.dt.metadata.mdclass.Indexing;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory;

public class EdtMetadataTypeSpecContractTest {

    @Test
    public void appliesIndexingAndFullTextSearchToRegisterDimension() throws Exception {
        var dimension = MdClassFactory.eINSTANCE.createInformationRegisterDimension();
        dimension.setIndexing(Indexing.DONT_INDEX);
        dimension.setFullTextSearch(FullTextSearchUsing.DONT_USE);

        applyBasicFeatureProperties(dimension);

        assertSame(Indexing.INDEX, dimension.getIndexing());
        assertSame(FullTextSearchUsing.USE, dimension.getFullTextSearch());
    }

    @Test
    public void retainsIndexingAndFullTextSearchForCatalogAttribute() throws Exception {
        var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setIndexing(Indexing.DONT_INDEX);
        attribute.setFullTextSearch(FullTextSearchUsing.DONT_USE);

        applyBasicFeatureProperties(attribute);

        assertSame(Indexing.INDEX, attribute.getIndexing());
        assertSame(FullTextSearchUsing.USE, attribute.getFullTextSearch());
    }

    private void applyBasicFeatureProperties(BasicFeature feature) throws Exception {
        Method method = EdtMetadataService.class.getDeclaredMethod(
                "applyBasicFeatureCreateProperties", BasicFeature.class, Map.class);
        method.setAccessible(true);
        method.invoke(new EdtMetadataService(), feature, Map.of("indexing", "index", "full_text_search", "use"));
    }

    @Test
    public void inlineNumberInsideChildPropertiesKeepsItsBaseTypeAndQualifiers() throws Exception {
        Object spec = normalizeTypeSpec(Map.of("type", "Number(15,2)"));
        assertEquals("Number", accessor(spec, "typeQuery"));
        assertEquals(15, intAccessor(spec, "numberPrecision"));
        assertEquals(2, intAccessor(spec, "numberScale"));
    }

    @Test
    public void inlineStringInsideChildPropertiesKeepsItsLength() throws Exception {
        Object spec = normalizeTypeSpec(Map.of("type", "String(75)"));
        assertEquals("String", accessor(spec, "typeQuery"));
        assertEquals(75, intAccessor(spec, "stringLength"));
    }

    @Test
    public void nestedInlineNumberAndExplicitScaleKeepExistingPrecedence() throws Exception {
        Object spec = normalizeTypeSpec(Map.of(
                "type", Map.of("type", "Number(15,2)"),
                "scale", 3));
        assertEquals("Number", accessor(spec, "typeQuery"));
        assertEquals(15, intAccessor(spec, "numberPrecision"));
        assertEquals(3, intAccessor(spec, "numberScale"));
    }

    @Test
    public void directInlineTypeKeepsExistingContract() throws Exception {
        Object spec = normalizeTypeSpec("Число(12,4)");
        assertEquals("Number", accessor(spec, "typeQuery"));
        assertEquals(12, intAccessor(spec, "numberPrecision"));
        assertEquals(4, intAccessor(spec, "numberScale"));
    }

    @Test
    public void childBatchPreResolutionUsesCanonicalBaseTypes() throws Exception {
        AddMetadataChildRequest request = new AddMetadataChildRequest(
                "Fixture", "Document.Purchase", MetadataChildKind.ATTRIBUTE, null, null, null,
                Map.of("children", List.of(
                        Map.of("name", "Amount", "type", "Number(15,2)"),
                        Map.of("name", "Title", "type", "String(75)"))));
        Method method = EdtMetadataService.class.getDeclaredMethod("collectChildTypeStrings", AddMetadataChildRequest.class);
        method.setAccessible(true);
        assertEquals(Set.of("Number", "String"), method.invoke(new EdtMetadataService(), request));
    }

    @Test
    public void childUpdatesPreResolveEveryComponentOfACompositeType() throws Exception {
        var changes = Map.of("children_ops", List.of(
                Map.of("op", "update", "child_fqn", "Document.Purchase.Attribute.Amount",
                        "set", Map.of("type", List.of("Number(15,2)", "CatalogRef.Items"))),
                Map.of("op", "update", "child_fqn", "Document.Purchase.Attribute.Title",
                        "properties", Map.of("type", Map.of("types", List.of("String(75)", "CatalogRef.Products"))))));
        Method method = EdtMetadataService.class.getDeclaredMethod("collectTypeStrings", Map.class);
        method.setAccessible(true);

        assertEquals(Set.of("Number", "String", "CatalogRef.Items", "CatalogRef.Products"),
                method.invoke(new EdtMetadataService(), changes));
    }

    @Test
    public void formRecipePreResolvesInheritedTypesInAttributesAndTableColumns() throws Exception {
        var attributes = List.of(
                Map.of("name", "Warehouse", "set", Map.of("field_type", "CatalogRef.Warehouses")),
                Map.of("name", "Related", "type", "ValueTable", "properties", Map.of("columns", List.of(
                        Map.of("name", "Document", "type", Map.of("types",
                                List.of("DocumentRef.GoodsReceipt", "DocumentRef.Purchase"))),
                        Map.of("name", "Filter", "fieldType", "Number(10,0)|CatalogRef.Products")))));
        Method method = EdtMetadataService.class.getDeclaredMethod("collectFormAttributeTypeStrings", List.class);
        method.setAccessible(true);
        assertEquals(Set.of("CatalogRef.Warehouses", "ValueTable", "DocumentRef.GoodsReceipt",
                "DocumentRef.Purchase", "Number", "CatalogRef.Products"),
                method.invoke(new EdtMetadataService(), attributes));
    }

    @Test
    public void formCompositeDescriptionKeepsAllMembersAndNumericQualifiers() throws Exception {
        Method method = EdtMetadataService.class.getDeclaredMethod("splitCompositeTypeValue", Object.class);
        method.setAccessible(true);
        var input = Map.of("types", List.of("DocumentRef.Purchase", "Number(10,0)", "String(9)"),
                "scale", 3);
        List<?> components = (List<?>) method.invoke(new EdtMetadataService(), input);
        assertEquals(3, components.size());
        assertEquals("DocumentRef.Purchase", accessor(normalizeTypeSpec(components.get(0)), "typeQuery"));
        assertEquals(3, intAccessor(normalizeTypeSpec(components.get(1)), "numberScale"));
        assertEquals(9, intAccessor(normalizeTypeSpec(components.get(2)), "stringLength"));
    }

    @Test
    public void defaultStringAcceptsFlatAndDottedQualifiers() throws Exception {
        Object input = basicFeatureCreateType(Map.of("Length", "50.0", "type.stringQualifiers.fixed", true),
                Set.of());
        Object spec = normalizeTypeSpec(input);
        assertEquals("String", accessor(spec, "typeQuery"));
        assertEquals(50, intAccessor(spec, "stringLength"));
        assertEquals(Boolean.TRUE, accessor(spec, "stringFixed"));
    }

    @Test
    public void batchEnvelopeAndCompositeTypeStaySupported() throws Exception {
        var types = List.of("Number(15,2)", "String(75)");
        assertSame(types, basicFeatureCreateType(Map.of("name", "Value", "synonym", "Value",
                "comment", "Note", "type", types, "multi_line", false), Set.of("name", "synonym", "comment")));
    }

    @Test
    public void unknownKeysAndAmbiguousCompositeQualifiersFailExplicitly() {
        for (var properties : List.<Map<String, Object>>of(Map.of("lenght", 25),
                Map.of("type.lengthTypo", 25), Map.of("type", List.of("String", "Number"), "length", 25))) {
            var failure = assertThrows(InvocationTargetException.class,
                    () -> basicFeatureCreateType(properties, Set.of()));
            assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    ((MetadataOperationException) failure.getCause()).getCode());
        }
    }

    @Test
    public void numericQualifiersRejectFractionsAndInvalidTextWithoutFallingBack() {
        for (Object value : List.of(-1, 50.5, "typo", "2147483648")) {
            var failure = assertThrows(InvocationTargetException.class,
                    () -> normalizeTypeSpec(Map.of("type", "String(25)", "length", value)));
            assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    ((MetadataOperationException) failure.getCause()).getCode());
        }
    }

    private Object basicFeatureCreateType(Map<String, Object> properties, Set<String> envelope) throws Exception {
        Method method = EdtMetadataService.class.getDeclaredMethod(
                "basicFeatureCreateType", Map.class, MetadataChildKind.class, String.class, Set.class);
        method.setAccessible(true);
        return method.invoke(new EdtMetadataService(), properties, MetadataChildKind.ATTRIBUTE, "Value", envelope);
    }

    @Test
    public void fractionDigitsIsAcceptedAsNumberScaleAlias() throws Exception {
        Object typeSpec = normalizeTypeSpec(Map.of(
                "type", "Number", //$NON-NLS-1$ //$NON-NLS-2$
                "numberQualifiers", Map.of( //$NON-NLS-1$
                        "precision", 15, //$NON-NLS-1$
                        "fractionDigits", 3))); //$NON-NLS-1$

        assertEquals(15, intAccessor(typeSpec, "numberPrecision")); //$NON-NLS-1$
        assertEquals(3, intAccessor(typeSpec, "numberScale")); //$NON-NLS-1$
    }

    @Test
    public void rootFractionDigitsIsAcceptedAsNumberScaleAlias() throws Exception {
        Object typeSpec = normalizeTypeSpec(Map.of(
                "type", "Number", //$NON-NLS-1$ //$NON-NLS-2$
                "precision", 15, //$NON-NLS-1$
                "fractionDigits", 3)); //$NON-NLS-1$

        assertEquals(15, intAccessor(typeSpec, "numberPrecision")); //$NON-NLS-1$
        assertEquals(3, intAccessor(typeSpec, "numberScale")); //$NON-NLS-1$
    }

    @Test
    public void fillValueUsesExactDecimalWithoutCoercingStringsOrArrays() throws Exception {
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        TypeDescription type = McoreFactory.eINSTANCE.createTypeDescription();
        Type number = McoreFactory.eINSTANCE.createType();
        number.setName("Number"); //$NON-NLS-1$
        type.getTypes().add(number);
        attribute.setType(type);
        Method setter = featureSetter();
        EdtMetadataService service = new EdtMetadataService();
        setter.invoke(service, null, attribute, "fillValue", //$NON-NLS-1$
                Map.of("kind", "number", "value", "9007199254740993.01"), null, Map.of(), null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        NumberValue saved = (NumberValue) attribute.getFillValue();
        assertEquals(new BigDecimal("9007199254740993.01"), saved.getValue()); //$NON-NLS-1$

        for (Map<String, ?> bad : List.of(Map.of("kind", "string", "value", "20"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                Map.of("kind", "fixedArray", "values", List.of()))) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            InvocationTargetException failed = assertThrows(InvocationTargetException.class,
                    () -> setter.invoke(service, null, attribute, "fillValue", bad, null, Map.of(), null)); //$NON-NLS-1$
            assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    ((MetadataOperationException) failed.getCause()).getCode());
            assertSame(saved, attribute.getFillValue());
        }
    }

    @Test
    public void fillValueResolvesEnumValueThroughTheProducedTypeWrapper() throws Exception {
        var configuration = MdClassFactory.eINSTANCE.createConfiguration();
        var kind = MdClassFactory.eINSTANCE.createEnum();
        kind.setName("Status"); //$NON-NLS-1$
        var member = MdClassFactory.eINSTANCE.createEnumValue();
        member.setName("Ready"); //$NON-NLS-1$
        kind.getEnumValues().add(member);
        configuration.getEnums().add(kind);
        var produced = MdTypeFactory.eINSTANCE.createEnumTypes();
        var reference = MdTypeFactory.eINSTANCE.createMdRefType();
        Type refType = McoreFactory.eINSTANCE.createType();
        refType.setName("EnumRef.Status"); //$NON-NLS-1$
        reference.setType(refType);
        produced.setRefType(reference);
        kind.setProducedTypes(produced);
        var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        var type = McoreFactory.eINSTANCE.createTypeDescription();
        type.getTypes().add(refType);
        attribute.setType(type);

        featureSetter().invoke(new EdtMetadataService(), configuration, attribute, "fillValue", //$NON-NLS-1$
                Map.of("kind", "ref", "ref", "Enum.Status.EnumValue.Ready"), null, Map.of(), null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertSame(member, ((ReferenceValue) attribute.getFillValue()).getValue());
    }

    private static Method featureSetter() throws NoSuchMethodException {
        Method setter = EdtMetadataService.class.getDeclaredMethod("setFeatureValue", Configuration.class, //$NON-NLS-1$
                MdObject.class, String.class, Object.class, IBmPlatformTransaction.class, Map.class, String.class);
        setter.setAccessible(true);
        return setter;
    }

    @Test
    public void paletteColorAcceptsOnlyExactRgbChannels() throws Exception {
        var palette = MdClassFactory.eINSTANCE.createPaletteColor();
        Method setter = featureSetter();
        EdtMetadataService service = new EdtMetadataService();
        setter.invoke(service, null, palette, "color", Map.of("red", 0, "green", 42, "blue", 255), null, Map.of(), null);
        var actual = (com._1c.g5.v8.dt.mcore.ColorDef) palette.getColor();
        assertEquals(0, actual.getRed());
        assertEquals(42, actual.getGreen());
        assertEquals(255, actual.getBlue());
        var failure = assertThrows(InvocationTargetException.class, () -> setter.invoke(service, null,
                palette, "color", Map.of("red", 256, "green", 0, "blue", 0), null, Map.of(), null));
        assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, ((MetadataOperationException) failure.getCause()).getCode());
        assertSame(actual, palette.getColor());
    }

    private Object normalizeTypeSpec(Object value) throws Exception {
        Method method = EdtMetadataService.class.getDeclaredMethod("normalizeTypeSpec", Object.class); //$NON-NLS-1$
        method.setAccessible(true);
        return method.invoke(new EdtMetadataService(), value);
    }

    private int intAccessor(Object instance, String methodName) throws Exception {
        return ((Integer) accessor(instance, methodName)).intValue();
    }

    private Object accessor(Object instance, String methodName) throws Exception {
        Method method = instance.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        return method.invoke(instance);
    }
}

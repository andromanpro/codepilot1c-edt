package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormFactory;

public class ChoiceParametersContractTest {
    @Test
    public void wrapsAndReadsTypedArraysWithoutLosingPrecision() {
        var number = Map.of("kind", "number", "value", "9007199254740993.01");
        var bool = Map.of("kind", "boolean", "value", true);
        var patch = List.of(Map.of("name", "Filter", "value",
                Map.of("kind", "fixedArray", "values", List.of(number, bool))));
        assertEquals(patch, ChoiceParameters.describe(ChoiceParameters.parameters(patch, reference -> null, false)));
        assertEquals(patch, ChoiceParameters.describe(ChoiceParameters.parameters(patch, reference -> null, true)));
    }

    @Test
    public void storesCanonicalFormPathAndRefusesAnUnresolvedPath() {
        var patch = List.of(Map.of("name", "Filter", "dataPath", "Объект.Склад", "changeMode", "Clear"));
        var canonical = FormFactory.eINSTANCE.createDataPath();
        canonical.getSegments().addAll(List.of("Object", "Склад"));
        var links = ChoiceParameters.formLinks(patch, path -> canonical);
        assertNotSame(canonical, links.get(0).getDatapath());
        assertEquals(List.of(Map.of("name", "Filter", "dataPath", "Object.Склад", "changeMode", "Clear")),
                ChoiceParameters.describe(links));
        assertThrows(MetadataOperationException.class, () -> ChoiceParameters.formLinks(patch, path -> null));
        assertEquals(List.of(), ChoiceParameters.formLinks(List.of(), path -> {
            throw new AssertionError("Clearing must not require a data-source lookup");
        }));
    }
}

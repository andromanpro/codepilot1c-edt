package com.codepilot1c.core.edt.rights;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.rights.model.Right;
import com._1c.g5.v8.dt.rights.model.RightValue;
import com._1c.g5.v8.dt.rights.model.RightsFactory;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.validation.MetadataRequestValidationService;

public class EdtRoleRightsServiceTest {

    @Test
    public void resolvesTheExactAttributeInItsOwner() {
        var factory = MdClassFactory.eINSTANCE;
        var configuration = factory.createConfiguration();
        var first = factory.createCatalog();
        first.setName("First");
        var second = factory.createCatalog();
        second.setName("Second");
        var firstAttribute = factory.createCatalogAttribute();
        firstAttribute.setName("CodeText");
        first.getAttributes().add(firstAttribute);
        var secondAttribute = factory.createCatalogAttribute();
        secondAttribute.setName("CodeText");
        second.getAttributes().add(secondAttribute);
        configuration.getCatalogs().addAll(List.of(first, second));
        var service = new EdtRoleRightsService();

        assertSame(firstAttribute, service.resolveRightsTarget(configuration, "Catalog.First.Attribute.CodeText"));
        assertSame(secondAttribute, service.resolveRightsTarget(configuration, "Catalog.Second.Attribute.CodeText"));
        assertThrows(MetadataOperationException.class,
                () -> service.resolveRightsTarget(configuration, "Catalog.First.Attribute.Missing"));
    }

    @Test
    public void removesOnlyTheMatchedUnavailableRight() {
        var factory = RightsFactory.eINSTANCE;
        var block = factory.createObjectRights();
        var removed = factory.createObjectRight();
        var unavailable = factory.createRight();
        unavailable.setName("ThinClient");
        unavailable.setNameRu("ТонкийКлиент");
        removed.setRight(unavailable);
        removed.setValue(RightValue.SET);
        var neighbour = factory.createObjectRight();
        var available = factory.createRight();
        available.setName("WebClient");
        neighbour.setRight(available);
        block.getRights().addAll(List.of(removed, neighbour));
        var changes = new ArrayList<String>();
        var service = new EdtRoleRightsService();

        assertTrue(service.revokeUnavailableRight(block, "тонкийклиент", changes));
        assertEquals(List.of(neighbour), block.getRights());
        assertEquals(List.of("remove unavailable ThinClient (was Set)"), changes);
        assertEquals(false, service.revokeUnavailableRight(block, "ThinClient", changes));
    }

    @Test
    public void revisionTracksConditionsDefaultsAndTemplates() {
        var role = MdClassFactory.eINSTANCE.createRole();
        role.setName("Probe");
        var model = RightsFactory.eINSTANCE.createRoleDescription();
        role.setRights(model);
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("TestCatalog");
        var objectRights = RightsFactory.eINSTANCE.createObjectRights();
        objectRights.setObject(catalog);
        model.getRights().add(objectRights);
        var read = RightsFactory.eINSTANCE.createObjectRight();
        var right = RightsFactory.eINSTANCE.createRight();
        right.setName("Read");
        read.setRight(right);
        read.setValue(RightValue.SET);
        objectRights.getRights().add(read);
        var rule = RightsFactory.eINSTANCE.createRls();
        rule.setCondition("WHERE FALSE");
        read.getRestrictionsByCondition().add(rule);
        var template = RightsFactory.eINSTANCE.createRestrictionTemplate();
        template.setName("ProbeTemplate");
        template.setCondition("WHERE FALSE");
        model.getTemplates().add(template);

        String unchanged = EdtRoleRightsService.revisionOf(role);
        assertEquals(unchanged, EdtRoleRightsService.revisionOf(role));
        rule.setCondition("WHERE TRUE");
        String newRule = EdtRoleRightsService.revisionOf(role);
        assertNotEquals(unchanged, newRule);
        template.setCondition("WHERE TRUE");
        String newTemplate = EdtRoleRightsService.revisionOf(role);
        assertNotEquals(newRule, newTemplate);
        model.setSetForNewObjects(true);
        assertNotEquals(newTemplate, EdtRoleRightsService.revisionOf(role));
    }

    @Test
    public void validatesTheEntireRightsBatchAndRequiresARlsRevision() {
        var validation = new MetadataRequestValidationService();
        var ordinary = List.of(Map.of("op", "set_flags", "set_for_new_objects", false));
        assertEquals(ordinary, validation.normalizeMutateRoleRightsPayload("Demo", "Probe", ordinary, null)
                .get("operations"));
        var rls = Map.of("op", " CLEAR_RLS ", "object_fqn", "Catalog.Probe", "right", "Read");
        assertThrows(MetadataOperationException.class,
                () -> validation.normalizeMutateRoleRightsPayload("Demo", "Probe", List.of(rls), null));
        String revision = "a".repeat(64);
        assertEquals(revision, validation.normalizeMutateRoleRightsPayload("Demo", "Probe", List.of(rls), revision)
                .get("expected_revision"));
        assertThrows(MetadataOperationException.class, () ->
                validation.normalizeMutateRoleRightsPayload("Demo", "Probe", List.of(rls, 42), revision));
    }

    @Test
    public void unsupportedExtensionConfigurationRightHasDedicatedCodeAndContext() {
        EdtRoleRightsService service = new EdtRoleRightsService();
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        configuration.setNamePrefix("ар_"); //$NON-NLS-1$

        MetadataOperationException exception = service.unsupportedRightException(
                "ДО.Артель", //$NON-NLS-1$
                "Role.ар_ОсновнаяРоль", //$NON-NLS-1$
                configuration,
                "Administration", //$NON-NLS-1$
                Set.<Right>of());

        assertEquals(MetadataOperationCode.UNSUPPORTED_IN_EXTENSION, exception.getCode());
        assertTrue(exception.getMessage().contains("\"error\":\"UNSUPPORTED_IN_EXTENSION\"")); //$NON-NLS-1$
        assertTrue(exception.getMessage().contains("\"project\":\"ДО.Артель\"")); //$NON-NLS-1$
        assertTrue(exception.getMessage().contains("\"role\":\"Role.ар_ОсновнаяРоль\"")); //$NON-NLS-1$
        assertTrue(exception.getMessage().contains("\"right\":\"Administration\"")); //$NON-NLS-1$
        assertTrue(exception.getMessage().contains("\"targetKind\":\"Configuration\"")); //$NON-NLS-1$
        assertTrue(exception.getMessage().contains("\"isExtensionProject\":true")); //$NON-NLS-1$
        assertTrue(exception.getMessage().contains("ThinClient")); //$NON-NLS-1$
    }

    @Test
    public void jsonEscapingHandlesControlCharacters() {
        String escaped = EdtRoleRightsService.escapeJson("Role.A\nB\r\"C"); //$NON-NLS-1$

        assertEquals("Role.A\\nB\\r\\\"C", escaped); //$NON-NLS-1$
    }

    @Test
    public void fallbackExtensionConfigRightsAreNotEmpty() {
        assertTrue(EdtRoleRightsService.fallbackExtensionConfigRights()
                .containsAll(List.of("ThinClient", "WebClient"))); //$NON-NLS-1$ //$NON-NLS-2$
    }
}

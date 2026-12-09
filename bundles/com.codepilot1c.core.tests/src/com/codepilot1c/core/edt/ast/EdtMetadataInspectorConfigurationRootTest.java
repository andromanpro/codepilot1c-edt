package com.codepilot1c.core.edt.ast;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.AutoRegistrationChanges;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlanContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

public class EdtMetadataInspectorConfigurationRootTest {

    @Test
    public void detailsReadRootPropertiesThroughBothAliases() {
        Configuration configuration = configuration();
        List<MetadataNode> nodes = service(configuration).getMetadataDetails(new MetadataDetailsRequest(
                "DifferentProject", List.of("Configuration", "configuration.actualname", "Конфигурация"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                false, "ru")).getNodes(); //$NON-NLS-1$

        assertEquals(3, nodes.size());
        for (MetadataNode node : nodes) {
            assertEquals("Configuration", node.getType()); //$NON-NLS-1$
            assertEquals("ActualName", node.getName()); //$NON-NLS-1$
            assertEquals("Keep_", node.getProperties().get("namePrefix")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(CompatibilityMode.VERSION8_324.toString(), node.getProperties().get("compatibilityMode")); //$NON-NLS-1$
            assertFalse(node.getProperties().containsKey("exists")); //$NON-NLS-1$
        }
    }

    @Test
    public void standardAndConfigurationSubsystemPicturesHaveDifferentAddresses() {
        Configuration configuration = configuration();
        var standard = MdClassFactory.eINSTANCE.createSubsystem();
        standard.setName("NativeImage");
        var custom = MdClassFactory.eINSTANCE.createSubsystem();
        custom.setName("ProjectImage");
        configuration.getSubsystems().add(standard);
        configuration.getSubsystems().add(custom);
        var mcore = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE;
        var platform = com._1c.g5.v8.dt.platform.model.PlatformFactory.eINSTANCE.createPlatformPicture();
        ((org.eclipse.emf.ecore.InternalEObject) platform).eSetProxyURI(
                org.eclipse.emf.common.util.URI.createURI("v8:/Pictures/Std/v8.3.27#/Folder"));
        var standardRef = mcore.createPictureRef();
        standardRef.setPicture(platform);
        standard.setPicture(standardRef);
        var picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName("Folder");
        configuration.getCommonPictures().add(picture);
        var commonRef = mcore.createPictureRef();
        commonRef.setPicture(picture);
        custom.setPicture(commonRef);

        var nodes = service(configuration).getMetadataDetails(new MetadataDetailsRequest("DifferentProject",
                List.of("Subsystem.NativeImage", "Subsystem.ProjectImage"), false, "ru")).getNodes();
        assertEquals("StdPicture.Folder", nodes.get(0).getProperties().get("picture"));
        assertEquals("CommonPicture.Folder", nodes.get(1).getProperties().get("picture"));
    }

    @Test
    public void foreignAndMalformedRootAliasesRemainMissing() {
        List<MetadataNode> nodes = service(configuration()).getMetadataDetails(new MetadataDetailsRequest(
                "DifferentProject", List.of("Configuration.Foreign", "Configuration.", "ActualName"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                false, "ru")).getNodes(); //$NON-NLS-1$
        assertEquals(3, nodes.size());
        for (MetadataNode node : nodes) {
            assertEquals(Boolean.FALSE, node.getProperties().get("exists")); //$NON-NLS-1$
        }
    }

    @Test
    public void ordinaryTopLevelAndNestedMetadataKeepTheirResolution() {
        Configuration configuration = configuration();
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Items"); //$NON-NLS-1$
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Value"); //$NON-NLS-1$
        catalog.getAttributes().add(attribute);
        configuration.getCatalogs().add(catalog);
        List<MetadataNode> nodes = service(configuration).getMetadataDetails(new MetadataDetailsRequest(
                "DifferentProject", List.of("Catalog.Items", "Catalog.Items.Attribute.Value", "Catalog.Foreign"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                false, "ru")).getNodes(); //$NON-NLS-1$

        assertEquals("Catalog", nodes.get(0).getType()); //$NON-NLS-1$
        assertEquals("Items", nodes.get(0).getName()); //$NON-NLS-1$
        assertEquals("CatalogAttribute", nodes.get(1).getType()); //$NON-NLS-1$
        assertEquals("Value", nodes.get(1).getName()); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, nodes.get(2).getProperties().get("exists")); //$NON-NLS-1$
    }

    @Test
    public void compactExchangePlanContentKeepsOrderAndMarksMissingAndTruncatedRows() {
        Configuration configuration = configuration();
        ExchangePlan plan = exchangePlan(configuration);
        for (int index = 0; index < 201; index++) {
            ExchangePlanContentItem item = MdClassFactory.eINSTANCE.createExchangePlanContentItem();
            if (index != 1) {
                Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
                catalog.setName("Catalog" + index); //$NON-NLS-1$
                configuration.getCatalogs().add(catalog);
                item.setMdObject(catalog);
            }
            if (index == 0) {
                item.setAutoRecord(AutoRegistrationChanges.ALLOW);
            }
            plan.getContent().add(item);
        }

        MetadataNode node = service(configuration).getMetadataDetails(MetadataDetailsRequest.fromParameters(Map.of(
                "projectName", "DifferentProject", "objectFqns", List.of("ExchangePlan.Synchronization"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "full", true, "compactExchangePlanContent", true))).getNodes().get(0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Map.of(
                "total", 201, "returned", 200, "truncated", true), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                node.getProperties().get("exchangePlanContent")); //$NON-NLS-1$
        List<MetadataNode> rows = node.getChildren().stream()
                .filter(child -> "ExchangePlanContentItem".equals(child.getType())).toList(); //$NON-NLS-1$
        assertEquals(200, rows.size());
        assertEquals("Catalog.Catalog0", rows.get(0).getName()); //$NON-NLS-1$
        assertEquals(Map.of("autoRecord", "Allow", "referenceStatus", "resolved"), rows.get(0).getProperties()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(Map.of("autoRecord", "Deny", "referenceStatus", "missing"), rows.get(1).getProperties()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("Catalog.Catalog199", rows.get(199).getName()); //$NON-NLS-1$
    }

    @Test
    public void ordinaryExchangePlanDetailsKeepLegacyContentNodes() {
        Configuration configuration = configuration();
        ExchangePlan plan = exchangePlan(configuration);
        plan.getContent().add(MdClassFactory.eINSTANCE.createExchangePlanContentItem());

        MetadataNode node = service(configuration).getMetadataDetails(new MetadataDetailsRequest(
                "DifferentProject", List.of("ExchangePlan.Synchronization"), true, "ru")).getNodes().get(0); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(node.getProperties().containsKey("exchangePlanContent")); //$NON-NLS-1$
        MetadataNode item = node.getChildren().stream()
                .filter(child -> "ExchangePlanContentItem".equals(child.getType())).findFirst().orElseThrow(); //$NON-NLS-1$
        assertEquals("ExchangePlan.Synchronization.content", item.getPath()); //$NON-NLS-1$
    }

    private static ExchangePlan exchangePlan(Configuration configuration) {
        ExchangePlan plan = MdClassFactory.eINSTANCE.createExchangePlan();
        plan.setName("Synchronization"); //$NON-NLS-1$
        configuration.getExchangePlans().add(plan);
        return plan;
    }

    @Test
    public void nestedSubsystemsWithSameNameResolveThroughTheirOwnBranches() {
        Configuration configuration = configuration();
        Subsystem left = subsystem("Left"); //$NON-NLS-1$
        Subsystem right = subsystem("Right"); //$NON-NLS-1$
        Subsystem leftChild = subsystem("Shared"); //$NON-NLS-1$
        Subsystem rightChild = subsystem("Shared"); //$NON-NLS-1$
        Subsystem leaf = subsystem("Leaf"); //$NON-NLS-1$
        leftChild.setIncludeInCommandInterface(true);
        rightChild.setIncludeInCommandInterface(false);
        configuration.getSubsystems().addAll(List.of(left, right, leftChild, rightChild, leaf));
        left.getSubsystems().add(leftChild);
        right.getSubsystems().add(rightChild);
        leftChild.getSubsystems().add(leaf);

        List<MetadataNode> nodes = service(configuration).getMetadataDetails(new MetadataDetailsRequest(
                "DifferentProject", List.of( //$NON-NLS-1$
                        "Subsystem.Left.Subsystem.Shared", //$NON-NLS-1$
                        "Subsystem.Right.Subsystem.Shared", //$NON-NLS-1$
                        "Subsystem.Left.Subsystem.Shared.Subsystem.Leaf", //$NON-NLS-1$
                        "Subsystem.Right.Subsystem.Shared.Subsystem.Leaf", //$NON-NLS-1$
                        "Subsystem.Left.Subsystem.Shared.Subsystem"), //$NON-NLS-1$
                false, "ru")).getNodes(); //$NON-NLS-1$

        assertEquals("Subsystem", nodes.get(0).getType()); //$NON-NLS-1$
        assertEquals("true", nodes.get(0).getProperties().get("includeInCommandInterface")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("false", nodes.get(1).getProperties().get("includeInCommandInterface")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Leaf", nodes.get(2).getName()); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, nodes.get(3).getProperties().get("exists")); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, nodes.get(4).getProperties().get("exists")); //$NON-NLS-1$
    }

    private static Subsystem subsystem(String name) {
        Subsystem subsystem = MdClassFactory.eINSTANCE.createSubsystem();
        subsystem.setName(name);
        return subsystem;
    }

    private static Configuration configuration() {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        configuration.setName("ActualName"); //$NON-NLS-1$
        configuration.setNamePrefix("Keep_"); //$NON-NLS-1$
        configuration.setCompatibilityMode(CompatibilityMode.VERSION8_324);
        return configuration;
    }

    private static EdtMetadataInspectorService service(Configuration configuration) {
        EdtServiceGateway gateway = new EdtServiceGateway() {
            @Override public IProject resolveProject(String name) { return null; }
            @Override public IConfigurationProvider getConfigurationProvider() {
                return (IConfigurationProvider) Proxy.newProxyInstance(IConfigurationProvider.class.getClassLoader(),
                        new Class<?>[] {IConfigurationProvider.class}, (self, method, args) -> configuration);
            }
        };
        ProjectReadinessChecker ready = new ProjectReadinessChecker(gateway) {
            @Override public void ensureReady(IProject project) { }
        };
        return new EdtMetadataInspectorService(gateway, ready);
    }
}

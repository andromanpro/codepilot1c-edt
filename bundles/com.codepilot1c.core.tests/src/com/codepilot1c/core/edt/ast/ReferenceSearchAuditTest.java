package com.codepilot1c.core.edt.ast;

import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.Path;
import org.junit.Test;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

public class ReferenceSearchAuditTest {
    @Test
    public void incompleteMetadataIndexCannotBeReportedAsNoReferences() {
        var renderer = new MarkdownRenderer();
        var result = new ReferenceSearchResult("Catalog.Products", "edt_bm", java.util.List.of(), false, true, false);
        String text = renderer.renderReferences(result);
        assertTrue(text.contains("Metadata reference index unavailable"));
        assertFalse(text.contains("No references found."));
        assertFalse(new com.google.gson.Gson().toJsonTree(result).getAsJsonObject()
                .get("metadataIndexAvailable").getAsBoolean());
    }

    @Test
    public void nestedTargetsWithSameOwnerResolveAsDistinctObjects() {
        var factory = MdClassFactory.eINSTANCE;
        var configuration = factory.createConfiguration();
        var catalog = factory.createCatalog();
        catalog.setName("Products");
        configuration.getCatalogs().add(catalog);
        var first = factory.createCatalogAttribute();
        first.setName("First");
        catalog.getAttributes().add(first);
        var second = factory.createCatalogAttribute();
        second.setName("Second");
        catalog.getAttributes().add(second);
        assertSame(first, EdtReferenceService.resolveTarget(configuration, "Catalog.Products.Attribute.First"));
        assertSame(second, EdtReferenceService.resolveTarget(configuration, "Catalog.Products.Attribute.Second"));
        assertThrows(EdtAstException.class,
                () -> EdtReferenceService.resolveTarget(configuration, "Catalog.Products.Attribute.Missing"));
        assertThrows(EdtAstException.class,
                () -> EdtReferenceService.resolveTarget(configuration, "Catalog.Products."));
    }

    @Test
    public void sameModulePathInTwoProjectsGetsDistinctWorkspacePaths() {
        var first = EdtReferenceService.bslReferencePath(file("ExtensionA"));
        var second = EdtReferenceService.bslReferencePath(file("ExtensionB"));
        assertEquals("/ExtensionA/src/CommonModules/Shared/Module.bsl", first);
        assertNotEquals(first, second);
    }

    private static IFile file(String project) {
        return (IFile) Proxy.newProxyInstance(IFile.class.getClassLoader(), new Class<?>[]{IFile.class},
                (proxy, method, args) -> new Path(method.getName().equals("getFullPath")
                        ? "/" + project + "/src/CommonModules/Shared/Module.bsl"
                        : "src/CommonModules/Shared/Module.bsl"));
    }
}

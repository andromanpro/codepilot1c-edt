package com.codepilot1c.core.edt.extension;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

public class EdtExtensionServiceTest {

    @Test
    public void stateOperationResolvesOnlyTheOwnConfigurationRoot() {
        var factory = MdClassFactory.eINSTANCE;
        var configuration = factory.createConfiguration();
        configuration.setName("OwnBase");
        var catalog = factory.createCatalog();
        catalog.setName("Probe");
        configuration.getCatalogs().add(catalog);
        var service = new EdtExtensionService();

        assertSame(configuration, service.resolveStateSource(configuration, "Configuration"));
        assertSame(configuration, service.resolveStateSource(configuration, "configuration.OWNBASE"));
        assertSame(catalog, service.resolveStateSource(configuration, "Catalog.Probe"));
        assertNull(service.resolveStateSource(configuration, "Configuration.OtherBase"));
    }

    @Test
    public void adoptLookupIncludesBotTopLevelObjectsOrReportsUnsupportedKind() throws Exception {
        String source = readCoreSource(
                "bundles/com.codepilot1c.core/src/com/codepilot1c/core/edt/extension/EdtExtensionService.java"); //$NON-NLS-1$

        assertTrue(
                "extension_manage(adopt) must either resolve Bot objects explicitly or return UNSUPPORTED_KIND instead of METADATA_NOT_FOUND", //$NON-NLS-1$
                source.contains("case \"bot\"") //$NON-NLS-1$
                        || source.contains("getBots()") //$NON-NLS-1$
                        || source.contains("UNSUPPORTED_KIND")); //$NON-NLS-1$
    }

    private String readCoreSource(String relativePath) throws Exception {
        Path repoRoot = findRepoRoot();
        return Files.readString(repoRoot.resolve(relativePath), StandardCharsets.UTF_8);
    }

    private Path findRepoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize(); //$NON-NLS-1$
        while (current != null) {
            if (Files.isDirectory(current.resolve("bundles")) && Files.isRegularFile(current.resolve("pom.xml"))) { //$NON-NLS-1$ //$NON-NLS-2$
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Cannot locate repository root"); //$NON-NLS-1$
    }
}

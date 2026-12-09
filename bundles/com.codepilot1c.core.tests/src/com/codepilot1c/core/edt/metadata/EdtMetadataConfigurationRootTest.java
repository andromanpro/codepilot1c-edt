package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmPlatformTransaction;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmPlatformGlobalEditingContext;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.platform.version.Version;

public class EdtMetadataConfigurationRootTest {

    @Test
    public void rootUpdateExportsCanonicalFqnAndPreservesChildUuids() throws Exception {
        for (String fqn : List.of("Configuration", "configuration.actualname", "Конфигурация")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Fixture fixture = new Fixture();
            MetadataOperationResult result = fixture.service.updateMetadata(
                    fixture.update(fqn, Map.of("version", "2.0"))); //$NON-NLS-1$ //$NON-NLS-2$

            assertEquals("2.0", fixture.configuration.getVersion()); //$NON-NLS-1$
            assertTrue(result.success());
            assertEquals(List.of(List.of("Configuration")), fixture.exports); //$NON-NLS-1$
            assertTrue(fixture.reads > 0);
            assertNotNull(fixture.configuration.getUuid());
            assertNull(fixture.catalog.getUuid());
            assertNull(fixture.attribute.getUuid());
            assertEquals(fixture.existingUuid, fixture.existingAttribute.getUuid());
        }
    }

    @Test
    public void rootCompatibilityUpdateKeepsExtensionCompatibilityIndependent() throws Exception {
        Fixture fixture = new Fixture();
        UUID rootUuid = UUID.randomUUID();
        fixture.configuration.setUuid(rootUuid);
        fixture.service.updateMetadata(fixture.update("Configuration.ActualName", //$NON-NLS-1$
                Map.of("compatibilityMode", CompatibilityMode.VERSION8_324.name()))); //$NON-NLS-1$

        assertSame(CompatibilityMode.VERSION8_324, fixture.configuration.getCompatibilityMode());
        assertSame(CompatibilityMode.VERSION8_327,
                fixture.configuration.getConfigurationExtensionCompatibilityMode());
        assertEquals(rootUuid, fixture.configuration.getUuid());
        assertThrows(MetadataOperationException.class, () -> fixture.service.updateMetadata(
                fixture.update("Configuration", Map.of("compatibilityMode", "invalid")))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertSame(CompatibilityMode.VERSION8_324, fixture.configuration.getCompatibilityMode());
        assertEquals(1, fixture.exports.size());
    }

    @Test
    public void ordinaryUpdateKeepsRecursiveUuidRepairAndExport() throws Exception {
        Fixture fixture = new Fixture();
        fixture.service.updateMetadata(fixture.update("Catalog.Items", Map.of("codeLength", 12))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(12, fixture.catalog.getCodeLength());
        assertNotNull(fixture.catalog.getUuid());
        assertNotNull(fixture.attribute.getUuid());
        assertEquals(fixture.existingUuid, fixture.existingAttribute.getUuid());
        assertNull(fixture.configuration.getUuid());
        assertEquals(List.of(List.of("Catalog.Items", "Configuration")), fixture.exports); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void foreignAndMalformedRootsFailBeforeMutationOrExport() throws Exception {
        Fixture fixture = new Fixture();
        for (String fqn : List.of("Configuration.Foreign", "Configuration.")) { //$NON-NLS-1$ //$NON-NLS-2$
            assertThrows(MetadataOperationException.class, () -> fixture.service.updateMetadata(
                    fixture.update(fqn, Map.of("version", "changed")))); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals("1.0", fixture.configuration.getVersion()); //$NON-NLS-1$
        assertNull(fixture.configuration.getUuid());
        assertTrue(fixture.exports.isEmpty());
    }

    @Test
    public void defaultsResolveRootAliasesAndClassNameWithoutChangingObjects() throws Exception {
        Fixture fixture = new Fixture();
        for (String fqn : List.of("Configuration", "Configuration.ActualName")) { //$NON-NLS-1$ //$NON-NLS-2$
            Map<String, Object> result = fixture.service.inspectCreationDefaults(
                    "DifferentProject", fqn, null, Set.of("namePrefix")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("Configuration", result.get("class_name")); //$NON-NLS-1$ //$NON-NLS-2$
            Map<?, ?> actual = (Map<?, ?>) result.get("actual"); //$NON-NLS-1$
            assertEquals("Keep_", ((Map<?, ?>) actual.get("namePrefix")).get("effective")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertSame(fixture.v8Project, fixture.creationArguments[1]);
        }
        Map<String, Object> byClass = fixture.service.inspectCreationDefaults(
                "DifferentProject", null, "Configuration", Set.of("namePrefix")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(byClass.containsKey("actual")); //$NON-NLS-1$
        assertEquals(3, fixture.creations);
        assertEquals("Keep_", fixture.configuration.getNamePrefix()); //$NON-NLS-1$
        assertNull(fixture.configuration.getUuid());
        assertNull(fixture.catalog.getUuid());
        assertTrue(fixture.exports.isEmpty());
    }

    @Test
    public void defaultsRejectForeignRootBeforeCallingFactory() throws Exception {
        Fixture fixture = new Fixture();
        assertThrows(MetadataOperationException.class, () -> fixture.service.inspectCreationDefaults(
                "DifferentProject", "Configuration.Foreign", null, Set.of())); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, fixture.creations);
    }

    @Test
    public void persistedVerificationAcceptsRootAliasesAndRejectsForeignRoot() throws Exception {
        Fixture fixture = new Fixture();
        Method verify = EdtMetadataService.class.getDeclaredMethod(
                "verifyObjectPersisted", IProject.class, String.class, String.class); //$NON-NLS-1$
        verify.setAccessible(true);
        invoke(verify, fixture.service, fixture.project, "Configuration", "test"); //$NON-NLS-1$ //$NON-NLS-2$
        invoke(verify, fixture.service, fixture.project, "Configuration.ActualName", "test"); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(MetadataOperationException.class,
                () -> invoke(verify, fixture.service, fixture.project, "Configuration.Foreign", "test")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void destructiveEntryPointsStillRejectConfigurationRoots() throws Exception {
        Fixture fixture = new Fixture();
        assertThrows(MetadataOperationException.class,
                () -> fixture.service.previewDelete("DifferentProject", "Configuration")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(MetadataOperationException.class,
                () -> fixture.service.previewDelete("DifferentProject", "Configuration.ActualName")); //$NON-NLS-1$ //$NON-NLS-2$
        MetadataOperationException bareRename = assertThrows(MetadataOperationException.class,
                () -> fixture.service.renameMetadata("DifferentProject", "Configuration", "Renamed", false, null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(MetadataOperationCode.METADATA_PARENT_NOT_FOUND, bareRename.getCode());
        IllegalArgumentException namedRename = assertThrows(IllegalArgumentException.class,
                () -> fixture.service.renameMetadata("DifferentProject", "Configuration.ActualName", "Renamed", false, null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Metadata not found: Configuration.ActualName", namedRename.getMessage()); //$NON-NLS-1$
        MetadataOperationException bareDelete = assertThrows(MetadataOperationException.class,
                () -> fixture.service.deleteMetadata(new DeleteMetadataRequest("DifferentProject", "Configuration", true, true))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(MetadataOperationCode.METADATA_PARENT_NOT_FOUND, bareDelete.getCode());
        MetadataOperationException namedDelete = assertThrows(MetadataOperationException.class,
                () -> fixture.service.deleteMetadata(new DeleteMetadataRequest("DifferentProject", "Configuration.ActualName", true, true))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(MetadataOperationCode.METADATA_NOT_FOUND, namedDelete.getCode());
        assertTrue(fixture.exports.isEmpty());
        assertEquals("ActualName", fixture.configuration.getName()); //$NON-NLS-1$
    }

    @Test
    public void sharedResolverStillRejectsRootAndResolvesOrdinaryMetadata() throws Exception {
        Fixture fixture = new Fixture();
        Method resolve = EdtMetadataService.class.getDeclaredMethod(
                "resolveByFqn", Configuration.class, String.class); //$NON-NLS-1$
        resolve.setAccessible(true);
        assertThrows(MetadataOperationException.class,
                () -> invoke(resolve, fixture.service, fixture.configuration, "Configuration")); //$NON-NLS-1$
        assertNull(invoke(resolve, fixture.service, fixture.configuration, "Configuration.ActualName")); //$NON-NLS-1$
        assertSame(fixture.catalog,
                invoke(resolve, fixture.service, fixture.configuration, "Catalog.Items")); //$NON-NLS-1$
        assertSame(fixture.attribute,
                invoke(resolve, fixture.service, fixture.configuration, "Catalog.Items.Attribute.Value")); //$NON-NLS-1$
    }

    private static final class Fixture extends EdtMetadataGateway {
        final Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        final Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        final CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        final CatalogAttribute existingAttribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        final UUID existingUuid = UUID.randomUUID();
        final List<Object> exports = new ArrayList<>();
        final IProject project = proxy(IProject.class, (self, method, args) -> switch (method.getName()) {
            case "getName" -> "DifferentProject"; //$NON-NLS-1$ //$NON-NLS-2$
            case "exists", "isOpen", "isAccessible" -> true; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default -> null;
        });
        final IV8Project v8Project = proxy(IV8Project.class, (self, method, args) ->
                "getVersion".equals(method.getName()) ? Version.create("8.3.27") : null); //$NON-NLS-1$ //$NON-NLS-2$
        final IBmPlatformTransaction transaction = proxy(IBmPlatformTransaction.class, (self, method, args) ->
                "toTransactionObject".equals(method.getName()) ? args[0] : null); //$NON-NLS-1$
        final IBmTransaction readTransaction = proxy(IBmTransaction.class, (self, method, args) ->
                "toTransactionObject".equals(method.getName()) ? args[0] : null); //$NON-NLS-1$
        final EdtMetadataService service;
        Object[] creationArguments;
        int creations;
        int reads;

        Fixture() throws Exception {
            configuration.setName("ActualName"); //$NON-NLS-1$
            configuration.setVersion("1.0"); //$NON-NLS-1$
            configuration.setNamePrefix("Keep_"); //$NON-NLS-1$
            configuration.setConfigurationExtensionCompatibilityMode(CompatibilityMode.VERSION8_327);
            catalog.setName("Items"); //$NON-NLS-1$
            attribute.setName("Value"); //$NON-NLS-1$
            existingAttribute.setName("Existing"); //$NON-NLS-1$
            existingAttribute.setUuid(existingUuid);
            catalog.getAttributes().add(attribute);
            catalog.getAttributes().add(existingAttribute);
            configuration.getCatalogs().add(catalog);
            service = new EdtMetadataService(this);
            IModelObjectFactory factory = proxy(IModelObjectFactory.class, (self, method, args) -> {
                if ("create".equals(method.getName())) { //$NON-NLS-1$
                    creations++;
                    creationArguments = args;
                    return MdClassFactory.eINSTANCE.createConfiguration();
                }
                return null;
            });
            Field creation = EdtMetadataService.class.getDeclaredField("nativeCreation"); //$NON-NLS-1$
            creation.setAccessible(true);
            creation.set(service, new EdtNativeCreation(this, () -> factory));
        }

        UpdateMetadataRequest update(String fqn, Map<String, Object> properties) {
            return new UpdateMetadataRequest("DifferentProject", fqn, Map.of("set", properties)); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override public void ensureMutationRuntimeAvailable() { }
        @Override public IProject resolveProject(String name) { return project; }
        @Override public IConfigurationProvider getConfigurationProvider() {
            return proxy(IConfigurationProvider.class, (self, method, args) -> configuration);
        }
        @Override public IV8ProjectManager getV8ProjectManager() {
            return proxy(IV8ProjectManager.class, (self, method, args) -> v8Project);
        }
        @Override public IDtProjectManager getDtProjectManager() {
            IDtProject dtProject = proxy(IDtProject.class, (self, method, args) -> null);
            return proxy(IDtProjectManager.class, (self, method, args) -> dtProject);
        }
        @Override public IDerivedDataManagerProvider getDerivedDataManagerProvider() {
            IDerivedDataManager ready = proxy(IDerivedDataManager.class, (self, method, args) ->
                    method.getReturnType() == boolean.class ? true : null);
            return proxy(IDerivedDataManagerProvider.class, (self, method, args) -> ready);
        }
        @Override public IBmModelManager getBmModelManager() {
            return proxy(IBmModelManager.class, (self, method, args) -> switch (method.getName()) {
                case "executeReadOnlyTask" -> { //$NON-NLS-1$
                    reads++;
                    yield ((IBmSingleNamespaceTask<?>) args[1]).execute(readTransaction);
                }
                case "forceExport" -> { exports.add(args[1]); yield true; } //$NON-NLS-1$
                default -> null;
            });
        }
        @Override public IBmPlatformGlobalEditingContext getGlobalEditingContext() {
            return proxy(IBmPlatformGlobalEditingContext.class, (self, method, args) -> {
                Method execute = Arrays.stream(method.getParameterTypes()[3].getMethods())
                        .filter(candidate -> Modifier.isAbstract(candidate.getModifiers())
                                && candidate.getParameterCount() == 1)
                        .findFirst().orElseThrow();
                return invoke(execute, args[3], transaction);
            });
        }
    }

    private static Object invoke(Method method, Object owner, Object... arguments) throws Exception {
        try {
            return method.invoke(owner, arguments);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw error;
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (self, method, args) -> {
                    Object value = handler.invoke(self, method, args);
                    if (value == null && method.getReturnType().isPrimitive()
                            && method.getReturnType() != void.class) {
                        return java.lang.reflect.Array.get(
                                java.lang.reflect.Array.newInstance(method.getReturnType(), 1), 0);
                    }
                    return value;
                }));
    }
}

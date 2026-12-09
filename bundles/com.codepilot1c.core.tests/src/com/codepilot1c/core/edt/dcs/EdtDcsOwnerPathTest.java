package com.codepilot1c.core.edt.dcs;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.bm.integration.IBmPlatformGlobalEditingContext;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;
import com._1c.g5.v8.dt.metadata.mdclass.*;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.metadata.MetadataProjectReadinessChecker;

/** Public DCS routes with real EDT model classes and memory-only project resources. */
public class EdtDcsOwnerPathTest {
    private static final String XML = "<DataCompositionSchema xmlns=\"http://v8.1c.ru/8.1/data-composition-system/schema\" "
            + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"><dataSource><name>S</name>"
            + "<dataSourceType>Local</dataSourceType></dataSource><dataSet xsi:type=\"DataSetQuery\">"
            + "<name>D</name><dataSource>S</dataSource><query>SELECT 1 AS Value</query></dataSet></DataCompositionSchema>";

    @Test public void reportUsesReports() throws Exception { assertPath("Report", "Reports"); }
    @Test public void processorUsesDataProcessors() throws Exception { assertPath("DataProcessor", "DataProcessors"); }
    @Test public void externalReportUsesExternalReports() throws Exception { assertPath("ExternalReport", "ExternalReports"); }
    @Test public void externalProcessorUsesExternalDataProcessors() throws Exception { assertPath("ExternalDataProcessor", "ExternalDataProcessors"); }

    @Test public void canonicalReadAndDatasetWriteWorkForAllFourOwnerKinds() throws Exception {
        for (String kind : List.of("Report", "DataProcessor", "ExternalReport", "ExternalDataProcessor")) {
            Fixture f = new Fixture(kind);
            MemoryFile file = f.file(f.canonical(), XML);
            assertEquals(kind, 1, f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn())).dataSetsCount());
            f.service.upsertQueryDataset(new DcsUpsertQueryDatasetRequest("P", f.fqn(), "D", "SELECT 2 AS Value", null, null, null));
            assertEquals(kind, 1, file.writes);
            assertTrue(new String(file.bytes, StandardCharsets.UTF_8).contains("SELECT 2 AS Value"));
            assertEquals(kind, 0, f.bmWriteRequests);
        }
    }

    @Test public void guardedReplacementResetsTheSelectedSchemaWithoutARebind() throws Exception {
        for (String kind : List.of("Report", "DataProcessor", "ExternalReport", "ExternalDataProcessor")) {
            Fixture f = new Fixture(kind);
            MemoryFile file = f.file(f.canonical(), XML);
            DcsSummaryResult summary = f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn()));
            String revision = summary.revision();
            assertEquals("T", summary.templateName());

            DcsCreateMainSchemaResult result = f.service.createMainSchema(
                    new DcsCreateMainSchemaRequest("P", f.fqn(), summary.templateName(), true, revision));

            assertEquals("T", result.templateName());
            assertTrue(result.schemaCreated());
            assertFalse(result.templateCreated());
            assertFalse(result.mainBindingUpdated());
            assertEquals(0, f.bmWriteRequests);
            assertEquals(1, file.writes);
            assertSame(f.template, f.templates().get(0));
            DcsSummaryResult reread = f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn()));
            assertEquals(0, reread.dataSetsCount());
            assertNotEquals(revision, reread.revision());
        }
    }

    @Test public void guardedReplacementRejectsStaleBytesBeforeAndDuringTheWrite() throws Exception {
        Fixture f = new Fixture("Report");
        MemoryFile file = f.file(f.canonical(), XML);
        String firstRevision = DcsRevision.hash(file.bytes);
        byte[] concurrent = XML.replace("SELECT 1", "SELECT 2").getBytes(StandardCharsets.UTF_8);
        file.bytes = concurrent;
        assertGuardedReplaceError(f, "T", firstRevision, MetadataOperationCode.DCS_REVISION_CONFLICT);
        assertArrayEquals(concurrent, file.bytes);

        byte[] latest = XML.replace("SELECT 1", "SELECT 3").getBytes(StandardCharsets.UTF_8);
        file.beforeWorkspaceWrite = () -> file.bytes = latest;
        assertGuardedReplaceError(f, "T", DcsRevision.hash(concurrent), MetadataOperationCode.DCS_REVISION_CONFLICT);
        assertArrayEquals(latest, file.bytes);
        assertEquals(0, file.writes);
        assertSame(f.template, ((Report) f.owner).getMainDataCompositionSchema());
    }

    @Test public void guardedReplacementRefusesADifferentTemplateOrAnUnboundReport() throws Exception {
        Fixture f = new Fixture("Report");
        MemoryFile file = f.file(f.canonical(), XML);
        String revision = DcsRevision.hash(file.bytes);
        assertGuardedReplaceError(f, "Other", revision, MetadataOperationCode.DCS_REVISION_UNAVAILABLE);
        assertSame(f.template, ((Report) f.owner).getMainDataCompositionSchema());

        ((Report) f.owner).setMainDataCompositionSchema(null);
        assertGuardedReplaceError(f, "T", revision, MetadataOperationCode.DCS_REVISION_UNAVAILABLE);
        assertNull(((Report) f.owner).getMainDataCompositionSchema());
        assertEquals(0, file.writes);
        assertArrayEquals(XML.getBytes(StandardCharsets.UTF_8), file.bytes);
    }

    @Test public void guardedReplacementRequiresTheOriginalTemplateEvenWhenAnotherHasIdenticalBytes() throws Exception {
        Fixture f = new Fixture("Report");
        MemoryFile first = f.file(f.canonical(), XML);
        DcsSummaryResult summary = f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn()));
        assertGuardedReplaceError(f, null, summary.revision(), MetadataOperationCode.INVALID_PROPERTY_VALUE);

        Template other = MdClassFactory.eINSTANCE.createTemplate();
        other.setName("Other");
        other.setTemplateType(TemplateType.DATA_COMPOSITION_SCHEMA);
        f.templates().add(other);
        MemoryFile second = f.file("src/Reports/R/Templates/Other/Template.dcs", XML);
        ((Report) f.owner).setMainDataCompositionSchema(other);
        assertGuardedReplaceError(f, summary.templateName(), summary.revision(),
                MetadataOperationCode.DCS_REVISION_UNAVAILABLE);
        assertEquals(0, first.writes + second.writes);
        assertSame(other, ((Report) f.owner).getMainDataCompositionSchema());
    }

    @Test public void modelOnlySchemaOffersNoSavedRevisionAndPreservesModelOnGuardedReplacement() throws Exception {
        Fixture f = new Fixture("Report");
        var schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        f.template.setTemplate(schema);
        DcsSummaryResult summary = f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn()));
        assertTrue(summary.schemaPresent());
        assertNull(summary.revision());
        assertGuardedReplaceError(f, "T", "0".repeat(64), MetadataOperationCode.DCS_REVISION_UNAVAILABLE);
        assertFalse(f.file(f.canonical(), null).file.exists());
        assertSame(schema, f.template.getTemplate());
    }

    private static void assertGuardedReplaceError(Fixture f, String template, String revision,
            MetadataOperationCode expected) {
        try {
            f.service.createMainSchema(new DcsCreateMainSchemaRequest("P", f.fqn(), template, true, revision));
            fail("Expected " + expected);
        } catch (MetadataOperationException error) {
            assertEquals(expected, error.getCode());
        }
        assertEquals(0, f.bmWriteRequests);
    }

    @Test public void legacyOnlyReadsWarnForBothExternalOwnerKindsWithoutWriting() throws Exception {
        for (String kind : List.of("ExternalReport", "ExternalDataProcessor")) {
            Fixture f = new Fixture(kind);
            MemoryFile legacy = f.file(f.legacy(), XML);
            DcsSummaryResult summary = f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn()));
            assertEquals(1, summary.dataSetsCount());
            assertTrue("Legacy read must disclose exclusion from native export", summary.schemaSource().contains("excluded from SDK export"));
            assertTrue(summary.schemaSource().contains(f.legacy()));
            assertEquals(0, legacy.writes);
            assertFalse(f.file(f.canonical(), null).file.exists());
        }
    }

    @Test public void legacyCreateRefusesBeforeExistingSchemaFastSuccess() throws Exception {
        legacyMutation(f -> f.service.createMainSchema(new DcsCreateMainSchemaRequest("P", f.fqn(), "T", false)));
    }

    @Test public void legacyForceCreateRefusesBeforeBmWrite() throws Exception {
        legacyMutation(f -> f.service.createMainSchema(new DcsCreateMainSchemaRequest("P", f.fqn(), "T", true)));
    }

    @Test public void legacyDatasetRefusesBeforeFileWrite() throws Exception {
        legacyMutation(f -> f.service.upsertQueryDataset(new DcsUpsertQueryDatasetRequest("P", f.fqn(), "D", "SELECT 2", null, null, null)));
    }

    @Test public void legacyParameterRefusesBeforeFileWrite() throws Exception {
        legacyMutation(f -> f.service.upsertParameter(new DcsUpsertParameterRequest("P", f.fqn(), "P", "1", null, null, null, null)));
    }

    @Test public void legacyCalculatedFieldRefusesBeforeFileWrite() throws Exception {
        legacyMutation(f -> f.service.upsertCalculatedField(new DcsUpsertCalculatedFieldRequest("P", f.fqn(), "C", "1", null)));
    }

    @Test public void canonicalAndLegacyConflictRefusesReadEvenWhenModelIsLoaded() throws Exception {
        for (String kind : List.of("ExternalReport", "ExternalDataProcessor")) {
            Fixture f = new Fixture(kind);
            f.template.setTemplate(DcsFactory.eINSTANCE.createDataCompositionSchema());
            MemoryFile canonical = f.file(f.canonical(), XML);
            MemoryFile legacy = f.file(f.legacy(), XML.replace("SELECT 1", "SELECT 9"));
            assertRefusal(f, () -> f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn())));
            assertEquals(0, canonical.writes + legacy.writes);
        }
    }

    @Test public void identicalCanonicalAndLegacyCopiesRequireExplicitRepair() throws Exception {
        Fixture f = new Fixture("ExternalReport");
        f.file(f.canonical(), XML);
        f.file(f.legacy(), XML);
        assertRefusal(f, () -> f.service.getSummary(new DcsGetSummaryRequest("P", f.fqn())));
    }

    @Test public void canonicalAndLegacyConflictRefusesMutationWithoutChangingEitherFile() throws Exception {
        Fixture f = new Fixture("ExternalDataProcessor");
        MemoryFile canonical = f.file(f.canonical(), XML);
        MemoryFile legacy = f.file(f.legacy(), XML.replace("SELECT 1", "SELECT 9"));
        byte[] beforeCanonical = canonical.bytes.clone(), beforeLegacy = legacy.bytes.clone();
        assertRefusal(f, () -> f.service.upsertParameter(new DcsUpsertParameterRequest("P", f.fqn(), "P", "1", null, null, null, null)));
        assertArrayEquals(beforeCanonical, canonical.bytes);
        assertArrayEquals(beforeLegacy, legacy.bytes);
        assertEquals(0, canonical.writes + legacy.writes + f.bmWriteRequests);
    }

    @Test public void orphanMisplacedRequestedTemplateRefusesBeforeCreatingBmChild() throws Exception {
        Fixture f = new Fixture("ExternalReport");
        f.owner.eSet(f.owner.eClass().getEStructuralFeature("mainDataCompositionSchema"), null);
        f.templates().clear();
        f.file(f.legacy(), XML);
        assertRefusal(f, () -> f.service.createMainSchema(new DcsCreateMainSchemaRequest("P", f.fqn(), "T", false)));
        assertTrue(f.templates().isEmpty());
        assertEquals(0, f.bmWriteRequests);
    }

    private static void assertPath(String kind, String folder) throws Exception {
        Fixture f = new Fixture(kind);
        Method resolver = EdtDcsService.class.getDeclaredMethod("resolveExternalSchemaFile", IProject.class, MdObject.class, String.class);
        resolver.setAccessible(true);
        IFile file = (IFile) resolver.invoke(f.service, f.project, f.owner, "T");
        assertEquals("Owner kind must use its SDK folder", "src/" + folder + "/R/Templates/T/Template.dcs", file.getProjectRelativePath().toString());
    }

    private static void legacyMutation(Operation operation) throws Exception {
        for (String kind : List.of("ExternalReport", "ExternalDataProcessor")) {
            Fixture f = new Fixture(kind);
            MemoryFile legacy = f.file(f.legacy(), XML);
            byte[] before = legacy.bytes.clone();
            int children = f.templates().size();
            assertRefusal(f, () -> operation.run(f));
            assertArrayEquals(before, legacy.bytes);
            assertEquals(0, legacy.writes + f.bmWriteRequests);
            assertEquals(children, f.templates().size());
            assertFalse(f.file(f.canonical(), null).file.exists());
        }
    }

    private static void assertRefusal(Fixture f, Action operation) throws Exception {
        try {
            operation.run();
            fail("Misplaced schema must refuse before success or writes");
        } catch (MetadataOperationException error) {
            assertEquals(MetadataOperationCode.KNOWLEDGE_REQUIRED, error.getCode());
            assertTrue(error.getMessage().contains(f.canonical()));
            assertTrue(error.getMessage().contains(f.legacy()));
        }
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }
    @FunctionalInterface private interface Operation { void run(Fixture fixture) throws Exception; }

    private static final class Fixture extends EdtMetadataGateway {
        final String kind;
        final MdObject owner;
        final Template template = MdClassFactory.eINSTANCE.createTemplate();
        final Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        final Map<String, MemoryFile> files = new HashMap<>();
        final IProject project;
        final EdtDcsService service;
        int bmWriteRequests;

        Fixture(String kind) throws Exception {
            this.kind = kind;
            owner = switch (kind) {
                case "Report" -> MdClassFactory.eINSTANCE.createReport();
                case "DataProcessor" -> MdClassFactory.eINSTANCE.createDataProcessor();
                case "ExternalReport" -> MdClassFactory.eINSTANCE.createExternalReport();
                case "ExternalDataProcessor" -> MdClassFactory.eINSTANCE.createExternalDataProcessor();
                default -> throw new IllegalArgumentException(kind);
            };
            owner.setName("R");
            template.setName("T");
            template.setTemplateType(TemplateType.DATA_COMPOSITION_SCHEMA);
            templates().add(template);
            if (owner instanceof Report report) { configuration.getReports().add(report); report.setMainDataCompositionSchema(template); }
            if (owner instanceof DataProcessor processor) configuration.getDataProcessors().add(processor);
            if (owner instanceof ExternalReport report) report.setMainDataCompositionSchema(template);
            project = proxy(IProject.class, (method, args) -> switch (method) {
                case "getName" -> "P";
                case "exists", "isOpen", "isAccessible" -> true;
                case "getFile" -> file(String.valueOf(args[0]), null).file;
                default -> null;
            });
            service = new EdtDcsService(this);
            Field ready = EdtDcsService.class.getDeclaredField("readinessChecker");
            ready.setAccessible(true);
            ready.set(service, new MetadataProjectReadinessChecker(null) { @Override public void ensureReady(IProject ignored) { } });
        }

        @SuppressWarnings("unchecked") List<Template> templates() {
            return (List<Template>) owner.eGet(owner.eClass().getEStructuralFeature("templates"));
        }
        String fqn() { return kind + ".R"; }
        String canonical() { return "src/" + kind + "s/R/Templates/T/Template.dcs"; }
        String legacy() { return "src/" + (kind.equals("ExternalReport") ? "Reports" : "DataProcessors") + "/R/Templates/T/Template.dcs"; }
        MemoryFile file(String path, String initial) {
            MemoryFile file = files.computeIfAbsent(path, MemoryFile::new);
            if (initial != null) file.bytes = initial.getBytes(StandardCharsets.UTF_8);
            return file;
        }
        @Override public void ensureValidationRuntimeAvailable() { }
        @Override public void ensureMutationRuntimeAvailable() { }
        @Override public IProject resolveProject(String name) { return project; }
        @Override public IConfigurationProvider getConfigurationProvider() {
            return proxy(IConfigurationProvider.class, (method, args) -> configuration);
        }
        @Override public IV8ProjectManager getV8ProjectManager() {
            IExternalObjectProject external = proxy(IExternalObjectProject.class, (method, args) -> switch (method) {
                case "getExternalObjects" -> List.of(owner);
                case "getProject" -> project;
                default -> null;
            });
            return proxy(IV8ProjectManager.class, (method, args) -> kind.startsWith("External") ? external : null);
        }
        @Override public IBmPlatformGlobalEditingContext getGlobalEditingContext() {
            bmWriteRequests++;
            throw new IllegalStateException("BM write reached before path refusal");
        }
    }

    private static final class MemoryFile {
        byte[] bytes;
        int writes;
        Runnable beforeWorkspaceWrite = () -> { };
        final IFile file;
        MemoryFile(String path) {
            IWorkspace workspace = proxy(IWorkspace.class, (method, args) -> {
                if (method.equals("run")) {
                    beforeWorkspaceWrite.run();
                    ((ICoreRunnable) args[0]).run(null);
                }
                return null;
            });
            file = proxy(IFile.class, (method, args) -> switch (method) {
                case "exists" -> bytes != null;
                case "getContents" -> new ByteArrayInputStream(bytes);
                case "getWorkspace" -> workspace;
                case "create", "setContents" -> { writes++; bytes = ((InputStream) args[0]).readAllBytes(); yield null; }
                case "getProjectRelativePath" -> new org.eclipse.core.runtime.Path(path);
                default -> null;
            });
        }
    }

    @FunctionalInterface private interface Invocation { Object call(String method, Object[] arguments) throws Exception; }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Invocation invocation) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            if (method.getName().equals("equals")) return self == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(self);
            Object value = invocation.call(method.getName(), args);
            if (value != null || !method.getReturnType().isPrimitive() || method.getReturnType() == void.class) return value;
            return java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(method.getReturnType(), 1), 0);
        });
    }
}

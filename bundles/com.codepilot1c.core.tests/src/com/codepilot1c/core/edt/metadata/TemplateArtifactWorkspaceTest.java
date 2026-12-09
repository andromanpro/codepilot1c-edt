package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.junit.Test;

/** Workspace-writer and preflight tests. Native BM creation/import is a separate gate. */
public class TemplateArtifactWorkspaceTest {
    @Test
    public void textBinaryAndHtmlWriteTheActualServicePayloadPathsAndBytes() throws Exception {
        WorkspaceFixture workspace = new WorkspaceFixture();
        EdtMetadataService service = new EdtMetadataService(new EdtMetadataGateway());
        Map<String, String> types = Map.of("Текст", "text", "Двоичные", "binary", "Страница", "html");

        for (Map.Entry<String, String> entry : types.entrySet()) {
            TemplateArtifact.Requested requested = TemplateArtifact.requestedTemplates(
                    request(entry.getKey(), Map.of("template_type", entry.getValue()))).get(0);
            String path = write(service, workspace.project, requested);
            assertEquals("src/DataProcessors/TestProcessor/Templates/" + entry.getKey() + "/"
                    + requested.artifact().fileName(), path);
            assertArrayEquals(requested.artifact().initialContent(), workspace.files.get(path));
            assertFalse(workspace.files.containsKey(path.substring(0, path.lastIndexOf('/') + 1) + "Template.mxl"));
        }
        assertEquals(3, workspace.files.size());
    }

    @Test
    public void typedBatchUsesEachChildsTypeInTheActualWriter() throws Exception {
        WorkspaceFixture workspace = new WorkspaceFixture();
        EdtMetadataService service = new EdtMetadataService(new EdtMetadataGateway());
        AddMetadataChildRequest request = request(null, Map.of("template_type", "spreadsheet", "children", List.of(
                Map.of("name", "Текст", "template_type", "text"),
                Map.of("name", "Двоичные", "template_type", "binary"),
                Map.of("name", "Страница", "template_type", "html"),
                Map.of("name", "Схема", "template_type", "dcs"))));
        request.validate();

        for (TemplateArtifact.Requested child : TemplateArtifact.requestedTemplates(request)) {
            String path = write(service, workspace.project, child);
            if (child.artifact().hasFile()) {
                assertArrayEquals(child.artifact().initialContent(), workspace.files.get(path));
            } else {
                assertNull(path);
            }
        }
        assertEquals(3, workspace.files.size());
        assertTrue(workspace.files.keySet().stream().anyMatch(path -> path.endsWith("/Template.txt")));
        assertTrue(workspace.files.keySet().stream().anyMatch(path -> path.endsWith("/Template.bin")));
        assertTrue(workspace.files.keySet().stream().anyMatch(path -> path.endsWith("/Template.htmldoc")));
    }

    @Test
    public void existingPayloadIsPreservedOnRepeat() throws Exception {
        WorkspaceFixture workspace = new WorkspaceFixture();
        EdtMetadataService service = new EdtMetadataService(new EdtMetadataGateway());
        TemplateArtifact.Requested requested = TemplateArtifact.requestedTemplates(
                request("Текст", Map.of("template_type", "text"))).get(0);
        String path = "src/DataProcessors/TestProcessor/Templates/Текст/Template.txt";
        byte[] original = "Existing content".getBytes(StandardCharsets.UTF_8);
        workspace.files.put(path, original.clone());

        assertEquals(path, write(service, workspace.project, requested));
        assertArrayEquals(original, workspace.files.get(path));
        assertEquals(0, workspace.creations);
    }

    @Test
    public void dcsLeavesItsPayloadToTheDcsService() throws Exception {
        WorkspaceFixture workspace = new WorkspaceFixture();
        TemplateArtifact.Requested requested = TemplateArtifact.requestedTemplates(
                request("Схема", Map.of("template_type", "dcs"))).get(0);

        assertNull(write(new EdtMetadataService(new EdtMetadataGateway()), workspace.project, requested));
        assertTrue(workspace.files.isEmpty());
        assertEquals(0, workspace.fileRequests);
    }

    @Test
    public void publicServiceRefusesUnsupportedAndUnknownTypesBeforeRuntimeOrMutation() {
        for (String type : List.of("active_document", "geographical_schema", "graphical_schema", "add_in", "unknown")) {
            TrackingGateway gateway = new TrackingGateway();
            try {
                new EdtMetadataService(gateway).addMetadataChild(request("Refused", Map.of("template_type", type)));
                fail(type + " must be refused before accessing the mutation runtime");
            } catch (MetadataOperationException failure) {
                assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, failure.getCode());
                assertFalse(gateway.runtimeAccessed);
            }
        }
    }

    @Test
    public void invalidLaterBatchChildIsRejectedBeforeAnyRuntimeAccess() {
        TrackingGateway gateway = new TrackingGateway();
        AddMetadataChildRequest request = request(null, Map.of("children", List.of(
                Map.of("name", "First", "template_type", "text"),
                Map.of("name", "Second", "template_type", "active_document"))));
        try {
            new EdtMetadataService(gateway).addMetadataChild(request);
            fail("The entire request must be preflighted before the BM transaction");
        } catch (MetadataOperationException failure) {
            assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, failure.getCode());
            assertFalse(gateway.runtimeAccessed);
        }
    }

    private static AddMetadataChildRequest request(String name, Map<String, Object> properties) {
        return new AddMetadataChildRequest("TemplateTest", "DataProcessor.TestProcessor", MetadataChildKind.TEMPLATE,
                name, null, null, properties);
    }

    private static String write(EdtMetadataService service, IProject project,
            TemplateArtifact.Requested requested) throws Exception {
        Method writer = EdtMetadataService.class.getDeclaredMethod("ensureTemplateArtifact", IProject.class,
                String.class, String.class, com._1c.g5.v8.dt.metadata.mdclass.TemplateType.class, String.class);
        writer.setAccessible(true);
        return (String) writer.invoke(service, project, "DataProcessor.TestProcessor", requested.name(),
                requested.type(), "template-workspace-fixture");
    }

    private static final class TrackingGateway extends EdtMetadataGateway {
        private boolean runtimeAccessed;

        @Override
        public void ensureMutationRuntimeAvailable() {
            runtimeAccessed = true;
            throw new AssertionError("Refused request reached mutation runtime");
        }
    }

    private static final class WorkspaceFixture {
        private final Map<String, byte[]> files = new LinkedHashMap<>();
        private int creations;
        private int fileRequests;
        private final IFolder folder = (IFolder) Proxy.newProxyInstance(IFolder.class.getClassLoader(),
                new Class<?>[] { IFolder.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "exists" -> Boolean.TRUE;
                    case "getParent" -> null;
                    case "toString" -> "ExistingTemplateFolder";
                    default -> throw new AssertionError("Unexpected folder call " + method.getName());
                });
        private final IProject project = (IProject) Proxy.newProxyInstance(IProject.class.getClassLoader(),
                new Class<?>[] { IProject.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getFile")) {
                        fileRequests++;
                        return file(args[0].toString());
                    }
                    throw new AssertionError("Unexpected project call " + method.getName());
                });

        private IFile file(String path) {
            return (IFile) Proxy.newProxyInstance(IFile.class.getClassLoader(), new Class<?>[] { IFile.class },
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "exists":
                                return files.containsKey(path);
                            case "getParent":
                                return folder;
                            case "create":
                                assertFalse("Existing content must not be replaced", files.containsKey(path));
                                files.put(path, ((InputStream) args[0]).readAllBytes());
                                creations++;
                                return null;
                            case "refreshLocal":
                                return null;
                            case "toString":
                                return path;
                            default:
                                throw new AssertionError("Unexpected file call " + method.getName());
                        }
                    });
        }
    }
}

package com.codepilot1c.core.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.junit.Test;

/** Verifies the packaged UI tool's discovery and its behavior without an Eclipse workspace. */
public class DiagnosticsAvailabilityTest {
    private ITool tool() throws Exception {
        return (ITool) Class.forName("com.codepilot1c.ui.tools.GetDiagnosticsTool")
                .getConstructor().newInstance();
    }

    @Test
    public void diagnosticsDeclaresItsReadOnlyPublicIdentity() throws Exception {
        ToolMeta metadata = tool().getClass().getAnnotation(ToolMeta.class);
        assertNotNull(metadata);
        assertEquals("get_diagnostics", metadata.name());
        assertFalse(metadata.mutating());
    }

    @Test
    public void unavailableProjectDiagnosticsCannotReportSuccess() throws Exception {
        ToolResult result = tool().execute(Map.of("scope", "project", "project_name", "AbsentProject",
                "include_runtime_markers", false)).get(5, TimeUnit.SECONDS);
        assertFalse(result.isSuccess());
    }

    @Test
    public void unavailableFileDiagnosticsCannotReportSuccess() throws Exception {
        ToolResult result = tool().execute(Map.of("scope", "file", "path", "AbsentProject/Module.bsl",
                "include_runtime_markers", false)).get(5, TimeUnit.SECONDS);
        assertFalse(result.isSuccess());
    }

    @Test
    public void readsOnlyProblemMarkerSubtypesAtBothWorkspaceScopes() throws Exception {
        String qualifiedName = "com.codepilot1c.ui.diagnostics.EdtDiagnosticsCollector";
        Class<?> type = Class.forName(qualifiedName);
        Object collector = type.getMethod("getInstance").invoke(null);
        Class<?> queryType = Class.forName(qualifiedName + "$DiagnosticsQuery");
        Object defaults = queryType.getMethod("defaults").invoke(null);
        var projectReader = type.getDeclaredMethod("collectWorkspaceProjectMarkers",
                IProject.class, queryType, List.class, java.util.Set.class);
        projectReader.setAccessible(true);
        projectReader.invoke(collector, resourceWithProblemMarkers(IProject.class, IResource.DEPTH_INFINITE),
                defaults, new ArrayList<>(), new HashSet<>());
        var fileReader = type.getDeclaredMethod("collectFromMarkers", IFile.class, String.class,
                queryType, List.class, java.util.Set.class, Class.forName(qualifiedName + "$MarkerTimes"));
        fileReader.setAccessible(true);
        fileReader.invoke(collector, resourceWithProblemMarkers(IFile.class, IResource.DEPTH_ZERO),
                "/Fixture/src/Module.bsl", defaults, new ArrayList<>(), new HashSet<>(), null);
    }

    private static Object resourceWithProblemMarkers(Class<?> type, int depth) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if ("getName".equals(method.getName())) {
                return "Fixture";
            }
            assertEquals("findMarkers", method.getName());
            assertEquals(IMarker.PROBLEM, args[0]);
            assertEquals(Boolean.TRUE, args[1]);
            assertEquals(depth, args[2]);
            return new IMarker[0];
        });
    }
}

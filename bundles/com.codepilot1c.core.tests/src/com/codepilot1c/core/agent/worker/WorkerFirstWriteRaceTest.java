/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.filesystem.SecureDirectoryMutation;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.file.WriteTool;
import com.codepilot1c.core.tools.file.EditFileTool;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.runtime.agent.ToolExecutionResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Actual scoped WriteTool entrypoint with filesystem-backed IFile contract fixtures. */
public class WorkerFirstWriteRaceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void appearedCodeMdBeforeFirstWritePreservesItsForeignBytes() throws Exception {
        Fixture fixture = new Fixture();
        PreparedWorkerTask task = new PreparedWorkerTask(fixture.spec);
        ScopedWorkerToolRuntime runtime = fixture.runtime(task);
        assertFalse(Files.exists(fixture.output));
        Files.writeString(fixture.output, "foreign before first write");
        fixture.workspaceKnowsOutput.set(true);

        ToolExecutionResult result = fixture.write(runtime, "worker replacement");

        assertTrue(result.error());
        assertEquals("foreign before first write", Files.readString(fixture.output));
        assertEquals(0, fixture.overwrites.get());
    }

    @Test public void physicalAppearanceWithStaleWorkspacePreservesItsForeignBytes() throws Exception {
        Fixture fixture = new Fixture();
        PreparedWorkerTask task = new PreparedWorkerTask(fixture.spec);
        ScopedWorkerToolRuntime runtime = fixture.runtime(task);
        Files.writeString(fixture.output, "physical foreign file with stale IFile.exists");
        assertFalse(fixture.workspaceKnowsOutput.get());

        ToolExecutionResult result = fixture.write(runtime, "worker replacement");

        assertTrue(result.error());
        assertEquals("physical foreign file with stale IFile.exists", Files.readString(fixture.output));
        assertEquals(0, fixture.overwrites.get());
    }

    @Test public void twoWritesToCodeMdCreatedByThisAttemptRemainAllowed() throws Exception {
        Fixture fixture = new Fixture();
        PreparedWorkerTask task = new PreparedWorkerTask(fixture.spec);
        ScopedWorkerToolRuntime runtime = fixture.runtime(task);

        assertFalse(fixture.write(runtime, "first own content").error());
        assertEquals("first own content", Files.readString(fixture.output));
        assertFalse(fixture.write(runtime, "second own content").error());
        assertEquals("second own content", Files.readString(fixture.output));
        assertEquals(1, fixture.overwrites.get());
    }

    @Test public void editCreateCannotReplaceAForeignCodeMdAfterTaskConstruction() throws Exception {
        Fixture fixture = new Fixture(true);
        ScopedWorkerToolRuntime runtime = fixture.runtime(new PreparedWorkerTask(fixture.spec));
        Files.writeString(fixture.output, "foreign before edit create");
        fixture.workspaceKnowsOutput.set(true);
        assertTrue(fixture.edit(runtime, "replacement", true).error());
        assertEquals("foreign before edit create", Files.readString(fixture.output));
        assertEquals(0, fixture.overwrites.get());
    }

    @Test public void editWithoutCreateCannotAdoptAForeignInitialOutput() throws Exception {
        Fixture fixture = new Fixture(true);
        ScopedWorkerToolRuntime runtime = fixture.runtime(new PreparedWorkerTask(fixture.spec));
        Files.writeString(fixture.output, "foreign before ordinary edit");
        fixture.workspaceKnowsOutput.set(true);
        assertTrue(fixture.edit(runtime, "replacement", false).error());
        assertEquals("foreign before ordinary edit", Files.readString(fixture.output));
        assertEquals(0, fixture.overwrites.get());
    }

    @Test public void editCreateAndFollowingWriteShareOneAttemptTracker() throws Exception {
        Fixture fixture = new Fixture(true);
        ScopedWorkerToolRuntime runtime = fixture.runtime(new PreparedWorkerTask(fixture.spec));
        assertFalse(fixture.edit(runtime, "created through edit", true).error());
        assertEquals("created through edit", Files.readString(fixture.output));
        assertFalse(fixture.write(runtime, "updated through write").error());
        assertEquals("updated through write", Files.readString(fixture.output));
        assertEquals(1, fixture.overwrites.get());
    }

    @Test public void ownFollowingEditPreservesCharsetLineEndingsAndHistoryFlags() throws Exception {
        Fixture fixture = new Fixture(true);
        ScopedWorkerToolRuntime runtime = fixture.runtime(new PreparedWorkerTask(fixture.spec));
        assertFalse(fixture.write(runtime, "Начало\r\n").error());
        assertFalse(fixture.edit(runtime, "Продолжение\n", false).error());
        assertEquals("Продолжение\r\n", Files.readString(fixture.output));
        assertTrue(fixture.lastOverwriteKeptHistory);
    }

    @Test public void ordinaryCallerWithoutTrackerKeepsItsExplicitOverwrite() throws Exception {
        Fixture fixture = new Fixture();
        Files.writeString(fixture.output, "ordinary existing file");
        fixture.workspaceKnowsOutput.set(true);
        var context = new com.codepilot1c.core.tools.ToolExecutionContext("code",
                com.codepilot1c.core.agent.profiles.AgentCapability.MUTATING, 0, fixture.base.root.toString(), "ordinary");
        var result = fixture.writeTool.execute(Map.of("path", "LogicalProject/Code.md", "content", "ordinary replacement",
                "overwrite", true), context, CancellationToken.none()).get(5, TimeUnit.SECONDS);
        assertTrue(result.isSuccess());
        assertEquals("ordinary replacement", Files.readString(fixture.output));
        assertEquals(1, fixture.overwrites.get());
    }

    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture base = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final Path output = base.root.resolve("Code.md");
        final JsonObject spec = base.spec("first-Code-md-write");
        final AtomicBoolean workspaceKnowsOutput = new AtomicBoolean();
        final AtomicInteger creations = new AtomicInteger();
        final AtomicInteger overwrites = new AtomicInteger();
        final IProject project;
        final IFile file;
        final ITool writeTool;
        final ITool editTool;
        IWorkspace workspace;
        boolean lastOverwriteKeptHistory;

        Fixture() throws Exception {
            this(false);
        }

        Fixture(boolean withEdit) throws Exception {
            spec.add("allowed_tools", withEdit ? array("write_file", "edit_file", "ask_architect")
                    : array("write_file", "ask_architect"));
            spec.getAsJsonObject("assignment").add("write_files", array("Code.md"));
            project = (IProject) Proxy.newProxyInstance(IProject.class.getClassLoader(),
                    new Class<?>[] {IProject.class}, (proxy, method, arguments) -> switch (method.getName()) {
                        case "exists", "isOpen", "isAccessible" -> true;
                        case "getName" -> "LogicalProject";
                        case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(base.root.toString());
                        case "getFile" -> assignedFile(arguments[0].toString());
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> defaultValue(method.getReturnType());
                    });
            file = (IFile) Proxy.newProxyInstance(IFile.class.getClassLoader(),
                    new Class<?>[] {IFile.class}, (proxy, method, arguments) -> switch (method.getName()) {
                        case "getProject", "getParent" -> project;
                        case "getWorkspace" -> workspace;
                        case "refreshLocal" -> refresh();
                        case "getCharset" -> "UTF-8";
                        case "getName" -> "Code.md";
                        case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(output.toString());
                        case "getProjectRelativePath" -> org.eclipse.core.runtime.Path.fromPortableString("Code.md");
                        case "getFullPath" -> org.eclipse.core.runtime.Path.fromPortableString("/LogicalProject/Code.md");
                        case "exists" -> workspaceKnowsOutput.get();
                        case "getContents" -> Files.newInputStream(output);
                        case "create" -> create((InputStream) arguments[0], arguments[1]);
                        case "setContents" -> overwrite((InputStream) arguments[0], arguments[1], arguments[2]);
                        default -> defaultValue(method.getReturnType());
                    });
            IWorkspaceRoot root = (IWorkspaceRoot) Proxy.newProxyInstance(IWorkspaceRoot.class.getClassLoader(),
                    new Class<?>[] {IWorkspaceRoot.class}, (proxy, method, arguments) -> switch (method.getName()) {
                        case "getFile" -> assignedFile(arguments[0].toString());
                        case "findMember" -> workspaceKnowsOutput.get() ? assignedFile(arguments[0].toString()) : null;
                        case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(base.root.getParent().toString());
                        default -> defaultValue(method.getReturnType());
                    });
            workspace = (IWorkspace) Proxy.newProxyInstance(IWorkspace.class.getClassLoader(),
                    new Class<?>[] {IWorkspace.class}, (proxy, method, arguments) -> switch (method.getName()) {
                        case "getRoot" -> root;
                        case "validatePath" -> org.eclipse.core.runtime.Status.OK_STATUS;
                        case "run" -> runWorkspace((IWorkspaceRunnable) arguments[0], arguments[3]);
                        default -> defaultValue(method.getReturnType());
                    });
            // Reuse the existing file-backed WriteTool test constructor.
            Constructor<WriteTool> constructor = WriteTool.class.getDeclaredConstructor(
                    SecureDirectoryMutation.MutationHook.class, IWorkspaceRoot.class, IProject.class,
                    SecureDirectoryMutation.CapabilityPolicy.class);
            constructor.setAccessible(true);
            writeTool = constructor.newInstance(null, root, project,
                    SecureDirectoryMutation.CapabilityPolicy.REQUIRE_SECURE);
            if (withEdit) {
                Constructor<EditFileTool> editConstructor = EditFileTool.class.getDeclaredConstructor(
                        IWorkspaceRoot.class, IProject.class);
                editConstructor.setAccessible(true);
                editTool = editConstructor.newInstance(root, project);
            } else {
                editTool = null;
            }
        }

        private Object refresh() {
            workspaceKnowsOutput.set(Files.exists(output));
            return null;
        }

        private Object runWorkspace(IWorkspaceRunnable operation, Object monitor) throws Exception {
            operation.run((org.eclipse.core.runtime.IProgressMonitor) monitor);
            return null;
        }

        private IFile assignedFile(String path) {
            path = path.replace((char) 92, (char) 47);
            if (!path.equals("Code.md") && !path.equals("LogicalProject/Code.md")) {
                throw new AssertionError("Unexpected workspace file lookup: " + path);
            }
            return file;
        }

        private Object create(InputStream content, Object flags) throws Exception {
            creations.incrementAndGet();
            boolean lastCreateForced = flags instanceof Boolean force ? force : (((Integer) flags & IResource.FORCE) != 0);
            try {
                if (lastCreateForced) {
                    Files.write(output, content.readAllBytes(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                } else {
                    if (Files.exists(output)) throw new java.nio.file.FileAlreadyExistsException(output.toString());
                    Files.write(output, content.readAllBytes(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                }
            } catch (java.io.IOException conflict) {
                throw new org.eclipse.core.runtime.CoreException(new org.eclipse.core.runtime.Status(
                        org.eclipse.core.runtime.IStatus.ERROR, "com.codepilot1c.core.tests",
                        "Physical target appeared at the IFile.create boundary", conflict));
            }
            workspaceKnowsOutput.set(true);
            return null;
        }

        private Object overwrite(InputStream content, Object flags, Object thirdArgument) throws Exception {
            overwrites.incrementAndGet();
            lastOverwriteKeptHistory = flags instanceof Boolean
                    ? Boolean.TRUE.equals(thirdArgument) : (((Integer) flags & IResource.KEEP_HISTORY) != 0);
            Files.write(output, content.readAllBytes(), StandardOpenOption.TRUNCATE_EXISTING);
            return null;
        }

        ScopedWorkerToolRuntime runtime(PreparedWorkerTask task) throws Exception {
            return new ScopedWorkerToolRuntime(task, project, "code", "first-write-fixture",
                    editTool == null ? Map.of("write_file", writeTool)
                            : Map.of("write_file", writeTool, "edit_file", editTool), ignored -> { });
        }

        ToolExecutionResult edit(ScopedWorkerToolRuntime runtime, String content, boolean create) throws Exception {
            JsonObject arguments = new JsonObject();
            arguments.addProperty("path", "Code.md");
            arguments.addProperty("content", content);
            arguments.addProperty("create", create);
            return runtime.execute("edit_file", arguments, CancellationToken.none())
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
        }

        ToolExecutionResult write(ScopedWorkerToolRuntime runtime, String content) throws Exception {
            JsonObject arguments = new JsonObject();
            arguments.addProperty("path", "Code.md");
            arguments.addProperty("content", content);
            arguments.addProperty("overwrite", true);
            return runtime.execute("write_file", arguments, CancellationToken.none())
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static JsonArray array(String... values) {
        JsonArray result = new JsonArray();
        for (String value : values) result.add(value);
        return result;
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        if (type == char.class) return '\0';
        return 0;
    }
}

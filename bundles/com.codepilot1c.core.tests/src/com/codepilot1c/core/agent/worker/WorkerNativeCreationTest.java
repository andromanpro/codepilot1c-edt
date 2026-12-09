// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.metadata.CreateMetadataTool;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class WorkerNativeCreationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void nativeArtifactCreationReleasesOnlyTheObservedFirstCreationScope() throws Exception {
        Fixture fixture = new Fixture();
        var runtime = fixture.runtime();
        fixture.base.action = arguments -> {
            try { Files.writeString(fixture.generated, "created by native model"); }
            catch (Exception failure) { return CompletableFuture.failedFuture(failure); }
            return CompletableFuture.completedFuture(ToolResult.success("Native creation complete"));
        };
        var result = runtime.execute("create_metadata", fixture.creation(), CancellationToken.none()).toCompletableFuture().get();
        assertFalse(result.error());
        assertFalse(fixture.base.lastContext.initialFileCreation().requiresCreation(fixture.generated));
    }

    @Test public void aFilePresentBeforeTheNativeCallKeepsItsCollisionProtection() throws Exception {
        Fixture fixture = new Fixture();
        var runtime = fixture.runtime();
        Files.writeString(fixture.generated, "another writer");
        fixture.base.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("No new file created"));
        assertFalse(runtime.execute("create_metadata", fixture.creation(), CancellationToken.none()).toCompletableFuture().get().error());
        assertTrue(fixture.base.lastContext.initialFileCreation().requiresCreation(fixture.generated));
        assertEquals("another writer", Files.readString(fixture.generated));
    }

    @Test public void failedNativeCallsCannotAdoptFilesEvenIfTheyAppear() throws Exception {
        Fixture fixture = new Fixture();
        var runtime = fixture.runtime();
        fixture.base.action = arguments -> {
            try { Files.writeString(fixture.generated, "partial or external"); }
            catch (Exception failure) { return CompletableFuture.failedFuture(failure); }
            return CompletableFuture.completedFuture(ToolResult.failure("Native operation failed"));
        };
        assertTrue(runtime.execute("create_metadata", fixture.creation(), CancellationToken.none()).toCompletableFuture().get().error());
        assertTrue(fixture.base.lastContext.initialFileCreation().requiresCreation(fixture.generated));
    }

    @Test public void sourceCreationRequiresAnExplicitOwnedOutputMap() throws Exception {
        Fixture fixture = new Fixture();
        fixture.specification.getAsJsonObject("assignment").remove("metadata_outputs");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.specification));
    }

    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture base = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final Path generated = base.root.resolve("src/Generated.bsl");
        final JsonObject specification = base.spec("native-creation");
        final IProject project;

        Fixture() throws Exception {
            specification.add("allowed_tools", array("create_metadata", "ask_architect"));
            JsonObject assignment = specification.getAsJsonObject("assignment");
            assignment.add("write_files", array("src/Module.bsl", "src/Generated.bsl"));
            assignment.add("metadata_objects", array("DataProcessor.Allowed"));
            JsonObject outputs = new JsonObject();
            outputs.add("DataProcessor.Allowed", array("src/Generated.bsl"));
            assignment.add("metadata_outputs", outputs);
            CreateMetadataTool actual = new CreateMetadataTool();
            base.available = Map.of("create_metadata", base.tool("create_metadata", actual.getParameterSchema()));
            project = (IProject) Proxy.newProxyInstance(IProject.class.getClassLoader(), new Class<?>[] {IProject.class},
                    (proxy, method, arguments) -> {
                        if (!"getFile".equals(method.getName())) return method.invoke(base.project, arguments);
                        Path file = base.root.resolve(arguments[0].toString());
                        return Proxy.newProxyInstance(IFile.class.getClassLoader(), new Class<?>[] {IFile.class},
                                (entry, operation, values) -> switch (operation.getName()) {
                                    case "exists" -> Files.exists(file);
                                    case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(file.toString());
                                    default -> null;
                                });
                    });
        }

        ScopedWorkerToolRuntime runtime() throws Exception {
            return new ScopedWorkerToolRuntime(new PreparedWorkerTask(specification), project, "code", "fixture", base.available, ignored -> { });
        }

        JsonObject creation() {
            JsonObject request = new JsonObject();
            request.addProperty("project", "LogicalProject");
            request.addProperty("kind", "DataProcessor");
            request.addProperty("name", "Allowed");
            request.addProperty("validation_token", "fixture");
            return request;
        }
    }

    private static JsonArray array(String... values) {
        JsonArray result = new JsonArray();
        for (String value : values) result.add(value);
        return result;
    }
}

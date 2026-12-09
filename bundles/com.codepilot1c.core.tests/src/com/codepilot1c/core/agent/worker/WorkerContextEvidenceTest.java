/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class WorkerContextEvidenceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void justifiedBspNonApplicabilityAndLegacyAssignmentsRemainSupported() throws Exception {
        Fixture fixture = new Fixture();
        JsonObject assignment = fixture.spec.getAsJsonObject("assignment");
        assignment.remove("parent_project");
        assignment.getAsJsonArray("context_sources").remove(1);
        JsonObject bsp = object("status", "not_applicable");
        bsp.add("source_ids", array());
        bsp.addProperty("reason", "The assigned local arithmetic change has no BSP calls");
        assignment.getAsJsonObject("context_evidence").add("bsp", bsp);
        assertNull(new PreparedWorkerTask(fixture.spec).parent());
        assertTrue(new PreparedWorkerTask(fixture.base.spec("legacy")).contextIsCurrent());
        assignment.addProperty("schema_version", 1);
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
    }

    @Test public void versionTwoRequiresReferencedEvidenceAndMatchingReadOnlyFiles() throws Exception {
        Fixture fixture = new Fixture();
        assertTrue(new PreparedWorkerTask(fixture.spec).contextIsCurrent());
        JsonObject invalid = fixture.spec.deepCopy();
        invalid.getAsJsonObject("assignment").getAsJsonObject("context_evidence").remove("platform");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(invalid));
        for (String category : List.of("configuration", "platform", "rules")) {
            JsonObject copy = fixture.spec.deepCopy();
            copy.getAsJsonObject("assignment").getAsJsonObject("context_evidence")
                    .getAsJsonObject(category).add("source_ids", array("unknown"));
            assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(copy));
        }
        JsonObject writable = fixture.spec.deepCopy();
        writable.getAsJsonObject("assignment").add("write_files", array("context.txt"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(writable));
        JsonObject unexplained = fixture.spec.deepCopy();
        JsonObject bsp = unexplained.getAsJsonObject("assignment").getAsJsonObject("context_evidence").getAsJsonObject("bsp");
        bsp.addProperty("status", "not_applicable");
        bsp.add("source_ids", array());
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(unexplained));
        Files.writeString(fixture.contextFile, "changed version");
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
    }

    @Test public void unreadableContextRequestsArchitectClarificationBeforeDispatch() throws Exception {
        Assume.assumeTrue("Windows mandatory byte-range locking is required",
                System.getProperty("os.name", "").startsWith("Windows"));
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        try (var channel = java.nio.channels.FileChannel.open(fixture.contextFile,
                java.nio.file.StandardOpenOption.WRITE); var lock = channel.lock()) {
            assertEquals("WORKER_CONTEXT_CHANGED", runtime.execute("read_file", object("path", "src/Module.bsl"),
                    CancellationToken.none()).toCompletableFuture().get().code());
            assertEquals(0, fixture.base.dispatches.get());
        }
    }

    @Test public void contextSourceReplacedByDirectoryRequestsArchitectBeforeDispatch() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        Files.delete(fixture.contextFile);
        Files.createDirectory(fixture.contextFile);
        assertEquals("WORKER_CONTEXT_CHANGED", runtime.execute("read_file", object("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.base.dispatches.get());
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
    }

    @Test public void writableHardLinksCannotAliasLocalOrParentContextSources() throws Exception {
        for (boolean parentSource : List.of(false, true)) {
            Fixture fixture = new Fixture();
            Path protectedFile = parentSource ? fixture.parentModule : fixture.contextFile;
            String original = Files.readString(protectedFile);
            replaceWithLink(fixture.base.module, protectedFile, false);
            assertTrue(Files.isSameFile(fixture.base.module, protectedFile));
            assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
            assertEquals(original, Files.readString(protectedFile));
        }
    }

    @Test public void writableFileReplacedWithAContextHardLinkIsDeniedBeforeDispatch() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        String original = Files.readString(fixture.contextFile);
        replaceWithLink(fixture.base.module, fixture.contextFile, false);
        assertEquals("WORKER_SCOPE_DENIED", runtime.execute("edit_file", object("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.base.dispatches.get());
        assertEquals(original, Files.readString(fixture.contextFile));
    }

    @Test public void snapshottedReadOnlyInputsAreProtectedWithoutContextEvidence() throws Exception {
        EmbeddedWorkerBackendTest.Fixture fixture = new EmbeddedWorkerBackendTest.Fixture(temporary);
        JsonObject spec = fixture.spec("legacy-input-alias");
        spec.add("input_files", array("src/Module.bsl", "src/Hidden.bsl"));
        Path protectedFile = fixture.root.resolve("src/Hidden.bsl");
        replaceWithLink(fixture.module, protectedFile, false);
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(spec));
        assertEquals("hidden", Files.readString(protectedFile));
    }

    @Test public void inProjectWritableSymbolicLinksAreDeniedBeforeAdmissionAndDispatch() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        String original = Files.readString(fixture.contextFile);
        replaceWithLink(fixture.base.module, fixture.contextFile, true);
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
        assertEquals("WORKER_SCOPE_DENIED", runtime.execute("edit_file", object("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().code());
        assertEquals(0, fixture.base.dispatches.get());
        assertEquals(original, Files.readString(fixture.contextFile));
    }

    @Test public void linkedAncestorsCannotRedirectAssignedNewFiles() throws Exception {
        Fixture fixture = new Fixture();
        Path actual = Files.createDirectory(fixture.base.root.resolve("actual"));
        Path alias = fixture.base.root.resolve("alias");
        createLink(alias, actual, true);
        fixture.spec.getAsJsonObject("assignment").add("write_files", array("alias/new.txt"));
        assertThrows(IllegalArgumentException.class, () -> new PreparedWorkerTask(fixture.spec));
        assertFalse(Files.exists(actual.resolve("new.txt")));
    }

    @Test public void distinctWritablePathsPreserveAssignedSnapshotsAndNativeIdentity() throws Exception {
        Fixture fixture = new Fixture();
        Path newFile = fixture.base.root.resolve("new-folder/new.txt");
        fixture.spec.getAsJsonObject("assignment").add("write_files", array("src/Module.bsl", "new-folder/new.txt"));
        JsonObject before = WorkerContextEvidence.parse(fixture.spec).snapshot(true);
        PreparedWorkerTask task = new PreparedWorkerTask(fixture.spec);
        assertEquals(fixture.base.module, task.file("src/Module.bsl", true));
        assertEquals(newFile, task.file("new-folder/new.txt", true));
        assertEquals(java.util.Set.of(fixture.base.module, newFile), task.writableFiles());
        assertEquals(fixture.spec.getAsJsonObject("assignment"), task.context());
        assertEquals(before, WorkerContextEvidence.parse(fixture.spec).snapshot(true));
        assertTrue(task.contextIsCurrent());
        assertFalse(Files.exists(newFile));
    }

    @Test public void readOnlyAliasesKeepTheirDeclaredSnapshotAndReadPath() throws Exception {
        Fixture fixture = new Fixture();
        Path alias = fixture.base.root.resolve("context-alias.txt");
        createLink(alias, fixture.contextFile, true);
        fixture.spec.add("input_files", array("src/Module.bsl", "context.txt", "context-alias.txt"));
        fixture.spec.getAsJsonObject("assignment").add("read_files",
                array("src/Module.bsl", "context.txt", "context-alias.txt"));
        PreparedWorkerTask task = new PreparedWorkerTask(fixture.spec);
        assertEquals(alias, task.file("context-alias.txt", false));
        assertEquals(fixture.spec.getAsJsonObject("assignment"), task.context());
        assertTrue(task.contextIsCurrent());
    }

    @Test public void normalMcpAdmissionRequiresEvidenceButExistingLegacyRetriesRemainIdempotent() throws Exception {
        Fixture fixture = new Fixture();
        WorkerBackend backend = (id, spec, event) -> run(CompletableFuture.completedFuture(terminal("COMPLETED")));
        try (WorkerService service = new WorkerService(temporary.newFolder().toPath(), fixture.base.root, backend)) {
            JsonObject legacy = fixture.base.spec("old-assignment");
            assertThrows(IllegalArgumentException.class, () -> service.submitPrepared(legacy));
            String old = service.submit(legacy).get("job_id").getAsString();
            waitFor(service, old, "COMPLETED");
            assertEquals(old, service.submitPrepared(legacy).get("job_id").getAsString());
            String current = service.submitPrepared(fixture.spec).get("job_id").getAsString();
            assertEquals("COMPLETED", waitFor(service, current, "COMPLETED").get("status").getAsString());
        }
    }

    @Test public void parentModuleReadsHaveIndependentWorkspaceIdentityAndNoWritePermission() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        JsonObject method = object("projectName", "ParentERP");
        method.addProperty("filePath", "CommonModules/BSP/Module.bsl");
        method.addProperty("name", "PublicApi");
        assertFalse(runtime.execute("bsl_get_method_body", method, CancellationToken.none())
                .toCompletableFuture().get().error());
        assertEquals("CommonModules/BSP/Module.bsl", fixture.base.lastArguments.get("filePath"));
        assertEquals(fixture.parent.toString(), fixture.base.lastContext.projectPath());
        assertEquals(AgentCapability.READ_ONLY, fixture.base.lastContext.delegationCeiling());
        assertFalse(runtime.execute("read_file", object("path", "ParentERP/src/CommonModules/BSP/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().error());
        for (String tool : List.of("read_file", "edit_file")) {
            String path = "read_file".equals(tool) ? "ParentERP/src/Hidden.bsl" : "ParentERP/src/CommonModules/BSP/Module.bsl";
            assertTrue(runtime.execute(tool, object("path", path), CancellationToken.none())
                    .toCompletableFuture().get().error());
        }
        method.addProperty("projectName", "UnassignedERP");
        assertTrue(runtime.execute("bsl_get_method_body", method, CancellationToken.none()).toCompletableFuture().get().error());
        assertEquals(2, fixture.base.dispatches.get());
    }

    @Test public void changedSourceStopsDependentToolsButArchitectQuestionStillReturnsControl() throws Exception {
        Fixture fixture = new Fixture();
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        Files.writeString(fixture.parentModule, "A changed BSP signature");
        assertEquals("WORKER_CONTEXT_CHANGED", runtime.execute("edit_file", object("path", "src/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get().code());
        fixture.parentOpen.set(false);
        assertTrue(runtime.execute("ask_architect", question(), CancellationToken.none())
                .toCompletableFuture().get().returnsControl());
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void parentBindingIsRequiredAndRecheckedBeforeDispatch() throws Exception {
        Fixture fixture = new Fixture();
        assertThrows(IllegalArgumentException.class, () -> new ScopedWorkerToolRuntime(
                new PreparedWorkerTask(fixture.spec), fixture.base.project, "code", "job", fixture.base.available,
                ignored -> { }, () -> fixture.base.project));
        ScopedWorkerToolRuntime runtime = fixture.runtime();
        fixture.parentOpen.set(false);
        var rejected = runtime.execute("read_file", object("path", "ParentERP/src/CommonModules/BSP/Module.bsl"),
                CancellationToken.none()).toCompletableFuture().get();
        assertTrue(rejected.error());
        assertEquals("WORKER_CONTEXT_CHANGED", rejected.code());
        assertTrue(rejected.message().contains("Assigned parent project was closed"));
        assertEquals(0, fixture.base.dispatches.get());
    }

    @Test public void queuedContextChangePreventsTheSecondBackendFromStarting() throws Exception {
        Fixture fixture = new Fixture();
        CompletableFuture<JsonObject> firstResult = new CompletableFuture<>();
        AtomicInteger starts = new AtomicInteger();
        WorkerBackend backend = (id, spec, checkpoint) -> {
            starts.incrementAndGet();
            return run(firstResult);
        };
        try (WorkerService service = new WorkerService(temporary.newFolder().toPath(), fixture.base.root, backend)) {
            String first = service.submit(fixture.base.spec("blocking")).get("job_id").getAsString();
            waitFor(service, first, "RUNNING");
            String second = service.submit(fixture.spec).get("job_id").getAsString();
            Files.writeString(fixture.parentModule, "new parent context while queued");
            firstResult.complete(terminal("COMPLETED"));
            JsonObject failed = waitFor(service, second, "FAILED");
            assertEquals("context_changed_before_start", failed.getAsJsonObject("result").get("error_code").getAsString());
            assertEquals(1, starts.get());
        }
    }

    @Test public void changedContextPreventsCompletionAndHistorySurvivesMissingSources() throws Exception {
        Fixture fixture = new Fixture();
        CompletableFuture<JsonObject> result = new CompletableFuture<>();
        Path store = temporary.newFolder().toPath();
        String id;
        try (WorkerService service = new WorkerService(store, fixture.base.root, (job, spec, event) -> run(result))) {
            id = service.submit(fixture.spec).get("job_id").getAsString();
            JsonObject running = waitFor(service, id, "RUNNING");
            assertEquals(2, running.getAsJsonObject("inputs_before").size());
            assertTrue(running.has("context_before"));
            Files.writeString(fixture.contextFile, "new context during execution");
            result.complete(terminal("COMPLETED"));
            JsonObject failed = waitFor(service, id, "FAILED");
            assertEquals("context_changed_during_execution", failed.getAsJsonObject("result").get("error_code").getAsString());
            assertTrue(failed.get("requires_state_verification").getAsBoolean());
            assertNotEquals(failed.get("context_before"), failed.get("context_after"));
        }
        Files.delete(fixture.contextFile);
        try (WorkerService recovered = new WorkerService(store, fixture.base.root,
                (job, spec, event) -> { throw new AssertionError("Historical job must remain stopped"); })) {
            assertEquals("FAILED", recovered.status(id, true).get("status").getAsString());
        }
    }

    @Test public void architectAnswerAndContinuationBindTheVersionedContext() throws Exception {
        Fixture fixture = new Fixture();
        AtomicInteger starts = new AtomicInteger();
        WorkerBackend backend = (id, spec, event) -> {
            JsonObject result = terminal(starts.getAndIncrement() == 0 ? "WAITING_ARCHITECT" : "COMPLETED");
            if ("WAITING_ARCHITECT".equals(result.get("status").getAsString())) {
                JsonObject question = question();
                question.addProperty("question_id", UUID.randomUUID().toString());
                result.add("question", question);
            }
            return run(CompletableFuture.completedFuture(result));
        };
        try (WorkerService service = new WorkerService(temporary.newFolder().toPath(), fixture.base.root, backend)) {
            String id = service.submit(fixture.spec).get("job_id").getAsString();
            JsonObject waiting = waitFor(service, id, "WAITING_ARCHITECT");
            JsonObject reply = object("answer_id", "approved-context");
            reply.add("question_id", waiting.getAsJsonObject("question").get("question_id"));
            reply.add("specification_sha256", waiting.get("specification_sha256"));
            reply.addProperty("message", "Use the approved BSP signature");
            reply.addProperty("classification", "context_already_sufficient");
            reply.addProperty("elapsed_ms", 1);
            reply.add("verified_inputs", waiting.get("inputs_after"));
            assertThrows(IllegalArgumentException.class, () -> service.recordAnswer(id, reply));
            reply.add("verified_context", waiting.get("context_after"));
            service.recordAnswer(id, reply);
            JsonObject continuation = fixture.spec.deepCopy();
            continuation.addProperty("request_id", "continuation");
            continuation.addProperty("previous_job_id", id);
            continuation.addProperty("architect_answer_id", "approved-context");
            continuation.addProperty("attempt", 2);
            String old = Files.readString(fixture.parentModule);
            Files.writeString(fixture.parentModule, "unapproved parent change");
            assertEquals("WAITING_ARCHITECT", service.recordAnswer(id, reply).get("status").getAsString());
            assertThrows(IllegalArgumentException.class, () -> service.submit(continuation));
            Files.writeString(fixture.parentModule, old);
            String next = service.submitPrepared(continuation).get("job_id").getAsString();
            assertTrue(waitFor(service, next, "COMPLETED").has("context_after"));
            assertEquals(2, starts.get());
        }
    }

    private final class Fixture {
        final EmbeddedWorkerBackendTest.Fixture base = new EmbeddedWorkerBackendTest.Fixture(temporary);
        final Path contextFile = base.root.resolve("context.txt");
        final Path parent = temporary.newFolder().toPath().toRealPath();
        final Path parentModule = parent.resolve("src/CommonModules/BSP/Module.bsl");
        final AtomicBoolean parentOpen = new AtomicBoolean(true);
        final IProject parentProject;
        final JsonObject spec = base.spec("context-v2");

        Fixture() throws Exception {
            Files.writeString(contextFile, "Synthetic configuration1; platform8.3.27.2342; keep public interfaces");
            Files.createDirectories(parentModule.getParent());
            Files.writeString(parentModule, "Function PublicApi() Export\nEndFunction");
            parentProject = (IProject) Proxy.newProxyInstance(IProject.class.getClassLoader(), new Class<?>[] {IProject.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "exists" -> true;
                        case "isOpen" -> parentOpen.get();
                        case "getName" -> "ParentERP";
                        case "getLocation" -> org.eclipse.core.runtime.Path.fromOSString(parent.toString());
                        case "getFile" -> Proxy.newProxyInstance(IFile.class.getClassLoader(), new Class<?>[] {IFile.class},
                                (file, operation, values) -> "getLocation".equals(operation.getName())
                                        ? org.eclipse.core.runtime.Path.fromOSString(parent.resolve(arguments[0].toString()).toString()) : null);
                        default -> null;
                    });
            base.action = arguments -> CompletableFuture.completedFuture(ToolResult.success("Synthetic read"));
            base.available = Map.of("read_file", base.tool("read_file", "{\"type\":\"object\"}"),
                    "edit_file", base.tool("edit_file", "{\"type\":\"object\"}"),
                    "bsl_get_method_body", base.tool("bsl_get_method_body", "{\"type\":\"object\"}"));
            spec.add("allowed_tools", array("read_file", "edit_file", "bsl_get_method_body", "ask_architect"));
            spec.add("input_files", array("src/Module.bsl", "context.txt"));
            JsonObject assignment = spec.getAsJsonObject("assignment");
            assignment.addProperty("schema_version", 2);
            assignment.addProperty("context_revision", "requirements1-context1");
            assignment.add("read_files", array("src/Module.bsl", "context.txt"));
            JsonObject parentRead = object("project_path", parent.toString());
            parentRead.add("read_files", array("src/CommonModules/BSP/Module.bsl"));
            assignment.add("parent_project", parentRead);
            JsonArray sources = new JsonArray();
            sources.add(source("environment", "task", "context.txt", contextFile));
            sources.add(source("bsp-api", "parent", "src/CommonModules/BSP/Module.bsl", parentModule));
            assignment.add("context_sources", sources);
            JsonObject evidence = new JsonObject();
            for (String category : List.of("configuration", "platform", "rules", "bsp")) {
                JsonObject item = object("status", "applicable");
                item.add("source_ids", array("bsp".equals(category) ? "bsp-api" : "environment"));
                evidence.add(category, item);
            }
            assignment.add("context_evidence", evidence);
        }

        ScopedWorkerToolRuntime runtime() throws Exception {
            return new ScopedWorkerToolRuntime(new PreparedWorkerTask(spec), base.project, "code", "job",
                    base.available, ignored -> { }, () -> parentProject);
        }
    }

    private static JsonObject source(String id, String project, String path, Path file) throws Exception {
        JsonObject value = object("id", id);
        value.addProperty("project", project);
        value.addProperty("path", path);
        value.addProperty("version", "synthetic1");
        value.addProperty("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
        return value;
    }

    private static void replaceWithLink(Path link, Path target, boolean symbolic) throws Exception {
        Files.delete(link);
        createLink(link, target, symbolic);
    }

    private static void createLink(Path link, Path target, boolean symbolic) throws Exception {
        try {
            if (symbolic) Files.createSymbolicLink(link, target);
            else Files.createLink(link, target);
        } catch (UnsupportedOperationException | FileSystemException | SecurityException unavailable) {
            Assume.assumeNoException(symbolic
                    ? "Symbolic links require filesystem support and Windows link privileges"
                    : "Hard links require same-volume filesystem support", unavailable);
        }
    }

    private static WorkerBackend.Run run(CompletableFuture<JsonObject> result) {
        return new WorkerBackend.Run() {
            @Override public CompletableFuture<JsonObject> result() { return result; }
            @Override public void cancel() { result.complete(terminal("CANCELLED")); }
        };
    }

    private static JsonObject waitFor(WorkerService service, String id, String state) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        JsonObject value;
        do {
            value = service.status(id, true);
            if (state.equals(value.get("status").getAsString())) return value;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected " + state + ", observed " + value);
    }

    private static JsonObject question() {
        JsonObject value = object("reason", "contradictory_sources");
        for (String key : List.of("question", "evidence", "impact", "options", "partial_work")) {
            value.addProperty(key, "Concrete " + key);
        }
        return value;
    }

    private static JsonObject terminal(String status) {
        return object("status", status);
    }
    private static JsonObject object(String key, String value) {
        JsonObject result = new JsonObject();
        result.addProperty(key, value);
        return result;
    }
    private static JsonArray array(String... entries) {
        JsonArray result = new JsonArray();
        for (String entry : entries) result.add(entry);
        return result;
    }
}

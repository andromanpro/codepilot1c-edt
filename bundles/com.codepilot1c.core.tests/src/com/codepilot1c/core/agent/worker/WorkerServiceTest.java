/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class WorkerServiceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void omittedExecutionModePreservesTheLegacySpecificationHash() throws Exception {
        Fixture fixture = fixture();
        JsonObject spec = fixture.spec("legacy-mode-hash");
        String canonical = new com.google.gson.Gson().toJson(new java.util.TreeMap<>(spec.asMap()));
        String expected = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        try (WorkerService service = fixture.service()) {
            JsonObject submitted = service.submit(spec);
            assertEquals(expected, submitted.get("specification_sha256").getAsString());
            assertFalse(spec.has("execution_mode"));
        }
    }

    @Test public void explicitSupportedExecutionModesRemainParentChoices() throws Exception {
        for (String mode : List.of("embedded", "external")) {
            Fixture fixture = fixture();
            JsonObject spec = fixture.spec("explicit-" + mode);
            spec.addProperty("execution_mode", mode);
            try (WorkerService service = fixture.service()) {
                JsonObject submitted = service.submit(spec);
                assertNotNull(submitted.get("job_id"));
                assertEquals(submitted.get("job_id"), service.submit(spec).get("job_id"));
            }
        }
    }

    @Test public void invalidExecutionModesAreRejectedBeforeJobCreation() throws Exception {
        for (com.google.gson.JsonElement mode : List.of(com.google.gson.JsonNull.INSTANCE,
                new com.google.gson.JsonPrimitive(true), new com.google.gson.JsonPrimitive(1),
                new com.google.gson.JsonPrimitive(""), new com.google.gson.JsonPrimitive("shell"))) {
            Fixture fixture = fixture();
            JsonObject spec = fixture.spec("invalid-mode");
            spec.add("execution_mode", mode);
            try (WorkerService service = fixture.service()) {
                assertThrows(IllegalArgumentException.class, () -> service.submit(spec));
                assertTrue(service.list().isEmpty());
                assertTrue(fixture.backend.runs.isEmpty());
            }
        }
    }

    @Test public void idleCheckpointSavesOnceAndClosesAdmissionBeforeTheSave() throws Exception {
        Fixture fixture = fixture();
        AtomicInteger saves = new AtomicInteger();
        try (WorkerService service = fixture.service()) {
            JsonObject result = service.checkpoint(() -> {
                assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("during-save")));
                saves.incrementAndGet();
            });
            assertTrue(result.get("saved").getAsBoolean());
            assertTrue(result.get("full_save").getAsBoolean());
            assertTrue(result.get("admission_closed").getAsBoolean());
            assertEquals(1, saves.get());
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("after-save")));
        }
    }

    @Test public void activeCheckpointRejectsBeforeTheSaveCallback() throws Exception {
        Fixture fixture = fixture();
        AtomicInteger saves = new AtomicInteger();
        try (WorkerService service = fixture.service()) {
            service.submit(fixture.spec("running"));
            service.submit(fixture.spec("queued"));
            assertThrows(IllegalStateException.class, () -> service.checkpoint(saves::incrementAndGet));
            assertEquals(0, saves.get());
        }
    }

    @Test public void failedCheckpointKeepsAdmissionClosedAndAllowsSaveRetry() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            assertThrows(IllegalStateException.class, () -> service.checkpoint(() -> {
                throw new IllegalStateException("fake save failed");
            }));
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("after-failure")));
            assertTrue(service.checkpoint(() -> { }).get("saved").getAsBoolean());
        }
    }

    @Test public void terminalCheckpointPreservesEvidenceAndIdempotentJobLookup() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            JsonObject spec = fixture.spec("completed");
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            JsonObject before = service.status(id, true);
            service.checkpoint(() -> { });
            assertEquals(before, service.status(id, true));
            assertEquals(id, service.submit(spec).get("job_id").getAsString());
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("new")));
        }
    }

    @Test public void completesAndRecoversResultWithStableIdentity() throws Exception {
        Fixture fixture = fixture();
        String id;
        try (WorkerService service = fixture.service()) {
            JsonObject spec = fixture.spec("one");
            id = service.submit(spec).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            assertEquals(id, service.submit(spec).get("job_id").getAsString());
            assertFalse(service.status(id, false).has("specification"));
            assertFalse(service.status(id, false).has("result"));
            assertTrue(service.status(id, true).has("result"));
            assertEquals(service.status(id, true).get("inputs_before"), service.status(id, true).get("inputs_after"));
        }
        try (WorkerService reopened = fixture.service()) {
            assertEquals("COMPLETED", reopened.status(id, true).get("status").getAsString());
            assertFalse(reopened.status(id, false).get("worker_requires_verification").getAsBoolean());
        }
    }

    @Test public void nativeAssignmentCannotBeAcceptedWithoutItsPrimaryTestEvidence() throws Exception {
        Fixture fixture = fixture();
        JsonObject spec = fixture.spec("missing-native-evidence");
        spec.addProperty("profile", "qa");
        JsonArray allowed = new JsonArray();
        List.of("read_file", "run_yaxunit_tests", "ask_architect").forEach(allowed::add);
        spec.add("allowed_tools", allowed);
        JsonObject assignment = new JsonObject();
        assignment.addProperty("schema_version", 1);
        for (String key : List.of("architecture", "configuration", "bsp", "rules", "acceptance_criteria")) {
            assignment.addProperty(key, "Synthetic native acceptance contract");
        }
        JsonArray files = new JsonArray();
        files.add("Module.bsl");
        assignment.add("read_files", files);
        assignment.add("write_files", new JsonArray());
        JsonArray cases = new JsonArray();
        cases.add("Suite.One");
        assignment.add("tests", cases);
        JsonObject delivery = new JsonObject();
        delivery.addProperty("target_binding", "b".repeat(64));
        delivery.addProperty("generation_id", "generation-one");
        delivery.addProperty("source_sha256", "a".repeat(64));
        assignment.add("expected_delivery", delivery);
        spec.add("assignment", assignment);
        try (WorkerService service = fixture.service()) {
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "accepted");
            audit.addProperty("artifact_sha256", "0".repeat(64));
            audit.addProperty("elapsed_ms", 0);
            assertThrows(java.io.IOException.class, () -> service.recordAudit(id, audit));
            assertEquals("not_reviewed", service.status(id, false).get("acceptance_status").getAsString());
        }
    }

    @Test public void rejectsConflictingIdAndForeignProject() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            JsonObject spec = fixture.spec("same");
            service.submit(spec);
            spec.addProperty("task", "another task");
            assertThrows(IllegalArgumentException.class, () -> service.submit(spec));
            JsonObject foreign = fixture.spec("foreign");
            foreign.addProperty("project_path", temporary.newFolder("outside").toString());
            assertThrows(IllegalArgumentException.class, () -> service.submit(foreign));
        }
    }

    @Test public void serializesAndRejectsChangedInputsBeforeNextRun() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            service.submit(fixture.spec("first"));
            String second = service.submit(fixture.spec("second")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            Files.writeString(fixture.project.resolve("Module.bsl"), "changed");
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "FAILED".equals(service.status(second, false).get("status").getAsString()));
            assertEquals(1, fixture.backend.runs.size());
            assertEquals("inputs_changed_before_start", service.status(second, true).getAsJsonObject("result").get("error_code").getAsString());
        }
    }

    @Test public void queuedCancellationDoesNotExecuteBackend() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            service.submit(fixture.spec("first"));
            String id = service.submit(fixture.spec("second")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            assertEquals("CANCELLED", service.cancel(id).get("status").getAsString());
            fixture.backend.runs.get(0).complete("COMPLETED");
            Thread.sleep(20);
            assertEquals(1, fixture.backend.runs.size());
        }
    }

    @Test public void runningCancellationRequiresVerificationAndRetainsResult() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("first")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            service.cancel(id);
            await(() -> "CANCELLED".equals(service.status(id, false).get("status").getAsString()));
            assertTrue(fixture.backend.runs.get(0).cancelled);
            assertTrue(service.status(id, true).get("requires_state_verification").getAsBoolean());
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("second")));
            AtomicInteger saves = new AtomicInteger();
            assertThrows(IllegalStateException.class, () -> service.checkpoint(saves::incrementAndGet));
            assertEquals(0, saves.get());
        }
    }

    @Test public void timeoutCancelsBackendAndMarksUnknownState() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            JsonObject spec = fixture.spec("slow");
            spec.addProperty("timeout_ms", 100);
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> "TIMED_OUT".equals(service.status(id, false).get("status").getAsString()));
            assertTrue(fixture.backend.runs.get(0).cancelled);
            assertTrue(service.status(id, true).get("timeout_exceeded").getAsBoolean());
        }
    }

    @Test public void restartRetainsInterruptedJobAndPreventsReplay() throws Exception {
        Fixture fixture = fixture();
        WorkerService service = fixture.service();
        String id = service.submit(fixture.spec("in-flight")).get("job_id").getAsString();
        await(() -> fixture.backend.runs.size() == 1);
        service.close();
        try (WorkerService reopened = fixture.service()) {
            assertEquals("INTERRUPTED", reopened.status(id, true).get("status").getAsString());
            assertThrows(IllegalStateException.class, () -> reopened.submit(fixture.spec("new")));
            assertEquals(id, reopened.submit(fixture.spec("in-flight")).get("job_id").getAsString());
        }
    }

    @Test public void closeRetainsOwnershipThroughLateBackendSettlementAndToolCleanup() throws Exception {
        Fixture fixture = fixture();
        CompletableFuture<JsonObject> late = new CompletableFuture<>();
        AtomicInteger cancelled = new AtomicInteger();
        WorkerBackend backend = (id, specification, checkpoint) -> new WorkerBackend.Run() {
            @Override public CompletableFuture<JsonObject> result() { return late; }
            @Override public void cancel() { cancelled.incrementAndGet(); }
        };
        String id;
        try (WorkerService service = new WorkerService(fixture.store, fixture.root, backend);
                WorkerToolOperations.Lease lease = WorkerToolOperations.begin(fixture.project)) {
            id = service.submit(fixture.spec("late-shutdown")).get("job_id").getAsString();
            await(() -> "RUNNING".equals(service.status(id, false).get("status").getAsString()));
            service.close();
            await(() -> cancelled.get() > 0);
            assertThrows(java.nio.channels.OverlappingFileLockException.class, () -> {
                try (WorkerService reopened = fixture.service()) { }
            });
            JsonObject result = new JsonObject();
            result.addProperty("status", "COMPLETED");
            result.addProperty("response", "late backend output");
            late.complete(result);
            assertThrows(java.nio.channels.OverlappingFileLockException.class, () -> {
                try (WorkerService reopened = fixture.service()) { }
            });
        } finally {
            late.cancel(false);
        }
        await(() -> {
            try (WorkerService reopened = fixture.service()) {
                JsonObject receipt = reopened.status(id, true);
                assertEquals("INTERRUPTED", receipt.get("status").getAsString());
                assertTrue(receipt.get("requires_state_verification").getAsBoolean());
                assertEquals("late backend output",
                        receipt.getAsJsonObject("backend_settlement").get("response").getAsString());
                return true;
            } catch (java.nio.channels.OverlappingFileLockException pending) {
                return false;
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
    }

    @Test public void lateMetricsCannotChangeCompletedEvidenceAndAuditsAppend() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("audit")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            FakeRun run = fixture.backend.runs.get(0);
            run.complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            JsonObject before = service.status(id, true);
            JsonObject update = new JsonObject();
            update.add("metrics", new JsonObject());
            run.checkpoint.accept(update);
            assertEquals(before, service.status(id, true));
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "accepted");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 120);
            service.recordAudit(id, audit);
            service.recordAudit(id, audit);
            assertEquals(2, service.status(id, false).getAsJsonArray("audits").size());
        }
    }

    @Test public void cancelledExplorationCannotBeAccepted() throws Exception {
        assertNonCompletedAuditRejected("CANCELLED");
    }

    @Test public void failedExplorationCannotBeAccepted() throws Exception {
        assertNonCompletedAuditRejected("FAILED");
    }

    @Test public void timedOutExplorationCannotBeAccepted() throws Exception {
        assertNonCompletedAuditRejected("TIMED_OUT");
    }

    @Test public void interruptedExplorationCannotBeAccepted() throws Exception {
        assertNonCompletedAuditRejected("INTERRUPTED");
    }

    @Test public void waitingArchitectQuestionCannotBeAccepted() throws Exception {
        assertNonCompletedAuditRejected("WAITING_ARCHITECT");
    }

    @Test public void cancellingAnArchitectWaitRequiresVerificationOfStartedWork() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("cancel-question")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            JsonObject question = new JsonObject();
            question.addProperty("question_id", java.util.UUID.randomUUID().toString());
            question.addProperty("reason", "missing_information");
            for (String field : List.of("question", "evidence", "impact", "options", "partial_work")) {
                question.addProperty(field, "Synthetic clarification after started work.");
            }
            JsonObject result = new JsonObject();
            result.addProperty("status", "WAITING_ARCHITECT");
            result.add("question", question);
            fixture.backend.runs.get(0).result.complete(result);
            await(() -> "WAITING_ARCHITECT".equals(service.status(id, false).get("status").getAsString()));
            JsonObject cancelled = service.cancel(id);
            assertEquals("CANCELLED", cancelled.get("status").getAsString());
            assertTrue(cancelled.get("worker_requires_verification").getAsBoolean());
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("after-cancelled-question")));
        }
    }

    @Test public void completedExplorationCanBeAcceptedWithoutNativeEvidence() throws Exception {
        Fixture fixture = fixture();
        JsonObject spec = fixture.spec("completed-exploration-audit");
        assertFalse(WorkerTestEvidence.required(spec));
        try (WorkerService service = fixture.service()) {
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "accepted");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 0);
            JsonObject accepted = service.recordAudit(id, audit);
            assertEquals("COMPLETED", accepted.get("status").getAsString());
            assertEquals("accepted", accepted.get("acceptance_status").getAsString());
            assertEquals(1, accepted.getAsJsonArray("audits").size());
        }
    }

    @Test public void outOfBandChangeToReadOnlyInputRejectsCompletion() throws Exception {
        Fixture fixture = fixture();
        JsonObject specification = readAssignment(fixture, "readonly-input-drift");
        try (WorkerService service = fixture.service()) {
            String id = service.submit(specification).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            Files.writeString(fixture.project.resolve("Module.bsl"), "external change");
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> !"RUNNING".equals(service.status(id, false).get("status").getAsString()));
            JsonObject result = service.status(id, true);
            assertEquals("FAILED", result.get("status").getAsString());
            assertEquals("readonly_inputs_changed_during_execution",
                    result.getAsJsonObject("result").get("error_code").getAsString());
            assertTrue(result.get("requires_state_verification").getAsBoolean());
        }
    }

    private static JsonObject readAssignment(Fixture fixture, String request) {
        JsonObject specification = fixture.spec(request);
        specification.getAsJsonArray("allowed_tools").add("ask_architect");
        JsonObject assignment = new JsonObject();
        assignment.addProperty("schema_version", 1);
        for (String key : List.of("architecture", "configuration", "bsp", "rules", "acceptance_criteria")) {
            assignment.addProperty(key, "Read the designated fixture and report.");
        }
        assignment.add("read_files", specification.getAsJsonArray("input_files").deepCopy());
        assignment.add("write_files", new JsonArray());
        assignment.add("tests", new JsonArray());
        specification.add("assignment", assignment);
        return specification;
    }

    @Test public void discoveredSourceIsRecheckedAtCompletionAndAcceptance() throws Exception {
        for (boolean changeBeforeCompletion : new boolean[] {true, false}) {
            Fixture fixture = fixture();
            JsonObject specification = readAssignment(fixture, "discovered-source-drift");
            JsonArray projects = new JsonArray();
            projects.add("task");
            specification.getAsJsonObject("assignment").add("semantic_read_projects", projects);
            Path discovered = Files.createDirectories(fixture.project.resolve("src")).resolve("Discovered.bsl");
            Files.writeString(discovered, "initial");
            try (WorkerService service = fixture.service()) {
                String id = service.submit(specification).get("job_id").getAsString();
                await(() -> fixture.backend.runs.size() == 1);
                PreparedWorkerTask task = new PreparedWorkerTask(specification);
                task.semanticModule(fixture.project.toRealPath(), "src/Discovered.bsl");
                JsonObject verification = new JsonObject();
                verification.add("discovered_context", task.discoveredContext());
                JsonObject completed = new JsonObject();
                completed.addProperty("status", "COMPLETED");
                completed.add("verification", verification);
                if (changeBeforeCompletion) Files.writeString(discovered, "external change");
                fixture.backend.runs.get(0).result.complete(completed);
                await(() -> !"RUNNING".equals(service.status(id, false).get("status").getAsString()));
                if (changeBeforeCompletion) {
                    assertEquals("discovered_context_changed_during_execution",
                            service.status(id, true).getAsJsonObject("result").get("error_code").getAsString());
                } else {
                    Files.writeString(discovered, "external change");
                    assertThrows(IllegalStateException.class, () -> service.recordAudit(id, acceptedAudit()));
                }
                assertEquals("not_reviewed", service.status(id, false).get("acceptance_status").getAsString());
            }
        }
    }

    @Test public void completedJobWithStaleInputsCannotBeAccepted() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("stale-audit")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            Files.writeString(fixture.project.resolve("Module.bsl"), "external change");
            assertThrows(IllegalStateException.class, () -> service.recordAudit(id, acceptedAudit()));
            assertEquals("not_reviewed", service.status(id, false).get("acceptance_status").getAsString());
        }
    }

    @Test public void discoveredContextAndNewOutputCanBeVerifiedWithoutDelivery() throws Exception {
        Fixture fixture = fixture();
        JsonObject specification = readAssignment(fixture, "create-with-discovered-source");
        specification.addProperty("profile", "code");
        specification.getAsJsonArray("allowed_tools").add("write_file");
        JsonObject assignment = specification.getAsJsonObject("assignment");
        JsonArray projects = new JsonArray();
        projects.add("task");
        assignment.add("semantic_read_projects", projects);
        assignment.getAsJsonArray("write_files").add("src/Created.bsl");
        Path src = Files.createDirectories(fixture.project.resolve("src"));
        Files.writeString(src.resolve("Discovered.bsl"), "initial");
        try (WorkerService service = fixture.service()) {
            String id = service.submit(specification).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            var task = new PreparedWorkerTask(specification);
            task.semanticModule(fixture.project.toRealPath(), "src/Discovered.bsl");
            var evidence = new WorkerTestEvidence(task, "Fixture");
            Path output = Files.writeString(src.resolve("Created.bsl"), "created through this task");
            JsonObject verification = evidence.snapshot();
            verification.add("discovered_context", task.discoveredContext());
            JsonObject completed = new JsonObject();
            completed.addProperty("status", "COMPLETED");
            completed.add("verification", verification);
            fixture.backend.runs.get(0).result.complete(completed);
            await(() -> service.status(id, true).has("completed_at"));
            assertEquals("COMPLETED", service.status(id, true).get("status").getAsString());
            assertThrows(IllegalStateException.class, () -> service.draftReleaseNotes(id));
            Files.writeString(output, "changed after completion");
            assertThrows(IllegalStateException.class, () -> service.recordAudit(id, acceptedAudit()));
            Files.writeString(output, "created through this task");
            assertEquals("accepted", service.recordAudit(id, acceptedAudit()).get("acceptance_status").getAsString());
            var draft = service.draftReleaseNotes(id);
            assertEquals("draft", draft.get("status").getAsString());
            assertEquals("src/Created.bsl", draft.getAsJsonArray("confirmed_changed_files").get(0).getAsString());
            assertTrue(draft.getAsJsonArray("yaxunit_cases").isEmpty());
            assertFalse(draft.get("markdown").getAsString().contains("created through this task"));
        }
    }

    @Test public void completedJobCannotBeAcceptedWhileASecondBackendIsRunning() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("completed-job")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            String second = service.submit(fixture.spec("running-job")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 2);
            assertThrows(IllegalStateException.class, () -> service.recordAudit(id, acceptedAudit()));
            fixture.backend.runs.get(1).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(second, false).get("status").getAsString()));
            assertEquals("accepted", service.recordAudit(id, acceptedAudit()).get("acceptance_status").getAsString());
        }
    }

    private static JsonObject acceptedAudit() {
        JsonObject audit = new JsonObject();
        audit.addProperty("verdict", "accepted");
        audit.addProperty("artifact_sha256", "a".repeat(64));
        audit.addProperty("elapsed_ms", 0);
        return audit;
    }

    @Test public void auditElapsedRequiresAnExactNonnegativeNumberWithinLongRange() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("audit-elapsed")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            JsonObject audit = acceptedAudit();
            for (var invalid : List.of(
                    new com.google.gson.JsonPrimitive("1"), new com.google.gson.JsonPrimitive(1.5),
                    new com.google.gson.JsonPrimitive(-1),
                    new com.google.gson.JsonPrimitive(new java.math.BigInteger("9223372036854775808")))) {
                audit.add("elapsed_ms", invalid);
                assertThrows(IllegalArgumentException.class, () -> service.recordAudit(id, audit));
            }
            audit.addProperty("elapsed_ms", 1.0);
            assertEquals("accepted", service.recordAudit(id, audit).get("acceptance_status").getAsString());
        }
    }

    @Test public void failedTerminalPersistenceQuarantinesTheCandidate() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("failed-terminal-write")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            Path receipt = fixture.store.resolve(id + ".json");
            byte[] original = Files.readAllBytes(receipt);
            Files.delete(receipt);
            Files.createDirectory(receipt);
            JsonObject result;
            try {
                fixture.backend.runs.get(0).complete("COMPLETED");
                await(() -> !"RUNNING".equals(service.status(id, false).get("status").getAsString()));
                result = service.status(id, false);
                assertFalse(result.get("result_persisted").getAsBoolean());
                assertTrue(result.get("worker_requires_verification").getAsBoolean());
            } finally {
                Files.delete(receipt);
                Files.write(receipt, original);
            }
            JsonObject audit = acceptedAudit();
            audit.addProperty("state_verified", true);
            assertThrows(IllegalStateException.class, () -> service.recordAudit(id, audit));
            assertEquals("not_reviewed", service.status(id, false).get("acceptance_status").getAsString());
        }
    }

    private void assertNonCompletedAuditRejected(String state) throws Exception {
        Fixture fixture = fixture();
        JsonObject spec = fixture.spec("non-completed-audit-" + state);
        assertFalse(WorkerTestEvidence.required(spec));
        try (WorkerService service = fixture.service()) {
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            FakeRun run = fixture.backend.runs.get(0);
            if ("WAITING_ARCHITECT".equals(state)) {
                JsonObject question = new JsonObject();
                question.addProperty("question_id", java.util.UUID.randomUUID().toString());
                question.addProperty("reason", "missing_information");
                for (String field : List.of("question", "evidence", "impact", "options", "partial_work")) {
                    question.addProperty(field, "Synthetic source clarification.");
                }
                JsonObject result = new JsonObject();
                result.addProperty("status", state);
                result.add("question", question);
                run.result.complete(result);
            } else {
                run.complete(state);
            }
            await(() -> state.equals(service.status(id, false).get("status").getAsString()));
            JsonObject before = service.status(id, true);
            Path stored = fixture.store.resolve(id + ".json");
            String storedBefore = Files.readString(stored);
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "accepted");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 0);
            assertThrows(IllegalStateException.class, () -> service.recordAudit(id, audit));
            assertEquals(before, service.status(id, true));
            assertEquals(storedBefore, Files.readString(stored));
            assertFalse(service.status(id, true).has("audits"));
            audit.addProperty("verdict", "rejected");
            audit.addProperty("state_verified", true);
            JsonObject rejected = service.recordAudit(id, audit);
            assertEquals(state, rejected.get("status").getAsString());
            assertEquals("rejected", rejected.get("acceptance_status").getAsString());
            assertFalse(rejected.get("worker_requires_verification").getAsBoolean());
            assertTrue(rejected.getAsJsonArray("audits").get(0).getAsJsonObject().get("state_verified").getAsBoolean());
        }
    }

    @Test public void explicitStateVerificationRecoversTheQueueAndPersists() throws Exception {
        Fixture fixture = fixture();
        String id;
        try (WorkerService service = fixture.service()) {
            id = service.submit(fixture.spec("cancel-before-audit")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            service.cancel(id);
            await(() -> "CANCELLED".equals(service.status(id, false).get("status").getAsString()));
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "changes_required");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 100);
            service.recordAudit(id, audit);
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("still-blocked")));
            audit.addProperty("state_verified", true);
            service.recordAudit(id, audit);
            assertFalse(service.status(id, false).get("worker_requires_verification").getAsBoolean());
        }
        try (WorkerService reopened = fixture.service()) {
            assertFalse(reopened.status(id, false).get("requires_state_verification").getAsBoolean());
            reopened.submit(fixture.spec("after-verified-recovery"));
            await(() -> fixture.backend.runs.size() == 2);
            fixture.backend.runs.get(1).complete("COMPLETED");
        }
    }

    @Test public void statusShowsQueueDeliveryAndFinalStateWithoutChangingMetrics() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            JsonObject submitted = service.submit(fixture.spec("delivery-progress"));
            String id = submitted.get("job_id").getAsString();
            assertEquals("queued", submitted.getAsJsonObject("progress").get("phase").getAsString());
            await(() -> fixture.backend.runs.size() == 1);
            FakeRun run = fixture.backend.runs.get(0);
            run.activity = new WorkerBackend.Activity(WorkerBackend.Phase.RUNNING_TOOL, List.of("edt_diagnostics"));
            await(() -> "delivering".equals(service.status(id, false)
                    .getAsJsonObject("progress").get("phase").getAsString()));
            JsonObject live = service.status(id, false).getAsJsonObject("progress");
            assertEquals("edt_diagnostics", live.getAsJsonArray("active_tools").get(0).getAsString());
            assertFalse(service.status(id, false).has("metrics"));
            run.complete("COMPLETED");
            await(() -> "finished".equals(service.status(id, false)
                    .getAsJsonObject("progress").get("phase").getAsString()));
            assertTrue(service.status(id, false).getAsJsonObject("progress").getAsJsonArray("active_tools").isEmpty());
        }
    }

    @Test public void statusPublishesTheFrozenTerminalMetrics() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("metrics")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            JsonObject metrics = new JsonObject();
            metrics.addProperty("frozen", true);
            metrics.add("usage", com.google.gson.JsonNull.INSTANCE);
            metrics.add("cost", com.google.gson.JsonNull.INSTANCE);
            metrics.add("model_time_ms", com.google.gson.JsonNull.INSTANCE);
            JsonObject result = new JsonObject();
            result.addProperty("status", "COMPLETED");
            result.add("metrics", metrics);
            fixture.backend.runs.get(0).result.complete(result);
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
            assertTrue(service.status(id, false).getAsJsonObject("metrics").get("frozen").getAsBoolean());
            JsonObject saved = com.google.gson.JsonParser.parseString(Files.readString(fixture.store.resolve(id + ".json"))).getAsJsonObject();
            assertEquals(service.status(id, false).getAsJsonObject("metrics"), saved.getAsJsonObject("metrics"));
        }
    }

    @Test public void exactTestToolIsAcceptedThroughTheNormalQueue() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            JsonObject spec = fixture.spec("exact-tests");
            JsonArray tools = new JsonArray();
            tools.add("run_yaxunit_tests");
            spec.add("allowed_tools", tools);
            String id = service.submit(spec).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            fixture.backend.runs.get(0).complete("COMPLETED");
            await(() -> "COMPLETED".equals(service.status(id, false).get("status").getAsString()));
        }
    }

    @Test public void unconfirmedBackendStopTerminatesTheJobAndQuarantinesQueuedWork() throws Exception {
        Fixture fixture = fixture();
        CompletableFuture<JsonObject> pending = new CompletableFuture<>();
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger cancellations = new AtomicInteger();
        WorkerBackend unresponsive = (id, spec, checkpoint) -> {
            starts.incrementAndGet();
            return new WorkerBackend.Run() {
                @Override public CompletableFuture<JsonObject> result() { return pending; }
                @Override public void cancel() { cancellations.incrementAndGet(); }
            };
        };
        String first;
        try (WorkerService service = new WorkerService(fixture.store, fixture.root, unresponsive, 100)) {
            JsonObject spec = fixture.spec("unresponsive");
            spec.addProperty("timeout_ms", 100);
            first = service.submit(spec).get("job_id").getAsString();
            String queued = service.submit(fixture.spec("queued")).get("job_id").getAsString();
            await(() -> "TIMED_OUT".equals(service.status(first, false).get("status").getAsString()));
            await(() -> "INTERRUPTED".equals(service.status(queued, false).get("status").getAsString()));
            assertEquals(1, starts.get());
            assertEquals(1, cancellations.get());
            assertTrue(service.status(first, true).get("requires_state_verification").getAsBoolean());
            JsonObject audit = new JsonObject();
            audit.addProperty("verdict", "changes_required");
            audit.addProperty("artifact_sha256", "a".repeat(64));
            audit.addProperty("elapsed_ms", 100);
            audit.addProperty("state_verified", true);
            assertThrows(IllegalStateException.class, () -> service.recordAudit(first, audit));
            JsonObject late = new JsonObject();
            late.addProperty("status", "COMPLETED");
            JsonObject metrics = new JsonObject();
            metrics.addProperty("llm_requests", 3);
            late.add("metrics", metrics);
            pending.complete(late);
            await(() -> service.status(first, true).has("backend_settlement"));
            JsonObject observed = service.status(first, true);
            assertEquals("TIMED_OUT", observed.get("status").getAsString());
            assertEquals(late, observed.getAsJsonObject("backend_settlement"));
            assertEquals(metrics, observed.get("metrics"));
            assertThrows(IllegalStateException.class, () -> service.submit(fixture.spec("new")));
        }
        try (WorkerService reopened = fixture.service()) {
            assertTrue(reopened.status(first, true).get("worker_requires_verification").getAsBoolean());
            assertEquals("COMPLETED", reopened.status(first, true).getAsJsonObject("backend_settlement")
                    .get("status").getAsString());
            assertThrows(IllegalStateException.class, () -> reopened.submit(fixture.spec("after-restart")));
        }
    }

    @Test public void failedLateSettlementWriteDoesNotPublishUnsavedState() throws Exception {
        Fixture fixture = fixture();
        CompletableFuture<JsonObject> pending = new CompletableFuture<>();
        WorkerBackend unresponsive = (id, spec, checkpoint) -> new WorkerBackend.Run() {
            @Override public CompletableFuture<JsonObject> result() { return pending; }
            @Override public void cancel() { }
        };
        String jobId;
        try (WorkerService service = new WorkerService(fixture.store, fixture.root, unresponsive, 100)) {
            JsonObject spec = fixture.spec("unsaved-settlement");
            spec.addProperty("timeout_ms", 100);
            jobId = service.submit(spec).get("job_id").getAsString();
            await(() -> "TIMED_OUT".equals(service.status(jobId, false).get("status").getAsString()));

            Path record = fixture.store.resolve(jobId + ".json");
            Path preserved = fixture.store.resolve("saved-" + jobId + ".backup");
            Files.move(record, preserved);
            try {
                Files.createDirectory(record);
                JsonObject late = new JsonObject();
                late.addProperty("status", "COMPLETED");
                JsonObject metrics = new JsonObject();
                metrics.addProperty("llm_requests", 3);
                late.add("metrics", metrics);
                assertTrue(pending.complete(late));

                JsonObject current = service.status(jobId, true);
                assertEquals("TIMED_OUT", current.get("status").getAsString());
                assertTrue(current.get("worker_requires_verification").getAsBoolean());
                assertFalse(current.has("backend_settlement"));
                assertFalse(current.has("backend_settled_at"));
                assertNotEquals(metrics, current.get("metrics"));
            } finally {
                Files.deleteIfExists(record);
                Files.move(preserved, record);
            }
        }
        try (WorkerService reopened = fixture.service()) {
            JsonObject current = reopened.status(jobId, true);
            assertEquals("TIMED_OUT", current.get("status").getAsString());
            assertTrue(current.get("worker_requires_verification").getAsBoolean());
            assertFalse(current.has("backend_settlement"));
        }
    }

    @Test public void rejectsUnsupportedToolsAndTraversal() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            JsonObject spec = fixture.spec("bad");
            JsonArray tools = new JsonArray();
            tools.add("task");
            spec.add("allowed_tools", tools);
            assertThrows(IllegalArgumentException.class, () -> service.submit(spec));
            JsonObject traversal = fixture.spec("escape");
            JsonArray files = new JsonArray();
            files.add("../outside.bsl");
            traversal.add("input_files", files);
            assertThrows(IllegalArgumentException.class, () -> service.submit(traversal));
        }
    }

    @Test public void duplicateStoreOwnerFailsBeforeExecution() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            assertThrows(java.nio.channels.OverlappingFileLockException.class, fixture::service);
            assertEquals(0, fixture.backend.runs.size());
        }
    }

    private Fixture fixture() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path project = Files.createDirectories(root.resolve("projects/WorkerPilot"));
        Files.writeString(project.resolve("Module.bsl"), "initial");
        return new Fixture(root.resolve("store"), root.resolve("projects"), project, new FakeBackend());
    }

    @Test public void architectReplyAcceptsIntegralMcpNumbersAndRejectsFractionalTime() throws Exception {
        Fixture fixture = fixture();
        try (WorkerService service = fixture.service()) {
            String id = service.submit(fixture.spec("numeric-architect-reply")).get("job_id").getAsString();
            await(() -> fixture.backend.runs.size() == 1);
            JsonObject question = new JsonObject();
            question.addProperty("question_id", java.util.UUID.randomUUID().toString());
            question.addProperty("reason", "missing_information");
            question.addProperty("question", "Clarify the approved synthetic API.");
            question.addProperty("evidence", "The fixture API signature differs from the assignment.");
            question.addProperty("impact", "Dependent changes require an architect decision.");
            question.addProperty("options", "Confirm the fixture signature.");
            question.addProperty("partial_work", "No source changes.");
            JsonObject result = new JsonObject();
            result.addProperty("status", "WAITING_ARCHITECT");
            result.add("question", question);
            fixture.backend.runs.get(0).result.complete(result);
            await(() -> "WAITING_ARCHITECT".equals(service.status(id, false).get("status").getAsString()));
            JsonObject waiting = service.status(id, true);
            JsonObject answer = new JsonObject();
            answer.addProperty("answer_id", "numeric-reply-1");
            answer.add("question_id", question.get("question_id"));
            answer.add("specification_sha256", waiting.get("specification_sha256"));
            answer.addProperty("message", "Use the verified fixture API.");
            answer.addProperty("classification", "preparation_omission");
            answer.addProperty("elapsed_ms", 0.5);
            answer.add("verified_inputs", waiting.get("inputs_after"));
            assertThrows(IllegalArgumentException.class, () -> service.recordAnswer(id, answer));
            answer.addProperty("elapsed_ms", 1000.0);
            assertEquals("awaiting_continuation", service.recordAnswer(id, answer).get("acceptance_status").getAsString());
        }
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue("Worker condition was not reached", condition.getAsBoolean());
    }

    private record Fixture(Path store, Path root, Path project, FakeBackend backend) {
        WorkerService service() throws Exception { return new WorkerService(store, root, backend); }
        JsonObject spec(String request) {
            JsonObject spec = new JsonObject();
            spec.addProperty("request_id", request);
            spec.addProperty("task", "Inspect the isolated fixture");
            spec.addProperty("project_path", project.toString());
            spec.addProperty("profile", "explore");
            spec.addProperty("provider_id", "fake-provider");
            spec.addProperty("model", "fake-model");
            spec.addProperty("max_steps", 3);
            spec.addProperty("timeout_ms", 5000);
            spec.addProperty("experiment_arm", "control_fake");
            JsonArray tools = new JsonArray();
            tools.add("read_file");
            spec.add("allowed_tools", tools);
            JsonArray inputs = new JsonArray();
            inputs.add("Module.bsl");
            spec.add("input_files", inputs);
            return spec;
        }
    }

    private static final class FakeBackend implements WorkerBackend {
        final List<FakeRun> runs = new CopyOnWriteArrayList<>();
        @Override public Run start(String id, JsonObject spec, Consumer<JsonObject> checkpoint) {
            FakeRun run = new FakeRun(checkpoint);
            runs.add(run);
            return run;
        }
    }

    private static final class FakeRun implements WorkerBackend.Run {
        final CompletableFuture<JsonObject> result = new CompletableFuture<>();
        final Consumer<JsonObject> checkpoint;
        volatile boolean cancelled;
        volatile WorkerBackend.Activity activity = new WorkerBackend.Activity(WorkerBackend.Phase.UNKNOWN, List.of());
        FakeRun(Consumer<JsonObject> checkpoint) { this.checkpoint = checkpoint; }
        @Override public CompletableFuture<JsonObject> result() { return result; }
        @Override public WorkerBackend.Activity activity() { return activity; }
        @Override public void cancel() { cancelled = true; complete("CANCELLED"); }
        void complete(String state) {
            JsonObject terminal = new JsonObject();
            terminal.addProperty("status", state);
            result.complete(terminal);
        }
    }
}

/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class WorkerTestEvidenceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void failedCleanupInvalidatesWitnessesAndRequiresStateVerification() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.record("Suite.One", "Suite.Two");
        JsonObject failure = new JsonObject();
        failure.addProperty("op_id", "yaxunit-run-bad1");
        failure.addProperty("error_code", "PROCESS_STOP_FAILED");
        failure.addProperty("requires_state_verification", true);
        fixture.evidence.record(Map.of("tests", List.of("Suite.One")), ToolResult.failure(failure.toString(), failure));
        assertTrue(fixture.evidence.requiresStateVerification());
        assertEquals(0, fixture.evidence.snapshot().getAsJsonArray("receipts").size());
        assertEquals("yaxunit-run-bad1", fixture.evidence.snapshot().getAsJsonObject("native_failure").get("op_id").getAsString());
        assertThrows(IOException.class, () -> WorkerTestEvidence.verify(fixture.spec, fixture.result()));
    }

    @Test public void ordinaryNativeFailureDoesNotManufactureAnUnknownProcessState() throws Exception {
        Fixture fixture = new Fixture(temporary);
        JsonObject failure = new JsonObject();
        failure.addProperty("error_code", "PROCESS_START_FAILED");
        fixture.evidence.record(Map.of("tests", List.of("Suite.One")), ToolResult.failure(failure.toString(), failure));
        assertFalse(fixture.evidence.requiresStateVerification());
    }

    @Test public void allAssignedCasesRequireFreshMatchingPrimaryReports() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.record("Suite.One");
        assertFalse(fixture.evidence.snapshot().get("complete").getAsBoolean());
        assertThrows(IOException.class, () -> WorkerTestEvidence.verify(fixture.spec, fixture.result()));
        fixture.record("Suite.Two");
        WorkerTestEvidence.verify(fixture.spec, fixture.result());
        assertEquals(2, fixture.evidence.snapshot().getAsJsonArray("receipts").size());
    }

    @Test public void writesAndFailedRetriesInvalidatePreviouslyPassingCases() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.record("Suite.One", "Suite.Two");
        fixture.evidence.before("run_yaxunit_tests", Map.of("tests", List.of("Suite.One")));
        fixture.evidence.record(Map.of("tests", List.of("Suite.One")), ToolResult.failure("expected error"));
        assertFalse(fixture.evidence.snapshot().get("complete").getAsBoolean());
        fixture.record("Suite.One");
        WorkerTestEvidence.verify(fixture.spec, fixture.result());
        fixture.evidence.before("edit_file", Map.of("path", "Module.bsl"));
        assertFalse(fixture.evidence.snapshot().get("complete").getAsBoolean());
        assertEquals(0, fixture.evidence.snapshot().getAsJsonArray("receipts").size());
    }

    @Test public void alteredPrimaryReportsAndPretendedCasesCannotBeAccepted() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.record("Suite.One", "Suite.Two");
        JsonObject result = fixture.result();
        JsonObject receipt = result.getAsJsonObject("verification").getAsJsonArray("receipts").get(0).getAsJsonObject();
        Path junit = Path.of(receipt.get("junit_file").getAsString());
        Files.writeString(junit, "<testsuite/>");
        assertThrows(IOException.class, () -> WorkerTestEvidence.verify(fixture.spec, result));

        ToolResult incorrect = fixture.report("Suite.Two");
        fixture.evidence.before("run_yaxunit_tests", Map.of("tests", List.of("Suite.One")));
        assertThrows(IOException.class, () -> fixture.evidence.record(Map.of("tests", List.of("Suite.One")), incorrect));
    }

    @Test public void inconsistentStructuredResultAndMissingDeliveryFlagAreRejected() throws Exception {
        Fixture fixture = new Fixture(temporary);
        ToolResult missingFlag = fixture.report("Suite.One");
        missingFlag.getStructuredData().addProperty("delivery_verified", false);
        assertThrows(IOException.class, () -> fixture.evidence.record(Map.of("tests", List.of("Suite.One")), missingFlag));
        ToolResult changed = fixture.report("Suite.One");
        changed.getStructuredData().addProperty("additional", "changed after persistence");
        assertThrows(IOException.class, () -> fixture.evidence.record(Map.of("tests", List.of("Suite.One")), changed));
    }

    @Test public void acceptanceKeepsTheOriginalPhysicalProjectIdentity() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.record("Suite.One", "Suite.Two");
        JsonObject result = fixture.result();
        result.getAsJsonObject("verification").addProperty("project_path", temporary.newFolder().toString());
        assertThrows(IOException.class, () -> WorkerTestEvidence.verify(fixture.spec, result));
    }

    @Test public void primaryReportsRemainRequiredAfterQueueRecovery() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.record("Suite.One", "Suite.Two");
        JsonObject complete = fixture.result();
        WorkerBackend backend = completed(complete);
        String id;
        try (WorkerService service = new WorkerService(fixture.root.resolve("store"), fixture.root, backend)) {
            id = service.submit(fixture.spec).get("job_id").getAsString();
            awaitCompleted(service, id);
            assertEquals("accepted", service.recordAudit(id, audit()).get("acceptance_status").getAsString());
            var notes = service.draftReleaseNotes(id);
            assertEquals(List.of("Suite.One", "Suite.Two"), notes.getAsJsonArray("yaxunit_cases").asList()
                    .stream().map(com.google.gson.JsonElement::getAsString).toList());
            assertTrue(notes.get("markdown").getAsString().contains("YAxUnit · Suite.One"));
        }
        try (WorkerService service = new WorkerService(fixture.root.resolve("store"), fixture.root, backend)) {
            JsonObject receipt = complete.getAsJsonObject("verification").getAsJsonArray("receipts").get(0).getAsJsonObject();
            Files.writeString(Path.of(receipt.get("result_file").getAsString()), "{}");
            assertThrows(IOException.class, () -> service.recordAudit(id, audit()));
        }
    }

    @Test public void nativeAcceptanceKeepsStatusReadableAndBlocksNewWork() throws Exception {
        Fixture fixture = new Fixture(temporary);
        fixture.record("Suite.One", "Suite.Two");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WorkerBackend backend = new WorkerBackend() {
            @Override public Run start(String id, JsonObject spec, java.util.function.Consumer<JsonObject> checkpoint) {
                return completed(fixture.result()).start(id, spec, checkpoint);
            }
            @Override public void verifyAcceptance(JsonObject spec, JsonObject result) throws IOException {
                WorkerBackend.super.verifyAcceptance(spec, result);
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Synthetic verification timeout");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
            }
        };
        try (WorkerService service = new WorkerService(fixture.root.resolve("store"), fixture.root, backend)) {
            String id = service.submit(fixture.spec).get("job_id").getAsString();
            awaitCompleted(service, id);
            CompletableFuture<JsonObject> acceptance = CompletableFuture.supplyAsync(() -> {
                try { return service.recordAudit(id, audit()); }
                catch (IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                assertEquals("COMPLETED", CompletableFuture.supplyAsync(() -> service.status(id, false))
                        .get(1, TimeUnit.SECONDS).get("status").getAsString());
                JsonObject next = fixture.spec.deepCopy();
                next.addProperty("request_id", "next");
                assertThrows(IllegalStateException.class, () -> service.submit(next));
                assertThrows(IllegalStateException.class, () -> service.checkpoint(() -> fail("Cannot save during native audit")));
            } finally {
                release.countDown();
            }
            assertEquals("accepted", acceptance.get(3, TimeUnit.SECONDS).get("acceptance_status").getAsString());
        }
    }

    private static void awaitCompleted(WorkerService service, String id) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!"COMPLETED".equals(service.status(id, false).get("status").getAsString()) && System.nanoTime() < end) {
            Thread.sleep(5);
        }
        assertEquals("COMPLETED", service.status(id, false).get("status").getAsString());
    }

    private static WorkerBackend completed(JsonObject result) {
        return (id, spec, checkpoint) -> new WorkerBackend.Run() {
            @Override public CompletableFuture<JsonObject> result() { return CompletableFuture.completedFuture(result.deepCopy()); }
            @Override public void cancel() { }
        };
    }

    private static JsonObject audit() {
        JsonObject audit = new JsonObject();
        audit.addProperty("verdict", "accepted");
        audit.addProperty("artifact_sha256", "0".repeat(64));
        audit.addProperty("elapsed_ms", 0);
        return audit;
    }

    private static final class Fixture {
        final Path root;
        final JsonObject spec = new JsonObject();
        final WorkerTestEvidence evidence;
        int runs;

        Fixture(TemporaryFolder temporary) throws Exception {
            root = temporary.newFolder().toPath();
            Path project = Files.createDirectory(root.resolve("project"));
            Files.writeString(project.resolve("Module.bsl"), "initial");
            spec.addProperty("request_id", "test-primary-evidence");
            spec.addProperty("task", "Run the assigned synthetic cases");
            spec.addProperty("project_path", project.toString());
            spec.addProperty("profile", "qa");
            spec.addProperty("provider_id", "synthetic");
            spec.addProperty("model", "synthetic");
            spec.addProperty("max_steps", 4);
            spec.addProperty("timeout_ms", 5000);
            spec.addProperty("experiment_arm", "synthetic-primary-evidence");
            spec.add("allowed_tools", array("run_yaxunit_tests", "ask_architect"));
            spec.add("input_files", array("Module.bsl"));
            JsonObject assignment = new JsonObject();
            assignment.addProperty("schema_version", 1);
            for (String key : List.of("architecture", "configuration", "bsp", "rules", "acceptance_criteria")) {
                assignment.addProperty(key, "Synthetic native test fixture");
            }
            assignment.add("read_files", array("Module.bsl"));
            assignment.add("write_files", new JsonArray());
            assignment.add("tests", array("Suite.One", "Suite.Two"));
            JsonObject pin = new JsonObject();
            pin.addProperty("target_binding", "b".repeat(64));
            pin.addProperty("generation_id", "generation-one");
            pin.addProperty("source_sha256", "a".repeat(64));
            assignment.add("expected_delivery", pin);
            spec.add("assignment", assignment);
            evidence = new WorkerTestEvidence(new PreparedWorkerTask(spec), "LogicalProject");
        }

        ToolResult report(String... tests) throws Exception {
            Path run = Files.createDirectory(root.resolve("run-" + ++runs));
            Path junit = run.resolve("junit.xml");
            StringBuilder xml = new StringBuilder("<testsuite>");
            for (String test : tests) {
                String[] parts = test.split("\\.");
                xml.append("<testcase classname='").append(parts[0]).append("' name='").append(parts[1]).append("'/>");
            }
            Files.writeString(junit, xml.append("</testsuite>").toString());
            JsonObject body = new JsonObject();
            body.addProperty("project_name", "LogicalProject");
            body.addProperty("op_id", "synthetic-run-" + runs);
            body.addProperty("run_dir", run.toString());
            body.addProperty("junit_xml_path", junit.toString());
            body.addProperty("tests_verified", true);
            body.addProperty("delivery_verified", true);
            body.add("expected_delivery", spec.getAsJsonObject("assignment").get("expected_delivery").deepCopy());
            Files.writeString(run.resolve("result.json"), body.toString());
            return ToolResult.success(body.toString(), body);
        }

        void record(String... cases) throws Exception {
            Map<String, Object> arguments = Map.of("tests", List.of(cases));
            evidence.before("run_yaxunit_tests", arguments);
            evidence.record(arguments, report(cases));
        }

        JsonObject result() {
            JsonObject result = new JsonObject();
            result.addProperty("status", "COMPLETED");
            result.add("verification", evidence.snapshot());
            return result;
        }
    }

    private static JsonArray array(String... values) {
        JsonArray array = new JsonArray();
        for (String value : values) array.add(value);
        return array;
    }
}

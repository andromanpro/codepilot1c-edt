/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.jira;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonObject;

public class JiraWorkflowTest {
    private static final TrackerWorkflow.Statuses STATUSES = new TrackerWorkflow.Statuses("11", "12", "13", "14", "15");

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void questionAndReplyLeadToOneWorkerAndVerifiedDelivery() throws Exception {
        Board board = new Board();
        Pipeline pipeline = new Pipeline();
        Path state = temporary.getRoot().toPath();
        var workflow = new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture");
        workflow.tick();
        assertEquals("12", board.status);
        assertEquals(0, pipeline.submissions);
        assertEquals(1, board.notes.size());

        board.replies.add("Сформировать итоги за период, строки 10 и 20 дают сумму 30.");
        board.status = "11";
        workflow.tick();
        assertEquals("13", board.status);
        assertEquals(1, pipeline.submissions);
        pipeline.state = new TrackerWorkflow.WorkerStatus("COMPLETED", "not_reviewed", "");

        workflow = new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture");
        workflow.tick();
        assertEquals("13", board.status);
        assertEquals(0, board.publications);
        pipeline.state = new TrackerWorkflow.WorkerStatus("COMPLETED", "accepted", "");
        workflow.tick();
        assertEquals("13", board.status);

        pipeline.delivery = new TrackerWorkflow.Publication("Проверка отчёта прошла", null, List.of());
        workflow.tick();
        workflow.tick();
        assertEquals("14", board.status);
        assertEquals(1, pipeline.submissions);
        assertEquals(1, board.publications);
    }

    @Test
    public void lostSubmissionResponseDoesNotDuplicateWorker() throws Exception {
        Board board = readyWithDescription();
        Pipeline pipeline = new Pipeline();
        pipeline.loseSubmitAcknowledgment = true;
        Path state = temporary.getRoot().toPath();
        var workflow = new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture");

        assertThrows(IOException.class, workflow::tick);
        assertEquals("11", board.status);
        assertEquals(1, pipeline.submissions);

        new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture").tick();
        assertEquals("13", board.status);
        assertEquals(1, pipeline.submissions);
        assertEquals(1, pipeline.assessments);
    }

    @Test
    public void failedTransitionKeepsPreparedJobAndRetriesTheTransition() throws Exception {
        Board board = readyWithDescription();
        board.failNextTransition = true;
        Pipeline pipeline = new Pipeline();
        Path state = temporary.getRoot().toPath();
        var workflow = new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture");

        assertThrows(IOException.class, workflow::tick);
        assertEquals("11", board.status);
        new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture").tick();
        assertEquals("13", board.status);
        assertEquals(1, pipeline.submissions);
        assertEquals(1, pipeline.assessments);
    }

    @Test
    public void editsDuringExecutionCannotPublishAnOldResult() throws Exception {
        Board board = readyWithDescription();
        Pipeline pipeline = new Pipeline();
        var workflow = new TrackerWorkflow(board, pipeline, STATUSES, temporary.getRoot().toPath(), "fixture");
        workflow.tick();
        board.description = "Изменили формулу расчёта";
        pipeline.state = new TrackerWorkflow.WorkerStatus("COMPLETED", "accepted", "");
        pipeline.delivery = new TrackerWorkflow.Publication("Выполнено", "https://example.test/commit/1", List.of());

        workflow.tick();
        assertEquals("12", board.status);
        assertEquals(0, board.publications);
        assertTrue(board.notes.values().iterator().next().contains("Постановка изменилась"));
    }

    @Test
    public void architectContinuationPublishesThroughTheExistingCardAfterRestart() throws Exception {
        Board board = readyWithDescription();
        Pipeline pipeline = new Pipeline();
        Path state = temporary.getRoot().toPath();
        var workflow = new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture");
        workflow.tick();
        pipeline.state = new TrackerWorkflow.WorkerStatus("WAITING_ARCHITECT", "needs_clarification", "First question");
        workflow.tick();
        pipeline.continuation = "worker-2";
        pipeline.state = new TrackerWorkflow.WorkerStatus("WAITING_ARCHITECT", "needs_clarification", "Second question");
        new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture").tick();
        assertEquals(2, board.notes.size());
        assertTrue(board.notes.values().stream().anyMatch(note -> note.contains("Second question")));
        pipeline.state = new TrackerWorkflow.WorkerStatus("COMPLETED", "accepted", "");
        pipeline.delivery = new TrackerWorkflow.Publication("Выполнено", "https://example.test/commit/1", List.of());

        new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture").tick();

        assertEquals("worker-2", pipeline.publicationJob);
        assertEquals(1, board.publications);
        assertEquals(1, pipeline.submissions);
        assertEquals("14", board.status);
        assertFalse(Files.exists(state.resolve("active.json")));
    }

    @Test
    public void changedBindingStopsBeforeReusingSavedJob() throws Exception {
        Board board = readyWithDescription();
        Pipeline pipeline = new Pipeline();
        Path state = temporary.getRoot().toPath();
        new TrackerWorkflow(board, pipeline, STATUSES, state, "original-binding").tick();

        var reconfigured = new TrackerWorkflow(board, pipeline, STATUSES, state, "different-project");
        assertThrows(IOException.class, reconfigured::tick);
        assertEquals(1, pipeline.submissions);
        assertEquals(0, board.publications);
    }

    @Test
    public void failedPublicationKeepsIssueInProgressUntilVerified() throws Exception {
        Board board = readyWithDescription();
        Pipeline pipeline = new Pipeline();
        var workflow = new TrackerWorkflow(board, pipeline, STATUSES, temporary.getRoot().toPath(), "fixture");
        workflow.tick();
        pipeline.state = new TrackerWorkflow.WorkerStatus("COMPLETED", "accepted", "");
        pipeline.delivery = new TrackerWorkflow.Publication("Выполнено", null, List.of());
        board.failNextPublication = true;

        assertThrows(IOException.class, workflow::tick);
        assertEquals("13", board.status);
        workflow.tick();
        assertEquals("14", board.status);
        assertEquals(1, board.publications);
    }

    @Test
    public void verifiedPublicationPersistsTheAcceptedReviewBeforeMovingJira() throws Exception {
        Path state = temporary.newFolder("state").toPath();
        Path project = temporary.newFolder("project").toPath();
        Path unrelated = temporary.newFolder("unrelated").toPath();
        String commit = "1".repeat(40);
        var history = new JiraCommitHistory(state);
        Board board = readyWithDescription();
        Pipeline pipeline = new Pipeline();
        pipeline.record = (issue, marker, publication) -> history.record(project, issue.key(),
                "https://example.atlassian.net/browse/" + issue.key(), issue.revision(), marker, publication.commit(),
                publication.manifestSha256(), publication.reviewReport());
        var workflow = new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture");
        workflow.tick();
        pipeline.state = new TrackerWorkflow.WorkerStatus("COMPLETED", "accepted", "");
        JsonObject report = new JsonObject();
        report.addProperty("job_id", "80353801-2f19-4e31-b68b-789bff36dfe1");
        report.addProperty("artifact_sha256", "a".repeat(64));
        report.addProperty("accepted_at", "2026-12-03T08:00:00Z");
        report.addProperty("markdown", "Предыдущий отчёт приёмки");
        pipeline.delivery = new TrackerWorkflow.Publication("Выполнено", "https://git.example.test/commit/" + commit,
                List.of(), "b".repeat(64), report);
        board.failNextPublication = true;
        assertThrows(IOException.class, workflow::tick);
        assertTrue(history.receipts(project, commit).isEmpty());
        board.failNextTransition = true;
        assertThrows(IOException.class, workflow::tick);
        assertEquals(1, history.receipts(project, commit).size());
        new TrackerWorkflow(board, pipeline, STATUSES, state, "fixture").tick();
        assertEquals("14", board.status);
        var persisted = new JiraCommitHistory(state).receipts(project, commit);
        assertEquals(1, persisted.size());
        assertEquals(report, persisted.get(0).review_report());
        assertTrue(history.receipts(unrelated, commit).isEmpty());
        assertFalse(Files.exists(state.resolve("active.json")));
    }

    private static Board readyWithDescription() {
        Board board = new Board();
        board.description = "Отчёт с итогом за период";
        return board;
    }

    private static final class Board implements TrackerWorkflow.Board {
        private final List<String> replies = new ArrayList<>();
        private final Map<String, String> notes = new LinkedHashMap<>();
        private String description = "";
        private String status = "11";
        private boolean failNextTransition;
        private boolean failNextPublication;
        private int publications;

        @Override public List<String> ready() {
            return "11".equals(status) ? List.of("10001") : List.of();
        }

        @Override public TrackerWorkflow.Issue issue(String id) {
            return new TrackerWorkflow.Issue(id, "PILOT-1", status, "Внешний отчёт", description, List.copyOf(replies));
        }

        @Override public void note(TrackerWorkflow.Issue issue, String marker, String message) {
            notes.putIfAbsent(marker, message);
        }

        @Override public void move(TrackerWorkflow.Issue issue, String target) throws IOException {
            if (failNextTransition) {
                failNextTransition = false;
                throw new IOException("Jira unavailable");
            }
            status = target;
        }

        @Override public void publish(TrackerWorkflow.Issue issue, String marker,
                TrackerWorkflow.Publication publication) throws IOException {
            if (failNextPublication) {
                failNextPublication = false;
                throw new IOException("Attachment has no confirmation");
            }
            publications++;
        }
    }

    private static final class Pipeline implements TrackerWorkflow.Pipeline {
        private TrackerWorkflow.WorkerStatus state = new TrackerWorkflow.WorkerStatus("RUNNING", "not_reviewed", "");
        private TrackerWorkflow.Publication delivery;
        private String idempotencyKey;
        private int submissions;
        private int assessments;
        private boolean loseSubmitAcknowledgment;
        private PublicationRecorder record;
        private String continuation;
        private String publicationJob;

        @Override public TrackerWorkflow.Assessment assess(TrackerWorkflow.Issue issue, String requestId) {
            assessments++;
            if (issue.description().isEmpty() && issue.replies().isEmpty()) {
                return TrackerWorkflow.Assessment.ask("Как считать итог?");
            }
            JsonObject spec = new JsonObject();
            spec.addProperty("request_id", requestId);
            return TrackerWorkflow.Assessment.proceed(spec);
        }

        @Override public String findJob(String requestId) {
            return requestId.equals(idempotencyKey) ? "worker-1" : null;
        }

        @Override public String submit(JsonObject specification) throws IOException {
            idempotencyKey = specification.get("request_id").getAsString();
            submissions++;
            if (loseSubmitAcknowledgment) {
                loseSubmitAcknowledgment = false;
                throw new IOException("Lost response");
            }
            return "worker-1";
        }

        @Override public String latestArchitectContinuation(String job) {
            return continuation == null ? job : continuation;
        }

        @Override public TrackerWorkflow.WorkerStatus status(String job) {
            return state;
        }

        @Override public TrackerWorkflow.Publication publication(String job) {
            publicationJob = job;
            return delivery;
        }

        @Override public void saveVerifiedPublication(TrackerWorkflow.Issue issue, String marker,
                TrackerWorkflow.Publication publication) throws IOException {
            if (record != null) record.save(issue, marker, publication);
        }
    }

    @FunctionalInterface
    private interface PublicationRecorder {
        void save(TrackerWorkflow.Issue issue, String marker, TrackerWorkflow.Publication publication) throws IOException;
    }
}

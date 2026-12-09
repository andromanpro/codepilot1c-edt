/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.jira;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

/** Runs one opted-in tracker project through the architect and EDT worker. */
final class TrackerWorkflow {
    private static final Gson JSON = new Gson();

    record Statuses(String ready, String question, String working, String review, String done) {
        Statuses {
            if (Set.of(ready, question, working, review, done).stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("Five distinct tracker statuses are required");
            }
        }

        void requireJiraIdentifiers() {
            if (Set.of(ready, question, working, review, done).stream().anyMatch(s -> !s.matches("[0-9]+"))) {
                throw new IllegalArgumentException("Jira statuses must use numeric IDs");
            }
        }
    }

    record Issue(String id, String key, String status, String title, String description, List<String> replies,
                 int trackerRevision, boolean stale) {
        Issue(String id, String key, String status, String title, String description, List<String> replies) {
            this(id, key, status, title, description, replies, 0, false);
        }
        String revision() {
            String content = JSON.toJson(List.of(title, description, replies));
            return sha256(stale ? "stale\n" + content : content);
        }
    }

    record Assessment(String question, JsonObject specification) {
        static Assessment ask(String question) {
            return new Assessment(question, null);
        }
        static Assessment proceed(JsonObject specification) {
            return new Assessment(null, specification);
        }
    }

    record WorkerStatus(String state, String acceptance, String question) { }
    record Attachment(Path path, String sha256) { }
    record Publication(String summary, String commit, List<Attachment> attachments,
                       String manifestSha256, JsonObject reviewReport) {
        Publication(String summary, String commit, List<Attachment> attachments) {
            this(summary, commit, attachments, null, null);
        }
    }

    interface Board {
        List<String> ready() throws Exception;
        Issue issue(String id) throws Exception;
        default boolean claim(Issue issue) throws Exception { return true; }
        void note(Issue issue, String marker, String message) throws Exception;
        void move(Issue issue, String target) throws Exception;
        void publish(Issue issue, String marker, Publication publication) throws Exception;
    }

    interface Pipeline {
        Assessment assess(Issue issue, String requestId) throws Exception;
        String findJob(String requestId) throws Exception;
        String submit(JsonObject specification) throws Exception;
        default String latestArchitectContinuation(String job) throws Exception { return job; }
        WorkerStatus status(String job) throws Exception;
        Publication publication(String job) throws Exception;
        default void saveVerifiedPublication(Issue issue, String marker, Publication publication) throws Exception { }
    }

    private record Active(String issueId, String revision, String marker, String question,
                          JsonObject specification, String job) {
        Active withJob(String submitted) {
            return new Active(issueId, revision, marker, question, specification, submitted);
        }
    }

    private final Board board;
    private final Pipeline pipeline;
    private final Statuses statuses;
    private final Path activeFile;
    private final String identity;
    private final String requestPrefix;

    TrackerWorkflow(Board board, Pipeline pipeline, Statuses statuses, Path directory, String identity) throws IOException {
        this(board, pipeline, statuses, directory, identity, "jira.");
    }

    TrackerWorkflow(Board board, Pipeline pipeline, Statuses statuses, Path directory, String identity,
                    String requestPrefix) throws IOException {
        this.board = board;
        this.pipeline = pipeline;
        this.statuses = statuses;
        this.identity = identity;
        this.requestPrefix = requestPrefix;
        Files.createDirectories(directory);
        activeFile = directory.resolve("active.json");
    }

    void tick() throws Exception {
        Active active = load();
        if (active != null) {
            advance(active, board.issue(active.issueId()));
            return;
        }
        for (String id : board.ready()) {
            Issue issue = board.issue(id);
            if (!statuses.ready().equals(issue.status()) || !board.claim(issue)) {
                continue;
            }
            String revision = issue.revision();
            String marker = sha256(JSON.toJson(List.of(identity, issue.id(), revision)));
            Assessment assessment;
            try {
                assessment = pipeline.assess(issue, requestPrefix + marker);
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception unavailable) {
                assessment = Assessment.ask("Архитектор не смог выдать оценку. Проверьте настройки провайдера "
                        + "и отправьте карточку на оценку повторно.");
            }
            active = new Active(id, revision, marker, assessment.question(), assessment.specification(), null);
            save(active);
            advance(active, board.issue(id));
            return;
        }
    }

    private void advance(Active active, Issue issue) throws Exception {
        if (active.question() != null) {
            if (sameReadyRevision(active, issue)) {
                board.note(issue, marker(active, "question"), active.question());
                board.move(issue, statuses.question());
            }
            clear();
            return;
        }

        if (active.job() == null) {
            String submitted = pipeline.findJob(requestPrefix + active.marker());
            if (submitted == null && !sameReadyRevision(active, issue)) {
                clear();
                return;
            }
            // A crash between submit and save replays this exact prepared specification.
            // WorkerService returns the existing job for the same request ID and content.
            active = active.withJob(submitted != null ? submitted : pipeline.submit(active.specification()));
            save(active);
        }

        String currentJob = pipeline.latestArchitectContinuation(active.job());
        WorkerStatus worker = pipeline.status(currentJob);
        if (sameReadyRevision(active, issue)) {
            board.move(issue, statuses.working());
            issue = board.issue(active.issueId());
        }
        String state = worker.state();
        if (Set.of("QUEUED", "RUNNING", "CANCELLING").contains(state)) {
            return;
        }

        if (statuses.done().equals(issue.status())) {
            clear();
            return;
        }
        if (!Set.of(statuses.working(), statuses.review()).contains(issue.status())) {
            clear();
            return;
        }
        if (!active.revision().equals(issue.revision())) {
            board.note(issue, marker(active, "changed"),
                    "Постановка изменилась после запуска. Проверьте задание EDT " + currentJob
                            + " и верните карточку на оценку после сверки изменений.");
            board.move(issue, statuses.question());
            clear();
            return;
        }
        if ("WAITING_ARCHITECT".equals(state)) {
            String questionMarker = currentJob.equals(active.job()) ? marker(active, "worker-question")
                    : "[EDF-" + sha256(active.marker() + currentJob).substring(0, 32) + "-worker-question]";
            board.note(issue, questionMarker, worker.question()
                    + "\n\nЗадание EDT " + currentJob + " ждёт решения архитектора.");
            board.move(issue, statuses.review());
            return;
        }
        if (!"COMPLETED".equals(state) || Set.of("rejected", "changes_required").contains(worker.acceptance())) {
            board.note(issue, marker(active, "failed"), "Задание EDT " + currentJob
                    + " требует проверки. Состояние " + state + ", приёмка " + worker.acceptance() + ".");
            board.move(issue, statuses.review());
            clear();
            return;
        }
        Publication publication = "accepted".equals(worker.acceptance()) ? pipeline.publication(currentJob) : null;
        if (publication == null) {
            board.note(issue, marker(active, "review"),
                    "Задание EDT " + currentJob + " передано на проверку. Здесь появится подтверждённая поставка.");
            return;
        }
        Issue beforePublication = board.issue(active.issueId());
        if (!issue.status().equals(beforePublication.status())
                || !active.revision().equals(beforePublication.revision())) {
            return;
        }
        board.publish(beforePublication, marker(active, "delivery"), publication);
        Issue confirmed = board.issue(active.issueId());
        if (!beforePublication.status().equals(confirmed.status())
                || !active.revision().equals(confirmed.revision())) {
            return;
        }
        pipeline.saveVerifiedPublication(confirmed, marker(active, "delivery"), publication);
        board.move(confirmed, statuses.review());
        clear();
    }

    private boolean sameReadyRevision(Active active, Issue issue) {
        return statuses.ready().equals(issue.status()) && active.revision().equals(issue.revision());
    }

    private static String marker(Active active, String effect) {
        return "[EDF-" + active.marker().substring(0, 32) + "-" + effect + "]";
    }

    private Active load() throws IOException {
        if (!Files.exists(activeFile)) {
            return null;
        }
        Active active = JSON.fromJson(Files.readString(activeFile), Active.class);
        if (active == null || !active.marker().equals(sha256(JSON.toJson(
                List.of(identity, active.issueId(), active.revision()))))) {
            throw new IOException("Tracker state belongs to a different project or is damaged");
        }
        return active;
    }

    private void clear() throws IOException {
        Files.deleteIfExists(activeFile);
    }

    private void save(Active active) throws IOException {
        Path target = Files.createTempFile(activeFile.getParent(), "jira-", ".tmp");
        try {
            Files.writeString(target, JSON.toJson(active));
            Files.move(target, activeFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(target);
        }
    }

    static String sha256(String content) {
        return HexFormat.of().formatHex(newDigest().digest(content.getBytes(StandardCharsets.UTF_8)));
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest = newDigest();
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int count; (count = input.read(buffer)) != -1;) {
                digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}

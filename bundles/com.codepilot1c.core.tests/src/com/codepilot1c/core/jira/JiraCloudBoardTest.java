/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.jira;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

public class JiraCloudBoardTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void nativeRestRoundTripDoesNotDuplicateAnAttachmentAfterALostResponse() throws Exception {
        Fixture fixture = new Fixture();
        var file = temporary.newFile("Totals.erf").toPath();
        Files.write(file, fixture.artifact);
        String sha = TrackerWorkflow.sha256(file);
        fixture.attachmentName = sha.substring(0, 16) + "-Totals.erf";
        try {
            var board = fixture.board();
            assertEquals(List.of("10001"), board.ready());
            var issue = board.issue("10001");
            assertEquals("PILOT-1", issue.key());
            assertEquals("Итоги за период", issue.description());
            board.note(issue, "[EDF-00000000000000000000000000000000-question]", "Как проверить итог?");
            assertEquals(issue.revision(), board.issue("10001").revision());
            board.move(issue, "13");

            var publication = new TrackerWorkflow.Publication("Файлы загружены", "https://git.example/commit/123",
                    List.of(new TrackerWorkflow.Attachment(file, sha)));
            var active = board.issue("10001");
            fixture.failFirstAttachmentRead = true;
            assertThrows(IOException.class, () -> board.publish(active, "[delivery]", publication));
            assertEquals(1, fixture.uploads);
            assertEquals(1, fixture.comments.size());

            board.publish(active, "[delivery]", publication);
            board.publish(active, "[delivery]", publication);
            board.move(active, "15");
            assertEquals(1, fixture.uploads);
            assertEquals(1, fixture.links);
            assertEquals(2, fixture.comments.size());
            assertEquals("15", board.issue("10001").status());
        } finally {
            fixture.server.stop(0);
        }
    }

    @Test
    public void workflowAndRestAdapterRunTheSameCardFromQuestionToVerifiedDelivery() throws Exception {
        Fixture fixture = new Fixture();
        fixture.description = "";
        var artifact = temporary.newFile("PeriodTotals.erf").toPath();
        Files.write(artifact, fixture.artifact);
        String sha = TrackerWorkflow.sha256(artifact);
        fixture.attachmentName = sha.substring(0, 16) + "-PeriodTotals.erf";
        try {
            var pipeline = new TrackerWorkflow.Pipeline() {
                private String request;
                @Override public TrackerWorkflow.Assessment assess(TrackerWorkflow.Issue issue, String requestId) {
                    if (issue.description().isBlank()) {
                        return TrackerWorkflow.Assessment.ask("Какие строки суммировать?");
                    }
                    var spec = new JsonObject();
                    spec.addProperty("request_id", requestId);
                    return TrackerWorkflow.Assessment.proceed(spec);
                }
                @Override public String findJob(String requestId) {
                    return requestId.equals(request) ? "worker" : null;
                }
                @Override public String submit(JsonObject specification) {
                    request = specification.get("request_id").getAsString();
                    return "worker";
                }
                @Override public TrackerWorkflow.WorkerStatus status(String job) {
                    return new TrackerWorkflow.WorkerStatus("COMPLETED", "accepted", "");
                }
                @Override public TrackerWorkflow.Publication publication(String job) {
                    return new TrackerWorkflow.Publication("Сборка проверена", null,
                            List.of(new TrackerWorkflow.Attachment(artifact, sha)));
                }
            };
            var statuses = new TrackerWorkflow.Statuses("11", "12", "13", "14", "15");
            var workflow = new TrackerWorkflow(fixture.board(), pipeline, statuses,
                    temporary.newFolder("state").toPath(), "fixture");
            workflow.tick();
            assertEquals("12", fixture.status);
            assertEquals(1, fixture.comments.size());

            fixture.description = "Сумма строк 10 и 20 равна 30";
            fixture.status = "11";
            fixture.failFirstAttachmentRead = true;
            assertThrows(IOException.class, workflow::tick);
            assertEquals("13", fixture.status);
            assertEquals(1, fixture.uploads);

            workflow.tick();
            assertEquals("14", fixture.status);
            workflow.tick();
            assertEquals("14", fixture.status);
            assertEquals(1, fixture.uploads);
            assertEquals(2, fixture.comments.size());
        } finally {
            fixture.server.stop(0);
        }
    }

    @Test
    public void missingRemoteLinkScopePublishesOneVerifiedClickableComment() throws Exception {
        Fixture fixture = new Fixture();
        fixture.remoteLinkError = "Unauthorized; scope does not match";
        String commit = "https://git.example/commit/" + "a".repeat(40);
        var publication = new TrackerWorkflow.Publication("Изменение принято", commit, List.of());
        try {
            var board = fixture.board();
            var issue = board.issue("10001");
            String marker = "[EDF-00000000000000000000000000000000-delivery]";
            board.publish(issue, marker, publication);
            board.publish(issue, marker, publication);
            assertEquals(0, fixture.links);
            assertEquals(1, fixture.comments.size());
            JsonElement body = fixture.comments.get(0).getAsJsonObject().get("body");
            assertEquals(marker + "\nИзменение принято\nКоммит (" + commit + ")", JiraCloudBoard.adfText(body).strip());
            var changed = new TrackerWorkflow.Publication("Изменение принято", commit + "0", List.of());
            assertThrows(IOException.class, () -> board.publish(issue, marker, changed));
            assertEquals(1, fixture.comments.size());
        } finally {
            fixture.server.stop(0);
        }
    }

    @Test
    public void genericUnauthorizedDoesNotFallBackToAComment() throws Exception {
        Fixture fixture = new Fixture();
        fixture.remoteLinkError = "Unauthorized";
        try {
            var board = fixture.board();
            var issue = board.issue("10001");
            var publication = new TrackerWorkflow.Publication("Изменение принято", "https://git.example/commit/abc", List.of());
            assertThrows(IOException.class, () -> board.publish(issue, "[delivery]", publication));
            assertEquals(0, fixture.comments.size());
        } finally {
            fixture.server.stop(0);
        }
    }

    private static final class Fixture {
        private final byte[] artifact = "binary delivery data for the REST test".getBytes(StandardCharsets.UTF_8);
        private final HttpServer server;
        private final JsonArray comments = new JsonArray();
        private String status = "11";
        private String description = "Итоги за период";
        private String attachmentName;
        private String link;
        private String remoteLinkError;
        private int links;
        private int uploads;
        private boolean failFirstAttachmentRead;

        private Fixture() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/rest/api/3/", this::handle);
            server.start();
        }

        private JiraCloudBoard board() {
            var http = HttpClient.newBuilder().proxy(java.net.ProxySelector.of(null)).build();
            return new JiraCloudBoard(http, "http://127.0.0.1:" + server.getAddress().getPort() + "/rest/api/3",
                    "test@example.test", "fixture", "PILOT", "11");
        }

        private void handle(HttpExchange request) throws IOException {
            try (request) {
                String path = request.getRequestURI().getPath().substring("/rest/api/3".length());
                boolean post = "POST".equals(request.getRequestMethod());
                if (!"Basic dGVzdEBleGFtcGxlLnRlc3Q6Zml4dHVyZQ==".equals(
                        request.getRequestHeaders().getFirst("Authorization"))) {
                    reply(request, 401, "{}");
                    return;
                }
                switch (path) {
                    case "/search/jql" -> {
                        String jql = input(request).get("jql").getAsString();
                        reply(request, jql.contains("project = PILOT AND status = 11") ? 200 : 400,
                                "{\"issues\":[{\"id\":\"10001\"}]}");
                    }
                    case "/issue/10001" -> reply(request, 200, """
                            {"id":"10001","key":"PILOT-1","fields":{"project":{"key":"PILOT"},
                            "status":{"id":"%s"},"summary":"Внешний отчёт",
                            "description":{"type":"doc","content":[{"type":"paragraph","content":[
                            {"type":"text","text":"%s"}]}]},"attachment":%s}}
                            """.formatted(status, description, uploads == 0 ? "[]" : attachment()));
                    case "/issue/10001/comment" -> {
                        if (post) {
                            JsonObject saved = new JsonObject();
                            saved.add("body", input(request).get("body"));
                            comments.add(saved);
                            reply(request, 201, "{\"id\":\"101\"}");
                        } else {
                            reply(request, 200, "{\"total\":" + comments.size() + ",\"comments\":" + comments + "}");
                        }
                    }
                    case "/issue/10001/transitions" -> {
                        if (post) {
                            status = input(request).getAsJsonObject("transition").get("id").getAsString();
                            reply(request, 204, "");
                        } else {
                            reply(request, 200, "{\"transitions\":[{\"id\":\"12\",\"to\":{\"id\":\"12\"}},"
                                    + "{\"id\":\"13\",\"to\":{\"id\":\"13\"}},"
                                    + "{\"id\":\"14\",\"to\":{\"id\":\"14\"}},{\"id\":\"15\",\"to\":{\"id\":\"15\"}}]}");
                        }
                    }
                    case "/issue/10001/attachments" -> {
                        var multipart = new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                        if (!multipart.contains("filename=\"" + attachmentName + "\"")
                                || !multipart.contains(new String(artifact, StandardCharsets.UTF_8))
                                || !"no-check".equals(request.getRequestHeaders().getFirst("X-Atlassian-Token"))) {
                            reply(request, 400, "{}");
                            return;
                        }
                        uploads++;
                        reply(request, 200, attachment());
                    }
                    case "/attachment/content/700" -> {
                        if (failFirstAttachmentRead) {
                            failFirstAttachmentRead = false;
                            reply(request, 503, "{}");
                        } else {
                            request.sendResponseHeaders(200, artifact.length);
                            request.getResponseBody().write(artifact);
                        }
                    }
                    case "/issue/10001/remotelink" -> {
                        if (post) {
                            if (remoteLinkError != null) {
                                reply(request, 401, remoteLinkError);
                                return;
                            }
                            link = input(request).getAsJsonObject("object").toString();
                            links++;
                            reply(request, 201, "{\"id\":\"44\"}");
                        } else {
                            reply(request, link == null ? 404 : 200,
                                    link == null ? "{}" : "{\"object\":" + link + "}");
                        }
                    }
                    default -> reply(request, 404, "{}");
                }
            }
        }

        private String attachment() {
            return "[{\"id\":\"700\",\"filename\":\"" + attachmentName + "\"}]";
        }

        private static JsonObject input(HttpExchange exchange) throws IOException {
            return JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8)).getAsJsonObject();
        }

        private static void reply(HttpExchange exchange, int status, String content) throws IOException {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
        }
    }
}

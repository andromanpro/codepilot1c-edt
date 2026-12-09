/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.jira;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

final class BlateroBoard implements TrackerWorkflow.Board {
    static final TrackerWorkflow.Statuses STATUSES = new TrackerWorkflow.Statuses(
            "ready", "question", "working", "review", "done");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .proxy(ProxySelector.of(null)).version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String base;
    private final String query;
    private final String token;

    BlateroBoard(String origin, String projectId, Path target, String token, UUID executor) {
        this.base = identity(origin, projectId);
        this.query = "?target=" + URLEncoder.encode(target.toString(), StandardCharsets.UTF_8)
                + "&executor=" + executor;
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Blatero worker token is missing");
        }
        this.token = token;
    }

    static String identity(String origin, String projectId) {
        if (origin == null || !origin.matches("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}")
                || URI.create(origin).getPort() > 65535) {
            throw new IllegalArgumentException("Blatero requires a local HTTP origin and an explicit port");
        }
        return origin + "/api/projects/agent/edt-dark-factory/" + id(projectId);
    }

    private static String id(String value) {
        if (value == null || !UUID.fromString(value).toString().equals(value)) {
            throw new IllegalArgumentException("A canonical Blatero UUID is required");
        }
        return value;
    }

    @Override
    public List<String> ready() throws IOException, InterruptedException {
        return request("queue", null).getAsJsonArray("ids").asList().stream()
                .map(item -> id(item.getAsString())).toList();
    }

    @Override
    public TrackerWorkflow.Issue issue(String handoffId) throws IOException, InterruptedException {
        JsonObject task = request("handoffs/" + id(handoffId), null);
        if (!handoffId.equals(task.get("id").getAsString())) {
            throw new IOException("Blatero returned a different handoff");
        }
        List<String> replies = task.getAsJsonArray("replies").asList().stream()
                .map(reply -> reply.getAsString()).toList();
        return new TrackerWorkflow.Issue(handoffId, id(task.get("key").getAsString()),
                task.get("phase").getAsString(), task.get("title").getAsString(),
                task.get("goal").getAsString(), replies, task.get("version").getAsInt(), task.get("stale").getAsBoolean());
    }

    @Override
    public boolean claim(TrackerWorkflow.Issue issue) throws IOException, InterruptedException {
        return request(action(issue, "claim"), version(issue)).get("claimed").getAsBoolean();
    }

    @Override
    public void note(TrackerWorkflow.Issue issue, String marker, String summary)
            throws IOException, InterruptedException {
        record("note", issue, message(issue, marker, summary));
    }

    @Override
    public void move(TrackerWorkflow.Issue issue, String target) throws IOException, InterruptedException {
        JsonObject body = version(issue);
        body.addProperty("to", target);
        JsonObject result = request(action(issue, "move"), body);
        if (!target.equals(result.get("phase").getAsString())) {
            throw new IOException("Blatero did not confirm the handoff transition");
        }
    }

    @Override
    public void publish(TrackerWorkflow.Issue issue, String marker, TrackerWorkflow.Publication publication)
            throws IOException, InterruptedException {
        JsonObject body = message(issue, marker, publication.summary());
        var outputs = new JsonArray();
        if (publication.commit() != null) {
            var output = new JsonObject();
            output.addProperty("label", "Коммит EDT Dark Factory");
            output.addProperty("url", publication.commit());
            outputs.add(output);
        }
        for (var attachment : publication.attachments()) {
            upload(issue, attachment);
            var output = new JsonObject();
            output.addProperty("label", attachment.path().getFileName().toString());
            output.addProperty("sha256", attachment.sha256());
            outputs.add(output);
        }
        body.add("outputs", outputs);
        record("publish", issue, body);
    }

    private void upload(TrackerWorkflow.Issue issue, TrackerWorkflow.Attachment attachment)
            throws IOException, InterruptedException {
        String checksum = attachment.sha256();
        if (!checksum.matches("[a-f0-9]{64}")) {
            throw new IOException("Invalid EDT artifact checksum");
        }
        var request = requestBuilder(id(issue.id()) + "/blobs/" + checksum, Duration.ofMinutes(2))
                .header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofFile(attachment.path())).build();
        if (!checksum.equals(send(request).get("sha256").getAsString())) {
            throw new IOException("Blatero did not confirm the artifact checksum");
        }
    }

    private void record(String operation, TrackerWorkflow.Issue issue, JsonObject body)
            throws IOException, InterruptedException {
        if (!request(action(issue, operation), body).get("stored").getAsBoolean()) {
            throw new IOException("Blatero did not confirm the handoff record");
        }
    }

    private static JsonObject message(TrackerWorkflow.Issue issue, String marker, String summary) {
        JsonObject body = version(issue);
        body.addProperty("marker", marker);
        body.addProperty("summary", summary);
        return body;
    }

    private static JsonObject version(TrackerWorkflow.Issue issue) {
        var body = new JsonObject();
        body.addProperty("version", issue.trackerRevision());
        return body;
    }

    private static String action(TrackerWorkflow.Issue issue, String operation) {
        return "handoffs/" + id(issue.id()) + "/" + operation;
    }

    private HttpRequest.Builder requestBuilder(String route, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(base + "/" + route + query))
                .timeout(timeout).header("Authorization", "Bearer " + token).header("Accept", "application/json");
    }

    private JsonObject request(String route, JsonObject body) throws IOException, InterruptedException {
        var request = requestBuilder(route, Duration.ofSeconds(15));
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        }
        return send(request.build());
    }

    private JsonObject send(HttpRequest request) throws IOException, InterruptedException {
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Blatero returned HTTP " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}


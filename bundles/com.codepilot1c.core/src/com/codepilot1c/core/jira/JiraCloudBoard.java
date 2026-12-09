/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.jira;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

final class JiraCloudBoard implements TrackerWorkflow.Board {
    private static final String FIELDS = "project,status,summary,description,labels";
    private final HttpClient http;
    private final String api;
    private final String authorization;
    private final String project;
    private String routeLabel;
    private final String readyStatus;

    JiraCloudBoard(HttpClient http, String api, String email, String token, String project, String readyStatus) {
        this.http = http;
        this.api = api;
        this.authorization = "Basic " + Base64.getEncoder().encodeToString((email + ":" + token)
                .getBytes(StandardCharsets.UTF_8));
        if (!project.matches("[A-Z][A-Z0-9_]*")) {
            throw new IllegalArgumentException("Invalid Jira project key");
        }
        this.project = project;
        this.readyStatus = readyStatus;
    }

    void bindTarget(String identity) {
        routeLabel = "edf-route-" + TrackerWorkflow.sha256(identity);
    }

    private boolean matchesTarget(JsonObject fields) {
        if (routeLabel == null || !fields.has("labels")) return true;
        for (JsonElement label : fields.getAsJsonArray("labels")) {
            String value = label.getAsString();
            if (value.startsWith("edf-route-") && !routeLabel.equals(value)) return false;
        }
        return true;
    }

    @Override
    public List<String> ready() throws Exception {
        JsonObject query = new JsonObject();
        query.addProperty("jql", "project = " + project + " AND status = " + readyStatus + " ORDER BY created ASC");
        query.addProperty("maxResults", 25);
        JsonArray fields = new JsonArray();
        fields.add("key");
        fields.add("labels");
        query.add("fields", fields);
        return json("POST", "/search/jql", query).getAsJsonArray("issues").asList().stream()
                .map(JsonElement::getAsJsonObject)
                .filter(issue -> !issue.has("fields") || matchesTarget(issue.getAsJsonObject("fields")))
                .map(issue -> issue.get("id").getAsString()).toList();
    }

    @Override
    public TrackerWorkflow.Issue issue(String id) throws Exception {
        JsonObject issue = read(id, FIELDS);
        JsonObject fields = issue.getAsJsonObject("fields");
        if (!matchesTarget(fields)) throw new IOException("Очередь указывает на другой проект EDT");
        var replies = new ArrayList<String>();
        for (String comment : comments(id)) {
            if (!comment.matches("(?s)^\\[EDF-[a-f0-9]{32}-(?:question|changed|worker-question|failed|review|delivery)\\].*")
                    && !comment.isBlank()) {
                replies.add(comment);
            }
        }
        return new TrackerWorkflow.Issue(id, issue.get("key").getAsString(), status(fields),
                fields.get("summary").getAsString(), adfText(fields.get("description")).strip(), List.copyOf(replies));
    }

    @Override
    public void note(TrackerWorkflow.Issue issue, String marker, String message) throws Exception {
        if (hasNote(issue.id(), marker)) {
            return;
        }
        JsonObject body = new JsonObject();
        body.add("body", adf(marker + "\n" + message));
        json("POST", "/issue/" + issue.id() + "/comment", body);
        if (!hasNote(issue.id(), marker)) {
            throw new IOException("Jira comment write has no read-back confirmation");
        }
    }

    @Override
    public void move(TrackerWorkflow.Issue issue, String target) throws Exception {
        String id = issue.id();
        JsonObject currentFields = read(id, "project,status,labels").getAsJsonObject("fields");
        if (!matchesTarget(currentFields)) throw new IOException("Проект EDT изменился перед переходом Jira");
        String current = status(currentFields);
        if (target.equals(current)) {
            return;
        }
        if (!issue.status().equals(current)) {
            throw new IOException("Jira status changed before transition");
        }
        JsonArray transitions = json("GET", "/issue/" + id + "/transitions", null).getAsJsonArray("transitions");
        String transitionId = null;
        for (JsonElement value : transitions) {
            JsonObject transition = value.getAsJsonObject();
            if (target.equals(transition.getAsJsonObject("to").get("id").getAsString())) {
                if (transitionId != null) {
                    throw new IOException("More than one Jira transition reaches the configured status");
                }
                transitionId = transition.get("id").getAsString();
            }
        }
        if (transitionId == null) {
            throw new IOException("No permissible Jira transition reaches configured status " + target);
        }
        JsonObject transition = new JsonObject();
        transition.addProperty("id", transitionId);
        JsonObject request = new JsonObject();
        request.add("transition", transition);
        json("POST", "/issue/" + id + "/transitions", request);
        if (!target.equals(status(read(id, "project,status").getAsJsonObject("fields")))) {
            throw new IOException("Jira transition has no read-back confirmation");
        }
    }

    @Override
    public void publish(TrackerWorkflow.Issue issue, String marker, TrackerWorkflow.Publication publication) throws Exception {
        for (var attachment : publication.attachments()) {
            ensureAttachment(issue.id(), attachment);
        }
        if (publication.commit() != null && !ensureLink(issue.id(), marker, publication.commit())) {
            noteCommit(issue.id(), marker, publication.summary(), publication.commit());
            return;
        }
        note(issue, marker, publication.summary());
    }

    private boolean hasNote(String id, String marker) throws Exception {
        return comments(id).stream().anyMatch(comment -> comment.startsWith(marker + "\n"));
    }

    private List<String> comments(String id) throws Exception {
        var result = new ArrayList<String>();
        for (int start = 0;;) {
            JsonObject page = json("GET", "/issue/" + id + "/comment?startAt=" + start + "&maxResults=100", null);
            JsonArray comments = page.getAsJsonArray("comments");
            for (JsonElement value : comments) {
                result.add(adfText(value.getAsJsonObject().get("body")).strip());
            }
            start += comments.size();
            if (start >= page.get("total").getAsInt()) {
                return result;
            }
            if (comments.isEmpty()) {
                throw new IOException("Jira comment pagination did not reach its reported total");
            }
        }
    }

    private boolean ensureLink(String id, String marker, String url) throws Exception {
        String path = "/issue/" + id + "/remotelink";
        String globalId = "edt-dark-factory:" + marker;
        URI uri = URI.create(api + path + "?globalId=" + URLEncoder.encode(globalId, StandardCharsets.UTF_8));
        var response = http.send(request(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200 && linkMatches(response.body(), url)) {
            return true;
        }
        if (missingRemoteLinkScope(response)) {
            return false;
        }
        if (response.statusCode() != 404 && response.statusCode() != 200) {
            requireSuccess(response.statusCode(), "read remote link");
        }
        JsonObject object = new JsonObject();
        object.addProperty("url", url);
        object.addProperty("title", "EDT Dark Factory — коммит");
        JsonObject payload = new JsonObject();
        payload.addProperty("globalId", globalId);
        payload.add("object", object);
        var written = http.send(request(URI.create(api + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build(), HttpResponse.BodyHandlers.ofString());
        if (missingRemoteLinkScope(written)) {
            return false;
        }
        requireSuccess(written.statusCode(), "write remote link");
        var verified = http.send(request(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
        requireSuccess(verified.statusCode(), "verify remote link");
        if (!linkMatches(verified.body(), url)) {
            throw new IOException("Jira remote link has no read-back confirmation");
        }
        return true;
    }

    private static boolean missingRemoteLinkScope(HttpResponse<String> response) {
        return response.statusCode() == 401 && response.body().toLowerCase(Locale.ROOT).contains("scope does not match");
    }

    private void noteCommit(String id, String marker, String summary, String url) throws Exception {
        String header = marker + "\n" + summary;
        String expected = header + "\nКоммит (" + url + ")";
        if (confirmedCommitNote(id, marker, expected)) {
            return;
        }
        JsonObject document = adf(header + "\nКоммит");
        JsonArray paragraphs = document.getAsJsonArray("content");
        JsonObject text = paragraphs.get(paragraphs.size() - 1).getAsJsonObject()
                .getAsJsonArray("content").get(0).getAsJsonObject();
        JsonObject attrs = new JsonObject();
        attrs.addProperty("href", url);
        JsonObject mark = new JsonObject();
        mark.addProperty("type", "link");
        mark.add("attrs", attrs);
        JsonArray marks = new JsonArray();
        marks.add(mark);
        text.add("marks", marks);
        JsonObject body = new JsonObject();
        body.add("body", document);
        json("POST", "/issue/" + id + "/comment", body);
        if (!confirmedCommitNote(id, marker, expected)) {
            throw new IOException("Jira commit comment has no read-back confirmation");
        }
    }

    private boolean confirmedCommitNote(String id, String marker, String expected) throws Exception {
        var matches = comments(id).stream().filter(comment -> comment.startsWith(marker + "\n")).toList();
        if (matches.isEmpty()) {
            return false;
        }
        if (matches.size() != 1 || !expected.equals(matches.get(0))) {
            throw new IOException("Jira delivery comment disagrees with the approved commit");
        }
        return true;
    }

    private static boolean linkMatches(String text, String url) {
        JsonElement value = JsonParser.parseString(text);
        return value.isJsonObject() && value.getAsJsonObject().has("object")
                && url.equals(value.getAsJsonObject().getAsJsonObject("object").get("url").getAsString());
    }

    private void ensureAttachment(String id, TrackerWorkflow.Attachment attachment) throws Exception {
        String hash = attachment.sha256();
        if (!hash.equals(TrackerWorkflow.sha256(attachment.path()))) {
            throw new IOException("The accepted file changed before upload");
        }
        String original = attachment.path().getFileName().toString().replaceAll("[\\p{Cntrl}\"\\\\]", "_");
        String filename = hash.substring(0, 16) + "-" + original;
        JsonArray existing = read(id, "project,attachment").getAsJsonObject("fields").getAsJsonArray("attachment");
        String attachmentId = attachmentId(existing, filename);
        if (attachmentId == null) {
            String boundary = UUID.randomUUID().toString();
            String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                    + filename + "\"\r\nContent-Type: application/octet-stream\r\n\r\n";
            var publisher = HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(head),
                    HttpRequest.BodyPublishers.ofFile(attachment.path()),
                    HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
            var response = http.send(request(URI.create(api + "/issue/" + id + "/attachments"))
                    .header("X-Atlassian-Token", "no-check")
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(publisher).build(), HttpResponse.BodyHandlers.ofString());
            requireSuccess(response.statusCode(), "upload attachment");
            attachmentId = attachmentId(JsonParser.parseString(response.body()).getAsJsonArray(), filename);
            if (attachmentId == null) {
                throw new IOException("Jira upload did not acknowledge the expected filename");
            }
        }
        numeric(attachmentId);
        var response = http.send(request(URI.create(api + "/attachment/content/" + attachmentId + "?redirect=false"))
                .GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        try (var input = response.body()) {
            requireSuccess(response.statusCode(), "verify attachment");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            new DigestInputStream(input, digest).transferTo(java.io.OutputStream.nullOutputStream());
            if (!hash.equals(HexFormat.of().formatHex(digest.digest()))) {
                throw new IOException("Jira attachment checksum disagrees with the approved file");
            }
        }
    }

    private static String attachmentId(JsonArray attachments, String expected) throws IOException {
        String matched = null;
        for (JsonElement value : attachments) {
            JsonObject item = value.getAsJsonObject();
            if (expected.equals(item.get("filename").getAsString())) {
                if (matched != null) {
                    throw new IOException("Multiple Jira attachments have the same delivery identity");
                }
                matched = item.get("id").getAsString();
            }
        }
        return matched;
    }

    private JsonObject read(String id, String fields) throws Exception {
        numeric(id);
        JsonObject issue = json("GET", "/issue/" + id + "?fields=" + fields, null);
        if (!id.equals(issue.get("id").getAsString())
                || !project.equals(issue.getAsJsonObject("fields").getAsJsonObject("project").get("key").getAsString())) {
            throw new IOException("Jira returned an issue outside the configured project");
        }
        return issue;
    }

    private static void numeric(String id) {
        if (!id.matches("[0-9]+")) {
            throw new IllegalArgumentException("Invalid Jira identity");
        }
    }

    private static String status(JsonObject fields) {
        return fields.getAsJsonObject("status").get("id").getAsString();
    }

    private HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60))
                .header("Authorization", authorization).header("Accept", "application/json");
    }

    private JsonObject json(String method, String path, JsonObject body) throws Exception {
        var builder = request(URI.create(api + path));
        if (body == null) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json").method(method,
                    HttpRequest.BodyPublishers.ofString(body.toString()));
        }
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        requireSuccess(response.statusCode(), method);
        return response.body().isBlank() ? new JsonObject() : JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static void requireSuccess(int status, String operation) throws IOException {
        if (status < 200 || status >= 300) {
            throw new IOException("Jira " + operation + " returned HTTP " + status);
        }
    }

    static String adfText(JsonElement node) {
        if (node == null || node.isJsonNull()) {
            return "";
        }
        JsonObject object = node.getAsJsonObject();
        String kind = object.get("type").getAsString();
        if ("text".equals(kind)) {
            String text = object.get("text").getAsString();
            if (object.has("marks")) {
                for (JsonElement value : object.getAsJsonArray("marks")) {
                    JsonObject mark = value.getAsJsonObject();
                    if ("link".equals(mark.get("type").getAsString())) {
                        return text + " (" + mark.getAsJsonObject("attrs").get("href").getAsString() + ")";
                    }
                }
            }
            return text;
        }
        if (!object.has("content")) {
            return "hardBreak".equals(kind) ? "\n" : "";
        }
        String text = object.getAsJsonArray("content").asList().stream().map(JiraCloudBoard::adfText)
                .reduce("", String::concat);
        return List.of("paragraph", "heading", "codeBlock", "listItem").contains(kind) ? text + "\n" : text;
    }

    private static JsonObject adf(String text) {
        JsonObject doc = new JsonObject();
        doc.addProperty("type", "doc");
        doc.addProperty("version", 1);
        JsonArray paragraphs = new JsonArray();
        for (String line : text.split("\\R", -1)) {
            JsonObject paragraph = new JsonObject();
            paragraph.addProperty("type", "paragraph");
            if (!line.isEmpty()) {
                JsonObject node = new JsonObject();
                node.addProperty("type", "text");
                node.addProperty("text", line);
                JsonArray content = new JsonArray();
                content.add(node);
                paragraph.add("content", content);
            }
            paragraphs.add(paragraph);
        }
        doc.add("content", paragraphs);
        return doc;
    }
}

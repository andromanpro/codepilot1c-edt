/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.jira;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Immutable local evidence for commit deliveries published by the Jira adapter. */
public final class JiraCommitHistory {
    private static final Gson JSON = new Gson();
    private static final Object LOCK = new Object();
    private final Path directory;

    public JiraCommitHistory(Path stateDirectory) {
        directory = stateDirectory.resolve("jira-commit-history");
    }

    public record Receipt(String project_scope, String commit, String commit_url, String jira_key, String jira_url,
            String jira_revision_sha256, String publication_marker, String delivery_sha256, JsonObject review_report) {
        public String jobId() { return review_report.get("job_id").getAsString(); }
        public String artifactSha256() { return review_report.get("artifact_sha256").getAsString(); }
        public Instant acceptedAt() { return Instant.parse(review_report.get("accepted_at").getAsString()); }

        public boolean verifiesSource(String path, String sha256) {
            JsonObject sources = review_report.getAsJsonObject("changed_source_sha256");
            if (sources != null && sources.has(path)) {
                return sha256.equals(sources.get(path).getAsString());
            }
            var files = review_report.getAsJsonArray("confirmed_changed_files");
            return files != null && sha256.equals(artifactSha256())
                    && files.asList().stream().anyMatch(file -> path.equals(file.getAsString()));
        }
    }

    void record(Path project, String key, String issueUrl, String issueRevision, String marker, String commitUrl,
            String deliveryHash, JsonObject report) throws IOException {
        Path folder = projectDirectory(project);
        String scope = folder.getFileName().toString();
        URI link = URI.create(commitUrl);
        String commit = link.getPath().substring(link.getPath().lastIndexOf('/') + 1);
        Receipt receipt = new Receipt(scope, commit, commitUrl, key, issueUrl, issueRevision, marker,
                deliveryHash, report.deepCopy());
        validate(receipt, scope);
        Path file = folder.resolve(fileName(receipt));
        synchronized (LOCK) {
            Files.createDirectories(folder);
            requireWithinHistory(folder);
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                if (!read(file, scope).equals(receipt)) throw new IOException("Conflicting Jira commit receipt");
                return;
            }
            Path temporary = Files.createTempFile(folder, "jira-commit-", ".tmp");
            try {
                Files.writeString(temporary, JSON.toJson(receipt));
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }

    public List<Receipt> receipts(Path project, String commit) throws IOException {
        Path folder = projectDirectory(project);
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return List.of();
        requireWithinHistory(folder);
        if (commit != null && !commit.matches("[a-f0-9]{40}|[a-f0-9]{64}")) {
            throw new IllegalArgumentException("An exact Git commit is required");
        }
        var records = new ArrayList<Receipt>();
        String scope = folder.getFileName().toString();
        try (var files = Files.newDirectoryStream(folder, (commit == null ? "*" : commit + "-*") + ".json")) {
            for (Path file : files) records.add(read(file, scope));
        }
        records.sort(Comparator.comparing(Receipt::acceptedAt).reversed().thenComparing(Receipt::jobId));
        return List.copyOf(records);
    }

    private Path projectDirectory(Path project) throws IOException {
        return directory.resolve(TrackerWorkflow.sha256(project.toRealPath().toString()));
    }

    private void requireWithinHistory(Path folder) throws IOException {
        if (!folder.toRealPath().getParent().equals(directory.toRealPath()) || Files.isSymbolicLink(folder)) {
            throw new IOException("Jira history is outside its assigned project directory");
        }
    }

    private static Receipt read(Path file, String scope) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Jira receipt is not a regular file");
        try {
            Receipt receipt = JSON.fromJson(JsonParser.parseString(Files.readString(file)), Receipt.class);
            validate(receipt, scope);
            if (!file.getFileName().toString().equals(fileName(receipt))) throw new IOException("Jira receipt name differs");
            return receipt;
        } catch (RuntimeException error) {
            throw new IOException("Invalid Jira commit receipt", error);
        }
    }

    private static String fileName(Receipt receipt) {
        return receipt.commit() + "-" + receipt.jobId() + ".json";
    }

    private static void validate(Receipt receipt, String scope) throws IOException {
        if (!scope.equals(receipt.project_scope()) || !receipt.commit().matches("[a-f0-9]{40}|[a-f0-9]{64}")
                || !validHttpLink(receipt.commit_url(), "/" + receipt.commit())
                || !receipt.jira_key().matches("[A-Z][A-Z0-9_]*-[1-9][0-9]*")
                || !validHttpLink(receipt.jira_url(), "/browse/" + receipt.jira_key())
                || !receipt.publication_marker().matches("\\[EDF-[a-f0-9]{32}-delivery]")) {
            throw new IOException("Invalid Jira commit publication identity");
        }
        if (!receipt.jira_revision_sha256().matches("[a-f0-9]{64}")
                || !receipt.delivery_sha256().matches("[a-f0-9]{64}")
                || !receipt.artifactSha256().matches("[a-f0-9]{64}")
                || !UUID.fromString(receipt.jobId()).toString().equals(receipt.jobId())) {
            throw new IOException("Invalid Jira commit publication digests");
        }
        receipt.acceptedAt();
    }

    private static boolean validHttpLink(String text, String suffix) {
        URI uri = URI.create(text);
        return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                && uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null
                && uri.getFragment() == null && uri.getPath().endsWith(suffix);
    }
}

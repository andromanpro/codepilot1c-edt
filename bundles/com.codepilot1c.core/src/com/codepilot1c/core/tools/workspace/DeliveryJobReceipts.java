// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry.JobState;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry.JobStatus;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Durable terminal summaries of native infobase deliveries in the current workspace. */
final class DeliveryJobReceipts {
    private static final Gson JSON = new Gson();
    private static final Set<String> KINDS = Set.of("edt_update_infobase", "edt_update_extension");
    private static final Set<String> FIELDS = Set.of("op_id", "status", "project_name", "base_project",
            "extension_project", "updated", "dry_run", "update_mode", "target_binding", "engine");
    private static final long MAX_BYTES = 16 * 1024;
    private final Path directory;

    DeliveryJobReceipts(Path directory) {
        this.directory = directory;
    }

    static boolean supports(String kind) {
        return KINDS.contains(kind);
    }

    synchronized void save(String id, String kind, Instant submitted, Instant started, Instant finished,
            JobState state, String result) throws IOException {
        if (!supports(kind) || state != JobState.DONE && state != JobState.FAILED) return;
        Files.createDirectories(directory);
        if (!isDirectory()) throw new IOException("Delivery receipt directory changed");
        Path target = file(id);
        if (target == null) throw new IllegalArgumentException("Invalid delivery job ID");

        JsonObject receipt = new JsonObject();
        receipt.addProperty("job_id", id);
        receipt.addProperty("kind", kind);
        receipt.addProperty("state", state.name());
        receipt.addProperty("submitted_at", submitted.toString());
        receipt.addProperty("started_at", started.toString());
        receipt.addProperty("finished_at", finished.toString());
        if (state == JobState.DONE) {
            JsonObject original = JsonParser.parseString(result).getAsJsonObject();
            JsonObject summary = new JsonObject();
            for (String field : FIELDS) {
                if (original.has(field) && original.get(field).isJsonPrimitive()) summary.add(field, original.get(field));
            }
            if (!summary.has("updated") || !summary.get("updated").getAsBoolean()) {
                throw new IOException("The native delivery did not return a confirmed update");
            }
            summary.addProperty("recovered_from_receipt", true);
            receipt.add("result", summary);
        }
        byte[] bytes = JSON.toJson(receipt).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Delivery receipt exceeds its size limit");
        try (var files = Files.list(directory)) {
            for (Path old : files.filter(path -> validId(path.getFileName().toString().replaceFirst("[.]json$", "")))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                if (Files.getLastModifiedTime(old, LinkOption.NOFOLLOW_LINKS).toInstant()
                        .isBefore(finished.minus(BackgroundJobRegistry.RESULT_RETENTION))) Files.deleteIfExists(old);
            }
        }
        Path temporary = Files.createTempFile(directory, "delivery-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    Optional<JobStatus> load(String id, Instant now) throws IOException {
        Path path = file(id);
        if (path == null || !isDirectory() || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        byte[] bytes;
        try (var source = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            bytes = source.readNBytes((int) MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) return Optional.empty();
        JsonObject receipt = JsonParser.parseString(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        String kind = receipt.get("kind").getAsString();
        JobState state = JobState.valueOf(receipt.get("state").getAsString());
        Instant finished = Instant.parse(receipt.get("finished_at").getAsString());
        if (!Objects.equals(id, receipt.get("job_id").getAsString()) || !supports(kind)
                || finished.plus(BackgroundJobRegistry.RESULT_RETENTION).isBefore(now)
                || finished.isAfter(now) || state != JobState.DONE && state != JobState.FAILED) return Optional.empty();
        JsonObject summary = receipt.getAsJsonObject("result");
        if (state == JobState.DONE && (summary == null || !summary.has("updated") || !summary.get("updated").getAsBoolean())) {
            return Optional.empty();
        }
        return Optional.of(new JobStatus(id, kind, state, Instant.parse(receipt.get("submitted_at").getAsString()),
                Instant.parse(receipt.get("started_at").getAsString()), finished,
                summary == null ? null : JSON.toJson(summary),
                state == JobState.FAILED ? "Native delivery failed. Inspect the EDT log for the original job." : null));
    }

    private boolean isDirectory() {
        return Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS);
    }

    private Path file(String id) {
        return validId(id) ? directory.resolve(id + ".json") : null;
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.forms.ordinary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.UUID;

import com.google.gson.Gson;

/** Immutable, workspace-local proposals for an exact ordinary-form artifact. */
public final class OrdinaryFormDrafts {
    private static final Gson JSON = new Gson();
    private static final int MAX_DRAFT_BYTES = 128 * 1024;
    private static final int MAX_DRAFTS = 256;
    private static final Object STORAGE_LOCK = new Object();
    private final Path storage;

    public record Target(String projectLocation, String path) {
        public Target {
            Objects.requireNonNull(projectLocation);
            Objects.requireNonNull(path);
        }
    }

    public record Patch(String action, String language, String before, String proposed) {
        public Patch {
            Objects.requireNonNull(before);
            Objects.requireNonNull(proposed);
            switch (action) {
                case "set_title" -> {
                    if (language == null || language.isBlank()) {
                        throw new IllegalArgumentException("language is required for the title draft");
                    }
                }
                case "replace_module_text" -> {
                    if (before.isEmpty() || language != null) {
                        throw new IllegalArgumentException("An exact old module fragment is required");
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported ordinary-form draft action");
            }
        }

        public void apply(OrdinaryFormArtifact artifact) {
            if ("set_title".equals(action)) {
                artifact.setTitle(language, proposed);
            } else {
                artifact.replaceModuleText(before, proposed);
            }
        }

    }

    public record Draft(String id, Target target, String baseSha256, Patch patch) {
        public Draft {
            Objects.requireNonNull(target);
            Objects.requireNonNull(patch);
            if (id == null || !id.matches("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
                    || baseSha256 == null || !baseSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid ordinary-form draft identity or baseline");
            }
        }
    }

    public OrdinaryFormDrafts(Path storage) {
        this.storage = storage;
    }

    public Draft create(Target target, String baseSha256, Patch patch) throws IOException {
        Draft draft = new Draft(UUID.randomUUID().toString(), target, baseSha256, patch);
        byte[] bytes = JSON.toJson(draft).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_DRAFT_BYTES) {
            throw new IllegalArgumentException("Ordinary-form draft exceeds 128 KiB");
        }
        synchronized (STORAGE_LOCK) {
            Files.createDirectories(storage);
            if (Files.isSymbolicLink(storage)) {
                throw new IOException("Ordinary-form draft directory is linked");
            }
            try (var files = Files.list(storage)) {
                if (files.filter(file -> file.getFileName().toString().endsWith(".json")).count() >= MAX_DRAFTS) {
                    throw new IOException("Ordinary-form draft limit reached. Discard a draft to free a slot.");
                }
            }
            Path file = storage.resolve(draft.id() + ".json");
            Path temporary = Files.createTempFile(storage, "proposal-", ".tmp");
            try {
                Files.write(temporary, bytes);
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        return draft;
    }

    public Draft read(String id, Target target) throws IOException {
        Path file = draftFile(id);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Ordinary-form draft does not exist");
        }
        Draft draft;
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(MAX_DRAFT_BYTES + 1);
            if (bytes.length > MAX_DRAFT_BYTES) {
                throw new IOException("Ordinary-form draft exceeds 128 KiB");
            }
            draft = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), Draft.class);
        }
        if (draft == null || !id.equals(draft.id()) || !target.equals(draft.target())) {
            throw new IllegalArgumentException("Draft belongs to another form or project");
        }
        return draft;
    }

    public void discard(String id, Target target) throws IOException {
        synchronized (STORAGE_LOCK) {
            read(id, target);
            Files.delete(draftFile(id));
        }
    }

    private Path draftFile(String id) throws IOException {
        if (id == null || !id.matches("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Invalid ordinary-form draft ID");
        }
        if (Files.isSymbolicLink(storage)) {
            throw new IOException("Ordinary-form draft directory is linked");
        }
        return storage.resolve(id + ".json");
    }
}

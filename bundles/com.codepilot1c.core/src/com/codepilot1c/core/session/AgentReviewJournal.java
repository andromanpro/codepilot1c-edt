// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Predicate;

import com.codepilot1c.core.agent.prompts.SystemPromptAssembler.PromptAssembly;
import com.codepilot1c.core.internal.VibeCorePlugin;
import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.model.LlmMessage;
import com.codepilot1c.core.model.LlmRequest;
import com.codepilot1c.core.model.ToolDefinition;
import com.google.gson.Gson;

/** Bounded workspace-only review history. It is separate from prompts and tool response bodies. */
public final class AgentReviewJournal {
    private static final int MAX_ENTRIES = 100;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Object LOCK = new Object();
    private static final Gson JSON = new Gson();
    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(AgentReviewJournal.class);
    private final Path directory;

    public record Entry(String task, String tool, AgentSourceChange change) { }

    public record RequestContext(String task, String at, String project, String profile, String provider, String model,
            int systemCharacters, Map<String, Integer> messages, Map<String, Integer> attachments,
            List<String> instructions, List<String> skills, int toolCount, List<String> tools) {
        public static RequestContext capture(String task, String project, String profile, String provider,
                LlmRequest request, PromptAssembly assembly) {
            Map<String, Integer> roles = new TreeMap<>();
            Map<String, Integer> attachments = new TreeMap<>();
            int systemCharacters = 0;
            for (LlmMessage message : request.getMessages()) {
                roles.merge(message.getRole().getValue(), 1, Integer::sum);
                if (message.getRole() == LlmMessage.Role.SYSTEM && message.getContent() != null) {
                    systemCharacters += message.getContent().length();
                }
                message.getAttachments().forEach(attachment ->
                        attachments.merge(attachment.getKind().name(), 1, Integer::sum));
            }
            var instructions = java.util.stream.Stream.concat(assembly.agentsLayers().stream(), assembly.codeLayers().stream())
                    .limit(32).map(layer -> layer.kind().name() + " · " + fileName(layer.sourcePath())
                            + " · " + label(layer.status()) + " · " + layer.readBytes() + "/" + layer.sizeBytes() + " B")
                    .toList();
            var skills = assembly.skills().stream().limit(32).map(skill -> label(skill.name())).toList();
            List<ToolDefinition> tools = request.hasTools() ? request.getTools() : List.of();
            return new RequestContext(task, Instant.now().toString(), fileName(project), label(profile), label(provider),
                    label(request.getModel()), systemCharacters, roles, attachments, instructions, skills, tools.size(),
                    tools.stream().limit(128).map(tool -> label(tool.getName())).toList());
        }

        private static String fileName(String path) {
            if (path == null) return "";
            int separator = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
            return label(path.substring(separator + 1));
        }

        private static String label(String value) {
            if (value == null) return "";
            return value.substring(0, Math.min(160, value.length())).replaceAll("\\p{Cntrl}", " ");
        }
    }

    public record WorkerTask(String id, String status, String request, String questionId,
            String question, String evidence, String impact, String options) { }

    public AgentReviewJournal(Path directory) {
        this.directory = Objects.requireNonNull(directory);
    }

    public static AgentReviewJournal currentWorkspace() {
        var plugin = VibeCorePlugin.getDefault();
        if (plugin == null) {
            throw new IllegalStateException("EDT plug-in state is unavailable");
        }
        return new AgentReviewJournal(plugin.getStateLocation().toFile().toPath().resolve("agent-review"));
    }

    public static void record(String owner, String task, String tool, AgentSourceChange change) {
        if (change == null || VibeCorePlugin.getDefault() == null) {
            return;
        }
        try {
            currentWorkspace().append(owner, new Entry(task, tool, change));
        } catch (IOException | RuntimeException error) {
            LOG.warn("Agent review evidence could not be saved: %s", error.getClass().getSimpleName());
        }
    }

    public void append(String owner, Entry entry) throws IOException {
        Objects.requireNonNull(entry.change());
        synchronized (LOCK) {
            var entries = new ArrayList<>(read(owner));
            entries.add(entry);
            write(path(owner), entries);
        }
    }

    public static void recordRequest(String owner, RequestContext request) {
        if (VibeCorePlugin.getDefault() == null) return;
        try {
            currentWorkspace().appendRequest(owner, request);
        } catch (IOException | RuntimeException error) {
            LOG.warn("Agent request summary could not be saved: %s", error.getClass().getSimpleName());
        }
    }

    public void appendRequest(String owner, RequestContext request) throws IOException {
        synchronized (LOCK) {
            var entries = new ArrayList<>(readRequests(owner));
            if (entries.stream().noneMatch(entry -> entry.task().equals(request.task()))) {
                entries.add(request);
                write(requestPath(owner), entries);
            }
        }
    }

    public List<RequestContext> readRequests(String owner) throws IOException {
        return read(requestPath(owner), RequestContext[].class, entry -> entry.task() != null
                && entry.messages() != null && entry.attachments() != null && entry.instructions() != null
                && entry.skills() != null && entry.tools() != null);
    }

    private Path requestPath(String owner) throws IOException {
        return path(owner).resolveSibling(owner + ".requests.json");
    }

    private void write(Path file, List<?> entries) throws IOException {
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
        byte[] bytes = encode(entries);
        while (bytes.length > MAX_BYTES && entries.size() > 1) {
            entries.remove(0);
            bytes = encode(entries);
        }
        if (bytes.length > MAX_BYTES) throw new IOException("Review entry exceeds the workspace history limit");
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "review-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public List<Entry> readProject(String owner, String projectLocation) throws IOException {
        return read(owner).stream().filter(entry -> projectLocation.equals(entry.change().projectLocation())).toList();
    }

    public List<Entry> read(String owner) throws IOException {
        return read(path(owner), Entry[].class, entry -> entry.change() != null);
    }

    private static <T> List<T> read(Path file, Class<T[]> arrayType, Predicate<T> valid) throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid review history file");
        }
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new IOException("Review history exceeds the workspace limit");
            }
            T[] entries = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), arrayType);
            if (entries == null) {
                return List.of();
            }
            if (entries.length > MAX_ENTRIES || Arrays.stream(entries).anyMatch(
                    entry -> entry == null || !valid.test(entry))) {
                throw new IOException("Invalid review history entries");
            }
            return List.copyOf(Arrays.asList(entries));
        }
    }

    private Path path(String owner) throws IOException {
        if (owner == null || !owner.matches("(chat|worker)-[a-zA-Z0-9_-]{1,100}")) {
            throw new IllegalArgumentException("Invalid review history owner");
        }
        if (Files.isSymbolicLink(directory)) {
            throw new IOException("Invalid review history directory");
        }
        return directory.resolve(owner + ".json");
    }

    private static byte[] encode(List<?> entries) {
        return JSON.toJson(entries).getBytes(StandardCharsets.UTF_8);
    }
}

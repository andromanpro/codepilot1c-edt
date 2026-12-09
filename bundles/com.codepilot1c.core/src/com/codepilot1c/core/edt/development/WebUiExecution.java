// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.codepilot1c.core.edt.infobase.InfobaseWorkflow;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.ToNumberPolicy;

/** Owns the browser runner and the exact publication lease for one web UI attempt. */
final class WebUiExecution {
    private static final int OUTPUT_LIMIT = 1024 * 1024;
    private static final String PROTOCOL = "codepilot-web-scenario/1";
    private static final String STEPS = "steps";
    private static final String HIGHLIGHT_ELEMENTS = "highlight_elements";
    private static final String ORIGINAL_SUFFIX = "-original.png";
    private static final String ANNOTATION_SUFFIX = "-annotated.png";
    private static final Set<String> RESOURCE_NAMES = Set.of("web_scenario.py", "web_observation.js");
    private static final Gson JSON = new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();

    private WebUiExecution() { }

    static Map<String, Object> run(Path root, Map<String, Object> request, UiRunService.WebProgress progress,
            CancellationToken token) throws Exception {
        var runtime = new EdtRuntimeService();
        String project = (String) request.get("project");
        String base = (String) request.get("base_uuid");
        String application = (String) request.get("application_id");
        String binding = (String) request.get("expected_binding");
        var initial = runtime.resolveBoundWebClient(project, application, base, binding);
        Path python = executable("codepilot.web.python", Set.of("python.exe"));
        Path browser = executable("codepilot.web.browser", Set.of("msedge.exe", "chrome.exe", "chromium.exe"));
        try (var lease = InfobaseWorkflow.useInfobase(project, initial.base())) {
            var target = runtime.resolveBoundWebClient(project, initial.applicationId(), base, binding);
            if (!target.info().serverRunning()) throw new IllegalStateException("Start the assigned web publication first");
            var access = runtime.resolveAccessSettings(target.base());
            if (access != null && access.isOsAuthentication()) {
                throw new IllegalStateException("The web runner requires an infobase user or a guest publication");
            }
            int seconds = DirectClientTiming.seconds(request);
            var payload = new LinkedHashMap<String,Object>(Map.of("publication_url", target.info().webClientUrl(), "browser_executable", browser.toString(),
                    "username", access == null ? "" : Objects.toString(access.getUserName(), ""),
                    "password", access == null ? "" : Objects.toString(access.getPassword(), ""),
                    STEPS, request.get(STEPS), "timeout_ms", Math.min(seconds, 10) * 1000));
            if (!expectedEvidenceFiles(request).isEmpty()) {
                payload.put("evidence_dir", Files.createTempDirectory(root, "web-evidence-").toRealPath().toString());
            }
            progress.update("web_bound", Map.of("application_id", target.applicationId(), "binding", target.binding()));
            return execute(root, python, payload, seconds, progress, token);
        }
    }

    static Map<String, Object> execute(Path root, Path python, Map<String, Object> payload, int seconds,
            UiRunService.WebProgress progress, CancellationToken token) throws Exception {
        byte[] request = JSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        if (request.length > 256 * 1024) throw new IllegalArgumentException("Web request exceeds 256 KiB");
        checkCancellation(token);
        String directoryName = "web-runner-" + java.util.UUID.randomUUID();
        Path directory = runnerDirectory(root, directoryName);
        progress.update("web_storage", Map.of("directory", directoryName));
        Files.createDirectory(directory);
        Process process = null;
        boolean dispatched = false;
        var children = new LinkedHashSet<ProcessHandle>();
        try {
            for (String name : RESOURCE_NAMES) {
                try (var source = WebUiExecution.class.getResourceAsStream("/resources/test-client/" + name)) {
                    if (source == null) throw new IOException("Packaged web runner resource missing");
                    Files.copy(source, directory.resolve(name));
                }
            }
            var builder = new ProcessBuilder(python.toString(), "-P", "-X", "utf8",
                    directory.resolve("web_scenario.py").toString(), "--owned-session");
            builder.directory(directory.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            var environment = RunnerEnvironment.isolated(builder.environment());
            builder.environment().clear();
            builder.environment().putAll(environment);
            checkCancellation(token);
            process = builder.start();
            var owned = process;
            var identity = new LinkedHashMap<>(identity(owned.toHandle()));
            progress.update("web_process", identity);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            var output = owned.getInputStream();
            {
                var hello = await(reader(() -> handshake(output)), owned, children, deadline, token);
                if (!PROTOCOL.equals(hello.get("protocol")) || !"windows_job".equals(hello.get("containment"))) {
                    throw new IllegalStateException("Web runner process containment unavailable");
                }
                identity.put("containment", "windows_job");
                progress.update("web_contained", identity);
                checkCancellation(token);
                progress.update("web_dispatch", Map.of());
                dispatched = true;
                await(reader(() -> {
                    try (var input = owned.getOutputStream()) { input.write(request); }
                    return null;
                }), owned, children, deadline, token);
                var response = await(reader(() -> output.readNBytes(OUTPUT_LIMIT + 1)), owned, children, deadline, token);
                if (response.length > OUTPUT_LIMIT || response.length == 0) throw new IOException("Invalid web runner result size");
                var result = parse(response);
                while (!owned.waitFor(100, TimeUnit.MILLISECONDS)) {
                    checkCancellation(token);
                    if (System.nanoTime() >= deadline) throw new TimeoutException("Web runner did not exit");
                }
                if ((owned.exitValue() == 0) != Boolean.TRUE.equals(result.get("success"))) {
                    throw new IOException("Web runner result does not match its exit code");
                }
                verifyArtifacts(payload, result);
                return result;
            }
        } finally {
            java.util.Arrays.fill(request, (byte) 0);
            boolean cleaned = false;
            try {
                if (stop(process, children)) {
                    deleteRunnerDirectory(directory);
                    cleaned = true;
                }
            } finally {
                progress.update("web_cleanup", Map.of("cleaned", cleaned, "dispatch_claimed", dispatched,
                        "descendants", children.stream().filter(ProcessHandle::isAlive).map(WebUiExecution::identity).toList()));
            }
        }
    }

    private static Set<String> expectedEvidenceFiles(Map<String, Object> request) {
        var files = new LinkedHashSet<String>();
        if (request.get(STEPS) instanceof List<?> steps) {
            for (int index = 0; index < steps.size(); index++) {
                if (steps.get(index) instanceof Map<?, ?> fields && fields.containsKey(HIGHLIGHT_ELEMENTS)) {
                    String prefix = String.format(Locale.ROOT, "step-%02d", index + 1);
                    files.add(prefix + ORIGINAL_SUFFIX);
                    files.add(prefix + ANNOTATION_SUFFIX);
                }
            }
        }
        return files;
    }

    static void verifyArtifacts(Map<String, Object> request, Map<String, Object> result) throws IOException {
        var expected = expectedEvidenceFiles(request);
        if (!(result.getOrDefault("artifacts", List.of()) instanceof List<?> artifacts)
                || artifacts.size() > expected.size()) {
            throw new IOException("Unexpected web screenshot evidence");
        }
        if (Boolean.TRUE.equals(result.get("success")) && artifacts.size() != expected.size()) {
            throw new IOException("Successful web run is missing requested screenshot evidence");
        }
        if (artifacts.isEmpty()) return;
        if (!(request.get("evidence_dir") instanceof String name)) {
            throw new IOException("Unexpected web screenshot evidence");
        }
        Path directory = Path.of(name);
        if (!directory.equals(directory.toRealPath()) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Web evidence directory changed");
        }
        var verified = new LinkedHashMap<String, Map<?, ?>>();
        for (Object item : artifacts) {
            var artifact = verifyArtifact(item, directory, expected);
            if (verified.putIfAbsent(artifact.getKey(), artifact.getValue()) != null) {
                throw new IOException("Duplicate web screenshot evidence");
            }
        }
        verifyAnnotationSources(verified);
    }

    private static Map.Entry<String, Map<?, ?>> verifyArtifact(Object item, Path directory, Set<String> expected)
            throws IOException {
        if (!(item instanceof Map<?, ?> record) || !(record.get("path") instanceof String path)) {
            throw new IOException("Invalid web screenshot receipt");
        }
        Path file = Path.of(path);
        String filename = Objects.toString(file.getFileName(), "");
        if (!directory.equals(file.getParent()) || !expected.contains(filename)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 8 * 1024 * 1024) {
            throw new IOException("Web screenshot path is outside the expected evidence files");
        }
        String role = filename.endsWith(ORIGINAL_SUFFIX) ? "original" : "annotation";
        if (!role.equals(record.get("role"))) throw new IOException("Incorrectly labeled web screenshot evidence");
        if (!evidenceSha256(file).equals(record.get("sha256"))) throw new IOException("Web screenshot SHA-256 mismatch");
        return Map.entry(filename, record);
    }

    private static void verifyAnnotationSources(Map<String, Map<?, ?>> verified) throws IOException {
        for (var entry : verified.entrySet()) {
            String annotated = entry.getKey();
            if (annotated.endsWith(ANNOTATION_SUFFIX)) {
                String original = annotated.substring(0, annotated.length() - ANNOTATION_SUFFIX.length()) + ORIGINAL_SUFFIX;
                var source = verified.get(original);
                if (source == null || !source.get("sha256").equals(entry.getValue().get("source_sha256"))) {
                    throw new IOException("Web screenshot annotation does not match its original");
                }
            }
        }
    }

    private static String evidenceSha256(Path file) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Required SHA-256 implementation is unavailable", impossible);
        }
    }

    static Map<String, Object> cleanupPlan(Path root, String directoryName, Map<String, Object> proof) throws IOException {
        boolean directoryPresent = directoryName != null
                && Files.exists(runnerDirectory(root, directoryName), LinkOption.NOFOLLOW_LINKS);
        return Map.of("runner_alive", owner(proof).isPresent(), "pid", proof.getOrDefault("pid", 0),
                "started_at", proof.getOrDefault("started_at", ""), "directory_recorded", directoryName != null,
                "directory_present", directoryPresent, "known_descendants", descendants(proof).size());
    }

    static Map<String, Object> captureCleanupProof(Map<String, Object> proof) {
        var updated = new LinkedHashMap<>(proof);
        var children = new LinkedHashSet<>(descendants(proof));
        owner(proof).ifPresent(handle -> handle.descendants().filter(ProcessHandle::isAlive)
                .map(WebUiExecution::identity).forEach(children::add));
        if (children.size() > 256) throw new IllegalStateException("Too many observed web processes");
        updated.put("descendants", List.copyOf(children));
        return updated;
    }

    static boolean cleanupInterrupted(Path root, String directoryName, Map<String, Object> proof,
            boolean dispatched) throws Exception {
        // Old unfinished receipts do not identify their resource directory.
        if (directoryName == null) return false;
        Path directory = runnerDirectory(root, directoryName);
        var process = owner(proof);
        var children = descendants(proof);
        if (!"windows_job".equals(proof.get("containment")) && (dispatched || !children.isEmpty())) {
            return false;
        }
        if (process.isPresent()) {
            var handle = process.get();
            handle.destroyForcibly();
            handle.onExit().get(5, TimeUnit.SECONDS);
        } else if (!proof.containsKey("pid") && Files.exists(directory.resolve("web_scenario.py"))) {
            // A crash may have happened between ProcessBuilder.start and recording its PID.
            return false;
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (children.stream().anyMatch(child -> owner(child).isPresent())) {
            if (System.nanoTime() >= deadline) return false;
            Thread.sleep(50);
        }
        deleteRunnerDirectory(directory);
        return true;
    }

    private static Path runnerDirectory(Path root, String directoryName) throws IOException {
        if (!directoryName.matches("web-runner-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw new IllegalStateException("Invalid web runner directory");
        }
        Path directory = root.resolve(directoryName);
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                && (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    || !directory.equals(directory.toRealPath()))) {
            throw new IllegalStateException("Web runner directory changed");
        }
        return directory;
    }

    private static void deleteRunnerDirectory(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        runnerDirectory(directory.getParent(), directory.getFileName().toString());
        try (var files = Files.list(directory)) {
            for (Path file : files.limit(RESOURCE_NAMES.size() + 1L).toList()) {
                if (!RESOURCE_NAMES.contains(file.getFileName().toString())
                        || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalStateException("Unexpected file in web runner directory");
                }
            }
        }
        for (String name : RESOURCE_NAMES) Files.deleteIfExists(directory.resolve(name));
        Files.delete(directory);
    }

    private static Map<String, Object> identity(ProcessHandle handle) {
        return Map.of("pid", handle.pid(), "started_at", handle.info().startInstant().orElseThrow().toString());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> descendants(Map<String, Object> proof) {
        return proof.get("descendants") instanceof List<?> children ? (List<Map<String, Object>>) children : List.of();
    }

    private static java.util.Optional<ProcessHandle> owner(Map<String, Object> proof) {
        if (!(proof.get("pid") instanceof Number pid)) return java.util.Optional.empty();
        Instant expected = Instant.parse((String) proof.get("started_at"));
        return ProcessHandle.of(pid.longValue()).filter(ProcessHandle::isAlive).filter(handle ->
                expected.equals(handle.info().startInstant().orElseThrow()));
    }

    private static boolean stop(Process process, Set<ProcessHandle> children) throws InterruptedException {
        if (process == null) return true;
        if (process.isAlive()) {
            process.descendants().forEach(children::add);
            process.destroyForcibly();
            if (!process.waitFor(5, TimeUnit.SECONDS)) return false;
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (children.stream().anyMatch(ProcessHandle::isAlive) && System.nanoTime() < end) {
            Thread.sleep(50);
        }
        return children.stream().noneMatch(ProcessHandle::isAlive);
    }

    private static Path executable(String property, Set<String> names) throws IOException {
        String value = System.getProperty(property);
        if (value == null || value.isBlank() || !Path.of(value).isAbsolute()) {
            throw new IllegalStateException("Configure " + property + " in the EDT launch profile");
        }
        Path path = Path.of(value).toRealPath();
        if (!Files.isRegularFile(path) || !names.contains(path.getFileName().toString().toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("Invalid executable in " + property);
        }
        return path;
    }

    private static Map<String, Object> handshake(InputStream input) throws IOException {
        var line = new ByteArrayOutputStream();
        for (int next; (next = input.read()) >= 0 && line.size() < 4096;) {
            if (next == '\n') return parse(line.toByteArray());
            line.write(next);
        }
        throw new IOException("Web runner did not provide a bounded handshake");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(byte[] data) {
        var result = JSON.fromJson(new String(data, StandardCharsets.UTF_8), LinkedHashMap.class);
        if (result == null) throw new IllegalArgumentException("Missing web runner response");
        return result;
    }

    private static <T> CompletableFuture<T> reader(java.util.concurrent.Callable<T> read) {
        var result = new CompletableFuture<T>();
        Thread thread = new Thread(() -> {
            try { result.complete(read.call()); }
            catch (Exception failure) { result.completeExceptionally(failure); }
        }, "codepilot-web-response");
        thread.setDaemon(true);
        thread.start();
        return result;
    }

    private static <T> T await(CompletableFuture<T> result, Process process, Set<ProcessHandle> children, long deadline,
            CancellationToken token) throws Exception {
        while (System.nanoTime() < deadline) {
            checkCancellation(token);
            process.descendants().forEach(children::add);
            try { return result.get(100, TimeUnit.MILLISECONDS); }
            catch (TimeoutException pending) { /* Check the run deadline and cancellation again. */ }
        }
        throw new TimeoutException("Web UI run timed out");
    }

    private static void checkCancellation(CancellationToken token) {
        if (token.isCancelled()) throw new CancellationException("Web UI run cancelled");
    }
}

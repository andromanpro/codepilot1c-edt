/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** One owned app-server process with bounded JSON-lines and correlated requests. */
final class CodexStdioClient implements AutoCloseable {
    private final Process process;
    private final BufferedWriter input;
    private final ArrayBlockingQueue<JsonObject> events = new ArrayBlockingQueue<>(256);
    private final ArrayBlockingQueue<String> outgoing = new ArrayBlockingQueue<>(16);
    private final Map<String, CompletableFuture<JsonObject>> requests = new ConcurrentHashMap<>();
    private final java.util.Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicBoolean aborted = new AtomicBoolean();
    private final Object admission = new Object();
    private final Thread writer;
    private final Thread reader;
    private final Thread errors;
    private volatile IOException failure;
    private volatile boolean closing;
    private volatile boolean brokenInput;

    CodexStdioClient(List<String> command, Path cwd, Map<String, String> environment) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile());
        builder.environment().putAll(environment);
        builder.environment().remove("CODEPILOT_JIRA_TOKEN");
        process = builder.start();
        input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        writer = new Thread(this::write, "Codex-worker-input");
        reader = new Thread(this::read, "Codex-worker-stdio");
        errors = new Thread(() -> drainErrors(cwd.resolve("codex.stderr.log")), "Codex-worker-stderr");
        writer.setDaemon(true);
        reader.setDaemon(true);
        errors.setDaemon(true);
        writer.start();
        reader.start();
        errors.start();
    }

    CompletableFuture<JsonObject> request(String method, JsonObject parameters) {
        String id = Long.toString(sequence.incrementAndGet());
        CompletableFuture<JsonObject> response = new CompletableFuture<>();
        requests.put(id, response);
        CompletableFuture<JsonObject> result = response.orTimeout(30, TimeUnit.SECONDS).whenComplete((value, error) -> {
            requests.remove(id, response);
            if (error instanceof TimeoutException) fail(new IOException("Codex request timed out", error));
        });
        JsonObject message = new JsonObject();
        message.addProperty("id", id);
        message.addProperty("method", method);
        message.add("params", parameters);
        try { send(message); }
        catch (IOException unavailable) { response.completeExceptionally(unavailable); }
        return result;
    }

    long pid() { return process.pid(); }

    void notify(String method, JsonObject parameters) throws IOException {
        JsonObject message = new JsonObject();
        message.addProperty("method", method);
        message.add("params", parameters);
        send(message);
    }

    void respond(JsonElement id, JsonObject result) throws IOException {
        JsonObject message = new JsonObject();
        message.add("id", id.deepCopy());
        message.add("result", result);
        send(message);
    }

    JsonObject event(Duration timeout) throws IOException, InterruptedException {
        if (failure != null) throw failure;
        JsonObject message = events.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (failure != null) throw failure;
        return message;
    }

    private void send(JsonObject message) throws IOException {
        String line = message.toString();
        if (line.length() > 2 * 1024 * 1024) throw new IOException("Codex message exceeds its size limit");
        synchronized (admission) {
            if (failure != null) throw failure;
            if (closing) throw new IOException("Codex input is closing");
            if (!process.isAlive()) throw new IOException("Codex process has exited");
            if (outgoing.offer(line)) return;
        }
        IOException overflow = new IOException("Codex outgoing queue overflow");
        fail(overflow);
        throw overflow;
    }

    private void write() {
        try {
            while (true) {
                String line = outgoing.take();
                if (line.isEmpty()) break;
                input.write(line);
                input.newLine();
                input.flush();
            }
        } catch (IOException error) {
            brokenInput = true;
            fail(new IOException("Codex input stream failed", error));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(new IOException("Codex input writer interrupted", interrupted));
        } finally {
            try { input.close(); }
            catch (IOException unavailable) { brokenInput = true; }
        }
    }

    private void read() {
        try (BufferedReader output = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = boundedLine(output)) != null) {
                JsonObject message = JsonParser.parseString(line).getAsJsonObject();
                if (!message.has("method") && message.has("id")) {
                    CompletableFuture<JsonObject> pending = requests.remove(message.get("id").getAsString());
                    if (pending == null) throw new IOException("Unexpected Codex response identity");
                    if (message.has("error") || !message.has("result") || !message.get("result").isJsonObject()) {
                        pending.completeExceptionally(new IOException("Codex request failed"));
                    } else pending.complete(message.getAsJsonObject("result"));
                } else if (!message.has("method") || !events.offer(message)) {
                    throw new IOException("Invalid or overflowing Codex event stream");
                }
            }
            IOException closed = new IOException("Codex event stream closed");
            if (closing) recordFailure(closed);
            else fail(closed);
        } catch (IOException | RuntimeException error) {
            fail(new IOException("Codex event stream failed"));
        }
    }

    private void drainErrors(Path log) {
        try (BufferedReader output = new BufferedReader(new InputStreamReader(
                process.getErrorStream(), StandardCharsets.UTF_8));
                BufferedWriter saved = Files.newBufferedWriter(log, StandardCharsets.UTF_8)) {
            int retained = 0;
            String line;
            while ((line = boundedLine(output)) != null) {
                if (retained < 4 * 1024 * 1024) {
                    saved.write(line);
                    saved.newLine();
                    saved.flush();
                    retained += line.length() + 1;
                }
            }
        } catch (IOException error) {
            fail(new IOException("Codex stderr stream failed"));
        }
    }

    private static String boundedLine(BufferedReader output) throws IOException {
        StringBuilder line = new StringBuilder();
        int character;
        while ((character = output.read()) != -1) {
            if (character == '\n') return line.toString();
            if (line.length() >= 2 * 1024 * 1024) throw new IOException("Codex message exceeds its size limit");
            if (character != '\r') line.append((char) character);
        }
        return line.isEmpty() ? null : line.toString();
    }

    private void fail(IOException error) {
        synchronized (admission) {
            if (failure == null) failure = error;
        }
        if (aborted.compareAndSet(false, true)) {
            descendants.addAll(process.descendants().toList());
            descendants.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
        recordFailure(error);
    }

    private void recordFailure(IOException error) {
        synchronized (admission) {
            if (failure == null) failure = error;
            outgoing.clear();
            outgoing.offer("");
        }
        requests.values().forEach(pending -> pending.completeExceptionally(failure));
        events.offer(new JsonObject());
    }

    @Override public void close() throws IOException, InterruptedException {
        descendants.addAll(process.descendants().toList());
        boolean queuedClose;
        synchronized (admission) {
            closing = true;
            queuedClose = outgoing.offer("");
        }
        if (!queuedClose) fail(new IOException("Codex input cannot close gracefully"));
        try {
            boolean forced = aborted.get();
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                forced = true;
                descendants.addAll(process.descendants().toList());
                descendants.forEach(ProcessHandle::destroyForcibly);
                process.destroy();
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                }
            }
            for (ProcessHandle child : descendants) {
                if (child.isAlive()) {
                    forced = true;
                    child.destroy();
                    try { child.onExit().get(5, TimeUnit.SECONDS); }
                    catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException timeout) {
                        child.destroyForcibly();
                    }
                }
            }
            writer.join(5000);
            reader.join(5000);
            errors.join(5000);
            if (brokenInput || forced || aborted.get() || process.isAlive() || process.exitValue() != 0
                    || writer.isAlive() || reader.isAlive() || errors.isAlive()
                    || descendants.stream().anyMatch(ProcessHandle::isAlive)) {
                throw new IOException("Codex process cleanup requires verification");
            }
        } catch (InterruptedException interrupted) {
            descendants.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw interrupted;
        }
    }
}

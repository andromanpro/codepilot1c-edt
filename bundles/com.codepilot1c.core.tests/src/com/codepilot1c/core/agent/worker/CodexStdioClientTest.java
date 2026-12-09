/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CodexStdioClientTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test(timeout = 45000) public void blockedPipeLeavesSubmissionAndCancellationBounded() throws Exception {
        Path root = temporary.newFolder().toPath();
        CodexStdioClient client = client(root, "stalled");
        ProcessHandle peer = ProcessHandle.of(client.pid()).orElseThrow();
        ExecutorService submissions = Executors.newFixedThreadPool(2, action -> {
            Thread thread = new Thread(action, "Codex-stdio-test-submission");
            thread.setDaemon(true);
            return thread;
        });
        try {
            awaitReady(root);
            JsonObject large = new JsonObject();
            large.addProperty("payload", "x".repeat(1024 * 1024));
            CompletableFuture<JsonObject> request = submissions.submit(() -> client.request("large", large))
                    .get(2, TimeUnit.SECONDS);
            CompletableFuture<JsonObject> cancellation = submissions.submit(() -> client.request("turn/interrupt", new JsonObject()))
                    .get(2, TimeUnit.SECONDS);
            ExecutionException failure = assertThrows(ExecutionException.class, () -> request.get(35, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof TimeoutException);
            assertThrows(ExecutionException.class, () -> cancellation.get(3, TimeUnit.SECONDS));
            peer.onExit().get(3, TimeUnit.SECONDS);
            assertFalse(peer.isAlive());
            assertThrows(IOException.class, client::close);
        } finally {
            // Kill before close so this test also terminates against the synchronous baseline.
            if (peer.isAlive()) peer.destroyForcibly();
            submissions.shutdownNow();
            submissions.awaitTermination(3, TimeUnit.SECONDS);
            try { client.close(); } catch (IOException expectedAfterAbort) { }
        }
    }

    @Test(timeout = 10000) public void correlatedWritesDrainBeforeGracefulEof() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (CodexStdioClient client = client(root, "responsive")) {
            awaitReady(root);
            assertTrue(client.request("ping", new JsonObject()).get(3, TimeUnit.SECONDS).get("received").getAsBoolean());
            JsonObject call = client.event(Duration.ofSeconds(3));
            assertNotNull(call);
            assertEquals("server-call", call.get("id").getAsString());
            client.respond(call.get("id"), new JsonObject());
            client.notify("finished", new JsonObject());
        }
        assertTrue(Files.isRegularFile(root.resolve("server-response")));
        assertTrue(Files.isRegularFile(root.resolve("notification")));
        assertTrue(Files.isRegularFile(root.resolve("closed")));
    }

    @Test(timeout = 10000) public void outgoingOverflowAbortsWithoutBlockingTheCaller() throws Exception {
        Path root = temporary.newFolder().toPath();
        CodexStdioClient client = client(root, "stalled");
        ProcessHandle peer = ProcessHandle.of(client.pid()).orElseThrow();
        ExecutorService submission = Executors.newSingleThreadExecutor(action -> {
            Thread thread = new Thread(action, "Codex-stdio-test-overflow");
            thread.setDaemon(true);
            return thread;
        });
        try {
            awaitReady(root);
            JsonObject large = new JsonObject();
            large.addProperty("payload", "x".repeat(1024 * 1024));
            IOException failure = submission.submit(() -> assertThrows(IOException.class, () -> {
                for (int index = 0; index < 32; index++) client.notify("queued", large);
            })).get(2, TimeUnit.SECONDS);
            assertEquals("Codex outgoing queue overflow", failure.getMessage());
            peer.onExit().get(3, TimeUnit.SECONDS);
            assertFalse(peer.isAlive());
        } finally {
            if (peer.isAlive()) peer.destroyForcibly();
            submission.shutdownNow();
            submission.awaitTermination(3, TimeUnit.SECONDS);
            try { client.close(); } catch (IOException expectedAfterAbort) { }
        }
    }

    private CodexStdioClient client(Path root, String mode) throws Exception {
        String executable = System.getProperty("os.name", "").startsWith("Windows") ? "java.exe" : "java";
        Path arguments = root.resolve("peer.args");
        var classpath = new LinkedHashSet<String>();
        for (Class<?> type : List.of(FakePeer.class, CodexStdioClient.class, JsonObject.class,
                org.junit.Assert.class, org.hamcrest.Matcher.class)) {
            classpath.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        }
        Files.writeString(arguments, "-Xmx32m\n-XX:ActiveProcessorCount=2\n-classpath\n\""
                + String.join(java.io.File.pathSeparator, classpath).replace('\\', '/') + "\"\n"
                + FakePeer.class.getName() + "\n" + mode + "\n\"" + root.toString().replace('\\', '/') + "\"\n");
        return new CodexStdioClient(List.of(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "@" + arguments), root, Map.of());
    }

    private static void awaitReady(Path root) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!Files.exists(root.resolve("ready")) && System.nanoTime() < deadline) Thread.sleep(10);
        Path errors = root.resolve("codex.stderr.log");
        assertTrue("Owned peer did not start. " + (Files.isRegularFile(errors) ? Files.readString(errors) : "No stderr receipt"),
                Files.exists(root.resolve("ready")));
    }

    public static final class FakePeer {
        public static void main(String[] args) throws Exception {
            Path root = Path.of(args[1]);
            Files.writeString(root.resolve("ready"), "ready");
            if ("stalled".equals(args[0])) {
                Thread.sleep(60000);
                return;
            }
            try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = input.readLine()) != null) {
                    JsonObject message = JsonParser.parseString(line).getAsJsonObject();
                    if (!message.has("method")) {
                        Files.writeString(root.resolve("server-response"), message.get("id").getAsString());
                    } else if (!message.has("id")) {
                        Files.writeString(root.resolve("notification"), message.get("method").getAsString());
                    } else {
                        JsonObject reply = new JsonObject();
                        reply.add("id", message.get("id"));
                        JsonObject result = new JsonObject();
                        result.addProperty("received", true);
                        reply.add("result", result);
                        System.out.println(reply);
                        JsonObject call = new JsonObject();
                        call.addProperty("method", "item/tool/call");
                        call.addProperty("id", "server-call");
                        call.add("params", new JsonObject());
                        System.out.println(call);
                        System.out.flush();
                    }
                }
            } finally { Files.writeString(root.resolve("closed"), "closed"); }
        }
    }
}

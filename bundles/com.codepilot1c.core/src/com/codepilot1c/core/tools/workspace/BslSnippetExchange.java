// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.UUID;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/** Carries one explicitly requested snippet to the receiver in one YAxUnit run. */
final class BslSnippetExchange {
    static final String JUNIT_NAME = "codepilot-snippet-junit.xml";
    static final String REQUEST_NAME = "codepilot-snippet-input.json";
    static final String RESULT_NAME = "codepilot-snippet-result.json";
    static final int MAX_SOURCE_BYTES = 65536;
    private static final int MAX_RECEIPT_BYTES = 1048576;
    private static final String PROTOCOL = "codepilot-snippet-v1";

    private final String ownedBaseId;
    private final String source;
    private final String requestId = UUID.randomUUID().toString();
    private Path directory;

    BslSnippetExchange(String ownedBaseId, String source) {
        if (!UUID.fromString(ownedBaseId).toString().equals(ownedBaseId)) {
            throw new IllegalArgumentException("owned_base_id must be a canonical UUID");
        }
        if (source.isBlank() || source.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_BYTES) {
            throw new IllegalArgumentException("snippet must contain 1 to " + MAX_SOURCE_BYTES + " UTF-8 bytes");
        }
        this.ownedBaseId = ownedBaseId;
        this.source = source;
    }

    String ownedBaseId() {
        return ownedBaseId;
    }

    void writeRequest(Path runDirectory) throws IOException {
        Path path = runDirectory.toAbsolutePath().normalize();
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())
                || Files.exists(path.resolve(RESULT_NAME), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The snippet run directory is linked, missing, or contains a prior result");
        }
        JsonObject input = new JsonObject();
        input.addProperty("protocol", PROTOCOL);
        input.addProperty("request_id", requestId);
        input.addProperty("source", source);
        Path file = path.resolve(REQUEST_NAME);
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            directory = path;
            writer.write(input.toString());
        }
    }

    JsonObject readResult() throws IOException {
        if (directory == null || !directory.equals(directory.toRealPath())) {
            throw new IOException("The snippet request directory is unknown or its identity changed");
        }
        Path resultFile = directory.resolve(RESULT_NAME);
        if (!Files.isRegularFile(resultFile, LinkOption.NOFOLLOW_LINKS)
                || Files.size(resultFile) > MAX_RECEIPT_BYTES) {
            throw new IOException("The snippet receiver did not produce a bounded result");
        }
        try (var stream = Files.newInputStream(resultFile, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(MAX_RECEIPT_BYTES + 1);
            if (bytes.length > MAX_RECEIPT_BYTES) {
                throw new IOException("The snippet result exceeds its size limit");
            }
            JsonObject receipt = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!receipt.keySet().equals(Set.of("protocol", "request_id", "value"))
                    || !PROTOCOL.equals(string(receipt, "protocol")) || !requestId.equals(string(receipt, "request_id"))
                    || string(receipt, "value") == null) {
                throw new IOException("The snippet result differs from the active request");
            }
            return receipt;
        } catch (JsonParseException | IllegalStateException badReceipt) {
            throw new IOException("The snippet result is not a valid JSON receipt", badReceipt);
        }
    }

    private static String string(JsonObject object, String name) {
        var value = object.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    boolean clearRequest() {
        if (directory == null) {
            return true;
        }
        try {
            if (!directory.equals(directory.toRealPath())) {
                return false;
            }
            Files.deleteIfExists(directory.resolve(REQUEST_NAME));
            return true;
        } catch (IOException error) {
            return false;
        }
    }
}

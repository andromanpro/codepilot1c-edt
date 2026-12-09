/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.cli.command;

import java.io.CharArrayReader;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;

import com.codepilot1c.runtime.agent.JobScopedMcpToolRuntime;
import com.codepilot1c.runtime.mcp.McpClientConfig;
import com.codepilot1c.runtime.provider.ProviderConfiguration;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** One explicit private job bootstrap. No ambient provider or credential configuration is read. */
final class WorkerJobBootstrap implements AutoCloseable {
    private static final Set<String> FIELDS = Set.of("schema_version", "protocol_version", "endpoint", "capability",
            "job_id", "attempt", "lease_id", "specification_sha256", "catalog_sha256", "deadline_epoch_ms", "max_steps", "timeout_ms", "controller");
    private static final Set<String> CONTROLLER_FIELDS = Set.of("kind", "provider_id", "model", "runtime_jar", "runtime_sha256",
            "recorder_endpoint", "reasoning_effort", "max_output_tokens", "network_route", "proxy_uri",
            "profile_manifest_sha256", "working_directory", "output_directory");
    private static final long MAX_JAR_BYTES = 256L * 1024 * 1024;
    private final char[] capability;
    private final JobScopedMcpToolRuntime.Identity identity;
    private final URI endpoint;
    private final URI recorder;
    private final Path output;
    private final String profileHash;
    private final long deadline;
    private boolean closed;

    private WorkerJobBootstrap(JsonObject value, Path bootstrapPath, Path executingJar) throws Exception {
        require(value.keySet().equals(FIELDS) && integer(value, "schema_version") == 1
                && integer(value, "protocol_version") == 1, "INVALID_BOOTSTRAP");
        String secret = text(value, "capability");
        require(secret.matches("[a-f0-9]{64}"), "INVALID_BOOTSTRAP_CAPABILITY");
        capability = secret.toCharArray();
        value.remove("capability");
        boolean success = false;
        try {
            identity = new JobScopedMcpToolRuntime.Identity(text(value, "job_id"), text(value, "lease_id"),
                    Math.toIntExact(integer(value, "attempt")), digest(value, "specification_sha256"), digest(value, "catalog_sha256"),
                    Math.toIntExact(integer(value, "max_steps")), integer(value, "timeout_ms"), integer(value, "deadline_epoch_ms"));
            long remaining = Math.min(identity.timeoutMillis(), identity.deadlineEpochMillis() - System.currentTimeMillis());
            require(remaining > 0, "WORKER_LEASE_EXPIRED");
            deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(remaining);
            endpoint = loopback(text(value, "endpoint"));
            require(endpoint.getPath().equals("/worker/" + identity.jobId() + "/" + identity.leaseId() + "/mcp"), "INVALID_WORKER_ENDPOINT");
            JsonObject controller = value.getAsJsonObject("controller");
            require(controller != null && controller.keySet().equals(CONTROLLER_FIELDS)
                    && safeText(controller.toString()) && "runtime-agent".equals(text(controller, "kind"))
                    && text(controller, "provider_id").matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}")
                    && "deepseek/deepseek-v4.1-flash".equals(text(controller, "model"))
                    && "none".equals(text(controller, "reasoning_effort")) && integer(controller, "max_output_tokens") == 2048
                    && "system-proxy".equals(text(controller, "network_route")), "INVALID_RUNTIME_PROFILE");
            recorder = loopback(text(controller, "recorder_endpoint"));
            URI proxy = URI.create(text(controller, "proxy_uri"));
            require("http".equals(proxy.getScheme()) && proxy.getHost() != null && proxy.getPort() > 0 && proxy.getPort() <= 65535
                    && proxy.getUserInfo() == null && proxy.getQuery() == null && proxy.getFragment() == null
                    && (proxy.getPath().isEmpty() || "/".equals(proxy.getPath())), "INVALID_PROXY_PROFILE");
            profileHash = digest(controller, "profile_manifest_sha256");
            Path jar = absolute(controller, "runtime_jar");
            require(executingJar != null && jar.toRealPath().equals(executingJar.toRealPath()), "RUNTIME_JAR_IDENTITY_MISMATCH");
            verifyJar(jar, digest(controller, "runtime_sha256"));
            Path working = absolute(controller, "working_directory").toRealPath();
            output = absolute(controller, "output_directory").toRealPath();
            require(Files.isDirectory(working) && Files.isDirectory(output) && !output.equals(working)
                    && output.startsWith(working) && bootstrapPath.toRealPath().getParent().equals(working), "INVALID_WORKER_DIRECTORY");
            success = true;
        } finally { if (!success) Arrays.fill(capability, '\0'); }
    }

    static WorkerJobBootstrap read(Path path) {
        try {
            URI location = AgentWorkerCommand.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            return read(path, Path.of(location));
        } catch (Exception failure) { throw new IllegalStateException("WORKER_BOOTSTRAP_FAILED"); }
    }

    static WorkerJobBootstrap read(Path path, Path executingJar) {
        char[] content = null;
        try {
            require(path != null && path.isAbsolute(), "ABSOLUTE_BOOTSTRAP_REQUIRED");
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            content = PrivateUtf8SecretReader.read(path, 64 * 1024);
            JsonObject value = JsonParser.parseReader(new CharArrayReader(content)).getAsJsonObject();
            require(same(before, Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)), "BOOTSTRAP_CHANGED");
            return new WorkerJobBootstrap(value, path, executingJar);
        } catch (Exception failure) { throw new IllegalStateException("WORKER_BOOTSTRAP_FAILED"); }
        finally { if (content != null) Arrays.fill(content, '\0'); }
    }

    JobScopedMcpToolRuntime.Identity identity() { return identity; }
    Path output() { return output; }
    String profileHash() { return profileHash; }
    Duration remaining() {
        long nanos = deadline - System.nanoTime();
        require(nanos > 0 && !closed, "WORKER_LEASE_EXPIRED");
        return Duration.ofNanos(nanos);
    }
    McpClientConfig mcpConfiguration() {
        return McpClientConfig.builder(endpoint).bearerToken(capability).connectTimeout(Duration.ofSeconds(2))
                .requestTimeout(Duration.ofSeconds(2)).protocolPreferences(java.util.List.of("2025-11-25")).build();
    }
    ProviderConfiguration providerConfiguration() {
        return ProviderConfiguration.builder().id("job-recorder").displayName("Job recorder")
                .baseUri(recorder).defaultModel("deepseek/deepseek-v4.1-flash").connectTimeout(Duration.ofSeconds(2))
                .requestTimeout(remaining().plusSeconds(1)).build();
    }
    synchronized boolean safeText(String value) {
        if (value == null || closed || value.indexOf('\0') >= 0) return false;
        for (int start = 0; start + capability.length <= value.length(); start++) {
            int index = 0;
            while (index < capability.length && Character.toLowerCase(value.charAt(start + index)) == capability[index]) index++;
            if (index == capability.length) return false;
        }
        return true;
    }
    @Override public synchronized void close() { Arrays.fill(capability, '\0'); closed = true; }
    @Override public String toString() { return "WorkerJobBootstrap{private job, capability=<redacted>}"; }

    private static Path absolute(JsonObject object, String key) throws Exception {
        Path path = Path.of(text(object, key));
        require(path.isAbsolute(), "ABSOLUTE_PROFILE_PATH_REQUIRED");
        for (Path part = path; part != null; part = part.getParent()) require(!Files.isSymbolicLink(part), "SYMLINK_PROFILE_PATH");
        return path;
    }
    private static URI loopback(String value) {
        URI endpoint = URI.create(value);
        require("http".equals(endpoint.getScheme()) && Set.of("127.0.0.1", "localhost", "[::1]", "::1").contains(
                endpoint.getHost() == null ? "" : endpoint.getHost()) && endpoint.getPort() > 0 && endpoint.getPort() <= 65535
                && endpoint.getUserInfo() == null && endpoint.getQuery() == null && endpoint.getFragment() == null, "INVALID_LOOPBACK_ENDPOINT");
        return endpoint;
    }
    private static void verifyJar(Path path, String expected) throws Exception {
        BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        require(before.isRegularFile() && before.size() > 0 && before.size() <= MAX_JAR_BYTES, "INVALID_RUNTIME_JAR");
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        long count = 0;
        try (InputStream stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[64 * 1024];
            for (int size; (size = stream.read(buffer)) != -1;) {
                count += size;
                require(count <= MAX_JAR_BYTES, "INVALID_RUNTIME_JAR");
                hash.update(buffer, 0, size);
            }
        }
        require(count == before.size() && same(before, Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS))
                && HexFormat.of().formatHex(hash.digest()).equals(expected), "RUNTIME_JAR_HASH_MISMATCH");
    }
    private static boolean same(BasicFileAttributes first, BasicFileAttributes second) {
        return second.isRegularFile() && Objects.equals(first.fileKey(), second.fileKey()) && first.size() == second.size()
                && first.lastModifiedTime().equals(second.lastModifiedTime());
    }
    private static String digest(JsonObject value, String key) {
        String result = text(value, key);
        require(result.matches("[a-f0-9]{64}"), "INVALID_BOOTSTRAP_DIGEST");
        return result;
    }
    private static String text(JsonObject value, String key) {
        JsonElement item = value.get(key);
        require(item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString(), "INVALID_BOOTSTRAP_TEXT");
        return item.getAsString();
    }
    private static long integer(JsonObject value, String key) {
        JsonElement item = value.get(key);
        require(item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isNumber(), "INVALID_BOOTSTRAP_INTEGER");
        return item.getAsBigDecimal().longValueExact();
    }
    private static void require(boolean condition, String code) { if (!condition) throw new IllegalStateException(code); }
}

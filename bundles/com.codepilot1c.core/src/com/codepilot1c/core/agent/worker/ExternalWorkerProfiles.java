/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.security.MessageDigest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Strict host-owned launch profiles and content-addressed controller assets. */
final class ExternalWorkerProfiles {
    private static final Set<String> REQUIRED = Set.of("controller", "launcher", "models", "codex_executable",
            "codex_home", "reasoning_effort", "network_route", "proxy_uri");
    private static final Set<String> ALLOWED = Set.of("controller", "launcher", "models", "codex_executable",
            "codex_home", "reasoning_effort", "network_route", "proxy_uri", "controller_script", "controller_sha256",
            "helper_script", "helper_sha256");
    private static final Set<String> RUNTIME_FIELDS = Set.of("controller", "launcher", "models", "runtime_jar",
            "runtime_sha256", "recorder_endpoint", "reasoning_effort", "max_output_tokens", "network_route", "proxy_uri");
    private static final Set<String> DSH_FIELDS = Set.of("controller", "launcher", "models", "node_executable", "dsh_executable",
            "dsh_home", "hermes_home", "project", "reasoning_effort", "network_route", "billing", "controller_script",
            "controller_sha256", "binding_script", "binding_sha256", "headless_script", "headless_sha256", "sdk_manifest", "sdk_manifest_sha256");
    static final long MAX_RUNTIME_JAR_BYTES = 256L * 1024 * 1024;

    record Profile(List<String> launcher, Path script, JsonObject controller, String manifestHash) {
        Profile { launcher = List.copyOf(launcher); controller = controller.deepCopy(); }
        @Override public JsonObject controller() { return controller.deepCopy(); }
        List<String> command(Path bootstrap) {
            List<String> command = new ArrayList<>(launcher);
            if ("runtime-agent".equals(controller.get("kind").getAsString())) {
                command.addAll(List.of("-Xmx512m", "-XX:ActiveProcessorCount=2", "-jar", script.toString(), "agent", "worker"));
            } else {
            command.add(script.toString());
            }
            command.add("--bootstrap");
            command.add(bootstrap.toString());
            return command;
        }
    }

    static Profile load(Path providers, Path state, String providerId, String model) throws IOException {
        try {
            if (!providerId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}")) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            Path root = providers.toRealPath();
            Path manifest = root.resolve("external-workers.json");
            if (Files.isSymbolicLink(manifest) || !Files.isRegularFile(manifest)) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            byte[] bytes = read(manifest);
            JsonObject document = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!document.keySet().equals(Set.of("schema_version", "providers"))
                    || !document.get("schema_version").isJsonPrimitive()
                    || !document.getAsJsonPrimitive("schema_version").isNumber()
                    || document.get("schema_version").getAsBigDecimal().intValueExact() != 1
                    || !document.get("providers").isJsonObject()) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            JsonObject definitions = document.getAsJsonObject("providers");
            if (!definitions.has(providerId) || !definitions.get(providerId).isJsonObject()) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            JsonObject entry = definitions.getAsJsonObject(providerId);
            if ("runtime-agent".equals(text(entry, "controller"))) {
                return runtimeProfile(entry, bytes, manifest, state, providerId, model);
            }
            if ("dsh".equals(text(entry, "controller"))) {
                return dshProfile(entry, bytes, manifest, state, providerId, model);
            }
            if (!entry.keySet().containsAll(REQUIRED) || !ALLOWED.containsAll(entry.keySet())
                    || !"codex-app-server".equals(text(entry, "controller"))) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            if (!PreparedWorkerTask.strings(entry, "models", 500).contains(model)) throw refusal("EXTERNAL_WORKER_MODEL_UNAVAILABLE");
            List<String> launcher = strings(entry, "launcher");
            launcher.set(0, executable(launcher.get(0)).toString());
            Path codex = executable(text(entry, "codex_executable"));
            Path codexHome = Path.of(text(entry, "codex_home"));
            if (!codexHome.isAbsolute() || !Files.isDirectory(codexHome)) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            String effort = text(entry, "reasoning_effort");
            if (!Set.of("low", "medium", "high", "xhigh", "max", "ultra").contains(effort)
                    || !"system-proxy".equals(text(entry, "network_route"))) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            URI proxy = URI.create(text(entry, "proxy_uri"));
            if (!"http".equals(proxy.getScheme()) || proxy.getHost() == null || proxy.getPort() < 1
                    || proxy.getUserInfo() != null || proxy.getQuery() != null || proxy.getFragment() != null) {
                throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            }
            byte[] main;
            byte[] helper;
            if (entry.has("controller_script")) {
                if (!entry.keySet().containsAll(Set.of("controller_sha256", "helper_script", "helper_sha256"))) {
                    throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
                }
                main = checkedAsset(entry, "controller_script", "controller_sha256");
                helper = checkedAsset(entry, "helper_script", "helper_sha256");
            } else {
                if (entry.has("controller_sha256") || entry.has("helper_script") || entry.has("helper_sha256")) {
                    throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
                }
                main = resource("worker/external_codex_worker.py");
                helper = resource("worker/codex_appserver.py");
            }
            String pairHash = WorkerExternalSessions.sha256(hash(main) + "\n" + hash(helper));
            Path assets = privateDirectory(privateDirectory(state).resolve("assets")).resolve(pairHash);
            privateDirectory(assets);
            stage(assets.resolve("external_codex_worker.py"), main);
            stage(assets.resolve("codex_appserver.py"), helper);
            if (!Arrays.equals(bytes, read(manifest))) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
            JsonObject controller = new JsonObject();
            controller.addProperty("kind", "codex-app-server");
            controller.addProperty("provider_id", providerId);
            controller.addProperty("codex_executable", codex.toString());
            controller.addProperty("codex_home", codexHome.toRealPath().toString());
            controller.addProperty("model", model);
            controller.addProperty("reasoning_effort", effort);
            controller.addProperty("network_route", "system-proxy");
            controller.addProperty("proxy_uri", proxy.toString());
            controller.addProperty("controller_sha256", hash(main));
            controller.addProperty("profile_manifest_sha256", hash(bytes));
            return new Profile(launcher, assets.resolve("external_codex_worker.py"), controller, hash(bytes));
        } catch (WorkerExternalSessions.ProtocolException failure) {
            if (failure.code().startsWith("EXTERNAL_WORKER_")) throw failure;
            throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        }
        catch (IOException | RuntimeException failure) { throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE"); }
    }

    private static Profile dshProfile(JsonObject entry, byte[] manifestBytes, Path manifest, Path state,
            String providerId, String model) throws IOException {
        if (!entry.keySet().equals(DSH_FIELDS)) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        if (!PreparedWorkerTask.strings(entry, "models", 500).contains(model)) throw refusal("EXTERNAL_WORKER_MODEL_UNAVAILABLE");
        if (!"glm-5.3-flash".equals(model) || !"direct".equals(text(entry, "network_route"))
                || !"subscription".equals(text(entry, "billing"))
                || !Set.of("low", "medium", "high", "max").contains(text(entry, "reasoning_effort"))) {
            throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        }
        List<String> launcher = strings(entry, "launcher");
        if (!(launcher.size() == 2 && "-B".equals(launcher.get(1))
                || launcher.size() == 3 && "-3.14".equals(launcher.get(1)) && "-B".equals(launcher.get(2)))) {
            throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        }
        launcher.set(0, executable(launcher.get(0)).toString());
        Path node = executable(text(entry, "node_executable"));
        Path dsh = executable(text(entry, "dsh_executable"));
        Path dshHome = Path.of(text(entry, "dsh_home"));
        Path hermesHome = Path.of(text(entry, "hermes_home"));
        String project = text(entry, "project");
        if (!dshHome.isAbsolute() || !hermesHome.isAbsolute() || !Files.isDirectory(dshHome) || !Files.isDirectory(hermesHome)
                || project.isBlank() || project.length() > 120 || project.chars().anyMatch(value -> value < 32)) {
            throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        }
        byte[] main = checkedAsset(entry, "controller_script", "controller_sha256");
        byte[] binding = checkedAsset(entry, "binding_script", "binding_sha256");
        byte[] headless = checkedAsset(entry, "headless_script", "headless_sha256");
        byte[] sdk = checkedAsset(entry, "sdk_manifest", "sdk_manifest_sha256");
        String assetHash = WorkerExternalSessions.sha256(hash(main) + "\n" + hash(binding) + "\n" + hash(headless) + "\n" + hash(sdk));
        Path privateState = privateDirectory(state);
        Path assetRoot = privateDirectory(privateState.resolve("assets"));
        Path assets = privateDirectory(assetRoot.resolve(assetHash));
        if (!assetRoot.getParent().equals(privateState) || !assets.getParent().equals(assetRoot)) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
        Path controllerPath = assets.resolve("external_dsh_worker.py");
        Path bindingPath = assets.resolve("dsh_job_binding.mjs");
        Path headlessPath = assets.resolve("dsh_headless_worker.mjs");
        Path sdkPath = assets.resolve("dsh_worker_sdk_manifest.json");
        stage(controllerPath, main);
        stage(bindingPath, binding);
        stage(headlessPath, headless);
        stage(sdkPath, sdk);
        if (!Arrays.equals(manifestBytes, read(manifest))) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
        JsonObject controller = new JsonObject();
        controller.addProperty("kind", "dsh");
        controller.addProperty("provider_id", providerId);
        controller.addProperty("model", model);
        controller.addProperty("node_executable", node.toString());
        controller.addProperty("dsh_executable", dsh.toString());
        controller.addProperty("dsh_home", dshHome.toRealPath().toString());
        controller.addProperty("hermes_home", hermesHome.toRealPath().toString());
        controller.addProperty("project", project);
        controller.addProperty("reasoning_effort", text(entry, "reasoning_effort"));
        controller.addProperty("network_route", "direct");
        controller.addProperty("billing", "subscription");
        controller.addProperty("controller_script", controllerPath.toString());
        controller.addProperty("controller_sha256", hash(main));
        controller.addProperty("binding_script", bindingPath.toString());
        controller.addProperty("binding_sha256", hash(binding));
        controller.addProperty("headless_script", headlessPath.toString());
        controller.addProperty("headless_sha256", hash(headless));
        controller.addProperty("sdk_manifest", sdkPath.toString());
        controller.addProperty("sdk_manifest_sha256", hash(sdk));
        controller.addProperty("profile_manifest_sha256", hash(manifestBytes));
        return new Profile(launcher, controllerPath, controller, hash(manifestBytes));
    }

    private static Profile runtimeProfile(JsonObject entry, byte[] manifestBytes, Path manifest, Path state,
            String providerId, String model) throws IOException {
        if (!entry.keySet().equals(RUNTIME_FIELDS)) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        if (!PreparedWorkerTask.strings(entry, "models", 500).contains(model)) throw refusal("EXTERNAL_WORKER_MODEL_UNAVAILABLE");
        if (!"deepseek/deepseek-v4.1-flash".equals(model) || !"none".equals(text(entry, "reasoning_effort"))
                || !entry.get("max_output_tokens").isJsonPrimitive() || !entry.getAsJsonPrimitive("max_output_tokens").isNumber()
                || entry.get("max_output_tokens").getAsBigDecimal().intValueExact() != 2048
                || !"system-proxy".equals(text(entry, "network_route"))) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        List<String> launcher = strings(entry, "launcher");
        if (launcher.size() != 1) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        launcher.set(0, executable(launcher.get(0)).toString());
        URI recorder = loopbackEndpoint(text(entry, "recorder_endpoint"));
        URI proxy = URI.create(text(entry, "proxy_uri"));
        if (!"http".equals(proxy.getScheme()) || proxy.getHost() == null || proxy.getPort() < 1 || proxy.getPort() > 65535
                || proxy.getUserInfo() != null || proxy.getQuery() != null || proxy.getFragment() != null
                || !(proxy.getPath().isEmpty() || "/".equals(proxy.getPath()))) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        Path source = Path.of(text(entry, "runtime_jar"));
        String expected = text(entry, "runtime_sha256");
        if (!source.isAbsolute() || !expected.matches("[a-f0-9]{64}")) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        Path privateState = privateDirectory(state);
        Path assetRoot = privateDirectory(privateState.resolve("assets"));
        Path assets = privateDirectory(assetRoot.resolve(expected));
        if (!assetRoot.getParent().equals(privateState) || !assets.getParent().equals(assetRoot)) {
            throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
        }
        Path staged = assets.resolve("codepilot-worker-runtime.jar");
        stageRuntimeJar(source, staged, expected);
        if (!Arrays.equals(manifestBytes, read(manifest))) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
        JsonObject controller = new JsonObject();
        controller.addProperty("kind", "runtime-agent");
        controller.addProperty("provider_id", providerId);
        controller.addProperty("model", model);
        controller.addProperty("runtime_jar", staged.toString());
        controller.addProperty("runtime_sha256", expected);
        controller.addProperty("recorder_endpoint", recorder.toString());
        controller.addProperty("reasoning_effort", "none");
        controller.addProperty("max_output_tokens", 2048);
        controller.addProperty("network_route", "system-proxy");
        controller.addProperty("proxy_uri", proxy.toString());
        controller.addProperty("profile_manifest_sha256", hash(manifestBytes));
        return new Profile(launcher, staged, controller, hash(manifestBytes));
    }

    private static URI loopbackEndpoint(String value) {
        URI endpoint = URI.create(value);
        String host = endpoint.getHost();
        if (!"http".equals(endpoint.getScheme()) || !Set.of("127.0.0.1", "localhost", "[::1]", "::1").contains(host == null ? "" : host)
                || endpoint.getPort() < 1 || endpoint.getPort() > 65535 || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        return endpoint;
    }

    /** Stream the executable asset while pinning both the source and staged identity. */
    private static void stageRuntimeJar(Path source, Path destination, String expected) throws IOException {
        BasicFileAttributes before = runtimeAttributes(source);
        Path temporary = Files.createTempFile(destination.getParent(), "runtime-", ".tmp");
        try {
            MessageDigest digest = sha256Digest();
            long copied = 0;
            try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
                    var output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[64 * 1024];
                for (int count; (count = input.read(buffer)) != -1;) {
                    copied += count;
                    if (copied > MAX_RUNTIME_JAR_BYTES) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
            }
            if (copied != before.size() || !sameIdentity(before, runtimeAttributes(source))
                    || !HexFormat.of().formatHex(digest.digest()).equals(expected)) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
            restrict(temporary, false);
            if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                try { Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE); }
                catch (java.nio.file.FileAlreadyExistsException concurrent) { /* Check the installed winner. */ }
            }
            BasicFileAttributes stagedBefore = runtimeAttributes(destination);
            MessageDigest stagedHash = sha256Digest();
            try (InputStream input = Files.newInputStream(destination, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[64 * 1024];
                long count = 0;
                for (int read; (read = input.read(buffer)) != -1;) {
                    count += read;
                    if (count > MAX_RUNTIME_JAR_BYTES) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
                    stagedHash.update(buffer, 0, read);
                }
                if (count != stagedBefore.size()) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
            }
            if (!sameIdentity(stagedBefore, runtimeAttributes(destination))
                    || !HexFormat.of().formatHex(stagedHash.digest()).equals(expected)) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
        } finally { Files.deleteIfExists(temporary); }
    }

    private static BasicFileAttributes runtimeAttributes(Path path) throws IOException {
        BasicFileAttributes value = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!value.isRegularFile() || value.size() < 1 || value.size() > MAX_RUNTIME_JAR_BYTES) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        return value;
    }
    private static boolean sameIdentity(BasicFileAttributes first, BasicFileAttributes second) {
        return Objects.equals(first.fileKey(), second.fileKey()) && first.size() == second.size()
                && first.lastModifiedTime().equals(second.lastModifiedTime());
    }
    private static MessageDigest sha256Digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String text(JsonObject entry, String key) { return WorkerExternalSessions.text(entry, key); }
    private static List<String> strings(JsonObject entry, String key) {
        if (!entry.has(key) || !entry.get(key).isJsonArray() || entry.getAsJsonArray(key).isEmpty()
                || entry.getAsJsonArray(key).size() > 32) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        List<String> result = new ArrayList<>();
        entry.getAsJsonArray(key).forEach(value -> {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank()
                    || value.getAsString().indexOf('\0') >= 0 || value.getAsString().length() > 4096) {
                throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            }
            result.add(value.getAsString());
        });
        return result;
    }
    private static Path executable(String value) throws IOException {
        Path path = Path.of(value);
        if (!path.isAbsolute() || !Files.isRegularFile(path) || !Files.isExecutable(path)) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        return path.toRealPath();
    }
    private static byte[] checkedAsset(JsonObject entry, String name, String digestName) throws IOException {
        Path path = Path.of(text(entry, name));
        if (!path.isAbsolute() || Files.isSymbolicLink(path)) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        String expected = text(entry, digestName);
        byte[] bytes = read(path);
        if (!expected.matches("[a-f0-9]{64}") || !hash(bytes).equals(expected)) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
        return bytes;
    }
    private static byte[] resource(String name) throws IOException {
        try (InputStream stream = ExternalWorkerProfiles.class.getClassLoader().getResourceAsStream(name)) {
            if (stream == null) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            byte[] bytes = stream.readNBytes(4 * 1024 * 1024 + 1);
            if (bytes.length == 0 || bytes.length > 4 * 1024 * 1024) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
            return bytes;
        }
    }
    private static byte[] read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > 4 * 1024 * 1024) throw refusal("EXTERNAL_WORKER_PROFILE_UNAVAILABLE");
        return Files.readAllBytes(path);
    }
    private static void stage(Path path, byte[] bytes) throws IOException {
        if (!Files.exists(path)) {
            Path temporary = Files.createTempFile(path.getParent(), "asset-", ".tmp");
            try {
                Files.write(temporary, bytes);
                restrict(temporary, false);
                try { Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE); }
                catch (java.nio.file.FileAlreadyExistsException concurrent) { /* Verify the winner below. */ }
            } finally { Files.deleteIfExists(temporary); }
        }
        if (Files.isSymbolicLink(path) || !Arrays.equals(read(path), bytes)) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
    }
    static Path privateDirectory(Path path) throws IOException {
        Files.createDirectories(path);
        if (Files.isSymbolicLink(path)) throw refusal("EXTERNAL_WORKER_PROFILE_CHANGED");
        restrict(path, true);
        return path.toRealPath();
    }
    static void restrict(Path path, boolean directory) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
        } else {
            AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (acl == null) throw new IOException("Private worker storage permissions unavailable");
            AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
            acl.setAcl(List.of(owner));
        }
    }
    private static String hash(byte[] value) { return HexFormat.of().formatHex(WorkerExternalSessions.digest(value)); }
    private static WorkerExternalSessions.ProtocolException refusal(String code) { return WorkerExternalSessions.failure(code, 409); }
}

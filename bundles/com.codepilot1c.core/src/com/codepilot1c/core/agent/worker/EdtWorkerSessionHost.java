/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;

import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolRegistry;
import com.codepilot1c.core.edt.runtime.EdtProjectResolver;
import com.codepilot1c.core.provider.config.DynamicLlmProvider;
import com.codepilot1c.core.provider.config.LlmProviderConfig;
import com.codepilot1c.core.provider.config.LlmProviderConfigStore;
import com.codepilot1c.runtime.agent.OpenAiCompatibleAgentModel;
import com.codepilot1c.runtime.config.RuntimeConfiguration;
import com.codepilot1c.runtime.config.RuntimeConfigurationLoader;
import com.codepilot1c.runtime.config.RuntimeSetting;
import com.codepilot1c.runtime.provider.OpenAiCompatibleProvider;
import com.codepilot1c.runtime.provider.ProviderConfiguration;
import com.codepilot1c.runtime.provider.RuntimeProviderFactory;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Gson;

/** EDT project/tool binding and host-owned provider configuration for each attempt. */
public final class EdtWorkerSessionHost implements EmbeddedWorkerBackend.Host {
    private static final ProxySelector DIRECT = new ProxySelector() {
        @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
        @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
    };
    private final Path directory;
    private final Function<Path, IProject> projects;
    private final Function<String, ITool> tools;
    private final ProxySelector systemProxy;
    private final Function<IProject, IProject> parentProjects;
    private final Function<String, LlmProviderConfig> codePilotConfigurations;

    public EdtWorkerSessionHost(Path directory) {
        this(directory, EdtWorkerSessionHost::workspaceProject,
                name -> ToolRegistry.getInstance().getTool(name), ProxySelector.getDefault());
    }

    public EdtWorkerSessionHost(Path directory, Function<Path, IProject> projects,
            Function<String, ITool> tools, ProxySelector systemProxy) {
        this(directory, projects, tools, systemProxy, EdtWorkerSessionHost::nativeParent);
    }

    public EdtWorkerSessionHost(Path directory, Function<Path, IProject> projects,
            Function<String, ITool> tools, ProxySelector systemProxy, Function<IProject, IProject> parentProjects) {
        this(directory, projects, tools, systemProxy, parentProjects,
                id -> LlmProviderConfigStore.getInstance().getProvider(id).orElse(null));
    }

    public EdtWorkerSessionHost(Path directory, Function<Path, IProject> projects,
            Function<String, ITool> tools, ProxySelector systemProxy, Function<IProject, IProject> parentProjects,
            Function<String, LlmProviderConfig> codePilotConfigurations) {
        this.directory = directory.toAbsolutePath().normalize();
        this.projects = java.util.Objects.requireNonNull(projects);
        this.tools = java.util.Objects.requireNonNull(tools);
        this.systemProxy = systemProxy;
        this.parentProjects = java.util.Objects.requireNonNull(parentProjects);
        this.codePilotConfigurations = java.util.Objects.requireNonNull(codePilotConfigurations);
    }

    @Override public EmbeddedWorkerBackend.Session open(String jobId, JsonObject specification,
            PreparedWorkerTask task, Consumer<JsonObject> questions) throws IOException {
        return open(jobId, specification, task, questions,
                com.codepilot1c.core.edt.development.SourceReceipt.Control.none("worker-initialize"));
    }

    @Override public EmbeddedWorkerBackend.Session open(String jobId, JsonObject specification,
            PreparedWorkerTask task, Consumer<JsonObject> questions,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        control.check();
        EmbeddedWorkerBackend.Session session = openControlled(jobId, specification, task, questions, control);
        try { control.check(); return session; }
        catch (IOException aborted) {
            try { session.close(); } catch (Exception cleanup) {
                if (cleanup instanceof InterruptedException) Thread.currentThread().interrupt();
                aborted.addSuppressed(cleanup);
            }
            throw aborted;
        }
    }

    private EmbeddedWorkerBackend.Session openControlled(String jobId, JsonObject specification,
            PreparedWorkerTask task, Consumer<JsonObject> questions,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        ScopedWorkerToolRuntime confined = openTools(jobId, specification, task, questions, control);
        String id = PreparedWorkerTask.text(specification, "provider_id");
        String model = PreparedWorkerTask.text(specification, "model");
        return openModel(jobId, id, model, confined);
    }

    /** Opens exactly the assigned host tools without creating a model or provider connection. */
    public ScopedWorkerToolRuntime openTools(String jobId, JsonObject specification,
            PreparedWorkerTask task, Consumer<JsonObject> questions,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        control.check();
        IProject project = projects.apply(task.project());
        Map<String, ITool> selected = new HashMap<>();
        for (String name : task.tools()) {
            if (!"ask_architect".equals(name)) selected.put(name, tools.apply(name));
        }
        ScopedWorkerToolRuntime confined = new ScopedWorkerToolRuntime(task, project,
                PreparedWorkerTask.text(specification, "profile"), jobId, selected, questions,
                () -> parentProjects.apply(project), control);
        control.check();
        return confined;
    }

    private EmbeddedWorkerBackend.Session openModel(String jobId, String id, String model,
            ScopedWorkerToolRuntime confined) throws IOException {
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}")) {
            throw new IllegalArgumentException("Invalid worker provider identity");
        }
        Path root = directory.toRealPath();
        Path manifest = confinedFile(root, "providers.json");
        byte[] manifestBytes = boundedFile(manifest);
        JsonObject providers = JsonParser.parseString(new String(manifestBytes, StandardCharsets.UTF_8)).getAsJsonObject();
        if (!providers.keySet().equals(Set.of("schema_version", "providers"))
                || providers.get("schema_version").getAsBigDecimal().intValueExact() != 1) {
            throw new IllegalArgumentException("Invalid worker provider manifest");
        }
        JsonElement value = providers.getAsJsonObject("providers").get(id);
        if (value == null || !value.isJsonObject()) throw new IllegalArgumentException("Worker provider unavailable");
        JsonObject entry = value.getAsJsonObject();
        String source = entry.has("provider_source") ? PreparedWorkerTask.text(entry, "provider_source") : "runtime";
        if ("codex-app-server".equals(source)) {
            Set<String> required = Set.of("provider_source", "executable", "codex_home", "models", "network_route");
            Set<String> allowed = Set.of("provider_source", "executable", "codex_home", "models", "network_route",
                    "proxy_uri", "reasoning_effort");
            if (!entry.keySet().containsAll(required) || !allowed.containsAll(entry.keySet())
                    || !PreparedWorkerTask.strings(entry, "models", 500).contains(model)) {
                throw new IllegalArgumentException("Worker model unavailable");
            }
            return codexSession(jobId, id, model, entry, manifest, manifestBytes, confined);
        }
        boolean codePilot = "codepilot".equals(source);
        if (!codePilot && !"runtime".equals(source)) throw new IllegalArgumentException("Unknown worker provider source");
        Set<String> required = codePilot ? Set.of("provider_source", "models", "network_route")
                : Set.of("configuration_file", "models", "network_route");
        Set<String> allowed = codePilot ? Set.of("provider_source", "models", "network_route", "proxy_uri")
                : Set.of("configuration_file", "models", "network_route", "proxy_uri", "provider_source");
        if (!entry.keySet().containsAll(required) || !allowed.containsAll(entry.keySet())
                || !PreparedWorkerTask.strings(entry, "models", 500).contains(model)) {
            throw new IllegalArgumentException("Worker model unavailable");
        }
        if (codePilot) return codePilotSession(jobId, id, model, entry, manifest, manifestBytes, confined);
        Path configFile = confinedFile(root, PreparedWorkerTask.text(entry, "configuration_file"));
        byte[] configBytes = boundedFile(configFile);
        try (RuntimeConfigurationLoader loader = RuntimeConfigurationLoader.builder()
                .configFile(configFile).override(RuntimeSetting.PROVIDER_MODEL, model);
                RuntimeConfiguration configuration = loader.load()) {
            if (!Arrays.equals(configBytes, boundedFile(configFile))
                    || !Arrays.equals(manifestBytes, boundedFile(manifest))) {
                throw new IllegalArgumentException("Worker provider settings changed during setup");
            }
            JsonObject info = new JsonObject();
            info.addProperty("provider_id", id);
            info.addProperty("model", model);
            info.addProperty("provider_manifest_sha256", digest(manifestBytes));
            info.addProperty("provider_configuration_sha256", digest(configBytes));
            URI endpoint = configuration.providerBaseUri().value();
            ProxySelector proxy = network(entry, endpoint, info);
            HttpClient client = HttpClient.newBuilder().connectTimeout(configuration.providerConnectTimeout().value())
                    .version(HttpClient.Version.HTTP_1_1).proxy(proxy).build();
            AutoCloseable clientResource = () -> {
                if (client instanceof AutoCloseable closeable) closeable.close();
            };
            ProviderConfiguration providerConfiguration = null;
            OpenAiCompatibleProvider provider = null;
            try {
                char[] key = configuration.copyProviderApiKey();
                try {
                    providerConfiguration = ProviderConfiguration.builder().id(id).displayName(id)
                            .baseUri(endpoint).defaultModel(model)
                            .connectTimeout(configuration.providerConnectTimeout().value())
                            .requestTimeout(configuration.providerRequestTimeout().value()).apiKey(key).build();
                } finally {
                    Arrays.fill(key, '\0');
                }
                provider = new RuntimeProviderFactory(client).create(providerConfiguration);
                OpenAiCompatibleProvider sessionProvider = provider;
                return new EmbeddedWorkerBackend.Session(new OpenAiCompatibleAgentModel(provider), confined, () -> {
                    try { sessionProvider.close(); }
                    finally { clientResource.close(); }
                }, info, confined::verification);
            } catch (RuntimeException | LinkageError failure) {
                closeFailedSetup(failure, provider == null ? providerConfiguration : provider, clientResource);
                throw failure;
            }
        }
    }

    private EmbeddedWorkerBackend.Session codexSession(String jobId, String id, String model, JsonObject entry,
            Path manifest, byte[] manifestBytes, ScopedWorkerToolRuntime confined) throws IOException {
        Path executable = Path.of(PreparedWorkerTask.text(entry, "executable"));
        Path codexHome = Path.of(PreparedWorkerTask.text(entry, "codex_home"));
        if (!executable.isAbsolute() || !Files.isRegularFile(executable) || !Files.isExecutable(executable)
                || !codexHome.isAbsolute() || !Files.isDirectory(codexHome)
                || !"system-proxy".equals(PreparedWorkerTask.text(entry, "network_route"))) {
            throw new IllegalArgumentException("Invalid Codex executable, authentication root or route");
        }
        executable = executable.toRealPath();
        codexHome = codexHome.toRealPath();
        String effort = entry.has("reasoning_effort") ? PreparedWorkerTask.text(entry, "reasoning_effort") : "low";
        if (!Set.of("low", "medium", "high", "xhigh", "max", "ultra").contains(effort)) {
            throw new IllegalArgumentException("Invalid Codex reasoning effort");
        }
        if (!Arrays.equals(manifestBytes, boundedFile(manifest))) {
            throw new IllegalArgumentException("Worker provider settings changed during setup");
        }
        JsonObject info = new JsonObject();
        info.addProperty("provider_id", id);
        info.addProperty("provider_source", "codex-app-server");
        info.addProperty("model", model);
        info.addProperty("reasoning_effort", effort);
        info.addProperty("provider_manifest_sha256", digest(manifestBytes));
        info.addProperty("accounting_scope", "app_server_worker_handoffs");
        info.addProperty("http_request_count_status", "unavailable");
        URI endpoint = URI.create("https://chatgpt.com/backend-api/codex/responses");
        Proxy chosen = network(entry, endpoint, info).select(endpoint).get(0);
        if (chosen.type() != Proxy.Type.HTTP || !(chosen.address() instanceof InetSocketAddress address)) {
            throw new IllegalArgumentException("Codex requires the selected HTTP system proxy");
        }
        String proxy;
        try { proxy = new URI("http", null, address.getHostString(), address.getPort(), null, null, null).toASCIIString(); }
        catch (java.net.URISyntaxException invalid) { throw new IOException("Invalid Codex proxy", invalid); }
        if (!jobId.matches("[A-Za-z0-9_.-]{1,100}")) {
            throw new IllegalArgumentException("Invalid Codex job identity");
        }
        Path attempts = directory.resolve("codex-attempts");
        Files.createDirectories(attempts);
        attempts = attempts.toRealPath();
        if (!attempts.startsWith(directory.toRealPath())) throw new IOException("Linked Codex working directory refused");
        Path cwd = Files.createTempDirectory(attempts, jobId + "-");
        CodexWorkerModel provider = null;
        try {
            provider = new CodexWorkerModel(executable, cwd, codexHome, proxy, model, effort);
            CodexWorkerModel sessionProvider = provider;
            return new EmbeddedWorkerBackend.Session(provider, confined, provider, info, () -> {
                JsonObject verification = confined.verification();
                verification.add("model_session", sessionProvider.sessionReceipt());
                return verification;
            });
        } catch (RuntimeException | LinkageError failure) {
            closeFailedSetup(failure, provider, () -> { Files.deleteIfExists(cwd); });
            throw failure;
        }
    }

    private EmbeddedWorkerBackend.Session codePilotSession(String jobId, String id, String model, JsonObject entry,
            Path manifest, byte[] manifestBytes, ScopedWorkerToolRuntime confined) throws IOException {
        LlmProviderConfig stored = codePilotConfigurations.apply(id);
        if (stored == null || !id.equals(stored.getId())) throw new IllegalArgumentException("CodePilot provider unavailable");
        LlmProviderConfig configuration = stored.copy();
        configuration.setModel(model);
        URI endpoint = URI.create(configuration.getChatEndpointUrl());
        if (!Set.of("http", "https").contains(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("Invalid CodePilot provider endpoint");
        }
        if (!Arrays.equals(manifestBytes, boundedFile(manifest))) {
            throw new IllegalArgumentException("Worker provider settings changed during setup");
        }
        JsonObject info = new JsonObject();
        info.addProperty("provider_id", id);
        info.addProperty("model", model);
        info.addProperty("provider_source", "codepilot");
        info.addProperty("provider_type", configuration.getType().getId());
        info.addProperty("provider_manifest_sha256", digest(manifestBytes));
        LlmProviderConfig fingerprint = configuration.copy();
        fingerprint.setApiKey("");
        info.addProperty("provider_configuration_sha256",
                digest(new Gson().toJson(fingerprint).getBytes(StandardCharsets.UTF_8)));
        info.addProperty("reasoning_effort", configuration.getReasoningEffort());
        info.addProperty("accounting_source", "codepilot_provider_response");
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30))
                .version(HttpClient.Version.HTTP_1_1).proxy(network(entry, endpoint, info)).build();
        DynamicLlmProvider provider = null;
        try {
            provider = new DynamicLlmProvider(configuration, client);
            if (!provider.isConfigured()) {
                throw new IllegalArgumentException("CodePilot provider is not configured");
            }
            DynamicLlmProvider sessionProvider = provider;
            return new EmbeddedWorkerBackend.Session(new CodePilotWorkerModel(provider, model, jobId), confined, () -> {
                try { sessionProvider.dispose(); }
                finally {
                    if (client instanceof AutoCloseable closeable) closeable.close();
                }
            }, info, confined::verification);
        } catch (RuntimeException | LinkageError failure) {
            DynamicLlmProvider failedProvider = provider;
            closeFailedSetup(failure, () -> {
                if (failedProvider != null) failedProvider.dispose();
            }, () -> {
                if (client instanceof AutoCloseable closeable) closeable.close();
            });
            throw failure;
        }
    }

    static void closeFailedSetup(Throwable failure, AutoCloseable... resources) {
        for (AutoCloseable resource : resources) {
            if (resource == null) continue;
            try { resource.close(); }
            catch (Exception | LinkageError cleanup) {
                if (cleanup instanceof InterruptedException) Thread.currentThread().interrupt();
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
        }
    }

    @Override public void verifyAcceptance(JsonObject specification, JsonObject result) throws IOException {
        verifyAcceptance(specification, result,
                com.codepilot1c.core.edt.development.SourceReceipt.Control.none("worker-final-audit"));
    }

    @Override public void verifyAcceptance(JsonObject specification, JsonObject result,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws IOException {
        control.check();
        PreparedWorkerTask task = PreparedWorkerTask.forAcceptance(specification,
                result == null ? null : result.getAsJsonObject("verification"));
        IProject project = projects.apply(task.project());
        if (project == null || !project.isOpen() || project.getLocation() == null
                || !task.project().equals(project.getLocation().toFile().toPath().toRealPath())) {
            throw new IOException("Assigned project is unavailable at native acceptance");
        }
        try {
            if (task.parent() != null) {
                IProject parent = parentProjects.apply(project);
                if (parent == null || !parent.isOpen() || parent.getLocation() == null
                        || !task.parent().equals(parent.getLocation().toFile().toPath().toRealPath())) {
                    throw new IOException("Assigned native parent changed before acceptance");
                }
            }
            JsonObject verification = result.getAsJsonObject("verification");
            JsonObject pin = task.deliveryPolicy() == null ? task.expectedDelivery()
                    : verification.getAsJsonObject("expected_delivery");
            var expected = com.codepilot1c.core.tools.workspace.YaxunitRunContract.delivery(
                    new com.google.gson.Gson().fromJson(pin, Map.class));
            var current = new com.codepilot1c.core.edt.runtime.EdtDeliveryStateService().observeWithSourceCheckpoint(
                    project.getName(), task.deliveryPolicy() == null ? java.util.Set.of() : task.writableFiles(),
                    control.withFormat(expected.sourceIdentity().format()));
            if (task.deliveryPolicy() != null) {
                boolean configuration = "native_configuration".equals(PreparedWorkerTask.text(task.deliveryPolicy(), "mode"));
                if (!(configuration ? "configuration" : "extension").equals(current.get("configuration_kind"))
                        || configuration && !project.getName().equals(current.get("runtime_project"))) {
                    throw new IOException("Current native project kind or owner differs from its delivery policy");
                }
            }
            if (!com.codepilot1c.core.tools.workspace.YaxunitRunContract.verifyDelivery(expected, current).isEmpty()) {
                throw new IOException("Native delivery changed before acceptance");
            }
            if (task.deliveryPolicy() != null) {
                var protectedSources = (Map<?, ?>) current.get("protected_source_receipt");
                if (!Boolean.TRUE.equals(protectedSources.get("complete"))
                        || !Boolean.TRUE.equals(current.get("protected_source_snapshot_stable"))
                        || !com.codepilot1c.core.edt.development.SourceIdentity.read(
                                verification.getAsJsonObject("delivery_receipt"), "protected_source_sha256", "protected_source_identity")
                                .equals(com.codepilot1c.core.edt.development.SourceIdentity.receipt(protectedSources))) {
                    throw new IOException("Unassigned sources changed before acceptance");
                }
            }
            control.check();
        } catch (Exception failure) {
            throw new IOException("Current native acceptance state cannot be verified", failure);
        }
    }

    private ProxySelector network(JsonObject entry, URI endpoint, JsonObject info) {
        String route = PreparedWorkerTask.text(entry, "network_route");
        info.addProperty("network_route", route);
        if ("direct".equals(route)) {
            if (entry.has("proxy_uri")) throw new IllegalArgumentException("Direct provider cannot configure a proxy");
            info.addProperty("proxy_source", "explicit_direct");
            return DIRECT;
        }
        if (!"system-proxy".equals(route)) throw new IllegalArgumentException("Unknown worker network route");
        ProxySelector selector = systemProxy;
        if (entry.has("proxy_uri")) {
            URI proxy = URI.create(PreparedWorkerTask.text(entry, "proxy_uri"));
            if (!"http".equals(proxy.getScheme()) || proxy.getHost() == null || proxy.getPort() < 1
                    || proxy.getPort() > 65535 || proxy.getUserInfo() != null || proxy.getQuery() != null
                    || proxy.getFragment() != null || proxy.getPath() != null
                            && !Set.of("", "/").contains(proxy.getPath())) {
                throw new IllegalArgumentException("Invalid worker proxy address");
            }
            selector = ProxySelector.of(new InetSocketAddress(proxy.getHost(), proxy.getPort()));
            info.addProperty("proxy_source", "host_configured_system_proxy");
        } else info.addProperty("proxy_source", "jvm_system_selector");
        if (selector == null) throw new IllegalArgumentException("System proxy selector unavailable");
        List<Proxy> selected = selector.select(endpoint);
        if (selected == null || selected.isEmpty()) throw new IllegalArgumentException("System proxy route unavailable");
        Proxy chosen = selected.get(0);
        if (chosen.type() == Proxy.Type.DIRECT) {
            if (!Set.of("localhost", "127.0.0.1", "[::1]", "::1").contains(endpoint.getHost())) {
                throw new IllegalArgumentException("System proxy required for remote provider");
            }
            info.addProperty("selected_proxy", "loopback_bypass");
            return DIRECT;
        } else {
            if (chosen.type() != Proxy.Type.HTTP || !(chosen.address() instanceof InetSocketAddress address)) {
                throw new IllegalArgumentException("Invalid system proxy route");
            }
            info.addProperty("selected_proxy", address.getHostString() + ":" + address.getPort());
            return ProxySelector.of(address);
        }
    }

    private static Path confinedFile(Path root, String name) throws IOException {
        Path relative = Path.of(name);
        Path file = root.resolve(relative).normalize();
        if (relative.isAbsolute() || !file.startsWith(root) || Files.isSymbolicLink(file)
                || !file.toRealPath().startsWith(root) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Invalid worker provider configuration path");
        }
        return file;
    }

    private static byte[] boundedFile(Path file) throws IOException {
        if (Files.size(file) > 1024 * 1024) throw new IllegalArgumentException("Worker provider configuration is too large");
        byte[] value = Files.readAllBytes(file);
        if (value.length > 1024 * 1024) throw new IllegalArgumentException("Worker provider configuration is too large");
        return value;
    }

    private static String digest(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static IProject workspaceProject(Path physical) {
        for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            try {
                if (project.exists() && project.isOpen() && project.getLocation() != null
                        && physical.equals(project.getLocation().toFile().toPath().toRealPath())) return project;
            } catch (IOException unavailable) { /* Continue searching by physical project identity. */ }
        }
        throw new IllegalArgumentException("Worker project is not open in this workspace");
    }

    private static IProject nativeParent(IProject project) {
        var workspace = ResourcesPlugin.getWorkspace().getRoot();
        String owner = new EdtProjectResolver().resolveTestRuntimeProjectName(
                project.getName(), workspace.getLocation().toFile());
        return workspace.getProject(owner);
    }
}

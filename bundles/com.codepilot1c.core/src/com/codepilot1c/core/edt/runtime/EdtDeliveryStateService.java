/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.runtime;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IInfobaseSynchronizationStateManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IDesignerSessionThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionArguments;
import com._1c.g5.v8.dt.platform.services.model.InfobaseAccess;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.edt.development.SourceReceipt;

/** Double-sampled native synchronization and generation observations for a selected configuration. */
public class EdtDeliveryStateService {
    private static final com.codepilot1c.core.logging.VibeLogger.CategoryLogger LOG =
            com.codepilot1c.core.logging.VibeLogger.forClass(EdtDeliveryStateService.class);
    private final EdtMetadataGateway metadata = new EdtMetadataGateway();
    private final EdtRuntimeService runtime = new EdtRuntimeService();
    private final EdtRuntimeGateway gateway = new EdtRuntimeGateway();

    protected record Target(IProject project, IProject owner, InfobaseReference infobase,
            String extensionName, String configurationVersion, String runtimeVersion) {
        String binding() { return EdtExtensionUpdateService.binding(infobase); }
    }

    protected record NativeState(boolean connected, String equality, boolean projectDirty,
            boolean hasSynchronizationInfo, boolean flowActive) { }

    public Map<String, Object> observeWithSources(String projectName) throws Exception {
        return observeWithSources(projectName, java.util.Set.of(), SourceReceipt.Control.none("delivery-observation"));
    }

    public Map<String, Object> observeWithSources(String projectName, java.util.Set<java.nio.file.Path> excluded,
            SourceReceipt.Control control) throws Exception {
        control.check();
        var before = captureSources(projectName, excluded, control.withPurpose(control.purpose() + "-before"));
        control.check();
        Map<String, Object> result = new LinkedHashMap<>(observe(projectName));
        control.check();
        var after = captureSources(projectName, excluded, control.withPurpose(control.purpose() + "-after"));
        control.check();
        result.put("source_receipt", after.full());
        result.put("source_snapshot_stable",
                "matched_at_checkpoints".equals(SourceReceipt.compare(before.full(), before.full(), after.full(), after.full())));
        result.put("protected_source_receipt", after.protectedReceipt());
        result.put("protected_source_snapshot_stable", "matched_at_checkpoints".equals(SourceReceipt.compare(
                before.protectedReceipt(), before.protectedReceipt(), after.protectedReceipt(), after.protectedReceipt())));
        result.put("source_capture_metrics", java.util.List.of(before.metrics(), after.metrics()));
        return result;
    }

    protected SourceReceipt.Pair captureSources(String projectName, java.util.Set<java.nio.file.Path> excluded,
            SourceReceipt.Control control) throws Exception {
        if (java.util.Set.of(com.codepilot1c.core.edt.development.SourceIdentity.MANIFEST,
                com.codepilot1c.core.edt.development.SourceIdentity.EDT).contains(control.format()))
            return com.codepilot1c.core.edt.development.VerifiedSourceCheckpoint.capture(projectName, excluded, control, () -> { });
        return SourceReceipt.workspacePair(projectName, excluded, control);
    }

    /** One content checkpoint bracketed by stable native delivery observations. */
    public Map<String, Object> observeWithSourceCheckpoint(String projectName, java.util.Set<java.nio.file.Path> excluded,
            SourceReceipt.Control control) throws Exception {
        control.check();
        Map<String, Object> before = observe(projectName);
        control.check();
        var after = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        var sources = captureSources(projectName, excluded, control, () -> {
            control.check();
            after.set(observe(projectName));
            control.check();
        });
        control.check();
        Map<String, Object> current = after.get();
        boolean nativeStable = current != null && nativeCheckpointsMatch(before, current);
        Map<String, Object> result = new LinkedHashMap<>(current == null ? before : current);
        result.put("snapshot_stable", nativeStable);
        result.put("configuration_synchronized", nativeStable
                && Boolean.TRUE.equals(before.get("configuration_synchronized"))
                && Boolean.TRUE.equals(current.get("configuration_synchronized")));
        result.put("source_receipt", sources.full());
        result.put("protected_source_receipt", sources.protectedReceipt());
        result.put("source_snapshot_stable", nativeStable && Boolean.TRUE.equals(sources.full().get("complete")));
        result.put("protected_source_snapshot_stable", nativeStable
                && Boolean.TRUE.equals(sources.protectedReceipt().get("complete")));
        result.put("source_observation_strategy", "native_bracketed_single_content_capture");
        result.put("source_checkpoint_native_before", before);
        result.put("source_capture_metrics", java.util.List.of(sources.metrics()));
        return result;
    }

    protected SourceReceipt.Pair captureSources(String projectName, java.util.Set<java.nio.file.Path> excluded,
            SourceReceipt.Control control, SourceReceipt.Checkpoint checkpoint) throws Exception {
        return com.codepilot1c.core.edt.development.VerifiedSourceCheckpoint.capture(projectName, excluded, control, checkpoint);
    }

    private static boolean nativeCheckpointsMatch(Map<String, Object> before, Map<String, Object> after) {
        if (!Boolean.TRUE.equals(before.get("snapshot_stable"))
                || !Boolean.TRUE.equals(after.get("snapshot_stable"))) return false;
        return java.util.List.of("project", "runtime_project", "configuration_kind", "configuration_version",
                "runtime_version", "extension_name", "target_binding", "generation_id", "connected", "equality",
                "project_dirty", "has_synchronization_info", "flow_active").stream()
                .allMatch(key -> Objects.equals(before.get(key), after.get(key)));
    }

    public Map<String, Object> observe(String projectName) throws Exception {
        Target target = resolve(projectName);
        String began = Instant.now().toString();
        NativeState before = state(target);
        Optional<String> first = before.flowActive() ? Optional.empty() : generation(target);
        Optional<String> second = before.flowActive() ? Optional.empty() : generation(target);
        NativeState after = state(target);
        Target current = resolve(projectName);
        boolean sameTarget = target.binding().equals(current.binding())
                && target.owner().getName().equals(current.owner().getName())
                && Objects.equals(target.extensionName(), current.extensionName())
                && Objects.equals(target.configurationVersion(), current.configurationVersion())
                && Objects.equals(target.runtimeVersion(), current.runtimeVersion());
        boolean available = first.filter(value -> !value.isBlank()).isPresent()
                && second.filter(value -> !value.isBlank()).isPresent();
        boolean stable = sameTarget && available && first.equals(second) && before.equals(after) && !after.flowActive();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("project", target.project().getName());
        result.put("runtime_project", target.owner().getName());
        result.put("configuration_kind", target.extensionName() == null ? "configuration" : "extension");
        result.put("configuration_version", target.configurationVersion());
        result.put("runtime_version", target.runtimeVersion());
        result.put("extension_name", target.extensionName());
        result.put("target_binding", target.binding());
        result.put("target_binding_after", current.binding());
        result.put("generation_id", first.orElse(null));
        result.put("generation_id_after", second.orElse(null));
        result.put("generation_available", available);
        result.put("connected", after.connected());
        result.put("equality", after.equality());
        result.put("project_dirty", after.projectDirty());
        result.put("has_synchronization_info", after.hasSynchronizationInfo());
        result.put("flow_active", after.flowActive());
        result.put("native_before", before);
        result.put("native_after", after);
        result.put("snapshot_stable", stable);
        result.put("configuration_synchronized", stable && !after.projectDirty()
                && after.hasSynchronizationInfo() && "EQUAL".equals(after.equality()));
        result.put("source_revision_verified", false);
        result.put("application_migrations_verified", false);
        result.put("started_at", began);
        result.put("checked_at", Instant.now().toString());
        return result;
    }

    protected Target resolve(String name) {
        IProject project = metadata.resolveProject(name);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new IllegalArgumentException("An open EDT configuration project is required");
        }
        IExtensionProject extension = metadata.getV8ProjectManager().getProjects(IExtensionProject.class).stream()
                .filter(candidate -> candidate.getProject() != null && name.equals(candidate.getProject().getName()))
                .findFirst().orElse(null);
        IProject owner = project;
        InfobaseReference base;
        String extensionName = null;
        var configuration = metadata.getConfigurationProvider().getConfiguration(project);
        if (extension != null) {
            var binding = new EdtExtensionUpdateService(metadata, runtime).resolve(name, null);
            owner = binding.base();
            base = binding.infobase();
            configuration = extension.getConfiguration();
            if (configuration == null || configuration.getName() == null || configuration.getName().isBlank()) {
                throw new IllegalStateException("Extension metadata identity is unavailable");
            }
            extensionName = configuration.getName();
        } else {
            if (metadata.getV8ProjectManager().getProject(name) instanceof IExternalObjectProject || configuration == null) {
                throw new IllegalArgumentException("Delivery state requires a configuration or extension project");
            }
            base = runtime.resolveDefaultInfobase(name);
        }
        var installation = runtime.resolveThickClientInfo(base);
        if (installation == null || installation.installation() == null || installation.installation().getVersion() == null) {
            throw new IllegalStateException("The infobase update runtime is unavailable");
        }
        return new Target(project, owner, base, extensionName,
                Objects.toString(configuration.getVersion(), ""), installation.installation().getVersion().toString());
    }

    protected NativeState state(Target target) throws Exception {
        try (var synchronization = gateway.acquireNativeInfobaseSynchronizationManager();
                var changes = gateway.acquireNativeSynchronizationStateManager()) {
            var manager = (IInfobaseSynchronizationManager) synchronization.service();
            var versions = (IInfobaseSynchronizationStateManager) changes.service();
            return new NativeState(manager.isConnected(target.owner(), target.infobase()),
                    manager.getEqualityState(target.project(), target.infobase()).name(),
                    versions.isProjectDirty(target.project(), target.infobase()),
                    versions.hasSynchronizationInfo(target.project(), target.infobase()),
                    versions.isFlowActive(target.infobase()));
        }
    }

    protected Optional<String> generation(Target target) throws Exception {
        return generation(runtime, target.infobase(), target.runtimeVersion(), target.extensionName(), new NullProgressMonitor());
    }

    static Optional<String> generation(EdtRuntimeService runtime, InfobaseReference infobase,
            String runtimeVersion, String extensionName, org.eclipse.core.runtime.IProgressMonitor monitor) throws Exception {
        return generation(runtime, infobase, runtime.resolveThickClientInfo(infobase, runtimeVersion),
                runtimeVersion, extensionName, monitor);
    }

    static Optional<String> generation(EdtRuntimeService runtime, InfobaseReference infobase,
            com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentManager.ThickClientInfo info,
            String runtimeVersion, String extensionName, org.eclipse.core.runtime.IProgressMonitor monitor) throws Exception {
        if (info == null || info.installation() == null || info.installation().getVersion() == null
                || !runtimeVersion.equals(info.installation().getVersion().toString())) {
            throw new IllegalStateException("The native generation runtime differs from the connection runtime");
        }
        if (!(info.launcher() instanceof IDesignerSessionThickClientLauncher launcher)) {
            throw new IllegalStateException("Native generation retrieval is unavailable");
        }
        var access = runtime.resolveAccessSettings(infobase);
        if (access == null || !access.isOsAuthentication() && !access.isInfobaseAuthentication()) {
            throw new IllegalStateException("Configured infobase access is required for native generation retrieval");
        }
        RuntimeExecutionArguments arguments = new RuntimeExecutionArguments();
        arguments.setMonitor(monitor);
        arguments.setAccess(access.isOsAuthentication() ? InfobaseAccess.OS : InfobaseAccess.INFOBASE);
        arguments.setUsername(access.getUserName());
        arguments.setPassword(access.getPassword());
        arguments.setAdditionalInfobaseParameters(access.getAdditionalParameters());
        arguments.setExtensionName(extensionName);
        arguments.setDisableStartupMessages(true);
        long began = System.nanoTime();
        String status = "failed";
        try {
            var result = launcher.retrieveGenerationId(info.component(), infobase, arguments);
            status = result.filter(value -> !value.isBlank()).isPresent() ? "available" : "unavailable";
            return result;
        } finally {
            LOG.info("Native generation query extension=%s elapsed_us=%d status=%s", extensionName != null,
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - began), status);
        }
    }
}

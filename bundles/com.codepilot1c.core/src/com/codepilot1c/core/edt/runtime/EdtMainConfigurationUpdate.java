/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.runtime;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.commons.lang3.tuple.Triple;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseUpdateCallback;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseChangesResolutionResult;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IInfobaseSynchronizationStateManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IUpdateInfobaseFlow;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallation;
import com._1c.g5.v8.dt.platform.services.core.profiles.IProfileProvider;
import com._1c.g5.v8.dt.platform.services.core.profiles.ProfileKeys;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.RuntimeInstallation;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService.ConfigurationUpdateTarget;
import com.codepilot1c.core.logging.VibeLogger;

/** Pinned EDT 2026.2.2 entry that cannot dispatch dependent projects or a full import. */
final class EdtMainConfigurationUpdate {
    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(EdtMainConfigurationUpdate.class);
    static final String ENGINE = "EDT.OnDemandSynchronizationStrategy.doUpdateInfobase";
    private static final String SERVICES = "com._1c.g5.v8.dt.platform.services.core";
    private static final String INTERNAL = "com._1c.g5.v8.dt.internal.platform.services.core.infobases.sync.";
    private static final String API = "com._1c.g5.v8.dt.platform.services.core.infobases.sync.";

    @FunctionalInterface interface Check { void run() throws Exception; }
    @FunctionalInterface interface UpdateBody { InfobaseSyncResolution run(IUpdateInfobaseFlow flow) throws Exception; }

    static boolean update(EdtRuntimeGateway gateway, EdtRuntimeService runtime, ConfigurationUpdateTarget target,
            String expectedGeneration, IProgressMonitor monitor) throws Exception {
        try (var synchronizationLease = gateway.acquireNativeInfobaseSynchronizationManager();
                var stateLease = gateway.acquireNativeSynchronizationStateManager()) {
            Layout layout = new Layout(synchronizationLease, stateLease);
            var metadata = new EdtMetadataGateway();
            IV8Project project = metadata.getV8ProjectManager().getProject(target.project().getName());
            require(project != null && !(project instanceof IExtensionProject)
                    && !(project instanceof IExternalObjectProject)
                    && target.project().equals(project.getProject())
                    && metadata.getConfigurationProvider().getConfiguration(target.project()) != null,
                    "A native main configuration is required");
            IDtProject dtProject = project.getDtProject();
            require(dtProject != null && target.project().equals(dtProject.getWorkspaceProject()),
                    "The native model owner changed");
            Object synchronization = invoke(layout.synchronization, synchronizationLease.service(), target.project());
            require(synchronization != null && synchronization.getClass() == layout.synchronizationType,
                    "Unknown native synchronization");
            synchronized (synchronization) {
                Object strategy = invoke(layout.strategy, synchronization);
                require(strategy != null && strategy.getClass() == layout.strategyType, "OnDemand strategy required");
                Object lock = invoke(layout.lock, strategy, target.infobase());
                require(lock != null, "Existing native connection required");
                synchronized (lock) {
                    Object carrier = invoke(layout.connection, strategy, target.infobase());
                    ConnectionIdentity captured = layout.captureConnection(carrier);
                    Object connection = captured.raw();
                    Check identity = () -> {
                        cancelled(monitor);
                        runtime.verifyConfigurationTarget(target);
                        require(!runtime.fullReloadRequired(target.infobase()), "The base requires explicit preparation");
                        require(invoke(layout.strategy, synchronization) == strategy
                                && invoke(layout.connection, strategy, target.infobase()) == carrier
                                && invoke(layout.lock, strategy, target.infobase()) == lock,
                                "The native strategy or connection changed");
                        layout.verifyConnection(captured, strategy, synchronization, target, dtProject);
                    };
                    identity.run();
                    invoke(layout.checkStatus, strategy, target.infobase());
                    Check beforeImport = () -> {
                        identity.run();
                        RuntimeInstallation installation = (RuntimeInstallation) invoke(layout.resolveInstallation, connection);
                        String generation = runtime.configurationGeneration(target.infobase(),
                                (IResolvableRuntimeInstallation) invoke(layout.installation, connection),
                                installation.getVersion().toString(), monitor);
                        requireGeneration(expectedGeneration, generation);
                        identity.run();
                    };
                    beforeImport.run();
                    var states = (IInfobaseSynchronizationStateManager) stateLease.service();
                    IUpdateInfobaseFlow real = null;
                    try {
                        real = states.startUpdateInfobaseFlow(dtProject, target.infobase());
                        require(real != null && real.getClass() == layout.flowType, "Unknown native flow");
                        var callback = (IInfobaseUpdateCallback) Proxy.newProxyInstance(
                                layout.callbackType.getClassLoader(), new Class<?>[] {layout.callbackType},
                                (proxy, method, args) -> EdtRuntimeService.handleConfigurationUpdateCallback(
                                        proxy, method, args, false));
                        IUpdateInfobaseFlow ownedFlow = real;
                        executeFlow(real, beforeImport, () -> layout.requirePureEmptyResources(ownedFlow),
                                guarded -> (InfobaseSyncResolution) invoke(layout.update,
                                strategy, false, dtProject, target.infobase(), callback, guarded, monitor));
                    } finally {
                        try {
                            if (real != null && !real.isFinished()) real.cancel();
                        } finally {
                            invoke(layout.notifyState, strategy, target.infobase());
                        }
                    }
                    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
                    var manager = (IInfobaseSynchronizationManager) synchronizationLease.service();
                    do {
                        identity.run();
                        if ("EQUAL".equals(manager.getEqualityState(target.project(), target.infobase()).name())) return true;
                        Thread.sleep(200);
                    } while (System.nanoTime() < deadline);
                    throw preparation("The delivered main configuration did not reach EQUAL");
                }
            }
        }
    }

    static void executeFlow(IUpdateInfobaseFlow real, Check beforeImport, UpdateBody body) throws Exception {
        executeFlow(real, beforeImport, () -> Layout.requireDefaultPureEmptyResources(real), body);
    }

    static void executeFlow(IUpdateInfobaseFlow real, Check beforeImport, Check pureEmptyResources,
            UpdateBody body) throws Exception {
        try {
            IUpdateInfobaseFlow guarded = guardFlow(real, beforeImport);
            InfobaseSyncResolution result = real.computeInFlow(() -> {
                guarded.isFullReloadRequired();
                guarded.hasSynchronizationInfo();
                Triple<?, ?, ?> delta = requireDeltaLayout(real.collectEdtObjectChanges());
                if (((Set<?>) delta.getLeft()).isEmpty() && ((Set<?>) delta.getMiddle()).isEmpty()
                        && ((Set<?>) delta.getRight()).isEmpty()) {
                    require(!real.isFullReloadRequired(), "The native flow changed to full import");
                    baseline(real);
                    pureEmptyResources.run();
                    beforeImport.run();
                    require(!real.isFullReloadRequired(), "The native flow changed to full import");
                    baseline(real);
                    pureEmptyResources.run();
                    LOG.info("Pure-empty native delta, resource-state-only synchronization, no platform update");
                    return new InfobaseSyncResolution(InfobaseChangesResolutionResult.NO_CHANGES);
                }
                requireDelta(delta);
                return body.run(guarded);
            }, EdtMainConfigurationUpdate::successful);
            require(successful(result), "Native incremental delivery did not finish");
        } finally {
            if (!real.isFinished()) real.cancel();
        }
    }

    /** Every native reader receives this proxy, while compute/finish/cancel retain the real handle. */
    static IUpdateInfobaseFlow guardFlow(IUpdateInfobaseFlow real, Check beforeImport) {
        return (IUpdateInfobaseFlow) Proxy.newProxyInstance(IUpdateInfobaseFlow.class.getClassLoader(),
                new Class<?>[] {IUpdateInfobaseFlow.class}, (proxy, method, args) -> {
                    if ("setFullReloadRequired".equals(method.getName())) {
                        throw preparation("A full import is outside this delivery");
                    }
                    Object result = invoke(method, real, args == null ? new Object[0] : args);
                    switch (method.getName()) {
                        case "isFullReloadRequired" -> {
                            require(Boolean.FALSE.equals(result), "The native flow requires full preparation");
                            baseline(real);
                            beforeImport.run();
                        }
                        case "getCurrentConfigDumpInfoPath" -> {
                            requireBaseline((Path) result);
                            beforeImport.run();
                        }
                        case "hasSynchronizationInfo" -> {
                            require(Boolean.TRUE.equals(result), "Native synchronization information is unavailable");
                            baseline(real);
                            beforeImport.run();
                        }
                        case "collectEdtObjectChanges" -> {
                            requireDelta(result);
                            require(!real.isFullReloadRequired(), "The native flow changed to full import");
                            baseline(real);
                            beforeImport.run();
                        }
                        default -> { }
                    }
                    return result;
                });
    }

    static void requireGeneration(String expected, String actual) {
        require(expected != null && !expected.isBlank() && expected.length() <= 4096
                && expected.equals(actual), "The approved database generation changed or is unavailable");
    }

    static void requireRawResourcesOutsideSourceScope(Object added, Object updated, Object removed) {
        require(added instanceof Map<?, ?> && updated instanceof Map<?, ?> && removed instanceof Set<?>,
                "Native raw resource changes are unavailable");
        requirePathsOutsideSourceScope(((Map<?, ?>) added).keySet());
        requirePathsOutsideSourceScope(((Map<?, ?>) updated).keySet());
        requirePathsOutsideSourceScope((Set<?>) removed);
    }

    private static void requirePathsOutsideSourceScope(Set<?> paths) {
        for (Object value : paths) {
            require(value instanceof String && !((String) value).isBlank(), "Unknown native resource path");
            String name = ((String) value).replace('\\', '/');
            Path path;
            try {
                path = Path.of(name);
            } catch (InvalidPathException failure) {
                throw preparation("Unknown native resource path");
            }
            require(path.getRoot() == null && name.equals(path.normalize().toString().replace('\\', '/')),
                    "Native resource paths must be canonical project-relative paths");
            for (Path segment : path) {
                String part = segment.toString();
                require(part.equals(part.strip()) && !part.endsWith("."), "Unknown native resource path");
            }
            String root = path.getName(0).toString();
            // SourceReceipt.files captures these project roots.
            require(!root.equalsIgnoreCase("src") && !root.equalsIgnoreCase("DT-INF")
                    && !root.equalsIgnoreCase(".settings") && !root.equalsIgnoreCase(".project"),
                    "Configuration source resources require native delivery");
        }
    }

    static void requireConnectionIdentity(ConfigurationUpdateTarget target, IProject project, InfobaseReference base)
            throws Exception {
        require(target.project().equals(project) && project.exists() && project.isOpen() && project.getLocation() != null
                && target.projectPath().equals(project.getLocation().toFile().toPath().toRealPath())
                && base != null && target.infobaseUuid() != null
                && Objects.equals(target.infobaseUuid(), base.getUuid())
                && target.binding().equals(EdtExtensionUpdateService.binding(base)),
                "The actual native connection differs from the approved project or base");
    }

    record ConnectionIdentity(Object carrier, Object raw, IProject initialProject, InfobaseReference initialInfobase,
            Object initialSettings, Object initialInstallation, ParticipantIdentity participants) {
        ConnectionIdentity(Object carrier, Object raw, IProject project, InfobaseReference base,
                Object settings, Object installation) {
            this(carrier, raw, project, base, settings, installation, null);
        }
    }

    record ParticipantIdentity(Object carrier, Collection<?> collection, List<?> members,
            Object profileProvider, Object projectManager) {
        ParticipantIdentity { members = List.copyOf(members); }
    }

    static Object unwrapConnection(Object carrier, Class<?> wrapperType, Field delegate,
            Class<?> incrementalType, Class<?> designerType) throws Exception {
        require(carrier != null, "Existing native connection required");
        require(delegate.getDeclaringClass() == wrapperType, "Unknown native delegate field");
        Object raw = carrier.getClass() == wrapperType ? delegate.get(carrier) : carrier;
        require(raw != null && (raw.getClass() == incrementalType || raw.getClass() == designerType),
                "Unknown native incremental connection");
        return raw;
    }

    record ConnectionPath(Object raw, Object participantCarrier) { }

    static ConnectionPath connectionPath(Object carrier, Class<?> reconnectableType, Field delegate,
            Class<?> participantType, Field participantDelegate, Class<?> incrementalType, Class<?> designerType) throws Exception {
        Object middle = carrier != null && carrier.getClass() == reconnectableType ? delegate.get(carrier) : null;
        if (middle != null && middle.getClass() == participantType) {
            return new ConnectionPath(unwrapConnection(middle, participantType, participantDelegate,
                    incrementalType, designerType), middle);
        }
        return new ConnectionPath(unwrapConnection(carrier, reconnectableType, delegate,
                incrementalType, designerType), null);
    }

    static void requireSameConnection(ConnectionIdentity captured, ConnectionIdentity current) {
        require(captured.carrier() == current.carrier() && captured.raw() == current.raw()
                && captured.initialProject() == current.initialProject()
                && captured.initialInfobase() == current.initialInfobase()
                && captured.initialSettings() == current.initialSettings()
                && captured.initialInstallation() == current.initialInstallation(),
                "The native carrier, delegate or reconnect state changed");
        requireSameParticipants(captured.participants(), current.participants());
    }

    static void requireParticipantTypes(List<?> members, Class<?> mobileType, Class<?> externalType) {
        require(members.isEmpty() || members.size() == 2 && members.get(0) != null && members.get(1) != null
                && members.get(0).getClass() == mobileType && members.get(1).getClass() == externalType,
                "Unknown native synchronization participants");
    }

    static void requireSameParticipants(ParticipantIdentity captured, ParticipantIdentity current) {
        if (captured == null && current == null) return;
        require(captured != null && current != null && captured.carrier() == current.carrier()
                && captured.collection() == current.collection()
                && captured.profileProvider() == current.profileProvider()
                && captured.projectManager() == current.projectManager()
                && captured.members().size() == current.members().size(),
                "The native participant carrier, collection or services changed");
        for (int index = 0; index < captured.members().size(); index++) {
            require(captured.members().get(index) == current.members().get(index),
                    "The native synchronization participants changed");
        }
    }

    static void requireMobileUpdateInactive(Object enabled) {
        require(enabled == null || Boolean.FALSE.equals(enabled), "Mobile publication update is outside this delivery");
    }

    static void requireParticipantsInactive(ParticipantIdentity participants, ConfigurationUpdateTarget target) throws Exception {
        if (participants == null || participants.members().isEmpty()) return;
        require(participants.profileProvider() instanceof IProfileProvider
                && participants.projectManager() instanceof IV8ProjectManager,
                "Native participant services are unavailable");
        var provider = (IProfileProvider) participants.profileProvider();
        var profile = provider.getProfile(target.infobase(), "1cv8.pfl", false);
        requireMobileUpdateInactive(profile == null ? null : profile.getBooleanValue(ProfileKeys.MOBILE_APPLICATION_AUTO_UPDATE));
        var manager = (IV8ProjectManager) participants.projectManager();
        var externalProjects = manager.getProjects(IExternalObjectProject.class);
        require(externalProjects != null, "Native external project inventory is unavailable");
        for (IExternalObjectProject project : externalProjects) {
            require(project != null && !IDependentProject.isDependent(project, target.project()),
                    "Dependent external object dumps are outside this delivery");
        }
    }

    static void requireReconnectTarget(ConnectionIdentity connection, ConfigurationUpdateTarget target,
            Object installation) throws Exception {
        if (connection.carrier() == connection.raw()) return;
        requireConnectionIdentity(target, connection.initialProject(), connection.initialInfobase());
        require(connection.initialInstallation() != null && connection.initialInstallation() == installation,
                "The native reconnect installation differs from its actual connection");
    }

    static Field pinnedField(Class<?> owner, String name, Class<?> type, int modifiers) throws Exception {
        Field field = owner.getDeclaredField(name);
        require(field.getDeclaringClass() == owner && field.getType() == type
                && field.getModifiers() == modifiers && field.trySetAccessible(),
                "The pinned native field layout is unavailable");
        return field;
    }

    static void requireDelta(Object result) {
        Triple<?, ?, ?> delta = requireDeltaLayout(result);
        require(!((Set<?>) delta.getLeft()).isEmpty() || !((Set<?>) delta.getMiddle()).isEmpty(),
                "No added or modified native objects were captured; explicit preparation is required");
    }

    private static Triple<?, ?, ?> requireDeltaLayout(Object result) {
        require(result instanceof Triple<?, ?, ?>, "Native delta is unavailable");
        Triple<?, ?, ?> delta = (Triple<?, ?, ?>) result;
        require(delta.getLeft() instanceof Set<?> && delta.getMiddle() instanceof Set<?> && delta.getRight() instanceof Set<?>,
                "Unknown native delta layout");
        return delta;
    }

    static boolean successful(InfobaseSyncResolution result) {
        if (result == null || !result.isFinished()) return false;
        var conflict = result.getInfobaseChangesResolutionResult();
        if (conflict != null && conflict != InfobaseChangesResolutionResult.NO_CHANGES) return false;
        var future = result.getConflictResolution();
        return future == null || future.isDone() && !future.isCancelled() && !future.isCompletedExceptionally()
                && future.getNow(null) != null && future.getNow(null).isOK();
    }

    private static void baseline(IUpdateInfobaseFlow real) throws Exception {
        requireBaseline(real.getCurrentConfigDumpInfoPath());
    }

    private static void requireBaseline(Path path) throws Exception {
        require(path != null && path.isAbsolute() && Files.isRegularFile(path) && Files.isReadable(path)
                && Files.size(path) > 0, "The native baseline dump information is unavailable");
    }

    static Object invoke(Method method, Object target, Object... args) throws Exception {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            if (failure.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException("Native invocation failed", failure.getCause());
        }
    }

    private static void cancelled(IProgressMonitor monitor) {
        if (monitor.isCanceled()) throw new OperationCanceledException();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw preparation(message);
    }

    private static EdtToolException preparation(String message) {
        return new EdtToolException(EdtToolErrorCode.EDT_NOT_READY, message);
    }

    /** All reflective members are resolved before a flow is started. No public-manager fallback exists. */
    private static final class Layout {
        final Class<?> synchronizationType, strategyType, flowType, callbackType, incrementalType, designerType, reconnectableType;
        final Class<?> participantType, mobileParticipantType, externalParticipantType;
        final Method synchronization, strategy, connection, lock, checkStatus, notifyState, update, strategyProject;
        final Method connectionProject, connectionBase, installation, resolveInstallation, incrementalSupported, connectionV8;
        final Method connectedBases;
        final Class<?> rawStateType;
        final Method currentFlowState, newResources, updatedResources, removedResources;
        final Field delegate, initialProject, initialInfobase, initialSettings, initialInstallation;
        final Field participantDelegate, participants, mobileProfileProvider, externalProjectManager;

        Layout(EdtRuntimeGateway.SynchronizationLease manager, EdtRuntimeGateway.SynchronizationLease states)
                throws Exception {
            Bundle provider = manager.reference().getBundle();
            requireBundle(provider, SERVICES, "24.0.0.v202610211527");
            require(provider == states.reference().getBundle(), "Native services have different providers");
            requireBundle(FrameworkUtil.getBundle(IDtProject.class), "com._1c.g5.v8.dt.core", "28.0.0.v202610211527");
            Class<?> managerType = provider.loadClass(INTERNAL + "InfobaseSynchronizationManager");
            Class<?> stateType = provider.loadClass(INTERNAL + "v2.InfobaseSynchronizationStateManager");
            require(manager.service().getClass() == managerType && states.service().getClass() == stateType
                    && FrameworkUtil.getBundle(managerType) == provider && FrameworkUtil.getBundle(stateType) == provider,
                    "Unknown native service implementation");
            synchronizationType = provider.loadClass(INTERNAL + "InfobaseSynchronization");
            strategyType = provider.loadClass(INTERNAL + "strategies.OnDemandSynchronizationStrategy");
            Class<?> strategyBase = provider.loadClass(INTERNAL + "strategies.AbstractSynchronizationStrategy");
            Class<?> connectionBaseType = provider.loadClass(INTERNAL + "connections.AbstractInfobaseConnection");
            incrementalType = provider.loadClass(INTERNAL + "connections.IncrementalInfobaseConnection");
            designerType = provider.loadClass(INTERNAL + "connections.DesignerSessionInfobaseConnection");
            reconnectableType = provider.loadClass(INTERNAL + "connections.ReconnectableInfobaseConnection");
            participantType = provider.loadClass(INTERNAL + "connections.ParticipantAwareInfobaseConnection");
            mobileParticipantType = provider.loadClass(INTERNAL + "MobileApplicationUpdateParticipant");
            externalParticipantType = provider.loadClass(INTERNAL + "ExternalObjectDumpParticipant");
            Class<?> connectionType = provider.loadClass(API + "connections.IInfobaseConnection");
            Class<?> reconnectableInterface = provider.loadClass(INTERNAL + "connections.IReconnectableInfobaseConnection");
            Class<?> participantInterface = provider.loadClass(INTERNAL + "IInfobaseSyncrhonizationParticipant");
            flowType = provider.loadClass(INTERNAL + "v2.UpdateInfobaseFlow");
            Class<?> abstractFlowType = provider.loadClass(INTERNAL + "v2.AbstractInfobaseSynchronizationFlow");
            Class<?> projectStateType = provider.loadClass(INTERNAL + "v2.IProjectSynchronizationFlowState");
            rawStateType = provider.loadClass(INTERNAL + "v2.SynchronizationFlowState");
            callbackType = provider.loadClass(API + "IInfobaseUpdateCallback");
            require(strategyType.getSuperclass() == strategyBase && incrementalType.getSuperclass() == connectionBaseType
                    && designerType.getSuperclass() == incrementalType && reconnectableType.getSuperclass() == Object.class
                    && Set.of(reconnectableType.getInterfaces()).equals(Set.of(connectionType, reconnectableInterface))
                    && participantType.getSuperclass() == Object.class
                    && Set.of(participantType.getInterfaces()).equals(Set.of(connectionType))
                    && mobileParticipantType.getSuperclass() == Object.class
                    && Set.of(mobileParticipantType.getInterfaces()).equals(Set.of(participantInterface))
                    && externalParticipantType.getSuperclass() == Object.class
                    && Set.of(externalParticipantType.getInterfaces()).equals(Set.of(participantInterface))
                    && callbackType == IInfobaseUpdateCallback.class
                    && provider.loadClass(API + "v2.IUpdateInfobaseFlow") == IUpdateInfobaseFlow.class,
                    "Native class hierarchy or interface wiring changed");
            for (Class<?> type : new Class<?>[] {synchronizationType, strategyType, strategyBase, connectionBaseType,
                    incrementalType, designerType, reconnectableType, connectionType, reconnectableInterface,
                    participantType, mobileParticipantType, externalParticipantType, participantInterface, flowType, callbackType,
                    abstractFlowType, projectStateType, rawStateType}) {
                require(FrameworkUtil.getBundle(type) == provider && type.getClassLoader() == managerType.getClassLoader(),
                        "Native classes have different providers or classloaders");
            }
            delegate = pinnedField(reconnectableType, "delegate", connectionType, Modifier.PRIVATE | Modifier.FINAL);
            initialProject = pinnedField(reconnectableType, "initialProject", IProject.class, Modifier.PRIVATE);
            initialInfobase = pinnedField(reconnectableType, "initialInfobase", InfobaseReference.class, Modifier.PRIVATE);
            initialSettings = pinnedField(reconnectableType, "initialSettings", provider.loadClass(
                    "com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessSettings"), Modifier.PRIVATE);
            initialInstallation = pinnedField(reconnectableType, "initialInstallation", IResolvableRuntimeInstallation.class,
                    Modifier.PRIVATE);
            participantDelegate = pinnedField(participantType, "delegate", connectionType, Modifier.PRIVATE | Modifier.FINAL);
            participants = pinnedField(participantType, "participants", Collection.class, Modifier.PRIVATE | Modifier.FINAL);
            mobileProfileProvider = pinnedField(mobileParticipantType, "profileProvider", IProfileProvider.class, Modifier.PRIVATE);
            externalProjectManager = pinnedField(externalParticipantType, "v8projectManager", IV8ProjectManager.class, Modifier.PRIVATE);
            synchronization = method(managerType, "getOrCreateSynchronization", synchronizationType, Modifier.PRIVATE, IProject.class);
            strategy = method(synchronizationType, "getStrategy", provider.loadClass(API + "strategies.ISynchronizationStrategy"), Modifier.PUBLIC);
            connectedBases = method(synchronizationType, "getConnectedInfobases", Collection.class, Modifier.PUBLIC);
            currentFlowState = method(abstractFlowType, "getCurrentFlowState", projectStateType, Modifier.PROTECTED);
            newResources = method(projectStateType, "getNewProjectResources", Map.class, Modifier.PUBLIC);
            updatedResources = method(projectStateType, "getUpdatedProjectResources", Map.class, Modifier.PUBLIC);
            removedResources = method(projectStateType, "getRemovedProjectResources", Set.class, Modifier.PUBLIC);
            connection = method(strategyBase, "getConnection", provider.loadClass(API + "connections.IInfobaseConnection"), Modifier.PUBLIC, InfobaseReference.class);
            lock = method(strategyBase, "getLock", Object.class, Modifier.PROTECTED, InfobaseReference.class);
            checkStatus = method(strategyBase, "checkSynchronizationStatus", void.class, Modifier.PROTECTED, InfobaseReference.class);
            notifyState = method(strategyBase, "notifySynchronizationStateChanged", void.class, Modifier.PROTECTED, InfobaseReference.class);
            strategyProject = method(strategyBase, "getProject", IProject.class, Modifier.PROTECTED);
            update = method(strategyType, "doUpdateInfobase", InfobaseSyncResolution.class, Modifier.PRIVATE,
                    boolean.class, IDtProject.class, InfobaseReference.class, IInfobaseUpdateCallback.class,
                    IUpdateInfobaseFlow.class, IProgressMonitor.class);
            connectionProject = method(connectionBaseType, "getProject", IProject.class, Modifier.PUBLIC);
            connectionBase = method(connectionBaseType, "getInfobaseReference", InfobaseReference.class, Modifier.PUBLIC);
            installation = method(connectionBaseType, "getInstallation", provider.loadClass(
                    "com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallation"), Modifier.PUBLIC);
            resolveInstallation = method(connectionBaseType, "resolveInstallationWithThickClient", RuntimeInstallation.class, Modifier.PRIVATE);
            incrementalSupported = method(connectionBaseType, "isIncrementalDumpSupported", boolean.class, Modifier.PROTECTED, RuntimeInstallation.class);
            connectionV8 = method(connectionBaseType, "getV8project", IV8Project.class, Modifier.PROTECTED);
            method(stateType, "startUpdateInfobaseFlow", IUpdateInfobaseFlow.class, Modifier.PUBLIC, IDtProject.class, InfobaseReference.class);
        }

        void requirePureEmptyResources(IUpdateInfobaseFlow flow) throws Exception {
            require(flow != null && flow.getClass() == flowType, "Unknown native flow");
            Object state = invoke(currentFlowState, flow);
            require(state != null && state.getClass() == rawStateType, "Unknown native raw resource state");
            requireRawResourcesOutsideSourceScope(invoke(newResources, state), invoke(updatedResources, state),
                    invoke(removedResources, state));
        }

        static void requireDefaultPureEmptyResources(IUpdateInfobaseFlow flow) throws Exception {
            require(flow != null, "Unknown native flow");
            Bundle provider = FrameworkUtil.getBundle(flow.getClass());
            requireBundle(provider, SERVICES, "24.0.0.v202610211527");
            Class<?> expectedFlow = provider.loadClass(INTERNAL + "v2.UpdateInfobaseFlow");
            Class<?> abstractFlow = provider.loadClass(INTERNAL + "v2.AbstractInfobaseSynchronizationFlow");
            Class<?> projectState = provider.loadClass(INTERNAL + "v2.IProjectSynchronizationFlowState");
            Class<?> rawState = provider.loadClass(INTERNAL + "v2.SynchronizationFlowState");
            require(flow.getClass() == expectedFlow && expectedFlow.getSuperclass() == abstractFlow,
                    "Unknown native flow");
            for (Class<?> type : new Class<?>[] {expectedFlow, abstractFlow, projectState, rawState}) {
                require(FrameworkUtil.getBundle(type) == provider && type.getClassLoader() == expectedFlow.getClassLoader(),
                        "Native raw state classes have different providers or classloaders");
            }
            Object state = invoke(method(abstractFlow, "getCurrentFlowState", projectState, Modifier.PROTECTED), flow);
            require(state != null && state.getClass() == rawState, "Unknown native raw resource state");
            requireRawResourcesOutsideSourceScope(
                    invoke(method(projectState, "getNewProjectResources", Map.class, Modifier.PUBLIC), state),
                    invoke(method(projectState, "getUpdatedProjectResources", Map.class, Modifier.PUBLIC), state),
                    invoke(method(projectState, "getRemovedProjectResources", Set.class, Modifier.PUBLIC), state));
        }

        ConnectionIdentity captureConnection(Object carrier) throws Exception {
            ConnectionPath path = connectionPath(carrier, reconnectableType, delegate, participantType,
                    participantDelegate, incrementalType, designerType);
            Object middle = path.participantCarrier();
            ParticipantIdentity participantIdentity = null;
            if (middle != null) {
                Object collection = participants.get(middle);
                require(collection instanceof Collection<?>, "Native participant collection is unavailable");
                List<?> members = new ArrayList<>((Collection<?>) collection);
                requireParticipantTypes(members, mobileParticipantType, externalParticipantType);
                participantIdentity = new ParticipantIdentity(middle, (Collection<?>) collection, members,
                        members.isEmpty() ? null : mobileProfileProvider.get(members.get(0)),
                        members.isEmpty() ? null : externalProjectManager.get(members.get(1)));
            }
            Object raw = path.raw();
            if (carrier == raw) return new ConnectionIdentity(carrier, raw, null, null, null, null);
            return new ConnectionIdentity(carrier, raw, (IProject) initialProject.get(carrier),
                    (InfobaseReference) initialInfobase.get(carrier), initialSettings.get(carrier),
                    initialInstallation.get(carrier), participantIdentity);
        }

        void verifyConnection(ConnectionIdentity captured, Object selectedStrategy, Object selectedSynchronization,
                ConfigurationUpdateTarget target, IDtProject dtProject) throws Exception {
            ConnectionIdentity current = captureConnection(captured.carrier());
            requireSameConnection(captured, current);
            requireParticipantsInactive(current.participants(), target);
            Object actual = current.raw();
            if (current.carrier() != actual) {
                requireReconnectTarget(current, target, invoke(installation, actual));
            }
            requireConnectionIdentity(target, (IProject) invoke(connectionProject, actual),
                    (InfobaseReference) invoke(connectionBase, actual));
            IV8Project owner = (IV8Project) invoke(connectionV8, actual);
            require(target.project().equals(invoke(strategyProject, selectedStrategy)) && owner != null
                    && !(owner instanceof IExtensionProject) && !(owner instanceof IExternalObjectProject)
                    && target.project().equals(owner.getProject()) && owner.getDtProject() == dtProject,
                    "The native connection model owner changed");
            Object connected = invoke(connectedBases, selectedSynchronization);
            require(connected instanceof Collection<?> && ((Collection<?>) connected).stream().anyMatch(value ->
                    value instanceof InfobaseReference base && target.binding().equals(EdtExtensionUpdateService.binding(base))),
                    "The approved base is not connected");
            RuntimeInstallation runtime = (RuntimeInstallation) invoke(resolveInstallation, actual);
            require(invoke(installation, actual) != null && runtime != null && runtime.getVersion() != null
                    && Boolean.TRUE.equals(invoke(incrementalSupported, actual, runtime)),
                    "The actual native runtime does not support incremental dump");
        }

        private static Method method(Class<?> owner, String name, Class<?> returns, int visibility, Class<?>... parameters)
                throws Exception {
            Method value = owner.getDeclaredMethod(name, parameters);
            int modifiers = value.getModifiers();
            require(value.getDeclaringClass() == owner && value.getReturnType() == returns
                    && !Modifier.isStatic(modifiers)
                    && (modifiers & (Modifier.PUBLIC | Modifier.PROTECTED | Modifier.PRIVATE)) == visibility
                    && value.trySetAccessible(), "The pinned native method layout is unavailable");
            return value;
        }

        private static void requireBundle(Bundle bundle, String name, String version) {
            require(bundle != null && name.equals(bundle.getSymbolicName()) && version.equals(bundle.getVersion().toString()),
                    "Unsupported native EDT provider or version");
        }
    }
}

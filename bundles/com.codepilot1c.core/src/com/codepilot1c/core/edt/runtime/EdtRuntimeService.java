package com.codepilot1c.core.edt.runtime;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessSettings;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAccessType;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolution;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolutionResult;
import com.codepilot1c.core.edt.infobase.NativeUpdateInteraction;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallation;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallationManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.MatchingRuntimeNotFound;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ComponentExecutorInfo;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ILaunchableRuntimeComponent;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentManager.ThickClientInfo;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionException;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder.ThickClientMode;
import com._1c.g5.v8.dt.platform.services.model.AppArch;
import com._1c.g5.v8.dt.platform.services.model.InfobaseAccess;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.RuntimeInstallation;
import com.codepilot1c.core.logging.VibeLogger;
import com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.IStandaloneServerService;
import com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.StandaloneServerInfobase;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.wst.server.core.IModule;
import org.eclipse.wst.server.core.IServer;

public class EdtRuntimeService {
    /** A known absent binding, preserving compatibility with IllegalStateException callers. */
    public static final class UnboundInfobaseException extends IllegalStateException {
        private static final long serialVersionUID=1L;
        public UnboundInfobaseException(String message){super(message);}
    }

    public static final String MAIN_CONFIGURATION_ENGINE = EdtMainConfigurationUpdate.ENGINE;

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(EdtRuntimeService.class);

    /**
     * Runtime-type and component-type ids used to resolve the thick client launcher. EDT 2025.2
     * (services.core 21.x) dropped the {@code IRuntimeComponentManager.getThickClientInfo(...)}
     * convenience methods; their former bodies resolved an {@link IResolvableRuntimeInstallation}
     * for these ids and delegated to {@code resolveExecutor(...)}. We inline that logic in
     * {@link #resolveThickClient}.
     */
    private static final String RUNTIME_TYPE_ENTERPRISE_PLATFORM =
            "com._1c.g5.v8.dt.platform.services.core.runtimeType.EnterprisePlatform"; //$NON-NLS-1$
    private static final String COMPONENT_TYPE_THICK_CLIENT =
            "com._1c.g5.v8.dt.platform.services.core.componentTypes.ThickClient"; //$NON-NLS-1$

    private final EdtRuntimeGateway gateway;

    public static final class AccessSettings {
        private final boolean osAuthentication;
        private final boolean infobaseAuthentication;
        private final String userName;
        private final String password;
        private final String additionalParameters;

        private AccessSettings(boolean osAuthentication, boolean infobaseAuthentication,
                               String userName, String password, String additionalParameters) {
            this.osAuthentication = osAuthentication;
            this.infobaseAuthentication = infobaseAuthentication;
            this.userName = userName;
            this.password = password;
            this.additionalParameters = additionalParameters;
        }

        public boolean isOsAuthentication() {
            return osAuthentication;
        }

        public boolean isInfobaseAuthentication() {
            return infobaseAuthentication;
        }

        public String getUserName() {
            return userName;
        }

        public String getPassword() {
            return password;
        }

        public String getAdditionalParameters() {
            return additionalParameters;
        }

        public static AccessSettings osAuthentication(String additionalParameters) {
            return new AccessSettings(true, false, null, null, additionalParameters);
        }

        public static AccessSettings infobaseAuthentication(String userName, String password,
                                                            String additionalParameters) {
            return new AccessSettings(false, true, userName, password, additionalParameters);
        }

        public static AccessSettings additionalParameters(String additionalParameters) {
            return new AccessSettings(false, false, null, null, additionalParameters);
        }

        public AccessSettings withAdditionalParameters(String additionalParameters) {
            return new AccessSettings(osAuthentication, infobaseAuthentication, userName, password,
                    additionalParameters);
        }
    }

    public EdtRuntimeService() {
        this(new EdtRuntimeGateway());
    }

    public EdtRuntimeService(EdtRuntimeGateway gateway) {
        this.gateway = gateway;
    }

    protected com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext currentContext(IProject project) {
        return new EdtInfobaseConnectService(gateway).currentContext(project);
    }

    public InfobaseReference resolveDefaultInfobase(String projectName) {
        IProject project = gateway.resolveProject(projectName);
        if (project == null) {
            throw new IllegalStateException("EDT project not found: " + projectName); //$NON-NLS-1$
        }

        // Primary path: file-binding via IInfobaseAssociationManager.
        boolean associationPresent = false;
        InfobaseReference infobase = null;
        Throwable primaryFailure = null;
        try {
            IInfobaseAssociationManager manager = gateway.getInfobaseAssociationManager();
            java.util.Optional<IInfobaseAssociation> associationOpt = manager.getAssociation(project, currentContext(project));
            if (associationOpt.isPresent()) {
                associationPresent = true;
                IInfobaseAssociation association = associationOpt.get();
                infobase = association.getDefaultInfobase();
                if (infobase == null && !association.getInfobases().isEmpty()) {
                    infobase = association.getInfobases().iterator().next();
                }
            }
        } catch (IllegalStateException e) {
            // IInfobaseAssociationManager service is unavailable; fall through to standalone path.
            LOG.warn("IInfobaseAssociationManager unavailable; attempting standalone-server fallback: " //$NON-NLS-1$
                    + e.getMessage(), e);
            primaryFailure = e;
        } catch (Exception e) {
            // EDT may throw InfobaseAssociationException for malformed/missing bindings;
            // treat as absent and fall back to the standalone path.
            LOG.warn("Failed to query IInfobaseAssociationManager for project " + projectName //$NON-NLS-1$
                    + "; attempting standalone-server fallback: " + e.getMessage(), e); //$NON-NLS-1$
            primaryFailure = e;
        }

        if (infobase != null) {
            return infobase;
        }

        // Fallback: standalone-server binding (com.e1c.g5.v8.dt.platform.standaloneserver.wst.core).
        InfobaseReference standaloneInfobase = resolveStandaloneInfobase(project);
        if (standaloneInfobase != null) {
            return standaloneInfobase;
        }

        String message;
        if (!associationPresent && primaryFailure == null) {
            message = "Infobase association not found for project: " + projectName; //$NON-NLS-1$
        } else {
            message = "Infobase reference not found for project: " + projectName; //$NON-NLS-1$
        }
        IllegalStateException failure = primaryFailure==null?new UnboundInfobaseException(message):new IllegalStateException(message);
        if (primaryFailure != null) {
            // Preserve the original primary-path exception so diagnostics can trace back to the
            // underlying IInfobaseAssociationManager failure even when fallback also fails.
            failure.addSuppressed(primaryFailure);
        }
        throw failure;
    }

    /**
     * Attempts to resolve an {@link InfobaseReference} for a project bound through the standalone
     * server plugin. Returns {@code null} if the standalone service is not registered, no server
     * hosts an infobase module for this project, or the module cannot be adapted.
     *
     * <p>Uses the non-blocking {@code peekStandaloneServerService()} accessor so that a missing
     * standalone-server service does not stall the agent tool dispatcher while a 30-second
     * {@code ServiceTracker.waitForService} elapses.
     */
    private InfobaseReference resolveStandaloneInfobase(IProject project) {
        IStandaloneServerService service = gateway.peekStandaloneServerService();
        if (service == null) {
            return null;
        }
        String projectName = project.getName();
        java.util.List<IServer> servers;
        try {
            servers = service.getServers();
        } catch (Exception | NoSuchMethodError e) {
            // Standalone-server enumeration runs through EDT internal services that may invoke
            // interruptible operations. Restore the interrupt flag if it was raised so that
            // upstream cancellation propagates instead of being silently swallowed.
            if (e instanceof InterruptedException || Thread.interrupted()) {
                Thread.currentThread().interrupt();
            }
            LOG.warn("Standalone server enumeration failed: " + e.getMessage(), e); //$NON-NLS-1$
            return null;
        }
        if (servers == null || servers.isEmpty()) {
            return null;
        }
        for (IServer server : servers) {
            if (server == null) {
                continue;
            }
            IModule[] modules = server.getModules();
            if (modules == null) {
                continue;
            }
            for (IModule module : modules) {
                if (!(module instanceof StandaloneServerInfobase standaloneInfobase)) {
                    continue;
                }
                if (!matchesProject(standaloneInfobase, project, projectName)) {
                    continue;
                }
                InfobaseReference adapted = adaptStandaloneInfobase(standaloneInfobase);
                if (adapted != null) {
                    return adapted;
                }
            }
        }
        return null;
    }

    private static boolean matchesProject(StandaloneServerInfobase infobase, IProject project, String projectName) {
        IProject modProject = infobase.getProject();
        if (modProject != null && modProject.equals(project)) {
            return true;
        }
        String modProjectName = infobase.getProjectName();
        return modProjectName != null && modProjectName.equals(projectName);
    }

    private static InfobaseReference adaptStandaloneInfobase(StandaloneServerInfobase infobase) {
        try {
            Object adapter = infobase.getAdapter(InfobaseReference.class);
            if (adapter instanceof InfobaseReference ref) {
                return ref;
            }
            // Fallback to loadAdapter if the adapter factory has not yet been registered.
            Object loaded = infobase.loadAdapter(InfobaseReference.class, new NullProgressMonitor());
            if (loaded instanceof InfobaseReference ref) {
                return ref;
            }
        } catch (Exception | NoSuchMethodError e) {
            // EDT adapter factories may run user/internal code that performs interruptible
            // operations; if the worker thread was interrupted during the adapter resolution
            // we must restore the interrupt flag so callers (and the agent dispatcher) can
            // observe cancellation instead of treating the result as a benign null.
            if (e instanceof InterruptedException || Thread.interrupted()) {
                Thread.currentThread().interrupt();
            }
            LOG.warn("Failed to adapt standalone-server infobase to InfobaseReference: " //$NON-NLS-1$
                    + e.getMessage(), e);
        }
        return null;
    }

    /**
     * Web client (and designer) URLs of the project's standalone-server infobase, plus the server
     * state. The web client URL ({@link #webClientUrl()}) is what a browser/Playwright session should
     * navigate to in order to verify the running 1C interface. The URL already embeds host and port.
     */
    public record WebClientInfo(
            boolean available,
            String message,
            String webClientUrl,
            String designerUrl,
            boolean serverRunning,
            String serverState,
            String serverName) {
        static WebClientInfo unavailable(String message) {
            return new WebClientInfo(false, message, null, null, false, null, null);
        }
    }

    public record BoundWebClient(WebClientInfo info, String applicationId, String baseUuid, String binding,
            InfobaseReference base) { }

    /** Resolves the publication of an explicitly assigned physical infobase. */
    public BoundWebClient resolveBoundWebClient(String project, String applicationId, String baseUuid,
            String expectedBinding) throws Exception {
        java.util.UUID expectedBase = java.util.UUID.fromString(baseUuid);
        if (!expectedBase.toString().equals(baseUuid)) {
            throw new IllegalArgumentException("Canonical base_uuid required");
        }
        var target = com.codepilot1c.core.edt.observability.StandaloneServerTarget.resolve(gateway, project, applicationId);
        if (!expectedBase.equals(target.base().getUuid())) {
            throw new IllegalStateException("The selected standalone application points to a different base_uuid");
        }
        var webUrl = target.service().getInfobaseUrl(target.module());
        if (webUrl == null || !webUrl.isAbsolute() || webUrl.getHost() == null
                || !java.util.Set.of("http", "https").contains(webUrl.getScheme())
                || webUrl.getUserInfo() != null || webUrl.getFragment() != null) {
            throw new IllegalStateException("A standalone HTTP(S) publication URL is required");
        }
        String binding = com.codepilot1c.core.edt.infobase.InfobasePaths.fingerprintHash(java.util.Map.of(
                "server_binding", target.binding(), "web_client_url", webUrl.toString()));
        if (expectedBinding != null && !expectedBinding.equals(binding)) {
            throw new IllegalStateException("The standalone web publication binding changed");
        }
        var server = target.server();
        var info = new WebClientInfo(true, "", webUrl.toString(),
                standaloneUrlString(() -> target.service().getDesignerUrl(target.module())),
                isServerRunning(server), serverStateName(server), safeServerName(server));
        return new BoundWebClient(info, target.applicationId(), baseUuid, binding, target.base());
    }

    /**
     * Resolves the web client URL of the standalone-server infobase bound to the given project,
     * using {@code IStandaloneServerService.getInfobaseUrl(...)}. Never throws — returns an
     * {@code available=false} {@link WebClientInfo} with a human-readable {@code message} instead.
     */
    public WebClientInfo resolveWebClientInfo(String projectName) {
        IProject project;
        try {
            project = gateway.resolveProject(projectName);
        } catch (RuntimeException e) {
            return WebClientInfo.unavailable("Project not found: " + projectName); //$NON-NLS-1$
        }
        if (project == null) {
            return WebClientInfo.unavailable("Project not found: " + projectName); //$NON-NLS-1$
        }
        IStandaloneServerService service = gateway.peekStandaloneServerService();
        if (service == null) {
            return WebClientInfo.unavailable("Standalone server service is not available in this EDT session."); //$NON-NLS-1$
        }
        java.util.List<IServer> servers;
        try {
            servers = service.getServers();
        } catch (Exception | NoSuchMethodError e) {
            if (e instanceof InterruptedException || Thread.interrupted()) {
                Thread.currentThread().interrupt();
            }
            return WebClientInfo.unavailable("Failed to enumerate standalone servers: " + e.getMessage()); //$NON-NLS-1$
        }
        if (servers == null || servers.isEmpty()) {
            return WebClientInfo.unavailable("No standalone server is registered in this EDT workspace."); //$NON-NLS-1$
        }
        for (IServer server : servers) {
            if (server == null) {
                continue;
            }
            IModule[] modules = server.getModules();
            if (modules == null) {
                continue;
            }
            for (IModule module : modules) {
                if (!(module instanceof StandaloneServerInfobase standaloneInfobase)
                        || !matchesProject(standaloneInfobase, project, project.getName())) {
                    continue;
                }
                String webUrl = standaloneUrlString(() -> service.getInfobaseUrl(standaloneInfobase));
                String designerUrl = standaloneUrlString(() -> service.getDesignerUrl(standaloneInfobase));
                return new WebClientInfo(true, "", webUrl, designerUrl, //$NON-NLS-1$
                        isServerRunning(server), serverStateName(server), safeServerName(server));
            }
        }
        return WebClientInfo.unavailable(
                "No standalone-server infobase is bound to project '" + project.getName() //$NON-NLS-1$
                        + "'. Connect/create the infobase and start the server first."); //$NON-NLS-1$
    }

    @FunctionalInterface
    private interface UrlSupplier {
        Object get() throws Exception; // NOSONAR — wraps EDT's checked StandaloneServerException
    }

    private static String standaloneUrlString(UrlSupplier supplier) {
        try {
            Object uri = supplier.get();
            return uri == null ? null : uri.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isServerRunning(IServer server) {
        try {
            return server.getServerState() == IServer.STATE_STARTED;
        } catch (Exception e) {
            return false;
        }
    }

    private static String serverStateName(IServer server) {
        try {
            return switch (server.getServerState()) {
                case IServer.STATE_STARTED -> "started"; //$NON-NLS-1$
                case IServer.STATE_STARTING -> "starting"; //$NON-NLS-1$
                case IServer.STATE_STOPPED -> "stopped"; //$NON-NLS-1$
                case IServer.STATE_STOPPING -> "stopping"; //$NON-NLS-1$
                default -> "unknown"; //$NON-NLS-1$
            };
        } catch (Exception e) {
            return "unknown"; //$NON-NLS-1$
        }
    }

    private static String safeServerName(IServer server) {
        try {
            String name = server.getName();
            return name == null ? "" : name; //$NON-NLS-1$
        } catch (Exception e) {
            return ""; //$NON-NLS-1$
        }
    }

    public AccessSettings resolveAccessSettings(String projectName) {
        InfobaseReference infobase = resolveDefaultInfobase(projectName);
        return resolveAccessSettings(infobase);
    }

    public AccessSettings resolveAccessSettings(InfobaseReference infobase) {
        if (infobase == null) {
            return null;
        }
        IInfobaseAccessSettings settings;
        try {
            IInfobaseAccessManager accessManager = gateway.getInfobaseAccessManager();
            settings = resolveAccessManagerSettings(accessManager, infobase);
        } catch (Exception | LinkageError e) {
            return null;
        }
        if (settings == null || settings == IInfobaseAccessSettings.NOT_DEFINED) {
            return null;
        }
        InfobaseAccess access = settings.access();
        boolean osAuth = access == InfobaseAccess.OS;
        boolean infobaseAuth = access == InfobaseAccess.INFOBASE;
        return new AccessSettings(osAuth, infobaseAuth, settings.userName(), settings.password(),
                settings.additionalProperties());
    }

    public ThickClientInfo resolveThickClientInfo(InfobaseReference infobase) {
        return resolveThickClientInfo(infobase, null);
    }

    public ThickClientInfo resolveThickClientInfo(InfobaseReference infobase, String versionMask) {
        IRuntimeComponentManager runtimeComponentManager = gateway.getRuntimeComponentManager();
        IResolvableRuntimeInstallationManager installationManager =
                gateway.getResolvableRuntimeInstallationManager();
        ThickClientInfo info;
        try {
            IResolvableRuntimeInstallation resolvable;
            if (versionMask != null && !versionMask.isBlank()) {
                resolvable = installationManager.resolveByVersionOrMask(RUNTIME_TYPE_ENTERPRISE_PLATFORM, versionMask);
            } else {
                resolvable = installationManager.resolveByProjectAndInfobase(RUNTIME_TYPE_ENTERPRISE_PLATFORM,
                        null, infobase, InfobaseAccessType.UPDATE);
            }
            info = resolveThickClient(runtimeComponentManager, resolvable, infobase);
        } catch (Exception | NoSuchMethodError e) {
            LOG.warn("Failed to resolve thick client (possible EDT API incompatibility): " + e.getMessage(), e); //$NON-NLS-1$
            return null;
        }
        if (info == null || info.component() == null || info.component().getFile() == null) {
            throw new IllegalStateException("Thick client runtime component not resolved for infobase"); //$NON-NLS-1$
        }
        return info;
    }

    /**
     * Resolves the thick client launcher for a runtime installation, replacing the
     * {@code IRuntimeComponentManager.getThickClientInfo(...)} methods removed in EDT 2025.2. This
     * mirrors their former private {@code resolveThickClient} body: pick the app architecture from
     * the infobase (or {@link AppArch#AUTO}), resolve the concrete {@link RuntimeInstallation} for
     * the thick client component, then ask {@code resolveExecutor} for the launchable component and
     * its launcher.
     */
    private static ThickClientInfo resolveThickClient(IRuntimeComponentManager runtimeComponentManager,
            IResolvableRuntimeInstallation resolvable, InfobaseReference infobase)
            throws MatchingRuntimeNotFound, RuntimeExecutionException {
        AppArch appArch = infobase != null ? infobase.getAppArch() : AppArch.AUTO;
        RuntimeInstallation installation = resolvable.resolve(List.of(COMPONENT_TYPE_THICK_CLIENT), appArch);
        ComponentExecutorInfo<ILaunchableRuntimeComponent, IThickClientLauncher> executorInfo =
                runtimeComponentManager.resolveExecutor(ILaunchableRuntimeComponent.class,
                        IThickClientLauncher.class, installation, COMPONENT_TYPE_THICK_CLIENT);
        return new ThickClientInfo(resolvable, executorInfo.getInstallation(), executorInfo.getComponent(),
                executorInfo.getExecutor());
    }

    public RuntimeExecutionCommandBuilder buildTestManagerCommand(String projectName, File epfPath,
                                                                  File vaParamsPath, File workspaceRoot,
                                                                  boolean showMainForm, boolean quietInstall,
                                                                  boolean clearStepsCache, File logFile) {
        return buildTestManagerCommand(projectName, epfPath, vaParamsPath, workspaceRoot, showMainForm,
                quietInstall, clearStepsCache, logFile, null);
    }

    public RuntimeExecutionCommandBuilder buildTestManagerCommand(String projectName, File epfPath,
                                                                  File vaParamsPath, File workspaceRoot,
                                                                  boolean showMainForm, boolean quietInstall,
                                                                  boolean clearStepsCache, File logFile,
                                                                  String versionMask) {
        return buildTestManagerCommand(projectName, epfPath, vaParamsPath, workspaceRoot, showMainForm,
                quietInstall, clearStepsCache, logFile, versionMask, null);
    }

    public RuntimeExecutionCommandBuilder buildTestManagerCommand(String projectName, File epfPath,
                                                                  File vaParamsPath, File workspaceRoot,
                                                                  boolean showMainForm, boolean quietInstall,
                                                                  boolean clearStepsCache, File logFile,
                                                                  String versionMask,
                                                                  AccessSettings explicitAccessSettings) {
        return buildTestManagerCommand(projectName, epfPath, vaParamsPath, workspaceRoot, showMainForm,
                quietInstall, clearStepsCache, logFile, versionMask, explicitAccessSettings, true);
    }

    /**
     * @param applyFeaturePlayerStartupOption when {@code false}, no {@code /C StartFeaturePlayer;...}
     *        option is added and the caller is expected to set its own startup option. The platform
     *        builder APPENDS startup options rather than replacing them, so a caller that needs a
     *        different {@code /C} (YAxUnit uses {@code /C RunUnitTests=<config.json>}) must suppress
     *        the Vanessa one — otherwise the command carries two {@code /C} parameters, only the
     *        first is honoured by the platform, and the client silently starts Vanessa FeaturePlayer
     *        instead of running the tests (empty yaxunit.log, no junit.xml).
     */
    public RuntimeExecutionCommandBuilder buildTestManagerCommand(String projectName, File epfPath,
                                                                  File vaParamsPath, File workspaceRoot,
                                                                  boolean showMainForm, boolean quietInstall,
                                                                  boolean clearStepsCache, File logFile,
                                                                  String versionMask,
                                                                  AccessSettings explicitAccessSettings,
                                                                  boolean applyFeaturePlayerStartupOption) {
        InfobaseReference infobase = resolveDefaultInfobase(projectName);
        ThickClientInfo info = resolveThickClientInfo(infobase, versionMask);
        File clientFile = info.component().getFile();

        RuntimeExecutionCommandBuilder builder = new RuntimeExecutionCommandBuilder(clientFile,
                ThickClientMode.ENTERPRISE);
        if (infobase.getConnectionString() == null) {
            throw new IllegalStateException("Infobase connection string not available"); //$NON-NLS-1$
        }
        builder.forInfobase(infobase.getConnectionString(), false);
        if (explicitAccessSettings != null) {
            applyAccessSettings(builder, explicitAccessSettings);
        } else {
            applyAccessSettings(builder, infobase);
        }
        builder.testManagerMode();
        if (epfPath != null) {
            builder.execute(epfPath.getAbsolutePath());
        }
        if (applyFeaturePlayerStartupOption) {
            builder.startupOption(buildStartupOption(vaParamsPath, workspaceRoot, showMainForm, quietInstall,
                    clearStepsCache));
        }
        builder.disableStartupDialogs();
        builder.disableStartupMessages();
        if (logFile != null) {
            builder.logTo(logFile, true);
        }
        return builder;
    }

    public RuntimeExecutionCommandBuilder buildSingleClientCommand(String projectName, File epfPath,
                                                                   File vaParamsPath, File workspaceRoot,
                                                                   boolean showMainForm, boolean quietInstall,
                                                                   boolean clearStepsCache, File logFile) {
        return buildSingleClientCommand(projectName, epfPath, vaParamsPath, workspaceRoot, showMainForm,
                quietInstall, clearStepsCache, logFile, null);
    }

    public RuntimeExecutionCommandBuilder buildSingleClientCommand(String projectName, File epfPath,
                                                                   File vaParamsPath, File workspaceRoot,
                                                                   boolean showMainForm, boolean quietInstall,
                                                                   boolean clearStepsCache, File logFile,
                                                                   String versionMask) {
        return buildSingleClientCommand(projectName, epfPath, vaParamsPath, workspaceRoot, showMainForm,
                quietInstall, clearStepsCache, logFile, versionMask, null);
    }

    public RuntimeExecutionCommandBuilder buildSingleClientCommand(String projectName, File epfPath,
                                                                   File vaParamsPath, File workspaceRoot,
                                                                   boolean showMainForm, boolean quietInstall,
                                                                   boolean clearStepsCache, File logFile,
                                                                   String versionMask,
                                                                   AccessSettings explicitAccessSettings) {
        InfobaseReference infobase = resolveDefaultInfobase(projectName);
        ThickClientInfo info = resolveThickClientInfo(infobase, versionMask);
        File clientFile = info.component().getFile();

        RuntimeExecutionCommandBuilder builder = new RuntimeExecutionCommandBuilder(clientFile,
                ThickClientMode.ENTERPRISE);
        if (infobase.getConnectionString() == null) {
            throw new IllegalStateException("Infobase connection string not available"); //$NON-NLS-1$
        }
        builder.forInfobase(infobase.getConnectionString(), false);
        if (explicitAccessSettings != null) {
            applyAccessSettings(builder, explicitAccessSettings);
        } else {
            applyAccessSettings(builder, infobase);
        }
        if (epfPath != null) {
            builder.execute(epfPath.getAbsolutePath());
        }
        builder.startupOption(buildStartupOption(vaParamsPath, workspaceRoot, showMainForm, quietInstall,
                clearStepsCache));
        builder.disableStartupDialogs();
        builder.disableStartupMessages();
        if (logFile != null) {
            builder.logTo(logFile, true);
        }
        return builder;
    }

    public RuntimeExecutionCommandBuilder buildUpdateCommand(String projectName, File logFile) {
        InfobaseReference infobase = resolveDefaultInfobase(projectName);
        ThickClientInfo info = resolveThickClientInfo(infobase);
        File clientFile = info.component().getFile();

        RuntimeExecutionCommandBuilder builder = new RuntimeExecutionCommandBuilder(clientFile,
                ThickClientMode.DESIGNER);
        if (infobase.getConnectionString() == null) {
            throw new IllegalStateException("Infobase connection string not available"); //$NON-NLS-1$
        }
        builder.forInfobase(infobase.getConnectionString(), false);
        applyAccessSettings(builder, infobase);
        invokeCompatibleNoArg(builder,
                "updateDatabaseConfiguration", "updateInfobase"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.disableStartupDialogs();
        builder.disableStartupMessages();
        if (logFile != null) {
            builder.logTo(logFile, true);
        }
        return builder;
    }

    public ProcessBuilder buildEnterpriseLaunchProcess(EdtResolvedLaunchContext context,
            String additionalParameters, File logFile) {
        if (context == null) {
            throw new IllegalArgumentException("Launch context is required"); //$NON-NLS-1$
        }
        InfobaseReference infobase = context.infobase();
        if (infobase == null) {
            throw new IllegalStateException("Infobase reference not available"); //$NON-NLS-1$
        }
        if (context.clientFile() == null) {
            throw new IllegalStateException("Client executable not available"); //$NON-NLS-1$
        }
        RuntimeExecutionCommandBuilder builder = new RuntimeExecutionCommandBuilder(
                context.clientFile(), ThickClientMode.ENTERPRISE);
        if (infobase.getConnectionString() == null) {
            throw new IllegalStateException("Infobase connection string not available"); //$NON-NLS-1$
        }
        builder.forInfobase(infobase.getConnectionString(), false);
        AccessSettings effectiveSettings = mergeAdditionalParameters(context.accessSettings(), additionalParameters);
        applyAccessSettings(builder, effectiveSettings);
        builder.disableStartupDialogs();
        builder.disableStartupMessages();
        if (logFile != null) {
            builder.logTo(logFile, true);
        }
        return builder.toProcessBuilder();
    }

    public boolean updateInfobase(String projectName) throws Exception {
        return updateInfobase(projectName, true, new NullProgressMonitor());
    }

    /** Updates the explicitly resolved test infobase through the existing Bridge workflow. */
    public boolean updateInfobase(String projectName, InfobaseReference infobase, boolean keepConnected,
            IProgressMonitor monitor) throws Exception {
        return updateBoundInfobase(projectName, infobase, keepConnected, monitor, false);
    }

    public boolean updateBoundInfobase(String projectName, InfobaseReference infobase, boolean keepConnected,
            IProgressMonitor monitor, boolean fullReload) throws Exception {
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !project.exists()) {
            throw new IllegalStateException("EDT project not found: " + projectName);
        }
        return updateInfobase(project, infobase, keepConnected, monitor, fullReload);
    }

    public boolean updateInfobase(String projectName, boolean keepConnected, IProgressMonitor monitor)
            throws Exception {
        return updateInfobase(projectName, keepConnected, monitor, false);
    }

    public boolean updateInfobase(String projectName, boolean keepConnected, IProgressMonitor monitor,
            boolean fullReload) throws Exception {
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !project.exists()) {
            throw new IllegalStateException("EDT project not found: " + projectName);
        }
        InfobaseReference infobase = resolveDefaultInfobase(projectName);
        return updateInfobase(project, infobase, keepConnected, monitor, fullReload);
    }

    /** Explicit-reference variant never redirects a provisioning operation to another default base. */
    public boolean updateInfobase(IProject project, InfobaseReference infobase, boolean keepConnected,
            IProgressMonitor monitor, boolean fullReload) throws Exception {
        return updateInfobase(project, infobase, keepConnected, monitor, fullReload, true);
    }

    /** Captured native target for a guarded main-configuration update. */
    public record ConfigurationUpdateTarget(IProject project, InfobaseReference infobase,
            String binding, java.util.UUID infobaseUuid, Path projectPath) { }

    public ConfigurationUpdateTarget prepareConfigurationUpdate(String projectName, InfobaseReference infobase,
            String expectedBinding) throws Exception {
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !java.util.Objects.equals(projectName, project.getName())
                || !project.exists() || !project.isOpen() || project.getLocation() == null
                || infobase == null || infobase.getUuid() == null
                || expectedBinding == null || !expectedBinding.matches("[a-f0-9]{64}")
                || !expectedBinding.equals(EdtExtensionUpdateService.binding(infobase))) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "The approved configuration update target differs");
        }
        return new ConfigurationUpdateTarget(project, infobase, expectedBinding, infobase.getUuid(),
                project.getLocation().toFile().toPath().toRealPath());
    }

    public boolean updateConfiguration(ConfigurationUpdateTarget target, String expectedGeneration,
            IProgressMonitor monitor) throws Exception {
        try (var operation = com.codepilot1c.core.edt.infobase.InfobaseWorkflow.useInfobase(target.project().getName(), target.infobase())) {
            verifyConfigurationTarget(target);
            EdtMainConfigurationUpdate.requireGeneration(expectedGeneration, expectedGeneration);
            if (fullReloadRequired(target.infobase())) {
                throw new EdtToolException(EdtToolErrorCode.EDT_NOT_READY, "Explicit native preparation is required");
            }
            return EdtMainConfigurationUpdate.update(gateway, this, target, expectedGeneration,
                    monitor == null ? new NullProgressMonitor() : monitor);
        }
    }

    void verifyConfigurationTarget(ConfigurationUpdateTarget target) throws Exception {
        IProject current = gateway.resolveProject(target.project().getName());
        if (current == null || !current.equals(target.project()) || !current.exists() || !current.isOpen()
                || current.getLocation() == null
                || !target.projectPath().equals(current.getLocation().toFile().toPath().toRealPath())
                || !target.binding().equals(EdtExtensionUpdateService.binding(target.infobase()))
                || !target.infobaseUuid().equals(target.infobase().getUuid())
                || !target.binding().equals(EdtExtensionUpdateService.binding(resolveDefaultInfobase(current.getName())))) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "The approved configuration update target changed");
        }
    }

    String configurationGeneration(InfobaseReference base, IResolvableRuntimeInstallation installation,
            String runtimeVersion, IProgressMonitor monitor) throws Exception {
        ThickClientInfo info = resolveThickClient(gateway.getRuntimeComponentManager(), installation, base);
        return EdtDeliveryStateService.generation(this, base, info, runtimeVersion, null, monitor).orElse(null);
    }

    private boolean updateInfobase(IProject project, InfobaseReference infobase, boolean keepConnected,
            IProgressMonitor monitor, boolean fullReload, boolean allowConflictOverride) throws Exception {
        try (var operation = com.codepilot1c.core.edt.infobase.InfobaseWorkflow.useInfobase(project == null ? null : project.getName(), infobase)) {
            fullReload = fullReload || fullReloadRequired(infobase);
            if (fullReload) fullReloadStarted(infobase);
            Object manager = gateway.getInfobaseSynchronizationManager();
            IProgressMonitor usedMonitor = monitor != null ? monitor : new NullProgressMonitor();
            Object callback = createAutoUpdateCallback(manager.getClass().getClassLoader(), allowConflictOverride);
            Method updateMethod = findMethod(manager.getClass(), fullReload ? "reloadInfobase" : "updateInfobase", 5);
            if (updateMethod == null) {
                throw new IllegalStateException("EDT updateInfobase method not found"); //$NON-NLS-1$
            }
            try (var interaction = NativeUpdateInteraction.observe(project == null ? null : project.getName(), infobase)) {
                Object result = updateMethod.invoke(manager, project, infobase, callback, Boolean.valueOf(keepConnected),
                        usedMonitor);
                boolean completed = interpretUpdateResult(result);
                if (completed && fullReload) {
                    verifyFullReload(project, infobase, usedMonitor);
                    fullReloadCompleted(infobase);
                }
                return completed;
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof Exception cause) {
                    throw cause;
                }
                throw new IllegalStateException("EDT updateInfobase failed: " + e.getMessage(), e); //$NON-NLS-1$
            }
        }
    }

    public boolean reloadExtension(IProject extension, InfobaseReference infobase, boolean keepConnected,
            boolean allowConflictOverride, IProgressMonitor monitor) throws Exception {
        IProgressMonitor usedMonitor = monitor != null ? monitor : new NullProgressMonitor();
        try (var operation = com.codepilot1c.core.edt.infobase.InfobaseWorkflow.useInfobase(extension.getName(), infobase);
                EdtRuntimeGateway.SynchronizationLease lease = gateway.acquireNativeInfobaseSynchronizationManager()) {
            Object manager = lease.service();
            Class<?> callbackType = Class.forName(
                    "com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseUpdateCallback",
                    true, manager.getClass().getClassLoader());
            Object callback = Proxy.newProxyInstance(callbackType.getClassLoader(), new Class<?>[] {callbackType},
                    (proxy, method, args) -> handleExtensionUpdateCallback(proxy, method, args, allowConflictOverride));
            return EdtExtensionReloadInvoker.reload(manager, extension, infobase, callback, keepConnected, usedMonitor,
                    EdtRuntimeService::verifyExtensionReloadStatus);
        }
    }

    static void verifyExtensionReloadStatus(org.eclipse.core.runtime.IStatus status) {
        if (!status.isOK()) {
            Throwable error = status.getException();
            String errorType = error == null ? "none" : error.getClass().getName();
            // Native errors can include credentials. Return only this recognized platform constraint.
            String compatibilityFailure =
                    "Режим совместимости расширения конфигурации больше режима совместимости основной конфигурации";
            boolean compatibilityMismatch = java.util.Objects.toString(status.getMessage(), "")
                    .contains(compatibilityFailure)
                    || error != null && java.util.Objects.toString(error.getMessage(), "")
                            .contains(compatibilityFailure);
            throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED,
                    "EDT extension reload failed [severity=" + status.getSeverity() + ", code=" + status.getCode()
                    + ", exception=" + errorType + "]"
                    + (compatibilityMismatch ? ". " + compatibilityFailure : ""));
        }
    }

    static Object handleExtensionUpdateCallback(Object proxy, Method method, Object[] args, boolean allowOverride) {
        if ("resolveInfobaseChanges".equals(method.getName()) || "onInfobaseChanges".equals(method.getName())) {
            if (!allowOverride) {
                throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED,
                        "The infobase extension has conflicting changes; review them before retrying with allow_conflict_override=true");
            }
            Object resolved = invokeConflictOverride(method, args);
            if (resolved == null || !method.getReturnType().isInstance(resolved)) {
                throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED,
                        "EDT could not resolve the extension conflict; no successful override was reported");
            }
            return resolved;
        }
        return handleUpdateCallback(proxy, method, args);
    }

    protected void fullReloadStarted(InfobaseReference base) throws Exception {
        com.codepilot1c.core.edt.infobase.InfobaseLifecycleState.requireFull(base);
    }

    protected void verifyFullReload(IProject project, InfobaseReference base, IProgressMonitor monitor) throws Exception {
        var manager = (com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager)
                gateway.getInfobaseSynchronizationManager();
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        do {
            if (monitor.isCanceled()) throw new org.eclipse.core.runtime.OperationCanceledException();
            if ("EQUAL".equals(manager.getEqualityState(project, base).name())) return;
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("Full reload did not reach EQUAL; next update still requires full reload");
    }

    public boolean requiresFullReload(String projectName) throws Exception {
        return fullReloadRequired(resolveDefaultInfobase(projectName));
    }

    protected boolean fullReloadRequired(InfobaseReference base) throws Exception {
        return com.codepilot1c.core.edt.infobase.InfobaseLifecycleState.requiresFull(base);
    }

    protected void fullReloadCompleted(InfobaseReference base) throws Exception {
        com.codepilot1c.core.edt.infobase.InfobaseLifecycleState.fullCompleted(base);
    }

    static boolean interpretUpdateResult(Object result) {
        if(result instanceof Boolean legacy){return legacy;}
        if(result instanceof org.eclipse.core.runtime.IStatus status){
            if(status.isOK()){return true;}
            if(status.matches(org.eclipse.core.runtime.IStatus.CANCEL)){throw new org.eclipse.core.runtime.OperationCanceledException("EDT update cancelled: "+status.getMessage());}
            throw new IllegalStateException("EDT update failed: "+status.getMessage(),status.getException());
        }
        throw new IllegalStateException("Unsupported EDT update result: "+(result==null?"null":result.getClass().getName()));
    }

    // EDT 2026.1 isConnected(project, base) only checks a project container.
    // A restored workspace can have that container without this base connection.
    static void ensureDevelopmentConnection(com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager manager,
            IProject project,InfobaseReference base,IProgressMonitor monitor) throws Exception {
        if(!"EQUAL".equals(manager.getEqualityState(project,base).name())) {
            try{manager.connectInfobase(project,base,monitor);}
            catch(Exception error){
                // The native strategy checks UUID membership and rejects a duplicate
                // connection even when that connected base is dirty. Suppress only
                // that exact SDK guard, never transport/access or generic errors.
                if(!isNativeAlreadyConnected(error,base))throw error;
            }
        }
    }

    static boolean isNativeAlreadyConnected(Throwable error,InfobaseReference base) {
        if(base==null||base.getName()==null||base.getName().isBlank())return false;
        for(Throwable cause=error;cause!=null;cause=cause.getCause()) {
            if(cause instanceof IllegalArgumentException && ("Infobase "+base.getName()+" is already connected").equals(cause.getMessage()))
                for(StackTraceElement frame:cause.getStackTrace())if(frame.getClassName().equals("com._1c.g5.v8.dt.internal.platform.services.core.infobases.sync.strategies.AbstractSynchronizationStrategy") && frame.getMethodName().equals("infobaseConnected"))return true;
        }
        return false;
    }

    public java.util.Map<String,Object> connectForDevelopment(String projectName,IProgressMonitor monitor) throws Exception {
        IProject project=gateway.resolveProject(projectName);
        InfobaseReference base=resolveDefaultInfobase(projectName);
        var manager=(com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager)gateway.getInfobaseSynchronizationManager();
        ensureDevelopmentConnection(manager,project,base,monitor);
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
        do {if(monitor.isCanceled()){throw new org.eclipse.core.runtime.OperationCanceledException();}var state=synchronizationState(projectName);if(Boolean.TRUE.equals(state.get("configuration_synchronized"))){return state;}Thread.sleep(200);}while(System.nanoTime()<deadline);
        return synchronizationState(projectName);
    }

    public java.util.Map<String,Object> synchronizationState(String projectName) throws Exception {
        return synchronizationState(projectName, resolveDefaultInfobase(projectName));
    }

    /** Read the named configuration's native equality against an already selected application. */
    public java.util.Map<String,Object> synchronizationState(String projectName, InfobaseReference base) throws Exception {
        IProject project=gateway.resolveProject(projectName);if(project==null || !project.exists()){throw new IllegalArgumentException("EDT project not found: "+projectName);}
        Object manager=gateway.getInfobaseSynchronizationManager();
        Method equality=manager.getClass().getMethod("getEqualityState",IProject.class,InfobaseReference.class);equality.setAccessible(true);Object state=equality.invoke(manager,project,base);
        Method connected=manager.getClass().getMethod("isConnected",IProject.class,InfobaseReference.class);connected.setAccessible(true);Object connection=connected.invoke(manager,project,base);
        String name=state instanceof Enum<?> value?value.name():String.valueOf(state);
        return java.util.Map.of("project",projectName,"name",java.util.Objects.toString(base.getName(),""),"uuid",java.util.Objects.toString(base.getUuid(),""),"connected",Boolean.TRUE.equals(connection),"equality",name,"configuration_synchronized","EQUAL".equals(name),"checked_at",java.time.Instant.now().toString(),"application_migrations_verified",false);
    }

    public void applyAccessSettings(RuntimeExecutionCommandBuilder builder, AccessSettings settings) {
        if (builder == null || settings == null) {
            return;
        }
        if (settings.isOsAuthentication()) {
            builder.osAuthentication(true);
        } else if (settings.isInfobaseAuthentication()) {
            String user = settings.getUserName();
            if (user != null && !user.isBlank()) {
                builder.userName(user);
            }
            String password = settings.getPassword();
            if (password != null && !password.isBlank()) {
                builder.userPassword(password);
            }
        }
        String additional = settings.getAdditionalParameters();
        if (additional != null && !additional.isBlank()) {
            builder.additionalParameters(additional);
        }
    }

    public AccessSettings mergeAdditionalParameters(AccessSettings settings, String additionalParameters) {
        if (settings == null) {
            String merged = normalizeAdditionalParameters(null, additionalParameters);
            return merged == null ? null : AccessSettings.additionalParameters(merged);
        }
        String merged = normalizeAdditionalParameters(settings.getAdditionalParameters(), additionalParameters);
        return settings.withAdditionalParameters(merged);
    }

    private static Object createAutoUpdateCallback(ClassLoader loader, boolean allowConflictOverride) throws ClassNotFoundException {
        Class<?> callbackInterface = Class.forName(
                "com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseUpdateCallback", //$NON-NLS-1$
                true,
                loader);
        return Proxy.newProxyInstance(callbackInterface.getClassLoader(),
                new Class<?>[] { callbackInterface },
                (Object proxy, Method method, Object[] args) -> handleConfigurationUpdateCallback(proxy, method, args, allowConflictOverride));
    }

    static Object handleConfigurationUpdateCallback(Object proxy, Method method, Object[] args, boolean allowOverride) {
        if (!allowOverride && ("resolveInfobaseChanges".equals(method.getName()) || "onInfobaseChanges".equals(method.getName()))) {
            throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED,
                    "The infobase has conflicting changes; architect verification is required before overriding them");
        }
        return handleUpdateCallback(proxy, method, args);
    }

    private static Object handleUpdateCallback(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        if ("onConfirm".equals(name)) { //$NON-NLS-1$
            return Boolean.TRUE;
        }
        // Perform the authorized override and adapt its result to the actual callback contract.
        // Current EDT returns an enum from overrideConflict and expects a resolution wrapper here.
        if ("resolveInfobaseChanges".equals(name) || "onInfobaseChanges".equals(name)) { //$NON-NLS-1$ //$NON-NLS-2$
            Object resolved = invokeConflictOverride(method, args);
            if (resolved == null) {
                throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED,
                        "EDT could not resolve the configuration conflict; no successful override was reported");
            }
            return resolved;
        }
        if ("toString".equals(name) && method.getParameterCount() == 0) { //$NON-NLS-1$
            return "AutoUpdateCallbackProxy"; //$NON-NLS-1$
        }
        if ("hashCode".equals(name) && method.getParameterCount() == 0) { //$NON-NLS-1$
            return Integer.valueOf(System.identityHashCode(proxy));
        }
        if ("equals".equals(name) && method.getParameterCount() == 1) { //$NON-NLS-1$
            return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
        }
        return defaultValue(method.getReturnType());
    }

    private static Method findUpdateMethod(Class<?> managerClass) {
        return findMethod(managerClass, "updateInfobase", 5); //$NON-NLS-1$
    }

    private static Method findMethod(Class<?> type, String name, int paramCount) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == paramCount) {
                return method;
            }
        }
        return null;
    }

    /**
     * Performs the infobase override by reflectively invoking {@code overrideConflict(...)} on the
     * conflict resolver passed in the callback args (the arg exposing such a method). Arguments are
     * matched to the available callback args by type. Preserve compatible results and asynchronous
     * wrappers. Wrap the current EDT enum only when the callback declares that wrapper type.
     */
    private static Object invokeConflictOverride(Method callback, Object[] args) {
        if (args == null) {
            return null;
        }
        for (Object resolver : args) {
            if (resolver == null) {
                continue;
            }
            Method override = findMethodByName(resolver.getClass(), "overrideConflict"); //$NON-NLS-1$
            if (override == null) {
                continue;
            }
            Object[] callArgs = matchArgsByType(override.getParameterTypes(), args, resolver);
            if (callArgs == null) {
                continue;
            }
            try {
                override.setAccessible(true);
                Object resolved = override.invoke(resolver, callArgs);
                if (callback.getReturnType().isInstance(resolved)) {
                    return resolved;
                }
                if (callback.getReturnType() == InfobaseConflictResolution.class
                        && resolved instanceof InfobaseConflictResolutionResult resolution) {
                    return new InfobaseConflictResolution(resolution);
                }
                return null;
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOG.warn("overrideConflict invocation failed: " //$NON-NLS-1$
                        + e.getMessage());
                return null;
            }
        }
        return null;
    }

    private static Method findMethodByName(Class<?> type, String name) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name)) {
                return method;
            }
        }
        return null;
    }

    /**
     * Best-effort matching of {@code paramTypes} against the available callback args (excluding
     * {@code exclude}, the resolver itself), by assignability. Returns {@code null} when any
     * non-primitive parameter has no assignable arg, so the caller can fall back instead of mis-invoking.
     */
    private static Object[] matchArgsByType(Class<?>[] paramTypes, Object[] available, Object exclude) {
        Object[] result = new Object[paramTypes.length];
        boolean[] used = new boolean[available.length];
        for (int p = 0; p < paramTypes.length; p++) {
            Object match = null;
            for (int a = 0; a < available.length; a++) {
                Object arg = available[a];
                if (used[a] || arg == null || arg == exclude) {
                    continue;
                }
                if (paramTypes[p].isInstance(arg)) {
                    match = arg;
                    used[a] = true;
                    break;
                }
            }
            if (match == null && !paramTypes[p].isPrimitive()) {
                return null;
            }
            result[p] = match;
        }
        return result;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == null || type == Void.TYPE || !type.isPrimitive()) {
            return null;
        }
        if (type == Boolean.TYPE) {
            return Boolean.FALSE;
        }
        if (type == Character.TYPE) {
            return Character.valueOf('\0');
        }
        if (type == Byte.TYPE) {
            return Byte.valueOf((byte) 0);
        }
        if (type == Short.TYPE) {
            return Short.valueOf((short) 0);
        }
        if (type == Integer.TYPE) {
            return Integer.valueOf(0);
        }
        if (type == Long.TYPE) {
            return Long.valueOf(0L);
        }
        if (type == Float.TYPE) {
            return Float.valueOf(0F);
        }
        if (type == Double.TYPE) {
            return Double.valueOf(0D);
        }
        return null;
    }

    private void applyAccessSettings(RuntimeExecutionCommandBuilder builder, InfobaseReference infobase) {
        if (builder == null || infobase == null) {
            return;
        }
        IInfobaseAccessSettings settings = null;
        try {
            IInfobaseAccessManager accessManager = gateway.getInfobaseAccessManager();
            settings = resolveAccessManagerSettings(accessManager, infobase);
        } catch (Exception | LinkageError e) {
            LOG.warn("Failed to resolve access settings (possible EDT 2025.2 API change): " + e.getMessage(), e); //$NON-NLS-1$
            settings = null;
        }

        if (settings != null && settings != IInfobaseAccessSettings.NOT_DEFINED) {
            InfobaseAccess access = settings.access();
            if (access == InfobaseAccess.OS) {
                builder.osAuthentication(true);
            } else if (access == InfobaseAccess.INFOBASE) {
                String user = settings.userName();
                if (user != null && !user.isBlank()) {
                    builder.userName(user);
                }
                String password = settings.password();
                if (password != null && !password.isBlank()) {
                    builder.userPassword(password);
                }
            }
            String additional = settings.additionalProperties();
            if (additional != null && !additional.isBlank()) {
                builder.additionalParameters(additional);
                return;
            }
        }

        String fallback = infobase.getAdditionalParameters();
        if (fallback != null && !fallback.isBlank()) {
            builder.additionalParameters(fallback);
        }
    }

    private static IInfobaseAccessSettings resolveAccessManagerSettings(
            IInfobaseAccessManager manager, InfobaseReference infobase) throws Exception {
        Method method = findCompatibleMethod(manager.getClass(),
                new String[] {"resolveSettings", "getSettings"}, //$NON-NLS-1$ //$NON-NLS-2$
                InfobaseReference.class);
        if (method == null) {
            throw new NoSuchMethodException(
                    "IInfobaseAccessManager settings resolver is unavailable"); //$NON-NLS-1$
        }
        try {
            Object value = method.invoke(manager, infobase);
            if (value == null || value instanceof IInfobaseAccessSettings) {
                return (IInfobaseAccessSettings) value;
            }
            throw new IllegalStateException(
                    "EDT access settings resolver returned an unexpected result type"); //$NON-NLS-1$
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            if (e.getCause() instanceof Error cause) {
                throw cause;
            }
            throw new IllegalStateException("Access settings resolution failed", e); //$NON-NLS-1$
        }
    }

    private static void invokeCompatibleNoArg(Object receiver, String... methodNames) {
        Method method = findCompatibleMethod(receiver.getClass(), methodNames);
        if (method == null) {
            throw new IllegalStateException(
                    "Compatible EDT runtime command builder operation is unavailable"); //$NON-NLS-1$
        }
        try {
            method.invoke(receiver);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(
                    "EDT runtime command builder operation failed: " + cause.getMessage(), cause); //$NON-NLS-1$
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "EDT runtime command builder operation failed: " + e.getMessage(), e); //$NON-NLS-1$
        }
    }

    private static Method findCompatibleMethod(
            Class<?> type, String[] methodNames, Class<?>... parameterTypes) {
        for (String name : methodNames) {
            try {
                return type.getMethod(name, parameterTypes);
            } catch (NoSuchMethodException e) {
                // try the next API-version name
            }
        }
        return null;
    }

    private String buildStartupOption(File vaParamsPath, File workspaceRoot, boolean showMainForm,
                                      boolean quietInstall, boolean clearStepsCache) {
        StringBuilder sb = new StringBuilder();
        sb.append("StartFeaturePlayer"); //$NON-NLS-1$
        if (vaParamsPath != null) {
            sb.append(";VAParams=").append(vaParamsPath.getAbsolutePath()); //$NON-NLS-1$
        }
        if (workspaceRoot != null) {
            sb.append(";WorkspaceRoot=").append(workspaceRoot.getAbsolutePath()); //$NON-NLS-1$
        }
        if (quietInstall) {
            sb.append(";QuietInstallVanessaExt"); //$NON-NLS-1$
        }
        if (!showMainForm) {
            sb.append(";ShowMainForm=Ложь"); //$NON-NLS-1$
        }
        if (clearStepsCache) {
            sb.append(";ClearStepsCache"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    static String normalizeAdditionalParameters(String base, String extra) {
        String left = base == null ? "" : base.trim(); //$NON-NLS-1$
        String right = extra == null ? "" : extra.trim(); //$NON-NLS-1$
        if (left.isBlank()) {
            return right.isBlank() ? null : right;
        }
        if (right.isBlank()) {
            return left;
        }
        if (left.contains(right)) {
            return left;
        }
        return left + " " + right; //$NON-NLS-1$
    }
}

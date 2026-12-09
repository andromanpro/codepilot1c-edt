import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import com.sun.tools.attach.VirtualMachine;

/** Native readiness inspection and explicit trust-dialog cancellation in a private EDT. */
public final class OwnedEdtReadinessProbe {
    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 5 && arguments.length != 6) {
            throw new IllegalArgumentException("PID, agent JAR, workspace, project, output and optional action required");
        }
        VirtualMachine machine = VirtualMachine.attach(arguments[0]);
        try {
            String action = arguments.length == 6 ? arguments[5] : "readiness";
            machine.loadAgent(arguments[1], String.join("\n", arguments[0], arguments[2], arguments[3], arguments[4], action));
        } finally {
            machine.detach();
        }
    }

    public static void agentmain(String arguments, Instrumentation instrumentation) throws Exception {
        String[] parts = arguments.split("\n", -1);
        if (parts.length != 5 || Long.parseLong(parts[0]) != ProcessHandle.current().pid()) {
            throw new IllegalArgumentException("Owned process identity differs");
        }
        Class<?> core = null;
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (type.getName().equals("com.codepilot1c.core.internal.VibeCorePlugin")) {
                core = type;
                break;
            }
        }
        if (core == null) throw new IllegalStateException("CodePilot runtime is unavailable");
        ClassLoader loader = core.getClassLoader();
        Object workspace = loader.loadClass("org.eclipse.core.resources.ResourcesPlugin")
                .getMethod("getWorkspace").invoke(null);
        Object root = invoke(loader, "org.eclipse.core.resources.IWorkspace", workspace, "getRoot");
        Object location = invoke(loader, "org.eclipse.core.resources.IResource", root, "getLocation");
        java.io.File workspaceFile = (java.io.File) invoke(loader, "org.eclipse.core.runtime.IPath", location, "toFile");
        Path actualWorkspace = workspaceFile.toPath().toRealPath();
        if (!actualWorkspace.equals(Path.of(parts[1]).toRealPath())) {
            throw new IllegalArgumentException("Owned workspace identity differs");
        }
        Path output = Path.of(parts[3]).toAbsolutePath().normalize();
        Path diagnostics = actualWorkspace.getParent().resolve("diagnostics").toRealPath();
        if (!output.startsWith(diagnostics) || !output.getParent().toRealPath().equals(output.getParent())) {
            throw new IllegalArgumentException("Output must belong to the private diagnostics directory");
        }
        if (parts[4].equals("source-reuse:enabled") || parts[4].equals("source-reuse:disabled")) {
            Class<?> cache = loader.loadClass("com.codepilot1c.core.edt.development.VerifiedSourceCheckpoint");
            String property = (String) cache.getField("PROPERTY").get(null);
            boolean enabled = parts[4].endsWith(":enabled");
            System.setProperty(property, Boolean.toString(enabled));
            cache.getMethod("clear").invoke(null);
            writeActionReport(loader, output, new LinkedHashMap<>(Map.of("action", "source-reuse",
                    "enabled", enabled, "cache_cleared", true)), actualWorkspace, parts[2]);
            return;
        }
        if (parts[4].startsWith("worker-tools:")) {
            Thread inspection = new Thread(() -> {
                Map<String, Object> result;
                try {
                    result = inspectWorkerTools(loader, actualWorkspace, parts[2],
                            Path.of(parts[4].substring("worker-tools:".length())));
                } catch (Throwable failure) {
                    result = new LinkedHashMap<>();
                    result.put("action", "worker-tools");
                    result.put("model_calls", 0);
                    result.put("worker_tools_ready", false);
                    result.put("failure_type", failure.getClass().getName());
                }
                try {
                    writeActionReport(loader, output, result, actualWorkspace, parts[2]);
                } catch (Exception failure) {
                    System.err.println("Owned worker inspection report failed " + failure.getClass().getName());
                }
            }, "OwnedEdtWorkerInspection");
            inspection.setDaemon(true);
            inspection.start();
            return;
        }
        if (parts[4].equals("cancel-p2-trust")) {
            writeActionReport(loader, output, cancelTrustDialog(loader), actualWorkspace, parts[2]);
            return;
        }
        if (parts[4].equals("inspect-infobase-access") || parts[4].equals("cancel-infobase-access")) {
            writeActionReport(loader, output, inspectInfobaseDialog(loader,
                    parts[4].equals("cancel-infobase-access")), actualWorkspace, parts[2]);
            return;
        }
        if (parts[4].equals("native-signatures") || parts[4].equals("refresh-native-signatures")
                || parts[4].startsWith("force-native-signatures:")) {
            Class<?> nativeCore = core;
            Thread inspection = new Thread(() -> {
                Map<String, Object> result;
                try {
                    result = inspectNativeSignatures(loader, nativeCore, root,
                            actualWorkspace, parts[2], parts[4].startsWith("refresh-"),
                            parts[4].startsWith("force-native-signatures:")
                                    ? parts[4].substring("force-native-signatures:".length()) : null);
                } catch (Throwable failure) {
                    result = new LinkedHashMap<>();
                    result.put("action", "native-signatures");
                    result.put("failure_type", failure.getClass().getName());
                }
                try {
                    writeActionReport(loader, output, result, actualWorkspace, parts[2]);
                } catch (Exception failure) {
                    System.err.println("Owned native signature report failed " + failure.getClass().getName());
                }
            }, "OwnedEdtSignatureInspection");
            inspection.setDaemon(true);
            inspection.start();
            return;
        }
        if (!parts[4].equals("readiness")) throw new IllegalArgumentException("Unknown native probe action");
        Object project = loader.loadClass("org.eclipse.core.resources.IWorkspaceRoot")
                .getMethod("getProject", String.class).invoke(root, parts[2]);
        Object plugin = core.getMethod("getDefault").invoke(null);
        Object manager = core.getMethod("getDtProjectManager").invoke(plugin);
        Class<?> projectType = loader.loadClass("org.eclipse.core.resources.IProject");
        Class<?> dtType = loader.loadClass("com._1c.g5.v8.dt.core.platform.IDtProject");
        Class<?> managerType = loader.loadClass("com._1c.g5.v8.dt.core.platform.IDtProjectManager");
        Object dtProject = managerType.getMethod("getDtProject", projectType).invoke(manager, project);
        if (dtProject == null) {
            Map<String, Object> pending = new LinkedHashMap<>();
            pending.put("idle", false);
            pending.put("project_active", false);
            pending.put("reason", "project_model_not_ready");
            writeActionReport(loader, output, pending, actualWorkspace, parts[2]);
            return;
        }
        Object provider = core.getMethod("getDerivedDataManagerProvider").invoke(plugin);
        Object derived = loader.loadClass("com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider")
                .getMethod("get", dtType).invoke(provider, dtProject);
        if (derived == null) {
            Map<String, Object> pending = new LinkedHashMap<>();
            pending.put("idle", false);
            pending.put("project_active", managerType.getMethod("isProjectActive", dtType).invoke(manager, dtProject));
            pending.put("reason", "derived_data_not_ready");
            writeActionReport(loader, output, pending, actualWorkspace, parts[2]);
            return;
        }
        String derivedType = "com._1c.g5.v8.derived.IDerivedDataManager";
        Object status = invoke(loader, derivedType, derived, "getDerivedDataStatus");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema_version", 1);
        result.put("probe_class", OwnedEdtReadinessProbe.class.getName());
        result.put("pid", ProcessHandle.current().pid());
        result.put("captured_at", Instant.now().toString());
        result.put("workspace", actualWorkspace.toString());
        result.put("project", parts[2]);
        result.put("project_active", managerType.getMethod("isProjectActive", dtType).invoke(manager, dtProject));
        result.put("idle", invoke(loader, derivedType, derived, "isIdle"));
        result.put("all_computed", invoke(loader, derivedType, derived, "isAllComputed"));
        result.put("derived_manager_class", derived.getClass().getName());
        result.put("status_details", scalarProperties(status));
        Class<?> statusType = loader.loadClass("com._1c.g5.v8.derived.DerivedDataStatus");
        result.put("active_stage", String.valueOf(statusType.getMethod("getActiveStage").invoke(status)));
        result.put("ready_segments", statusType.getMethod("getReadySegments").invoke(status));
        result.put("model_sync_active", statusType.getMethod("isModelSyncActive").invoke(status));
        result.put("pipeline", String.valueOf(statusType.getMethod("getPipelineStatus").invoke(status)));
        result.put("metadata_computed", loader.loadClass(derivedType).getMethod("isComputed", String[].class)
                .invoke(derived, (Object) new String[] {"MD"}));
        result.put("declared_metadata", readDeclaredMetadata(loader, core, plugin, project, projectType));
        Map<String, Object> segments = new LinkedHashMap<>();
        Map<?, ?> active = (Map<?, ?>) statusType.getMethod("getActivePipelineSegments").invoke(status);
        for (var entry : active.entrySet()) segments.put(String.valueOf(entry.getKey()), scalarProperties(entry.getValue()));
        result.put("active_segments", segments);
        writeReport(loader, output, result);
    }

    private static void writeReport(ClassLoader loader, Path output, Map<String, Object> result) throws Exception {
        Object gson = loader.loadClass("com.google.gson.GsonBuilder").getConstructor().newInstance();
        gson = gson.getClass().getMethod("setPrettyPrinting").invoke(gson);
        gson = gson.getClass().getMethod("create").invoke(gson);
        String json = (String) gson.getClass().getMethod("toJson", Object.class).invoke(gson, result);
        Path temporary = output.resolveSibling(output.getFileName() + ".tmp");
        Files.writeString(temporary, json + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        Files.move(temporary, output, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private static Map<String, Object> inspectNativeSignatures(ClassLoader loader, Class<?> core,
            Object workspaceRoot, Path workspace, String projectName, boolean refresh, String forceFile) throws Exception {
        long began = System.nanoTime();
        Object project = loader.loadClass("org.eclipse.core.resources.IWorkspaceRoot")
                .getMethod("getProject", String.class).invoke(workspaceRoot, projectName);
        Class<?> resourceType = loader.loadClass("org.eclipse.core.resources.IResource");
        Object location = resourceType.getMethod("getLocation").invoke(project);
        java.io.File directory = (java.io.File) invoke(loader, "org.eclipse.core.runtime.IPath", location, "toFile");
        Path expectedRoot = workspace.getParent().resolve("projects").resolve(projectName).toRealPath();
        if (!directory.toPath().toRealPath().equals(expectedRoot)) {
            throw new IllegalArgumentException("Signature project differs from owned project");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "native-signatures");
        result.put("refreshed", refresh);
        Class<?> monitorType = loader.loadClass("org.eclipse.core.runtime.IProgressMonitor");
        if (refresh) resourceType.getMethod("refreshLocal", int.class, monitorType).invoke(project, -1, null);
        Object plugin = core.getMethod("getDefault").invoke(null);
        Object projectManager = core.getMethod("getDtProjectManager").invoke(plugin);
        Class<?> dtType = loader.loadClass("com._1c.g5.v8.dt.core.platform.IDtProject");
        Object dtProject = loader.loadClass("com._1c.g5.v8.dt.core.platform.IDtProjectManager")
                .getMethod("getDtProject", loader.loadClass("org.eclipse.core.resources.IProject"))
                .invoke(projectManager, project);
        if (dtProject == null) throw new IllegalStateException("Owned project is not an EDT project");
        Object bundle = loader.loadClass("org.eclipse.core.runtime.Platform")
                .getMethod("getBundle", String.class).invoke(null, "com._1c.g5.v8.dt.core");
        Method loadClass = loader.loadClass("org.osgi.framework.Bundle").getMethod("loadClass", String.class);
        Class<?> syncType = (Class<?>) loadClass.invoke(bundle,
                "com._1c.g5.v8.dt.internal.core.platform.bm.ISynchronizationManager");
        Class<?> nativePlugin = (Class<?>) loadClass.invoke(bundle, "com._1c.g5.v8.dt.internal.core.V8CorePlugin");
        Object injector = nativePlugin.getMethod("getInjector").invoke(nativePlugin.getMethod("getDefault").invoke(null));
        Class<?> injectorType = (Class<?>) loadClass.invoke(bundle, "com.google.inject.Injector");
        Object fromInjector = injectorType.getMethod("getInstance", Class.class).invoke(injector, syncType);
        Object modelManager = core.getMethod("getBmModelManager").invoke(plugin);
        java.lang.reflect.Field field = modelManager.getClass().getDeclaredField("synchronizationManager");
        field.setAccessible(true);
        Object synchronization = field.get(modelManager);
        if (synchronization == null) throw new IllegalStateException("Active native synchronization service unavailable");
        result.put("service_class", synchronization.getClass().getName());
        result.put("injector_matches_active_service", fromInjector == synchronization);
        if (forceFile != null) {
            Path relative = Path.of(forceFile);
            if (relative.isAbsolute() || relative.startsWith("..")
                    || !expectedRoot.resolve(relative).toRealPath().startsWith(expectedRoot)) {
                throw new IllegalArgumentException("Forced import must belong to the private project");
            }
            Object file = loader.loadClass("org.eclipse.core.resources.IProject")
                    .getMethod("getFile", String.class).invoke(project, forceFile);
            syncType.getMethod("forceImport", loader.loadClass("org.eclipse.core.resources.IFile"), dtType)
                    .invoke(synchronization, file, dtProject);
            result.put("forced_file", forceFile);
        }
        long waitBegan = System.nanoTime();
        boolean settled = (Boolean) syncType.getMethod("waitSynchronization", dtType, long.class)
                .invoke(synchronization, dtProject, 10000L);
        result.put("synchronization_settled", settled);
        result.put("wait_ms", (System.nanoTime() - waitBegan) / 1_000_000.0);
        result.put("synchronization_active", syncType.getMethod("isSynchronizationActive", dtType)
                .invoke(synchronization, dtProject));
        long readBegan = System.nanoTime();
        Map<?, ?> raw = (Map<?, ?>) syncType.getMethod("getRawSignatures", dtType).invoke(synchronization, dtProject);
        Map<String, Object> signatures = new java.util.TreeMap<>();
        Class<?> metadataType = (Class<?>) loadClass.invoke(bundle, "com._1c.g5.v8.dt.core.resource.EdtResourceMetadata");
        Method signature = metadataType.getMethod("getSignature");
        Method uuid = metadataType.getMethod("getUuid");
        for (var entry : raw.entrySet()) {
            byte[] bytes = (byte[]) signature.invoke(entry.getValue());
            Object identity = uuid.invoke(entry.getValue());
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("signature", java.util.HexFormat.of().formatHex(bytes));
            value.put("uuid", identity == null ? null : identity.toString());
            signatures.put(String.valueOf(entry.getKey()), value);
        }
        result.put("read_ms", (System.nanoTime() - readBegan) / 1_000_000.0);
        result.put("signatures", signatures);
        result.put("resources", signatures.size());
        result.put("last_resource_update", syncType.getMethod("getLastResourceUpdateTimestamp", dtType)
                .invoke(synchronization, dtProject));
        result.put("elapsed_ms", (System.nanoTime() - began) / 1_000_000.0);
        return result;
    }

    private static void writeActionReport(ClassLoader loader, Path output, Map<String, Object> result,
            Path workspace, String project) throws Exception {
        result.put("schema_version", 1);
        result.put("probe_class", OwnedEdtReadinessProbe.class.getName());
        result.put("pid", ProcessHandle.current().pid());
        result.put("captured_at", Instant.now().toString());
        result.put("workspace", workspace.toString());
        result.put("project", project);
        writeReport(loader, output, result);
    }

    private static Map<String, Object> inspectInfobaseDialog(ClassLoader loader, boolean cancel) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        Class<?> displayType = loader.loadClass("org.eclipse.swt.widgets.Display");
        Object display = displayType.getMethod("getDefault").invoke(null);
        displayType.getMethod("syncExec", Runnable.class).invoke(display, (Runnable) () -> {
            try {
                Class<?> widget = loader.loadClass("org.eclipse.swt.widgets.Widget");
                java.util.List<Object> dialogs = new java.util.ArrayList<>();
                for (Object shell : (Object[]) displayType.getMethod("getShells").invoke(display)) {
                    Object data = widget.getMethod("getData").invoke(shell);
                    if (data != null && data.getClass().getName().equals(
                            "com._1c.g5.v8.dt.platform.services.ui.infobases.InfobaseAccessSettingsDialog")) {
                        dialogs.add(data);
                    }
                }
                result.put("action", cancel ? "cancel-infobase-access" : "inspect-infobase-access");
                result.put("dialog_count", dialogs.size());
                if (dialogs.size() != 1) {
                    result.put("failure_code", "OWNED_DIALOG_COUNT_MISMATCH");
                    result.put("cancelled", false);
                    return;
                }
                Object dialog = dialogs.get(0);
                result.put("dialog_class", dialog.getClass().getName());
                Object infobase = dialog.getClass().getMethod("getInfobase").invoke(dialog);
                result.put("infobase_class", infobase.getClass().getName());
                Object settings = dialog.getClass().getMethod("getSettings").invoke(dialog);
                result.put("settings_present", settings != null);
                if (settings != null) {
                    Class<?> type = loader.loadClass(
                            "com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessSettings");
                    result.put("access", String.valueOf(type.getMethod("access").invoke(settings)));
                    Object user = type.getMethod("userName").invoke(settings);
                    Object password = type.getMethod("password").invoke(settings);
                    result.put("user_present", user instanceof String value && !value.isBlank());
                    result.put("password_present", password instanceof String value && !value.isBlank());
                }
                if (cancel) {
                    Method method = loader.loadClass("org.eclipse.jface.dialogs.Dialog").getDeclaredMethod("cancelPressed");
                    method.setAccessible(true);
                    method.invoke(dialog);
                    Class<?> window = loader.loadClass("org.eclipse.jface.window.Window");
                    int code = (Integer) window.getMethod("getReturnCode").invoke(dialog);
                    if (code != window.getField("CANCEL").getInt(null)) {
                        throw new IllegalStateException("Infobase access dialog did not return cancellation");
                    }
                    result.put("return_code", code);
                    result.put("cancelled", true);
                }
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new IllegalStateException("Owned infobase dialog inspection failed", failure.get());
        return result;
    }

    private static Map<String, Object> cancelTrustDialog(ClassLoader loader) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        Class<?> displayType = loader.loadClass("org.eclipse.swt.widgets.Display");
        Object display = displayType.getMethod("getDefault").invoke(null);
        displayType.getMethod("syncExec", Runnable.class).invoke(display, (Runnable) () -> {
            try {
                Class<?> widget = loader.loadClass("org.eclipse.swt.widgets.Widget");
                java.util.List<Object> dialogs = new java.util.ArrayList<>();
                for (Object shell : (Object[]) displayType.getMethod("getShells").invoke(display)) {
                    Object data = widget.getMethod("getData").invoke(shell);
                    if (data != null && data.getClass().getName().equals(
                            "org.eclipse.equinox.internal.p2.ui.dialogs.TrustAuthorityDialog")) dialogs.add(data);
                }
                if (dialogs.size() != 1) throw new IllegalStateException("One owned p2 authority dialog required");
                Object dialog = dialogs.get(0);
                result.put("dialog_class", dialog.getClass().getName());
                Method cancel = loader.loadClass("org.eclipse.jface.dialogs.Dialog").getDeclaredMethod("cancelPressed");
                cancel.setAccessible(true);
                cancel.invoke(dialog);
                Class<?> window = loader.loadClass("org.eclipse.jface.window.Window");
                int code = (Integer) window.getMethod("getReturnCode").invoke(dialog);
                if (code != window.getField("CANCEL").getInt(null)) {
                    throw new IllegalStateException("p2 authority dialog did not return cancellation");
                }
                result.put("return_code", code);
                result.put("action", "cancel-p2-trust");
                result.put("cancelled", true);
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new IllegalStateException("Owned p2 trust cancellation failed", failure.get());
        return result;
    }

    private static Map<String, Object> inspectWorkerTools(ClassLoader loader, Path workspace,
            String project, Path specificationFile) throws Exception {
        Path stand = workspace.getParent();
        Path specification = specificationFile.toRealPath();
        if (!specification.startsWith(stand) || specification.startsWith(stand.resolve("projects"))) {
            throw new IllegalArgumentException("Worker specification must belong to private evidence");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "worker-tools");
        result.put("model_calls", 0);
        long started = System.nanoTime();
        try {
            Class<?> jsonObject = loader.loadClass("com.google.gson.JsonObject");
            Object gson = loader.loadClass("com.google.gson.Gson").getConstructor().newInstance();
            Object input = gson.getClass().getMethod("fromJson", String.class, Class.class)
                    .invoke(gson, Files.readString(specification), jsonObject);
            Class<?> taskType = loader.loadClass("com.codepilot1c.core.agent.worker.PreparedWorkerTask");
            Object task = taskType.getConstructor(jsonObject).newInstance(input);
            Path root = (Path) taskType.getMethod("project").invoke(task);
            if (!root.toRealPath().equals(stand.resolve("projects").resolve(project).toRealPath())) {
                throw new IllegalArgumentException("Worker project differs from private target");
            }
            Class<?> hostType = loader.loadClass("com.codepilot1c.core.agent.worker.EdtWorkerSessionHost");
            Object host = hostType.getConstructor(Path.class).newInstance(stand.resolve("providers"));
            Class<?> controlType = loader.loadClass("com.codepilot1c.core.edt.development.SourceReceipt$Control");
            Object control = controlType.getMethod("none", String.class).invoke(null, "worker-tools-diagnostic");
            java.util.function.Consumer<Object> questions = ignored -> {
                throw new IllegalStateException("Tool preparation must not ask the architect");
            };
            hostType.getMethod("openTools", String.class, jsonObject, taskType,
                    java.util.function.Consumer.class, controlType).invoke(host,
                    "diagnostic-" + java.util.UUID.randomUUID(), input, task, questions, control);
            result.put("worker_tools_ready", true);
        } catch (Throwable error) {
            result.put("worker_tools_ready", false);
            java.util.List<Map<String, Object>> causes = new java.util.ArrayList<>();
            for (Throwable cause = error; cause != null && causes.size() < 8; cause = cause.getCause()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", cause.getClass().getName());
                java.util.List<String> frames = new java.util.ArrayList<>();
                StackTraceElement[] stack = cause.getStackTrace();
                for (int index = 0; index < Math.min(stack.length, 12); index++) frames.add(stack[index].toString());
                item.put("frames", frames);
                causes.add(item);
            }
            result.put("failure_causes", causes);
        }
        result.put("elapsed_ms", (System.nanoTime() - started) / 1_000_000);
        return result;
    }

    private static Object invoke(ClassLoader loader, String owner, Object target, String method) throws Exception {
        return loader.loadClass(owner).getMethod(method).invoke(target);
    }

    private static Object readDeclaredMetadata(ClassLoader loader, Class<?> core, Object plugin,
            Object project, Class<?> projectType) throws Exception {
        Object manager = core.getMethod("getBmModelManager").invoke(plugin);
        Class<?> managerType = loader.loadClass("com._1c.g5.v8.dt.core.platform.IBmModelManager");
        Method read = null;
        for (Method method : managerType.getMethods()) {
            if (method.getName().equals("executeReadOnlyTask") && method.getParameterCount() == 2
                    && method.getParameterTypes()[0] == projectType) {
                read = method;
                break;
            }
        }
        if (read == null) throw new IllegalStateException("Public BM read transaction is unavailable");
        Class<?> taskType = read.getParameterTypes()[1];
        Object task = Proxy.newProxyInstance(loader, new Class<?>[] {taskType}, (proxy, method, arguments) -> {
            if (method.getName().equals("toString")) return "OwnedReadinessMetadataRead";
            if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
            if (method.getName().equals("equals")) return proxy == arguments[0];
            Object provider = core.getMethod("getConfigurationProvider").invoke(plugin);
            Object configuration = loader.loadClass("com._1c.g5.v8.dt.core.platform.IConfigurationProvider")
                    .getMethod("getConfiguration", projectType).invoke(provider, project);
            Class<?> configurationType = loader.loadClass("com._1c.g5.v8.dt.metadata.mdclass.Configuration");
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("name", configurationType.getMethod("getName").invoke(configuration));
            metadata.put("version", configurationType.getMethod("getVersion").invoke(configuration));
            metadata.put("common_modules", ((java.util.Collection<?>) configurationType
                    .getMethod("getCommonModules").invoke(configuration)).size());
            return metadata;
        });
        return read.invoke(manager, project, task);
    }

    private static Map<String, Object> scalarProperties(Object value) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value == null) return result;
        for (Method method : value.getClass().getMethods()) {
            Class<?> type = method.getReturnType();
            boolean getter = method.getName().startsWith("get") || method.getName().startsWith("is");
            if (getter && method.getParameterCount() == 0
                    && (type.isPrimitive() || Number.class.isAssignableFrom(type) || type == String.class || type.isEnum())) {
                Object property = method.invoke(value);
                result.put(method.getName(), property instanceof Enum<?> ? property.toString() : property);
            }
        }
        return result;
    }
}

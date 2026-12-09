/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.metadata;

import java.lang.reflect.InvocationTargetException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.ecore.EObject;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com.codepilot1c.core.edt.metadata.SupportLockGuard.SupportMode;
import com.codepilot1c.core.edt.metadata.SupportLockGuard.SupportModeLookup;
import com.codepilot1c.core.internal.VibeCorePlugin;

/** Adapts the legacy support description and the EDT 2026.2 distribution BM model. */
final class SupportModelBridge {
    private static final String LEGACY_BUNDLE = "com._1c.g5.v8.dt.md.distribution.support";
    private static final String DISTRIBUTION_BUNDLE = "com.e1c.g5.v8.dt.distribution";

    private SupportModelBridge() { }

    static SupportModeLookup resolve(IProject project) {
        Bundle legacy = Platform.getBundle(LEGACY_BUNDLE);
        if (legacy != null) {
            Object provider = service(legacy,
                    "com._1c.g5.v8.dt.internal.md.distribution.support.DistributionSupportPlugin",
                    "com._1c.g5.v8.dt.md.distribution.support.IDistributionDescriptionProvider");
            Object description = invoke(provider, "getDescription", new Class<?>[] { IProject.class }, project);
            return description == null ? null : legacyLookup(description);
        }
        Bundle distribution = Platform.getBundle(DISTRIBUTION_BUNDLE);
        if (distribution == null) throw unavailable("Distribution support bundle is unavailable", null);
        Object manager = service(distribution, "com.e1c.g5.v8.dt.internal.distribution.DistributionPlugin",
                "com.e1c.g5.v8.dt.distribution.IDistributionSupportManager");
        Object support = invoke(manager, "getDistributionSupport", new Class<?>[] { IProject.class }, project);
        if (support == null) return null;
        if (!(support instanceof EObject supportObject)) {
            throw unavailable("Distribution support is not an EMF model", null);
        }
        VibeCorePlugin plugin = VibeCorePlugin.getDefault();
        if (plugin == null) throw unavailable("EDT core plug-in is unavailable", null);
        IBmModel model = plugin.getBmModelManager().getModel(project);
        if (model == null) throw unavailable("Distribution support BM model is unavailable", null);
        return model.executeReadonlyTask(new AbstractBmTask<SupportModeLookup>("Read distribution support locks") {
            @Override public SupportModeLookup execute(IBmTransaction transaction, IProgressMonitor monitor) {
                return distributionLookup(transaction.toTransactionObject(supportObject));
            }
        }, true);
    }

    private static Object service(Bundle bundle, String pluginClass, String apiClass) {
        Object injector = EdtPluginInjectorLocator.pluginInjector(bundle.getSymbolicName(), pluginClass);
        try {
            return EdtPluginInjectorLocator.service(injector, bundle.loadClass(apiClass));
        } catch (ClassNotFoundException error) {
            throw unavailable("Distribution support API is unavailable", error);
        }
    }

    static SupportModeLookup legacyLookup(Object description) {
        return new SupportModeLookup() {
            @Override public boolean wholeConfigurationLocked() {
                if (Boolean.TRUE.equals(invoke(description, "isNormalConfiguration"))) return false;
                for (Object parent : collection(invoke(description, "getParents"))) {
                    if (mode(invoke(parent, "getNewObjectMode")) == SupportMode.CHANGES_NOT_ALLOWED) return true;
                }
                return false;
            }

            @Override public SupportMode modeOf(String uuid) {
                UUID id;
                try {
                    id = UUID.fromString(uuid);
                } catch (IllegalArgumentException invalidUuid) {
                    return null;
                }
                SupportMode strictest = null;
                Object modes = invoke(description, "getUserSupportMode", new Class<?>[] { UUID.class }, id);
                if (modes == null) return null;
                for (Object value : collection(modes)) strictest = strictest(strictest, mode(value));
                return strictest;
            }
        };
    }

    /** Copies the BM view while its read-only transaction is active. */
    static SupportModeLookup distributionLookup(Object support) {
        boolean normal = "NORMAL".equals(enumName(invoke(support, "getFileState")));
        boolean wholeLocked = false;
        Map<String, SupportMode> modes = new HashMap<>();
        for (Object parent : collection(invoke(support, "getParentConfigurationInfos"))) {
            if (!normal) {
                Object rules = invoke(parent, "getRules");
                if (mode(invoke(rules, "getNewObjectsWithWarningMode")) == SupportMode.CHANGES_NOT_ALLOWED) {
                    wholeLocked = true;
                }
            }
            for (Object item : collection(invoke(parent, "getItems"))) {
                Object uuid = invoke(item, "getUserId");
                SupportMode value = mode(invoke(item, "getUserMode"));
                if (!(uuid instanceof UUID)) throw unavailable("Support object UUID is unavailable", null);
                if (value != null) modes.merge(uuid.toString(), value, SupportModelBridge::strictest);
            }
        }
        return new Snapshot(wholeLocked, Map.copyOf(modes));
    }

    private static SupportMode mode(Object value) {
        String name = enumName(value);
        if (name == null) return null;
        try {
            return SupportMode.valueOf(name);
        } catch (IllegalArgumentException unknownMode) {
            throw unavailable("Unknown distribution support mode", unknownMode);
        }
    }

    private static String enumName(Object value) {
        if (value == null) return null;
        if (!(value instanceof Enum<?> mode)) throw unavailable("Support mode is not an enum", null);
        return mode.name();
    }

    private static SupportMode strictest(SupportMode first, SupportMode second) {
        if (first == null) return second;
        if (second == null) return first;
        return first.ordinal() <= second.ordinal() ? first : second;
    }

    private static Collection<?> collection(Object value) {
        if (value instanceof Collection<?> result) return result;
        throw unavailable("Distribution support collection is unavailable", null);
    }

    private static Object invoke(Object target, String name) {
        return invoke(target, name, new Class<?>[0]);
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... arguments) {
        if (target == null) throw unavailable("Distribution support API target is unavailable", null);
        try {
            return target.getClass().getMethod(name, types).invoke(target, arguments);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof LinkageError linkage) throw linkage;
            throw unavailable("Distribution support API failed", cause);
        } catch (ReflectiveOperationException error) {
            throw unavailable("Distribution support API method is unavailable: " + name, error);
        }
    }

    private static IllegalStateException unavailable(String message, Throwable cause) {
        return new IllegalStateException(message, cause);
    }

    private record Snapshot(boolean wholeConfigurationLocked, Map<String, SupportMode> modes)
            implements SupportModeLookup {
        @Override public SupportMode modeOf(String uuid) { return modes.get(uuid); }
    }
}

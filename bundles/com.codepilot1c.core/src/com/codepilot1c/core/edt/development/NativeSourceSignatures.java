// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Platform;
import com.codepilot1c.core.edt.ast.EdtServiceGateway;

/** Read the existing EDT resource signature store without importing or rewriting resources. */
final class NativeSourceSignatures {
    private NativeSourceSignatures() { }

    static Map<String, String> read(IProject project) throws Exception {
        var bundle = Platform.getBundle("com._1c.g5.v8.dt.core");
        if (bundle == null) throw new IllegalStateException("Native EDT signature provider unavailable");
        Class<?> plugin = bundle.loadClass("com._1c.g5.v8.dt.internal.core.V8CorePlugin");
        Class<?> service = bundle.loadClass("com._1c.g5.v8.dt.internal.core.platform.bm.ISynchronizationManager");
        Object injector = plugin.getMethod("getInjector").invoke(plugin.getMethod("getDefault").invoke(null));
        Object manager = bundle.loadClass("com.google.inject.Injector").getMethod("getInstance", Class.class)
                .invoke(injector, service);
        var dtProject = new EdtServiceGateway().getDtProjectManager().getDtProject(project);
        if (dtProject == null) throw new IllegalStateException("An active EDT project is required");
        Class<?> dtType = bundle.loadClass("com._1c.g5.v8.dt.core.platform.IDtProject");
        Map<?, ?> raw = (Map<?, ?>) service.getMethod("getRawSignatures", dtType).invoke(manager, dtProject);
        Class<?> metadata = bundle.loadClass("com._1c.g5.v8.dt.core.resource.EdtResourceMetadata");
        var signature = metadata.getMethod("getSignature");
        Map<String, String> result = new LinkedHashMap<>();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String name)) throw new IllegalStateException("Unknown native resource path");
            byte[] hash = (byte[]) signature.invoke(entry.getValue());
            if (hash == null || hash.length != 32) throw new IllegalStateException("Unknown native resource signature");
            result.put(name, HexFormat.of().formatHex(hash));
        }
        if (result.isEmpty()) throw new IllegalStateException("Native resource signatures are unavailable");
        return Map.copyOf(result);
    }
}

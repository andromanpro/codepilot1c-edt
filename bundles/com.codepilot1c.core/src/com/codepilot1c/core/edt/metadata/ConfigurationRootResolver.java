package com.codepilot1c.core.edt.metadata;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;

/** Resolves explicit configuration roots for property inspection and updates. */
public final class ConfigurationRootResolver {

    private ConfigurationRootResolver() {
    }

    public static Configuration resolve(Configuration configuration, String fqn) {
        if (configuration == null || fqn == null) {
            return null;
        }
        String trimmed = fqn.trim();
        if ("Configuration".equalsIgnoreCase(trimmed) //$NON-NLS-1$
                || "Конфигурация".equalsIgnoreCase(trimmed)) { //$NON-NLS-1$
            return configuration;
        }
        int dot = trimmed.indexOf('.');
        if (dot <= 0 || !"Configuration".equalsIgnoreCase(trimmed.substring(0, dot))) { //$NON-NLS-1$
            return null;
        }
        String name = trimmed.substring(dot + 1).trim();
        if (!name.isEmpty() && name.equalsIgnoreCase(configuration.getName())) {
            return configuration;
        }
        return null;
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import com._1c.g5.v8.dt.platform.version.Version;

/** Resolves the three-part version stored by EDT from a project version or a platform build. */
public final class EdtProjectVersion {
    private EdtProjectVersion() {
    }

    public static Version resolve(String requested, Version fallback) {
        if (requested == null || requested.isBlank()) {
            return fallback != null ? fallback : Version.LATEST;
        }
        String series = requested.trim();
        if (series.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")) {
            series = series.substring(0, series.lastIndexOf('.'));
        }
        Version version = Version.create(series);
        if (version == null || Version.EMPTY_VERSION.equals(version)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Invalid version: " + requested + ". Use a platform series such as 8.3.27 "
                    + "or a platform build such as 8.3.27.2342.", false);
        }
        return version;
    }
}

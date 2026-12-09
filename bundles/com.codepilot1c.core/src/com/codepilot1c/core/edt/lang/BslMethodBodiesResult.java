/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.lang;

import java.util.List;

/** Ordered results from one semantic snapshot of one BSL module. */
public record BslMethodBodiesResult(String projectName, String filePath, List<Entry> methods) {
    public BslMethodBodiesResult {
        methods = List.copyOf(methods);
    }

    public record Entry(String name, BslMethodBodyResult result, LookupError error) { }

    public record LookupError(String code, String message, boolean recoverable,
                              List<BslMethodCandidate> candidates) {
        public LookupError {
            candidates = List.copyOf(candidates);
        }
    }
}

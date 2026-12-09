/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.edt.profiling;

import java.util.List;
import java.util.UUID;

/**
 * One EDT profiling result set.
 */
public record ProfilingRunResult(
        String name,
        double totalDurability,
        int totalLineCount,
        int returnedLineCount,
        int moduleCount,
        List<ProfilingModuleResult> modules,
        Attribution attribution) {

    public ProfilingRunResult {
        modules = modules == null ? List.of() : List.copyOf(modules);
    }

    public ProfilingRunResult(String name, double totalDurability, int totalLineCount, int returnedLineCount,
            int moduleCount, List<ProfilingModuleResult> modules) {
        this(name, totalDurability, totalLineCount, returnedLineCount, moduleCount, modules, null);
    }

    public record Attribution(UUID resultId, String baseIdentitySha256, String sessionDateLocal,
            List<String> projectNames, List<String> debugTargetTypes, String selectedProject,
            int unattributedLineCount, String totalDurabilityScope) {
        public Attribution {
            projectNames = List.copyOf(projectNames);
            debugTargetTypes = List.copyOf(debugTargetTypes);
        }
    }
}

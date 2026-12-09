// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** One tool-name contract for public admission, published schemas and scoped execution. */
public final class WorkerToolCatalog {
    private static final List<String> NAMES;
    static {
        Set<String> names = new TreeSet<>(Set.of("read_file", "edit_file", "write_file", "bsl_get_method_body",
                "get_diagnostics", "inspect_platform_reference", "run_yaxunit_tests", "edt_update_extension",
                "edt_diagnostics", "ask_architect", "skill", "edt_ui_run", "edt_external_build"));
        names.addAll(WorkerSemanticAccess.READ_TOOLS);
        names.addAll(WorkerSemanticAccess.MUTATION_TOOLS);
        names.add("edt_validate_request");
        NAMES = List.copyOf(names);
    }

    private WorkerToolCatalog() { }

    public static List<String> names() { return NAMES; }
    public static boolean supports(String name) { return name != null && NAMES.contains(name); }
}

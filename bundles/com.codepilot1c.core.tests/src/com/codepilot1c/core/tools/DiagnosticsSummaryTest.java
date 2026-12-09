/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.tools;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import com.codepilot1c.ui.diagnostics.DiagnosticsSummary;
import com.codepilot1c.ui.diagnostics.EdtDiagnostic;
import com.codepilot1c.ui.diagnostics.EdtDiagnostic.Severity;
import com.codepilot1c.ui.diagnostics.EdtDiagnosticsCollector.DiagnosticsResult;
import com.codepilot1c.ui.diagnostics.EdtDiagnosticsCollector.FileDiagnosticsStatus;

public class DiagnosticsSummaryTest {
    private EdtDiagnostic diagnostic(String module, Severity severity, String check, String object) {
        return EdtDiagnostic.fromRuntimeMarker(module, 7, 0, 10, "Exact message", severity, "marker.type", check,
                "Title", "Description", "issue", "severity", object, "Exact location");
    }

    private DiagnosticsResult result() {
        return new DiagnosticsResult("/P", false, List.of(
                diagnostic("/P/src/CommonModules/A/Module.bsl", Severity.ERROR, "checkA", "Object A"),
                diagnostic("/P/src/CommonModules/A/Module.bsl", Severity.WARNING, "checkA", "Object A"),
                diagnostic("/P/src/CommonModules/B/Module.bsl", Severity.INFO, "checkB", "Object B")), 1, 1, 1);
    }

    @Test public void outputLimitsPreserveCompleteFilteredCountsAndExplicitTruncation() {
        var json = DiagnosticsSummary.format(result(), DiagnosticsSummary.Request.from(Map.of("max_groups", 1, "max_items", 1)));
        assertEquals(3, json.get("filtered_total").getAsInt());
        assertEquals(1, json.get("errors").getAsInt());
        assertEquals(1, json.get("warnings").getAsInt());
        assertEquals(1, json.get("infos").getAsInt());
        assertEquals(2, json.get("total_groups").getAsInt());
        assertEquals(1, json.get("returned_groups").getAsInt());
        assertTrue(json.get("groups_truncated").getAsBoolean());
        var row = json.getAsJsonArray("groups").get(0).getAsJsonObject();
        assertEquals("checkA", row.get("key").getAsString());
        assertEquals(2, row.get("count").getAsInt());
        assertTrue(row.get("examples_truncated").getAsBoolean());
        assertEquals("/P/src/CommonModules/A/Module.bsl", row.getAsJsonArray("examples").get(0).getAsJsonObject().get("file_path").getAsString());
    }

    @Test public void exactFiltersRunBeforeGroupingAndLimits() {
        var request = DiagnosticsSummary.Request.from(Map.of("check_ids", List.of("checkB"),
                "module_paths", List.of("P/src/CommonModules/B/Module.bsl"), "max_groups", 1));
        var json = DiagnosticsSummary.format(result(), request);
        assertEquals(1, json.get("filtered_total").getAsInt());
        assertEquals(1, json.get("infos").getAsInt());
        assertFalse(json.get("truncated").getAsBoolean());
    }

    @Test public void moduleAndObjectGroupsKeepTheirRealIdentities() {
        for (String group : List.of("module", "object")) {
            var json = DiagnosticsSummary.format(result(), DiagnosticsSummary.Request.from(Map.of("group_by", group)));
            assertEquals(2, json.get("total_groups").getAsInt());
            assertEquals(group.equals("module") ? "P/src/CommonModules/A/Module.bsl" : "Object A",
                    json.getAsJsonArray("groups").get(0).getAsJsonObject().get("key").getAsString());
        }
    }

    @Test public void invalidSummaryOptionsAreRejected() {
        for (Map<String,Object> arguments : List.<Map<String,Object>>of(Map.of("group_by", "invalid"),
                Map.of("max_groups", -1), Map.of("max_groups", 1.5), Map.of("check_ids", "wrong"))) {
            assertThrows(IllegalArgumentException.class, () -> DiagnosticsSummary.Request.from(arguments));
        }
    }

    @Test public void detailedFileStatusAndCountsDescribeTheSnapshotBeforeTheLimit() {
        var original = result();
        var state = new FileDiagnosticsStatus("building", "synchronized", "stale", true, 2, 0);
        var limited = new DiagnosticsResult(original.filePath(), false, original.diagnostics().subList(0, 1),
                1, 1, 1, state);
        var details = limited.fileDetails();
        assertEquals(3, details.get("total").getAsInt());
        assertEquals(1, details.get("returned").getAsInt());
        assertTrue(details.get("truncated").getAsBoolean());
        assertEquals("stale", details.getAsJsonObject("file_status").get("marker_freshness").getAsString());
        assertEquals("not_observed", details.getAsJsonObject("file_status").get("validation_completion").getAsString());
        assertTrue(limited.formatForLlm().contains("1 из 3"));
    }
}

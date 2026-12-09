/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.tools;

import static org.junit.Assert.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import com.codepilot1c.core.edt.runtime.EdtDeliveryStateService;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.tools.development.EdtInfobaseStateTool;

public class EdtInfobaseIdentityToolTest {
    @Test public void explicitFilesystemFormatsPreserveTheirObservationStrategy() throws Exception {
        AtomicInteger full = new AtomicInteger();
        AtomicInteger single = new AtomicInteger();
        var tool = new EdtInfobaseStateTool(new EdtRuntimeService(), new EdtDeliveryStateService() {
            @Override public Map<String, Object> observeWithSources(String project, java.util.Set<java.nio.file.Path> excluded,
                    com.codepilot1c.core.edt.development.SourceReceipt.Control control) {
                full.incrementAndGet();
                return Map.of("complete", true);
            }
            @Override public Map<String, Object> observeWithSourceCheckpoint(String project, java.util.Set<java.nio.file.Path> excluded,
                    com.codepilot1c.core.edt.development.SourceReceipt.Control control) {
                single.incrementAndGet();
                return Map.of("complete", true);
            }
        });
        assertTrue(tool.execute(Map.of("project", "Main", "delivery_identity", true, "source_receipt", true,
                "source_format", "source-stream-sha256-v1")).get().isSuccess());
        assertTrue(tool.execute(Map.of("project", "Main", "delivery_identity", true, "source_receipt", true,
                "source_observation_strategy", "native_bracketed_single_content_capture")).get().isSuccess());
        assertEquals(1, full.get());
        assertEquals(1, single.get());
        assertFalse(tool.execute(Map.of("project", "Main", "source_observation_strategy",
                "native_bracketed_single_content_capture")).get().isSuccess());
        assertFalse(tool.execute(Map.of("project", "Main", "delivery_identity", true, "source_receipt", true,
                "source_observation_strategy", "unknown")).get().isSuccess());
        assertEquals(1, single.get());
    }

    @Test public void ordinarySourceReceiptUsesTheEdtCheckpoint() throws Exception {
        AtomicInteger single = new AtomicInteger();
        var tool = new EdtInfobaseStateTool(new EdtRuntimeService(), new EdtDeliveryStateService() {
            @Override public Map<String, Object> observeWithSources(String project, java.util.Set<java.nio.file.Path> excluded,
                    com.codepilot1c.core.edt.development.SourceReceipt.Control control) {
                throw new AssertionError("The ordinary route must select its native checkpoint");
            }
            @Override public Map<String, Object> observeWithSourceCheckpoint(String project, java.util.Set<java.nio.file.Path> excluded,
                    com.codepilot1c.core.edt.development.SourceReceipt.Control control) {
                assertEquals(com.codepilot1c.core.edt.development.SourceIdentity.EDT, control.format());
                single.incrementAndGet();
                return Map.of("verification_mode", "edt_managed");
            }
        });
        assertTrue(tool.execute(Map.of("project", "Main", "delivery_identity", true, "source_receipt", true)).get().isSuccess());
        assertEquals(1, single.get());
    }
    @Test public void defaultResponseUsesTheExistingRuntimeEntryPoint() throws Exception {
        AtomicInteger legacy = new AtomicInteger();
        var tool = new EdtInfobaseStateTool(new EdtRuntimeService() {
            @Override public Map<String, Object> synchronizationState(String project) {
                legacy.incrementAndGet();
                return Map.of("project", project, "equality", "EQUAL");
            }
        }, new EdtDeliveryStateService() {
            @Override public Map<String, Object> observe(String project) { throw new AssertionError(); }
        });
        assertTrue(tool.execute(Map.of("project", "Main")).get().isSuccess());
        assertEquals(1, legacy.get());
    }

    @Test public void optionalIdentityModeRejectsInvalidFlagsAndRedactsFailures() throws Exception {
        AtomicInteger observations = new AtomicInteger();
        var tool = new EdtInfobaseStateTool(new EdtRuntimeService(), new EdtDeliveryStateService() {
            @Override public Map<String, Object> observe(String project) {
                observations.incrementAndGet();
                throw new IllegalStateException("Pwd=private; Connection=private");
            }
        });
        assertFalse(tool.execute(Map.of("project", "Main", "delivery_identity", "true")).get().isSuccess());
        assertEquals(0, observations.get());
        ToolResult result = tool.execute(Map.of("project", "Main", "delivery_identity", true)).get();
        assertFalse(result.isSuccess());
        assertEquals("native_delivery_identity_unavailable", result.getErrorMessage());
        assertFalse(result.getErrorMessage().contains("private"));
    }
}

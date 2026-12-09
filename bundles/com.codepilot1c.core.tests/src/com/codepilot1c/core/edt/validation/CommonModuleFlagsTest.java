// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.validation;

import static org.junit.Assert.*;

import java.util.Map;

import org.junit.Test;

import com.codepilot1c.core.edt.metadata.MetadataKind;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

public class CommonModuleFlagsTest {
    @Test
    public void presetsProduceCompleteAndValidCombinations() {
        var variants = Map.of("server", false, "client", false, "client_server", false, "server_call", true);
        variants.forEach((type, serverCall) -> {
            var flags = CommonModuleFlags.normalize(MetadataKind.COMMON_MODULE,
                    Map.of("commonModuleType", type, "privileged", true));
            assertEquals(6, flags.size());
            assertEquals(serverCall, flags.get("serverCall"));
            assertEquals(true, flags.get("privileged"));
            assertEquals("std469. Флаги соответствуют типу " + type, CommonModuleFlags.check(flags).get(0));
        });
    }

    @Test
    public void legacyServerFlagsKeepTheirValuesAndExplainTheMissingFlag() {
        var supplied = Map.<String, Object>of("server", true, "externalConnection", true);
        var flags = CommonModuleFlags.normalize(MetadataKind.COMMON_MODULE, supplied);
        assertEquals(supplied, flags);
        assertTrue(CommonModuleFlags.check(flags).get(0).contains("server (clientOrdinaryApplication=true)"));
    }

    @Test
    public void conflictingPresetCannotReachMetadataMutation() {
        var conflicting = Map.<String, Object>of("commonModuleType", "server", "ServerCall", true);
        var refusal = assertThrows(MetadataOperationException.class,
                () -> CommonModuleFlags.normalize(MetadataKind.COMMON_MODULE, conflicting));
        assertTrue(refusal.getMessage().contains("serverCall=false"));
        assertThrows(MetadataOperationException.class,
                () -> CommonModuleFlags.normalize(MetadataKind.CATALOG, Map.of("commonModuleType", "server")));
    }
}

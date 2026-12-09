/*
 * Copyright (c) 2024 Example
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.gsd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GsdFeatureGateTest {

    @Test
    public void missingWindowsAdapterIsDistinctFromUserDisablement() {
        GsdFeatureGate windows = new GsdFeatureGate(() -> null, () -> true, () -> "Windows 11", () -> false);
        assertTrue(windows.isEnabled());
        assertEquals(GsdFeatureGate.Availability.UNSUPPORTED_PLATFORM, windows.availability());
        assertFalse(windows.isToolVisible("gsd_get_state"));
        assertFalse(windows.isProfileAvailable("gsd-execute"));
        assertTrue(windows.isToolVisible("read_file"));
        assertTrue(windows.isProfileAvailable("build"));
        GsdFeatureGate disabled = new GsdFeatureGate(() -> "false", () -> true, () -> "Windows 11");
        assertEquals(GsdFeatureGate.Availability.DISABLED, disabled.availability());
    }

    @Test
    public void nativeWindowsAdapterEnablesToolsAndProfiles() {
        GsdFeatureGate windows = new GsdFeatureGate(() -> null, () -> true, () -> "Windows 11", () -> true);
        assertEquals(GsdFeatureGate.Availability.AVAILABLE, windows.availability());
        assertTrue(windows.isToolVisible("gsd_get_state"));
        assertTrue(windows.isProfileAvailable("gsd-execute"));
    }

    @Test
    public void linuxAndDarwinRetainPlatformEligibility() {
        for (String os : new String[] {"Linux", "Darwin", "Mac OS X"}) {
            GsdFeatureGate supported = new GsdFeatureGate(() -> null, () -> true, () -> os);
            assertEquals(GsdFeatureGate.Availability.AVAILABLE, supported.availability());
            assertTrue(supported.isToolVisible("gsd_get_state"));
        }
    }

    @Test
    public void unsupportedPlatformUsesTypedCapabilityFailureWithoutOpeningRoot() throws Exception {
        GsdFeatureGate windows = new GsdFeatureGate(() -> null, () -> true, () -> "Windows 11", () -> false);
        try {
            windows.requirePlatformSupport(java.nio.file.Path.of("unopened-test-root"));
            org.junit.Assert.fail("The release limitation must reject before opening the root");
        } catch (com.codepilot1c.core.filesystem.SecureDirectoryCapabilityException expected) {
            assertTrue(expected.getMessage().contains(GsdFeatureGate.WINDOWS_UNSUPPORTED_MESSAGE));
        }
    }

    @Test
    public void defaultsToWorkspacePreferenceWhenJvmKillSwitchIsAbsent() {
        assertTrue(new GsdFeatureGate(() -> null, () -> true).isEnabled());
        assertFalse(new GsdFeatureGate(() -> null, () -> false).isEnabled());
    }

    @Test
    public void explicitFalseJvmValueAlwaysDisablesGsd() {
        assertFalse(new GsdFeatureGate(() -> "false", () -> true).isEnabled()); //$NON-NLS-1$
        assertFalse(new GsdFeatureGate(() -> " FALSE ", () -> true).isEnabled()); //$NON-NLS-1$
    }

    @Test
    public void nonKillSwitchJvmValuesDoNotOverrideWorkspacePreference() {
        assertFalse(new GsdFeatureGate(() -> "true", () -> false).isEnabled()); //$NON-NLS-1$
        assertTrue(new GsdFeatureGate(() -> "invalid", () -> true).isEnabled()); //$NON-NLS-1$
    }
}

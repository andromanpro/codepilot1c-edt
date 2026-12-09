// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import com._1c.g5.v8.dt.platform.version.Version;
import com.codepilot1c.core.edt.extension.ExtensionCreateProjectRequest;
import com.codepilot1c.core.edt.external.ExternalCreateProcessingRequest;
import com.codepilot1c.core.edt.external.ExternalCreateReportRequest;

public class EdtProjectVersionTest {

    @Test
    public void projectRequestsUseTheRuntimeSeriesFromAnInstalledBuildNumber() {
        String build = " 8.3.27.2342 ";
        Version expected = Version.create("8.3.27");
        assertEquals(expected, processing(build).effectiveVersion(Version.LATEST));
        assertEquals(expected, report(build).effectiveVersion(Version.LATEST));
        assertEquals(expected, extension(build).effectiveVersion(Version.LATEST));
    }

    @Test
    public void explicitSeriesAndTheParentDefaultRemainAvailable() {
        Version parent = Version.create("8.3.27");
        assertEquals(parent, processing(null).effectiveVersion(parent));
        assertEquals(parent, report(" ").effectiveVersion(parent));
        assertEquals(parent, extension("8.3.27").effectiveVersion(Version.LATEST));
    }

    @Test
    public void invalidExplicitVersionsFailValidationBeforeProjectCreation() {
        assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, assertThrows(MetadataOperationException.class,
                () -> processing("8.3.27.bad").validate()).getCode());
        assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, assertThrows(MetadataOperationException.class,
                () -> report("8.3.27.2342.1").validate()).getCode());
        assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, assertThrows(MetadataOperationException.class,
                () -> extension("0.0.0").validate()).getCode());
    }

    private static ExternalCreateProcessingRequest processing(String version) {
        return new ExternalCreateProcessingRequest("Base", "Processing", "Processing", null, version, null, null);
    }

    private static ExternalCreateReportRequest report(String version) {
        return new ExternalCreateReportRequest("Base", "Report", "Report", null, version, null, null);
    }

    private static ExtensionCreateProjectRequest extension(String version) {
        return new ExtensionCreateProjectRequest("Base", "Extension", null, version, null, null, null);
    }
}

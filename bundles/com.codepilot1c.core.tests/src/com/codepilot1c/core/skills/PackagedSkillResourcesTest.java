// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.skills;

import static org.junit.Assert.assertNotNull;

import java.util.zip.ZipFile;
import com.google.gson.JsonParser;
import org.junit.Test;

public class PackagedSkillResourcesTest {
    @Test public void shippedCoreContainsEveryExistingBundledSkill() throws Exception {
        try (ZipFile bundle = new ZipFile(System.getProperty("core.bundle.path"))) {
            for (String name : new String[] {"review", "refactor", "explain", "architect", "validator", "verify-web-client", "web-e2e-qa"}) {
                assertNotNull("Missing bundled skill " + name, bundle.getEntry("skills/" + name + "/SKILL.md"));
            }
        }
    }

    @Test public void shippedBspManifestMatchesEveryResourceAndBothLicenses() throws Exception {
        try (ZipFile bundle = new ZipFile(System.getProperty("core.bundle.path"))) {
            String prefix = "skills/bsp/";
            String text = new String(bundle.getInputStream(bundle.getEntry(prefix + "PROVENANCE.json")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            var manifest = JsonParser.parseString(text).getAsJsonObject();
            for (var resource : manifest.getAsJsonObject("resources").entrySet()) {
                byte[] bytes = bundle.getInputStream(bundle.getEntry(prefix + resource.getKey())).readAllBytes();
                String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                org.junit.Assert.assertEquals(resource.getKey(), resource.getValue().getAsJsonObject().get("sha256").getAsString(), hash);
            }
            assertNotNull(bundle.getEntry(prefix + "licenses/brake71-MIT.md"));
            assertNotNull(bundle.getEntry(prefix + "licenses/Desko77-MIT.md"));
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

public class SourceManifestTest {
    private static SourceManifest.Leaf leaf(String text) throws Exception {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        return new SourceManifest.Leaf(data.length,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)));
    }

    @Test public void matchesIndependentPythonGoldenVectors() throws Exception {
        Path root = Path.of(".").toRealPath();
        var receipts = SourceManifest.receipts(root, Map.of("src/Я.bsl", leaf("AAAA"),
                "src/A.bsl", leaf("BBBB"), ".project", leaf("")), Set.of(root.resolve("src/A.bsl")), Map.of());
        assertEquals("f15635232e9638f034e6b9d1aef6fe4495b396bff1e420f465f6f4861f1a678d", SourceIdentity.receipt(receipts.full()).sha256());
        assertEquals("ce596eb3137c09d992b97a28cca6c78c18efffac2ecdf21e598743db2a40aad8", SourceIdentity.receipt(receipts.protectedReceipt()).sha256());
        assertFalse(receipts.full().containsKey("sha256"));
    }

    @Test public void scopeAndPathOrderingAreExplicit() throws Exception {
        assertTrue(SourceManifest.PATH_ORDER.compare("src/\uE000", "src/\uD800\uDC00") < 0);
        assertThrows(IllegalArgumentException.class, () -> SourceIdentity.scope(List.of("src/Z", "src/A")));
        assertThrows(IllegalArgumentException.class, () -> SourceIdentity.scope(List.of("src/A", "src/A")));
        assertThrows(IllegalArgumentException.class, () -> SourceIdentity.parse(Map.of("format", SourceIdentity.MANIFEST,
                "sha256", "a".repeat(64), "scope", Map.of("roots", List.of("src"), "excluded_paths", List.of()))));
    }

    @Test public void malformedPathsAreRejected() {
        for (String path : List.of("../escape", "/absolute", "src/./x", "src//x", "C:x", "src\\x", "src/\uD800", "src/x\0"))
            assertThrows(path, IllegalArgumentException.class, () -> SourceManifest.pathBytes(path));
    }

    @Test public void identityParserPreservesLegacyAndRejectsMixedFormats() {
        JsonObject legacy = new JsonObject();
        legacy.addProperty("source_sha256", "a".repeat(64));
        assertTrue(SourceIdentity.read(legacy, "source_sha256", "source_identity").legacy());
        var identity = new SourceIdentity(SourceIdentity.MANIFEST, "a".repeat(64), SourceIdentity.scope(List.of()));
        legacy.add("source_identity", new Gson().toJsonTree(identity.value()));
        assertThrows(IllegalArgumentException.class, () -> SourceIdentity.read(legacy, "source_sha256", "source_identity"));
        legacy.remove("source_sha256");
        assertEquals(identity, SourceIdentity.read(legacy, "source_sha256", "source_identity"));
        assertNotEquals(SourceIdentity.legacy(identity.sha256()), identity);
    }

    @Test public void fullIdentityRejectsProtectedScope() {
        assertThrows(IllegalArgumentException.class, () -> new SourceIdentity(SourceIdentity.MANIFEST,
                "a".repeat(64), SourceIdentity.scope(List.of("src/A"))).full());
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class WebUiExecutionTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void successRequiresOriginalAndAnnotationForEachRequestedHighlight() throws Exception {
        Path directory = temporary.newFolder().toPath().toRealPath();
        var request = request(directory);
        var original = artifact(directory, "step-02-original.png", "original");
        var annotation = artifact(directory, "step-02-annotated.png", "annotation");
        annotation.put("source_sha256", original.get("sha256"));

        WebUiExecution.verifyArtifacts(request, result(true, annotation, original));
        assertThrows(IOException.class, () -> WebUiExecution.verifyArtifacts(request, Map.of("success", true)));
        assertThrows(IOException.class, () -> WebUiExecution.verifyArtifacts(request, result(true, original)));
    }

    @Test
    public void failedStepMayRetainItsOriginalWithoutAnAnnotation() throws Exception {
        Path directory = temporary.newFolder().toPath().toRealPath();
        var original = artifact(directory, "step-02-original.png", "original");
        WebUiExecution.verifyArtifacts(request(directory), result(false, original));
        WebUiExecution.verifyArtifacts(request(directory), result(false));
        WebUiExecution.verifyArtifacts(Map.of("steps", List.of(Map.of("action", "observe"))), result(true));
    }

    @Test
    public void rejectsDuplicateMismatchedAndUnrequestedArtifacts() throws Exception {
        Path directory = temporary.newFolder().toPath().toRealPath();
        var request = request(directory);
        var original = artifact(directory, "step-02-original.png", "original");
        var otherStep = artifact(directory, "step-01-original.png", "original");
        var annotation = artifact(directory, "step-02-annotated.png", "annotation");
        annotation.put("source_sha256", otherStep.get("sha256"));

        assertThrows(IOException.class, () -> WebUiExecution.verifyArtifacts(request, result(true, original, original)));
        assertThrows(IOException.class, () -> WebUiExecution.verifyArtifacts(request, result(false, otherStep)));
        assertThrows(IOException.class, () -> WebUiExecution.verifyArtifacts(request, result(true, original, annotation)));
        annotation.put("source_sha256", original.get("sha256"));
        Files.writeString(Path.of((String) annotation.get("path")), "changed after capture");
        assertThrows(IOException.class, () -> WebUiExecution.verifyArtifacts(request, result(true, original, annotation)));
    }

    private static Map<String, Object> request(Path directory) {
        return Map.of("evidence_dir", directory.toString(), "steps", List.of(Map.of("action", "observe"),
                Map.of("action", "observe", "highlight_elements", List.of("Total"))));
    }

    private static Map<String, Object> result(boolean success, Map<?, ?>... artifacts) {
        return Map.of("success", success, "artifacts", List.of(artifacts));
    }

    private static Map<String, Object> artifact(Path directory, String filename, String role) throws Exception {
        Path file = Files.writeString(directory.resolve(filename), filename);
        var record = new LinkedHashMap<String, Object>();
        record.put("path", file.toString());
        record.put("role", role);
        record.put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
        return record;
    }
}

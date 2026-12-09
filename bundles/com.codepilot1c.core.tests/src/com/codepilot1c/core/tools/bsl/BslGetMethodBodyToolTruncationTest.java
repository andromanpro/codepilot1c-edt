/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.tools.bsl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.codepilot1c.core.edt.lang.BslMethodBodyRequest;
import com.codepilot1c.core.edt.lang.BslMethodBodyResult;
import com.codepilot1c.core.edt.lang.BslMethodBodiesResult;
import com.codepilot1c.core.edt.lang.BslSemanticService;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Map;
import java.util.List;
import org.junit.Test;

/**
 * Regression: the {@code bsl_get_method_body} tool must cap oversized method
 * body text and still produce valid JSON whose structural fields are preserved.
 */
public class BslGetMethodBodyToolTruncationTest {

    private static final int CAP = 40000;

    @Test
    public void thirtyOneSmallMethodsLeaveTheirUnusedBudgetToTheLargeMethod() {
        BslSemanticService service = new BslSemanticService() {
            @Override public BslMethodBodiesResult getMethodBodies(List<BslMethodBodyRequest> requests) {
                return new BslMethodBodiesResult("DemoConfiguration", "Module.bsl", requests.stream().map(request ->
                        new BslMethodBodiesResult.Entry(request.getName(), new BslMethodBodyResult(
                                "DemoConfiguration", "Module.bsl", request.getName(), "procedure", 1, 2,
                                request.getName().equals("Large") ? repeat('L', CAP * 2) : "short body"), null)).toList());
            }
        };
        List<String> names = new java.util.ArrayList<>();
        for (int index = 0; index < 31; index++) names.add("Small" + index);
        names.add("Large");
        ToolResult result = new BslGetMethodBodyTool(service).execute(Map.of("projectName", "DemoConfiguration",
                "filePath", "Module.bsl", "names", names)).join();
        assertTrue(result.getErrorMessage(), result.isSuccess());
        var methods = JsonParser.parseString(result.getContent()).getAsJsonObject().getAsJsonArray("methods");
        int returned = 0;
        for (int index = 0; index < 31; index++) {
            JsonObject body = methods.get(index).getAsJsonObject().getAsJsonObject("result");
            assertFalse(body.has("truncated"));
            assertEquals("short body", body.get("text").getAsString());
            returned += body.get("text").getAsString().length();
        }
        JsonObject large = methods.get(31).getAsJsonObject().getAsJsonObject("result");
        assertEquals((CAP - 31 * 10) * 5 / 8, large.get("body_excerpt_head").getAsInt());
        assertTrue(returned + large.get("text").getAsString().length() <= CAP);
    }

    @Test
    public void pageBoundaryPreservesSupplementaryUnicodeCharacters() {
        String original = repeat('x', CAP - 1) + "😀" + "tail";
        var service = new FakeService(new BslMethodBodyResult("DemoConfiguration", "Module.bsl", "First",
                "procedure", 1, 2, original));
        var tool = new BslGetMethodBodyTool(service);
        var first = JsonParser.parseString(tool.execute(Map.of("projectName", "DemoConfiguration", "filePath", "Module.bsl",
                "name", "First", "body_offset", 0)).join().getContent()).getAsJsonObject();
        assertEquals(CAP - 1, first.get("next_offset").getAsInt());
        @SuppressWarnings("unchecked") Map<String,Object> next = new com.google.gson.Gson().fromJson(
                first.getAsJsonObject("next_read").getAsJsonObject("arguments"), Map.class);
        var last = JsonParser.parseString(tool.execute(next).join().getContent()).getAsJsonObject();
        assertEquals(original, first.get("text").getAsString() + last.get("text").getAsString());
        assertFalse(last.get("has_more").getAsBoolean());
    }

    @Test
    public void missingMethodsDoNotConsumeTheBodyBudgetAndTruncationIncludesAContinuation() {
        FakeService service = new FakeService(new BslMethodBodyResult("DemoConfiguration", "Module.bsl",
                "First", "procedure", 1, 2000, repeat('b', CAP * 2)));
        ToolResult result = new BslGetMethodBodyTool(service).execute(Map.of("projectName", "DemoConfiguration",
                "filePath", "Module.bsl", "names", List.of("First", "Missing"))).join();
        assertTrue(result.isSuccess());
        JsonObject body = JsonParser.parseString(result.getContent()).getAsJsonObject()
                .getAsJsonArray("methods").get(0).getAsJsonObject().getAsJsonObject("result");
        assertEquals(CAP * 5 / 8, body.get("body_excerpt_head").getAsInt());
        assertTrue(body.has("next_read"));
        assertEquals("First", body.getAsJsonObject("next_read").getAsJsonObject("arguments").get("name").getAsString());
    }

    @Test
    public void explicitPagesReconstructTheWholeMethodAndRejectAChangedBody() {
        String text = repeat('a', CAP) + repeat('b', CAP) + repeat('c', 17);
        FakeService service = new FakeService(new BslMethodBodyResult("DemoConfiguration", "Module.bsl",
                "First", "procedure", 1, 2000, text));
        BslGetMethodBodyTool tool = new BslGetMethodBodyTool(service);
        Map<String, Object> args = new java.util.LinkedHashMap<>(Map.of("projectName", "DemoConfiguration",
                "filePath", "Module.bsl", "name", "First", "body_offset", 0));
        StringBuilder reconstructed = new StringBuilder();
        while (true) {
            ToolResult result = tool.execute(args).join();
            assertTrue(result.getErrorMessage(), result.isSuccess());
            JsonObject page = JsonParser.parseString(result.getContent()).getAsJsonObject();
            reconstructed.append(page.get("text").getAsString());
            assertTrue(page.has("has_more"));
            if (!page.get("has_more").getAsBoolean()) break;
            args.put("body_offset", page.get("next_offset").getAsInt());
            args.put("expected_body_sha256", page.get("body_sha256").getAsString());
        }
        assertEquals(text, reconstructed.toString());
        args.put("expected_body_sha256", "0".repeat(64));
        ToolResult changed = tool.execute(args).join();
        assertFalse(changed.isSuccess());
        assertTrue(changed.getErrorMessage().contains("SOURCE_CHANGED"));
    }

    @Test
    public void batchNamesHaveAnExplicitSchemaAndCannotBeCombinedWithSingleName() {
        BslGetMethodBodyTool tool = new BslGetMethodBodyTool(new FakeService(null));
        JsonObject schema = JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject();
        assertTrue(schema.getAsJsonObject("properties").has("names"));
        ToolResult result = tool.execute(Map.of("projectName", "DemoConfiguration",
                "filePath", "CommonModules/Orders/Module.bsl", "name", "Single",
                "names", List.of("First", "Second"))).join();
        assertFalse(result.isSuccess());
        assertEquals("INVALID_ARGUMENT", JsonParser.parseString(result.getErrorMessage())
                .getAsJsonObject().get("error").getAsString());
    }

    @Test
    public void batchRejectsAnEmptyOrMalformedNameList() {
        BslGetMethodBodyTool tool = new BslGetMethodBodyTool(new FakeService(null));
        for (Object names : List.of(List.of(), List.of(""), List.of(1), "First", java.util.Collections.nCopies(33, "First"))) {
            ToolResult result = tool.execute(Map.of("projectName", "DemoConfiguration",
                    "filePath", "CommonModules/Orders/Module.bsl", "names", names)).join();
            assertFalse(result.isSuccess());
            assertEquals("INVALID_ARGUMENT", JsonParser.parseString(result.getErrorMessage())
                    .getAsJsonObject().get("error").getAsString());
        }
    }

    @Test
    public void batchUsesOneServiceCallAndRetainsMissingNamesAndTruncation() {
        FakeService service = new FakeService(new BslMethodBodyResult("DemoConfiguration", "Module.bsl",
                "First", "procedure", 1, 2000, repeat('b', CAP * 2)));
        ToolResult result = new BslGetMethodBodyTool(service).execute(Map.of("projectName", "DemoConfiguration",
                "filePath", "Module.bsl", "names", List.of("First", "Missing"))).join();
        assertTrue(result.getContent(), result.isSuccess());
        assertEquals(1, service.batchCalls);
        assertEquals(0, service.singleCalls);
        var methods = JsonParser.parseString(result.getContent()).getAsJsonObject().getAsJsonArray("methods");
        assertEquals(2, methods.size());
        JsonObject body = methods.get(0).getAsJsonObject().getAsJsonObject("result");
        assertTrue(body.get("truncated").getAsBoolean());
        assertTrue(body.get("text").getAsString().length() <= CAP);
        JsonObject missing = methods.get(1).getAsJsonObject();
        assertEquals("Missing", missing.get("name").getAsString());
        assertEquals("METHOD_NOT_FOUND", missing.getAsJsonObject("error").get("code").getAsString());
    }

    @Test
    public void oversizedBodyIsTruncatedAndJsonStillParses() {
        String huge = repeat('b', CAP * 2);
        BslMethodBodyResult result = new BslMethodBodyResult(
                "DemoConfiguration",
                "CommonModules/Orders/Module.bsl",
                "Provesti",
                "procedure",
                10,
                2020,
                huge);

        FakeService service = new FakeService(result);
        ToolResult toolResult = new BslGetMethodBodyTool(service).execute(Map.of(
                "projectName", "DemoConfiguration",
                "filePath", "CommonModules/Orders/Module.bsl",
                "name", "Provesti"
        )).join();

        assertTrue(toolResult.isSuccess());

        // Must still parse cleanly after truncation.
        JsonObject json = JsonParser.parseString(toolResult.getContent()).getAsJsonObject();

        // Structural fields preserved.
        assertEquals("DemoConfiguration", json.get("projectName").getAsString());
        assertEquals("CommonModules/Orders/Module.bsl", json.get("filePath").getAsString());
        assertEquals("Provesti", json.get("name").getAsString());
        assertEquals("procedure", json.get("kind").getAsString());
        assertEquals(10, json.get("startLine").getAsInt());
        assertEquals(2020, json.get("endLine").getAsInt());

        // Body was replaced with a shorter excerpt containing the marker.
        String body = json.get("text").getAsString();
        assertTrue("body must be shorter than original", body.length() < huge.length());
        assertTrue("body must contain truncation marker", body.contains("[... truncated "));

        // Meta fields describing the drop are present.
        assertTrue(json.get("truncated").getAsBoolean());
        assertEquals(huge.length(), json.get("original_length").getAsInt());
        assertEquals((CAP * 5) / 8, json.get("body_excerpt_head").getAsInt());
        assertEquals((CAP * 2) / 8, json.get("body_excerpt_tail").getAsInt());
    }

    @Test
    public void smallBodyIsNotTruncated() {
        String small = "Procedure Provesti() EndProcedure";
        BslMethodBodyResult result = new BslMethodBodyResult(
                "DemoConfiguration",
                "CommonModules/Orders/Module.bsl",
                "Provesti",
                "procedure",
                10,
                12,
                small);

        FakeService service = new FakeService(result);
        ToolResult toolResult = new BslGetMethodBodyTool(service).execute(Map.of(
                "projectName", "DemoConfiguration",
                "filePath", "CommonModules/Orders/Module.bsl",
                "name", "Provesti"
        )).join();

        assertTrue(toolResult.isSuccess());
        JsonObject json = JsonParser.parseString(toolResult.getContent()).getAsJsonObject();
        assertEquals(small, json.get("text").getAsString());
        assertFalse("small bodies must not be flagged as truncated", json.has("truncated"));
        assertFalse(json.has("original_length"));
        assertFalse(json.has("body_excerpt_head"));
        assertFalse(json.has("body_excerpt_tail"));
    }

    private static String repeat(char c, int n) {
        char[] buf = new char[n];
        for (int i = 0; i < n; i++) {
            buf[i] = c;
        }
        return new String(buf);
    }

    private static final class FakeService extends BslSemanticService {
        private final BslMethodBodyResult result;
        private int singleCalls;
        private int batchCalls;

        FakeService(BslMethodBodyResult result) {
            this.result = result;
        }

        @Override
        public BslMethodBodyResult getMethodBody(BslMethodBodyRequest request) {
            singleCalls++;
            return result;
        }

        @Override
        public BslMethodBodiesResult getMethodBodies(List<BslMethodBodyRequest> requests) {
            batchCalls++;
            return new BslMethodBodiesResult("DemoConfiguration", "Module.bsl", List.of(
                    new BslMethodBodiesResult.Entry("First", result, null),
                    new BslMethodBodiesResult.Entry("Missing", null, new BslMethodBodiesResult.LookupError(
                            "METHOD_NOT_FOUND", "Method not found: Missing", false, List.of()))));
        }
    }
}

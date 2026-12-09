package com.codepilot1c.core.tools.bsl;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.AbstractTool;

import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.HexFormat;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.edt.ast.EdtAstException;
import com.codepilot1c.core.edt.ast.EdtAstErrorCode;
import com.codepilot1c.core.edt.lang.BslMethodBodyRequest;
import com.codepilot1c.core.edt.lang.BslMethodBodyResult;
import com.codepilot1c.core.edt.lang.BslMethodLookupException;
import com.codepilot1c.core.edt.lang.BslSemanticService;
import com.codepilot1c.core.tools.util.ToolResultTruncator;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Fetches a BSL method body by name.
 */
@ToolMeta(name = "bsl_get_method_body", category = "bsl", tags = {"read-only", "workspace", "edt"})
public class BslGetMethodBodyTool extends AbstractTool {

    private static final Gson GSON = new Gson();

    /**
     * Upper bound in characters for the serialized method body text (token-budget cap).
     * Oversized bodies are excerpted head+tail with sibling meta fields describing the drop.
     */
    private static final int MAX_BODY_CHARS = 40000;

    /**
     * Name of the JSON field holding the method body text (matches {@link BslMethodBodyResult#getText()}).
     * Kept as a constant so the truncation target stays in sync with the serialization shape.
     */
    private static final String BODY_FIELD = "text"; //$NON-NLS-1$

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "projectName": {"type": "string", "description": "EDT project containing the BSL module"},
                "filePath": {"type": "string", "description": "Path to the module relative to src/, for example CommonModules/MyModule/Module.bsl"},
                "name": {"type": "string", "description": "Exact procedure/function name to extract; use bsl_list_methods first if unknown"},
                "names": {"type": "array", "minItems": 1, "maxItems": 32, "items": {"type": "string", "minLength": 1}, "description": "Read several exact names from one module snapshot. Supply either name or names. Each missing or ambiguous name has its own error."},
                "kind": {"type": "string", "enum": ["any", "procedure", "function"], "description": "Optional method kind filter when the name is ambiguous"},
                "start_line": {"type": "integer", "minimum": 1, "description": "Optional exact start line when several methods share the same name"},
                "context_lines": {"type": "integer", "minimum": 0, "description": "Extra lines before and after the method body; not a whole-file read"},
                "body_offset": {"type": "integer", "minimum": 0, "description": "Single-name continuation offset in UTF-16 characters. Zero requests the first complete page. Follow next_read until has_more is false."},
                "expected_body_sha256": {"type": "string", "pattern": "^[a-f0-9]{64}$", "description": "Body identity from a previous page. A changed method returns SOURCE_CHANGED so pages from different revisions cannot be combined."}
              },
              "required": ["projectName", "filePath"]
            }
            """; //$NON-NLS-1$

    private final BslSemanticService service;

    public BslGetMethodBodyTool() {
        this(new BslSemanticService());
    }

    public BslGetMethodBodyTool(BslSemanticService service) {
        this.service = service;
    }

    @Override
    public String getDescription() {
        return "Возвращает тела методов BSL с точными строками из одного снимка. Усечённый метод содержит next_read для дочитывания с проверкой хеша."; //$NON-NLS-1$
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, Object> parameters = params.getRaw();
            try {
                if (parameters.containsKey("names")) {
                    return batch(parameters);
                }
                BslMethodBodyRequest request = BslMethodBodyRequest.fromParameters(parameters);
                request.validate();
                BslMethodBodyResult result = service.getMethodBody(request);
                JsonObject tree = GSON.toJsonTree(result).getAsJsonObject();
                String bodyHash = bodyHash(result.getText());
                if (parameters.containsKey("expected_body_sha256")
                        && !bodyHash.equals(parameters.get("expected_body_sha256"))) {
                    return ToolResult.failure("{\"error\":\"SOURCE_CHANGED\",\"recoverable\":true,"
                            + "\"message\":\"Method body changed. Restart reading this method.\"}");
                }
                if (parameters.containsKey("body_offset")) {
                    page(tree, request, offset(parameters.get("body_offset")), bodyHash);
                } else {
                    excerpt(tree, request, MAX_BODY_CHARS);
                }
                return ToolResult.success(GSON.toJson(tree), ToolResult.ToolResultType.CODE);
            } catch (EdtAstException e) {
                return ToolResult.failure(toErrorJson(e));
            } catch (Exception e) {
                return ToolResult.failure("{\"error\":\"INTERNAL_ERROR\",\"message\":\"" //$NON-NLS-1$
                        + escapeJson(e.getMessage()) + "\"}"); //$NON-NLS-1$
            }
        });
    }

    private ToolResult batch(Map<String, Object> parameters) {
        if (parameters.containsKey("name") || parameters.containsKey("body_offset")
                || parameters.containsKey("expected_body_sha256") || !(parameters.get("names") instanceof List<?> names)
                || names.isEmpty() || names.size() > 32) {
            throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT,
                    "Supply either name or a list of 1 to 32 names", false);
        }
        List<BslMethodBodyRequest> requests = new ArrayList<>();
        for (Object item : names) {
            if (!(item instanceof String name) || name.isBlank()) {
                throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT, "Every method name must be nonempty text", false);
            }
            Map<String, Object> arguments = new LinkedHashMap<>(parameters);
            arguments.remove("names");
            arguments.put("name", name);
            requests.add(BslMethodBodyRequest.fromParameters(arguments));
        }
        JsonObject result = GSON.toJsonTree(service.getMethodBodies(requests)).getAsJsonObject();
        List<JsonObject> bodies = new ArrayList<>();
        for (JsonElement entry : result.getAsJsonArray("methods")) {
            JsonObject body = entry.getAsJsonObject().getAsJsonObject("result");
            if (body != null && body.has(BODY_FIELD)) bodies.add(body);
        }
        bodies.sort(Comparator.comparingInt(body -> body.get(BODY_FIELD).getAsString().length()));
        int remaining = MAX_BODY_CHARS;
        int pending = bodies.size();
        for (JsonObject body : bodies) {
            int allocation = remaining / pending--;
            int consumed = Math.min(allocation, body.get(BODY_FIELD).getAsString().length());
            BslMethodBodyRequest request = new BslMethodBodyRequest(
                    body.get("projectName").getAsString(), body.get("filePath").getAsString(),
                    body.get("name").getAsString(), body.get("kind").getAsString(),
                    requests.get(0).getContextLines(), requests.get(0).getStartLine());
            excerpt(body, request, allocation);
            remaining -= consumed;
        }
        return ToolResult.success(GSON.toJson(result), ToolResult.ToolResultType.CODE);
    }

    private void excerpt(JsonObject body, BslMethodBodyRequest request, int limit) {
        String original = body.get(BODY_FIELD).getAsString();
        ToolResultTruncator.truncateJsonField(body, BODY_FIELD, limit);
        if (body.has("truncated")) {
            int offset = body.get("body_excerpt_head").getAsInt();
            if (offset > 0 && Character.isLowSurrogate(original.charAt(offset))) offset--;
            String hash = bodyHash(original);
            body.addProperty("body_sha256", hash);
            body.addProperty("has_more", true);
            body.add("next_read", continuation(request, offset, hash));
        }
    }

    private void page(JsonObject body, BslMethodBodyRequest request, int offset, String hash) {
        String text = body.get(BODY_FIELD).getAsString();
        if (offset > text.length() || offset < text.length() && offset > 0 && Character.isLowSurrogate(text.charAt(offset))) {
            throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT, "body_offset is outside the body or splits a Unicode character", false);
        }
        int end = (int) Math.min(text.length(), (long) offset + MAX_BODY_CHARS);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        body.addProperty(BODY_FIELD, text.substring(offset, end));
        body.addProperty("body_offset", offset);
        body.addProperty("original_length", text.length());
        body.addProperty("body_sha256", hash);
        body.addProperty("has_more", end < text.length());
        body.addProperty("truncated", offset > 0 || end < text.length());
        if (end < text.length()) {
            body.addProperty("next_offset", end);
            body.add("next_read", continuation(request, end, hash));
        }
    }

    private JsonObject continuation(BslMethodBodyRequest request, int offset, String hash) {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("projectName", request.getProjectName());
        arguments.addProperty("filePath", request.getFilePath());
        arguments.addProperty("name", request.getName());
        if (request.getKind() != null) arguments.addProperty("kind", request.getKind());
        arguments.addProperty("context_lines", request.getContextLines());
        if (request.getStartLine() != null) arguments.addProperty("start_line", request.getStartLine());
        arguments.addProperty("body_offset", offset);
        arguments.addProperty("expected_body_sha256", hash);
        JsonObject next = new JsonObject();
        next.addProperty("tool", getName());
        next.add("arguments", arguments);
        return next;
    }

    private static int offset(Object value) {
        try {
            int offset = new BigDecimal(String.valueOf(value)).intValueExact();
            if (offset >= 0) return offset;
        } catch (NumberFormatException | ArithmeticException invalid) {
            // Return the same structured argument error for every invalid offset.
        }
        throw new EdtAstException(EdtAstErrorCode.INVALID_ARGUMENT, "body_offset must be a nonnegative integer", false);
    }

    private static String bodyHash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private String toErrorJson(EdtAstException e) {
        JsonObject obj = new JsonObject();
        obj.addProperty("error", e.getCode().name()); //$NON-NLS-1$
        obj.addProperty("message", e.getMessage()); //$NON-NLS-1$
        obj.addProperty("recoverable", e.isRecoverable()); //$NON-NLS-1$
        if (e instanceof BslMethodLookupException lookup) {
            obj.add("candidates", GSON.toJsonTree(lookup.getCandidates())); //$NON-NLS-1$
        }
        return GSON.toJson(obj);
    }

    private String escapeJson(String text) {
        if (text == null) {
            return "unknown"; //$NON-NLS-1$
        }
        return text.replace("\\", "\\\\").replace("\"", "\\\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.util.List;
import java.util.Map;
import java.util.Set;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

/** Explicit content identity. Legacy hashes always retain their stream algorithm. */
public record SourceIdentity(String format, String sha256, Map<String, Object> scope) {
    public static final String STREAM = "source-stream-sha256-v1";
    public static final String MANIFEST = "source-manifest-sha256-v2";
    public static final String EDT = "source-edt-sha256-v1";
    public static final List<String> ROOTS = List.of("src", "DT-INF", ".settings", ".project");

    public SourceIdentity {
        if (format == null || !Set.of(STREAM, MANIFEST, EDT).contains(format) || sha256 == null || !sha256.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid source identity");
        scope = STREAM.equals(format) ? Map.of() : canonicalScope(scope);
    }

    public static SourceIdentity legacy(String hash) { return new SourceIdentity(STREAM, hash, Map.of()); }
    public boolean legacy() { return STREAM.equals(format); }
    public Map<String, Object> value() { return Map.of("format", format, "sha256", sha256, "scope", scope); }

    public SourceIdentity full() {
        if (!legacy() && !((List<?>) scope.get("excluded_paths")).isEmpty())
            throw new IllegalArgumentException("A full source identity cannot exclude files");
        return this;
    }

    public static SourceIdentity parse(Object raw) {
        if (!(raw instanceof Map<?, ?> value) || !value.keySet().equals(Set.of("format", "sha256", "scope"))
                || !(value.get("format") instanceof String format) || !Set.of(MANIFEST, EDT).contains(format)
                || !(value.get("sha256") instanceof String hash)
                || !(value.get("scope") instanceof Map<?, ?> descriptor))
            throw new IllegalArgumentException("A versioned source identity requires a supported format and scope");
        @SuppressWarnings("unchecked") Map<String, Object> scope = (Map<String, Object>) descriptor;
        return new SourceIdentity(format, hash, scope);
    }

    public static SourceIdentity read(JsonObject value, String legacyKey, String identityKey) {
        if (value == null || value.has(legacyKey) == value.has(identityKey))
            throw new IllegalArgumentException("Select exactly one source identity format");
        if (value.has(identityKey)) return parse(new Gson().fromJson(value.get(identityKey), Map.class));
        var hash = value.get(legacyKey);
        if (hash == null || !hash.isJsonPrimitive() || !hash.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("A legacy source hash must be a string");
        return legacy(hash.getAsString());
    }

    public static SourceIdentity receipt(Map<?, ?> value) {
        if (!Boolean.TRUE.equals(value.get("complete"))) throw new IllegalArgumentException("Incomplete source receipt");
        if (value.containsKey("source_identity")) {
            if (value.containsKey("sha256")) throw new IllegalArgumentException("Mixed source receipt formats");
            return parse(value.get("source_identity"));
        }
        if (!(value.get("sha256") instanceof String hash)) throw new IllegalArgumentException("Source hash is missing");
        return legacy(hash);
    }

    public static SourceIdentity read(Map<?, ?> value, String legacyKey, String identityKey) {
        if (value == null || value.containsKey(legacyKey) == value.containsKey(identityKey))
            throw new IllegalArgumentException("Select exactly one source identity format");
        if (value.containsKey(identityKey)) return parse(value.get(identityKey));
        if (!(value.get(legacyKey) instanceof String hash))
            throw new IllegalArgumentException("A legacy source hash must be a string");
        return legacy(hash);
    }

    public void write(JsonObject target, String legacyKey, String identityKey) {
        if (legacy()) target.addProperty(legacyKey, sha256);
        else target.add(identityKey, new Gson().toJsonTree(value()));
    }

    public static Map<String, Object> scope(List<String> exclusions) {
        return canonicalScope(Map.of("roots", ROOTS, "excluded_paths", exclusions));
    }

    private static Map<String, Object> canonicalScope(Map<String, Object> value) {
        if (value == null || !value.keySet().equals(Set.of("roots", "excluded_paths"))
                || !ROOTS.equals(value.get("roots")) || !(value.get("excluded_paths") instanceof List<?> raw))
            throw new IllegalArgumentException("Invalid manifest scope");
        List<String> exclusions = raw.stream().map(path -> {
            if (!(path instanceof String text)) throw new IllegalArgumentException("Invalid excluded path");
            SourceManifest.pathBytes(text);
            return text;
        }).toList();
        if (Set.copyOf(exclusions).size() != exclusions.size()
                || !exclusions.equals(exclusions.stream().sorted(SourceManifest.PATH_ORDER).toList()))
            throw new IllegalArgumentException("Excluded paths must be unique and UTF-8 ordered");
        return Map.of("roots", ROOTS, "excluded_paths", exclusions);
    }

    public static String fullSchema() {
        return """
            {"type":"object","properties":{
              "format":{"enum":["source-manifest-sha256-v2","source-edt-sha256-v1"]},
              "sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"},
              "scope":{"type":"object","properties":{
                "roots":{"const":["src","DT-INF",".settings",".project"]},
                "excluded_paths":{"type":"array","maxItems":0}},
                "required":["roots","excluded_paths"],"additionalProperties":false}},
             "required":["format","sha256","scope"],"additionalProperties":false}
            """;
    }
}

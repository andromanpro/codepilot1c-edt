// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Deterministic binary manifest codec shared by full and incremental source observations. */
public final class SourceManifest {
    public static final Comparator<String> PATH_ORDER = (left, right) -> Arrays.compareUnsigned(pathBytes(left), pathBytes(right));
    private static final byte[] DOMAIN = "codepilot-source-manifest-sha256-v2\0".getBytes(StandardCharsets.US_ASCII);

    public record Leaf(long bytes, String sha256) {
        public Leaf {
            if (bytes < 0 || sha256 == null || !sha256.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid manifest leaf");
        }
    }
    private record Item(String path, byte[] encoded, Leaf leaf) { }
    private SourceManifest() { }

    public static byte[] pathBytes(String path) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.contains("\\") || path.contains(":") || path.indexOf(0) >= 0
                || Arrays.stream(path.split("/", -1)).anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals("..")))
            throw new IllegalArgumentException("A normalized relative source path is required");
        try {
            ByteBuffer buffer = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(path));
            byte[] encoded = new byte[buffer.remaining()];
            buffer.get(encoded);
            return encoded;
        } catch (CharacterCodingException invalid) { throw new IllegalArgumentException("Invalid Unicode source path", invalid); }
    }

    public static SourceReceipt.Pair receipts(Path root, Map<String, Leaf> leaves, Set<Path> excluded,
            Map<String, Object> metrics) throws Exception {
        List<String> exclusions = excluded.stream().map(path -> {
            Path absolute = (path.isAbsolute() ? path : root.resolve(path)).toAbsolutePath().normalize();
            if (!absolute.startsWith(root)) throw new IllegalArgumentException("Excluded source escaped its project");
            return root.relativize(absolute).toString().replace('\\', '/');
        }).sorted(PATH_ORDER).toList();
        Map<String, Object> fullScope = SourceIdentity.scope(List.of());
        Map<String, Object> protectedScope = SourceIdentity.scope(exclusions);
        Set<String> omitted = Set.copyOf(exclusions);
        List<Item> ordered = leaves.entrySet().stream().map(entry -> new Item(entry.getKey(), pathBytes(entry.getKey()), entry.getValue()))
                .sorted((left, right) -> Arrays.compareUnsigned(left.encoded(), right.encoded())).toList();
        long protectedCount = ordered.stream().filter(item -> !omitted.contains(item.path())).count();
        MessageDigest full = begin(fullScope, ordered.size());
        MessageDigest protectedDigest = begin(protectedScope, protectedCount);
        long total = 0;
        long protectedBytes = 0;
        for (Item item : ordered) {
            total = Math.addExact(total, item.leaf().bytes());
            update(full, item);
            if (!omitted.contains(item.path())) {
                update(protectedDigest, item);
                protectedBytes = Math.addExact(protectedBytes, item.leaf().bytes());
            }
        }
        Map<String, Object> receipt = receipt(root, full, fullScope, ordered.size(), total);
        Map<String, Object> protectedReceipt = exclusions.isEmpty() ? receipt
                : receipt(root, protectedDigest, protectedScope, protectedCount, protectedBytes);
        return new SourceReceipt.Pair(receipt, protectedReceipt, metrics);
    }

    private static MessageDigest begin(Map<String, Object> scope, long count) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(DOMAIN);
        for (String key : List.of("roots", "excluded_paths")) {
            List<?> paths = (List<?>) scope.get(key);
            digest.update(ByteBuffer.allocate(4).putInt(paths.size()).array());
            for (Object path : paths) field(digest, pathBytes((String) path));
        }
        digest.update(ByteBuffer.allocate(8).putLong(count).array());
        return digest;
    }

    private static void update(MessageDigest digest, Item item) {
        field(digest, item.encoded());
        digest.update(ByteBuffer.allocate(8).putLong(item.leaf().bytes()).array());
        digest.update(HexFormat.of().parseHex(item.leaf().sha256()));
    }

    private static void field(MessageDigest digest, byte[] value) {
        digest.update(ByteBuffer.allocate(4).putInt(value.length).array());
        digest.update(value);
    }

    private static Map<String, Object> receipt(Path root, MessageDigest digest, Map<String, Object> scope,
            long files, long bytes) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("complete", true);
        result.put("source_identity", new SourceIdentity(SourceIdentity.MANIFEST,
                HexFormat.of().formatHex(digest.digest()), scope).value());
        result.put("files", files);
        result.put("bytes", bytes);
        result.put("scope", scope);
        result.put("project_location", root.toString());
        result.put("atomic", false);
        result.put("budget", SourceReceipt.budget().identity());
        return Map.copyOf(result);
    }

    static Leaf read(Path path, long expectedBytes, byte[] buffer, SourceReceipt.Control control,
            Map<String, Object> metrics) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long bytes = 0;
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            metrics.put("files_opened", ((Number) metrics.get("files_opened")).longValue() + 1);
            while (true) {
                control.check();
                metrics.put("read_calls", ((Number) metrics.get("read_calls")).longValue() + 1);
                int count = stream.read(buffer);
                if (count < 0) break;
                bytes = Math.addExact(bytes, count);
                if (bytes > expectedBytes) throw new IOException("source_changed_during_capture");
                metrics.put("read_bytes", Math.addExact(((Number) metrics.get("read_bytes")).longValue(), count));
                digest.update(buffer, 0, count);
            }
        }
        control.check();
        if (bytes != expectedBytes) throw new IOException("source_changed_during_capture");
        return new Leaf(bytes, HexFormat.of().formatHex(digest.digest()));
    }
}

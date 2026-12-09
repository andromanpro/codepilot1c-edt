package com.codepilot1c.core.edt.dcs;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

/** An exact revision of a saved DCS artifact. */
public final class DcsRevision {
    public static final String ARGUMENT = "expected_revision";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private DcsRevision() {
    }

    public static String parse(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String revision && SHA256.matcher(revision).matches()) {
            return revision;
        }
        throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                "expected_revision must be the 64-character lowercase SHA-256 from the DCS read result", false);
    }

    public static void bind(Map<String, Object> payload, Object value) {
        String revision = parse(value);
        if (revision != null) {
            payload.put(ARGUMENT, revision);
        }
    }

    static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    static void requireMatch(String expected, String current) {
        if (expected == null) {
            return;
        }
        if (current == null) {
            throw new MetadataOperationException(MetadataOperationCode.DCS_REVISION_UNAVAILABLE,
                    "An exact revision is available only for saved DCS artifacts", false);
        }
        if (!expected.equals(current)) {
            throw new MetadataOperationException(MetadataOperationCode.DCS_REVISION_CONFLICT,
                    "DCS schema changed after it was read. Current revision: " + current, true);
        }
    }
}

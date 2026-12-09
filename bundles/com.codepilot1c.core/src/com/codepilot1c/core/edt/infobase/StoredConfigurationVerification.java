// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.infobase;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;

import com.codepilot1c.core.edt.runtime.EdtToolErrorCode;
import com.codepilot1c.core.edt.runtime.EdtToolException;

/** Confirms top-level metadata in the stored database configuration via platform evidence. */
public final class StoredConfigurationVerification {
    private static final String NS = "http://v8.1c.ru/8.3/xcf/dumpinfo";
    private static final Pattern TOP_LEVEL_FQN = Pattern.compile("[A-Z][A-Za-z0-9]*\\.[\\p{L}_][\\p{L}\\p{N}_]*");
    private static final int MAX_EXPECTATIONS = 32;
    private static final int MAX_REPORT_BYTES = 1024 * 1024;
    private static final int MAX_INVENTORY_BYTES = 64 * 1024 * 1024;
    private static final Set<String> EMPTY_REPORT = Set.of("***- Object changed",
            "-->- Object available only in the main configuration", "<--- Object available only in the database configuration",
            "^- Object order changed");

    private StoredConfigurationVerification() {
    }

    public record Expectations(List<String> present, List<String> absent) {
        public Expectations {
            present = List.copyOf(present);
            absent = List.copyOf(absent);
            var all = new LinkedHashSet<>(present);
            all.addAll(absent);
            if (all.isEmpty() || all.size() > MAX_EXPECTATIONS || all.size() != present.size() + absent.size()
                    || all.stream().anyMatch(fqn -> fqn.length() > 256 || !TOP_LEVEL_FQN.matcher(fqn).matches())) {
                throw new IllegalArgumentException("expected_metadata requires 1–32 distinct top-level FQNs");
            }
        }

        public static Expectations parse(Object raw) {
            if (!(raw instanceof Map<?, ?> map) || !Set.of("present", "absent").containsAll(map.keySet())) {
                throw new IllegalArgumentException("expected_metadata accepts only present and absent arrays");
            }
            return new Expectations(names(map, "present"), names(map, "absent"));
        }

        private static List<String> names(Map<?, ?> map, String key) {
            if (!map.containsKey(key)) {
                return List.of();
            }
            if (!(map.get(key) instanceof List<?> values) || values.size() > MAX_EXPECTATIONS) {
                throw new IllegalArgumentException("expected_metadata." + key + " must be an array of top-level FQNs");
            }
            var names = new ArrayList<String>(values.size());
            for (Object value : values) {
                if (!(value instanceof String fqn)) {
                    throw new IllegalArgumentException("expected_metadata." + key + " requires string FQNs");
                }
                names.add(fqn);
            }
            return names;
        }
    }

    public static void verify(Path configuration, Path report, Expectations expected) throws Exception {
        requireEqualConfigurations(report);
        var names = new LinkedHashSet<>(expected.present());
        names.addAll(expected.absent());
        Set<String> inventory = databaseInventory(configuration, names);
        var missing = expected.present().stream().filter(fqn -> !inventory.contains(fqn)).toList();
        var remaining = expected.absent().stream().filter(inventory::contains).toList();
        if (!missing.isEmpty() || !remaining.isEmpty()) {
            throw failure("Stored database metadata differs from expectations: missing=" + missing
                    + ", still present=" + remaining);
        }
    }

    private static void requireEqualConfigurations(Path report) throws Exception {
        if (!Files.isRegularFile(report) || Files.size(report) > MAX_REPORT_BYTES) {
            throw failure("The native configuration comparison report is missing or too large");
        }
        byte[] bytes;
        try (var input = Files.newInputStream(report)) {
            bytes = input.readNBytes(MAX_REPORT_BYTES + 1);
        }
        if (bytes.length < 2 || bytes.length > MAX_REPORT_BYTES || bytes[0] != (byte) 0xff
                || bytes[1] != (byte) 0xfe) {
            throw failure("The native configuration comparison has an unknown encoding");
        }
        var lines = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE)
                .lines().map(String::trim).filter(line -> !line.isEmpty()).toList();
        if (lines.size() != EMPTY_REPORT.size() || !Set.copyOf(lines).equals(EMPTY_REPORT)) {
            throw failure("Main and database configurations differ or the native report format is unknown");
        }

    }

    private static Set<String> databaseInventory(Path configuration, Set<String> expected) throws Exception {
        if (!Files.isRegularFile(configuration) || Files.size(configuration) > MAX_INVENTORY_BYTES) {
            throw failure("The native metadata inventory is missing or too large");
        }
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var found = new LinkedHashSet<String>();
        try (var stream = Files.newInputStream(configuration)) {
            var reader = factory.createXMLStreamReader(stream);
            try {
                int depth = 0;
                boolean versions = false;
                boolean configurationSeen = false;
                while (reader.hasNext()) {
                    int event = reader.next();
                    if (event == XMLStreamConstants.DTD) {
                        throw failure("The native metadata inventory contains a document type");
                    }
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        depth++;
                        String name = reader.getLocalName();
                        boolean ownNamespace = NS.equals(reader.getNamespaceURI());
                        if (depth == 1 && (!ownNamespace || !"ConfigDumpInfo".equals(name))) {
                            throw failure("The native metadata inventory has an unknown format");
                        }
                        if (depth == 2) {
                            versions = ownNamespace && "ConfigVersions".equals(name);
                        }
                        if (depth == 3 && versions && ownNamespace && "Metadata".equals(name)) {
                            String fqn = reader.getAttributeValue(null, "name");
                            if (fqn != null) {
                                configurationSeen |= fqn.startsWith("Configuration.") && TOP_LEVEL_FQN.matcher(fqn).matches();
                                if (expected.contains(fqn)) {
                                    found.add(fqn);
                                }
                            }
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        depth--;
                    }
                }
                if (!configurationSeen) {
                    throw failure("The native configuration identity is missing from the metadata inventory");
                }
            } finally {
                reader.close();
            }
        }
        return found;
    }

    private static EdtToolException failure(String message) {
        return new EdtToolException(EdtToolErrorCode.UPDATE_VERIFICATION_FAILED, message);
    }
}

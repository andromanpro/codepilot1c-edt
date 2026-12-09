/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.cli.discovery;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import com.codepilot1c.cli.platform.HostSystem;
import com.codepilot1c.cli.platform.OperatingSystem;

/** Discovers EDT without invoking it or depending on Eclipse APIs. */
public final class EdtInstallationDiscovery {
    private static final Pattern VERSION_DIRECTORY = Pattern.compile(
            "(?i)(?:1c-)?(?:edt-)?(20[0-9]{2})[.]([0-9]{1,6})(?:[.]([0-9]{1,6}))?(?:[.]([0-9]{1,6}))?(?:[.]app)?");
    private final HostSystem host;

    public EdtInstallationDiscovery(HostSystem host) { this.host = host; }

    public List<EdtInstallation> discover() {
        OperatingSystem os = OperatingSystem.from(host.osName());
        List<Candidate> candidates = new ArrayList<>();
        add(candidates, host.systemProperty("edt.home"), "system-property");
        add(candidates, host.environment("EDT_HOME"), "environment");
        addStandardRoots(candidates, os);
        addPathEntries(candidates, os);

        Map<String, EdtInstallation> found = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            inspect(candidate.path(), candidate.source(), os, found);
        }
        return found.values().stream()
                .sorted(Comparator.comparing(EdtInstallation::home, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /** Applies configured-home precedence before falling back to deterministic discovery. */
    public Optional<EdtInstallation> preferred() {
        Optional<EdtInstallation> property = validateHome(host.systemProperty("edt.home"), "system-property");
        if (property.isPresent()) return property;
        Optional<EdtInstallation> environment = validateHome(host.environment("EDT_HOME"), "environment");
        if (environment.isPresent()) return environment;
        return discover().stream().min(Comparator
                .comparing((EdtInstallation installation) -> !installation.supportsHeadlessApplication())
                .thenComparingInt(installation -> sourcePriority(installation.source()))
                .thenComparing(EdtInstallation::home,
                        (left, right) -> java.util.Arrays.compare(versionInPath(right), versionInPath(left)))
                .thenComparing(EdtInstallation::home, String.CASE_INSENSITIVE_ORDER));
    }

    private static int sourcePriority(String source) {
        return switch (source) {
            case "system-property" -> 0;
            case "environment" -> 1;
            case "standard" -> 2;
            default -> 3;
        };
    }

    private static int[] versionInPath(String path) {
        int[] version = new int[4];
        for (String segment : path.replace('\\', '/').split("/")) {
            var match = VERSION_DIRECTORY.matcher(segment);
            if (match.matches()) {
                for (int i = 0; i < version.length; i++) {
                    String part = match.group(i + 1);
                    version[i] = part == null ? 0 : Integer.parseInt(part);
                }
            }
        }
        return version;
    }

    /** Validates one explicit Eclipse home without mutating process properties. */
    public Optional<EdtInstallation> validateHome(String home) {
        return validateHome(home, "command-line");
    }

    private Optional<EdtInstallation> validateHome(String home, String source) {
        if (home == null || home.isBlank()) return Optional.empty();
        OperatingSystem os = OperatingSystem.from(host.osName());
        Map<String, EdtInstallation> found = new LinkedHashMap<>();
        detectHome(home.trim(), source, os, found);
        detectApp(home.trim(), source, os, found);
        return found.values().stream().findFirst();
    }

    private void addStandardRoots(List<Candidate> candidates, OperatingSystem os) {
        String home = host.userHome();
        switch (os) {
        case MACOS -> {
            add(candidates, "/Applications/1C/1CE/components", "standard");
            add(candidates, "/Applications", "standard");
            add(candidates, join(os, home, "Applications", "1C", "1CE", "components"), "standard");
        }
        case LINUX -> {
            add(candidates, "/opt/1C/1CE/components", "standard");
            add(candidates, "/opt/1C", "standard");
            add(candidates, "/usr/local/1C/1CE/components", "standard");
            add(candidates, join(os, home, ".local", "share", "1C", "1CE", "components"), "standard");
        }
        case WINDOWS -> {
            add(candidates, join(os, host.environment("ProgramFiles"), "1C", "1CE", "components"), "standard");
            add(candidates, join(os, host.environment("ProgramFiles(x86)"), "1C", "1CE", "components"), "standard");
            add(candidates, join(os, host.environment("LOCALAPPDATA"), "1C", "1CE", "components"), "standard");
        }
        case OTHER -> { }
        }
    }

    private void addPathEntries(List<Candidate> candidates, OperatingSystem os) {
        String path = host.environment("PATH");
        if (path == null || path.isBlank()) return;
        String delimiter = os == OperatingSystem.WINDOWS ? ";" : ":";
        for (String entry : path.split(java.util.regex.Pattern.quote(delimiter))) {
            add(candidates, entry, "path");
        }
    }

    private void inspect(String path, String source, OperatingSystem os, Map<String, EdtInstallation> found) {
        detectHome(path, source, os, found);
        detectApp(path, source, os, found);
        if (!host.isDirectory(path)) return;
        for (String child : host.children(path)) {
            detectHome(child, source, os, found);
            detectApp(child, source, os, found);
            if (host.isDirectory(child) && looksLikeEdt(child)) {
                for (String grandchild : host.children(child)) {
                    detectHome(grandchild, source, os, found);
                    detectApp(grandchild, source, os, found);
                }
            }
        }
    }

    private void detectApp(String app, String source, OperatingSystem os, Map<String, EdtInstallation> found) {
        if (os != OperatingSystem.MACOS || !app.toLowerCase(Locale.ROOT).endsWith(".app")) return;
        detectHome(join(os, app, "Contents", "Eclipse"), source, os, found);
    }

    /**
     * Resolves one Eclipse home to its best launcher.
     *
     * <p>The Equinox RCP launcher wins over {@code 1cedtcli}: only the former accepts
     * {@code -application}, which the CLI needs to start the CodePilot headless host. On macOS the
     * two live in sibling directories of the same bundle — {@code Contents/Eclipse/1cedtcli} next to
     * {@code Contents/MacOS/1cedt} — so probing the Eclipse directory alone finds only the wrapper.
     * An installation that genuinely ships nothing but the wrapper is still reported, tagged
     * {@link LauncherKind#CLI_WRAPPER} so callers can fail closed with an actionable reason instead
     * of launching arguments it will reject.</p>
     */
    private void detectHome(String home, String source, OperatingSystem os, Map<String, EdtInstallation> found) {
        if (home == null || home.isBlank() || !host.isDirectory(home)) return;
        String key = normalizedKey(home, os);
        if (found.containsKey(key)) return;

        String eclipseName = os == OperatingSystem.WINDOWS ? "1cedt.exe" : "1cedt";
        String eclipseLauncher = firstRegularFile(join(os, home, eclipseName), bundleEclipseLauncher(home, os));
        if (eclipseLauncher != null) {
            found.put(key, new EdtInstallation(home, eclipseLauncher, source, LauncherKind.ECLIPSE));
            return;
        }

        String wrapperName = os == OperatingSystem.WINDOWS ? "1cedtcli.exe" : "1cedtcli";
        String wrapper = join(os, home, wrapperName);
        if (host.isRegularFile(wrapper)) {
            found.put(key, new EdtInstallation(home, wrapper, source, LauncherKind.CLI_WRAPPER));
        }
    }

    /** {@code <bundle>/Contents/MacOS/1cedt} for a home that is {@code <bundle>/Contents/Eclipse}. */
    private String bundleEclipseLauncher(String home, OperatingSystem os) {
        if (os != OperatingSystem.MACOS) return null;
        String normalized = normalizedKey(home, os);
        String suffix = "/Contents/Eclipse";
        if (!normalized.endsWith(suffix)) return null;
        String bundleRoot = normalized.substring(0, normalized.length() - suffix.length());
        return join(os, bundleRoot, "Contents", "MacOS", "1cedt");
    }

    private String firstRegularFile(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && host.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    private static boolean looksLikeEdt(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.contains("edt") || lower.contains("1ce");
    }

    private static String normalizedKey(String path, OperatingSystem os) {
        String value = path.replace('\\', '/');
        while (value.endsWith("/") && value.length() > 1) value = value.substring(0, value.length() - 1);
        return os == OperatingSystem.WINDOWS ? value.toLowerCase(Locale.ROOT) : value;
    }

    static String join(OperatingSystem os, String first, String... rest) {
        if (first == null || first.isBlank()) return null;
        String result = trimEnd(first, os.separator());
        for (String part : rest) {
            if (part == null || part.isBlank()) return null;
            result += os.separator() + trimBoth(part, os.separator());
        }
        return result;
    }

    private static String trimEnd(String value, String separator) {
        while (value.endsWith(separator) && value.length() > 1) value = value.substring(0, value.length() - 1);
        return value;
    }

    private static String trimBoth(String value, String separator) {
        while (value.startsWith(separator)) value = value.substring(1);
        return trimEnd(value, separator);
    }

    private static void add(List<Candidate> candidates, String path, String source) {
        if (path != null && !path.isBlank()) candidates.add(new Candidate(path.trim(), source));
    }

    private record Candidate(String path, String source) { }
}

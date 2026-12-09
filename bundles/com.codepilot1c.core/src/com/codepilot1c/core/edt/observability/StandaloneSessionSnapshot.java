package com.codepilot1c.core.edt.observability;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.TreeSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import com.codepilot1c.core.edt.runtime.EdtRuntimeGateway;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.e1c.g5.v8.dt.platform.standaloneserver.core.Ibcmd;

/** Reads session IDs from the runtime belonging to the verified server launch. */
final class StandaloneSessionSnapshot {
    private static final int MAX_BYTES = 512 * 1024;

    private StandaloneSessionSnapshot() { }

    static Map<String, Object> inspect(EdtRuntimeGateway gateway, StandaloneServerTarget target,
            StandaloneServerTarget.LaunchState observed) throws InterruptedException {
        var identity = observed.process();
        if (identity == null) return unavailable("server_identity_unverified");
        Process query = null;
        try {
            var ibcmd = Ibcmd.of(identity.executable().getParent());
            if (!ibcmd.exists()) return unavailable("ibcmd_unavailable");
            var credentials = new EdtRuntimeService(gateway).resolveAccessSettings(target.base());
            String name = credentials == null ? "" : Objects.toString(credentials.getUserName(), "");
            String password = credentials == null ? "" : Objects.toString(credentials.getPassword(), "");
            if (name.matches("(?s).*[\\r\\n].*") || password.matches("(?s).*[\\r\\n].*")) {
                return unavailable("unsupported_interactive_credentials");
            }
            var command = ibcmd.session().forStandaloneServerProcessWithPid(identity.pid()).list().build();
            if (!target.launchState().equals(observed)) return unavailable("server_identity_changed");
            query = new ProcessBuilder(command).redirectErrorStream(true).start();
            Process owned = query;
            FutureTask<byte[]> capture = new FutureTask<>(() -> {
                try (var input = owned.getInputStream()) {
                    return input.readNBytes(MAX_BYTES + 1);
                }
            });
            Thread reader = new Thread(capture, "standalone-session-list");
            reader.setDaemon(true);
            reader.start();
            try (var input = query.getOutputStream()) {
                if (!target.launchState().equals(observed)) return unavailable("server_identity_changed");
                if (!name.isBlank()) input.write((name + "\n" + password + "\n").getBytes(StandardCharsets.UTF_8));
            }
            if (!query.waitFor(8, TimeUnit.SECONDS)) return unavailable("ibcmd_timeout");
            if (query.exitValue() != 0) return unavailable("ibcmd_exit_" + query.exitValue());
            byte[] output = capture.get(1, TimeUnit.SECONDS);
            if (output.length > MAX_BYTES) return unavailable("session_output_too_large");
            if (!target.launchState().equals(observed)) return unavailable("server_identity_changed");
            List<String> ids = parse(new String(output, StandardCharsets.UTF_8));
            if (ids == null && java.io.File.separatorChar == '\\') {
                ids = parse(new String(output, Charset.forName("CP866")));
            }
            return ids == null ? unavailable("session_output_unrecognized")
                    : Map.of("state", "observed", "count", ids.size(), "ids", ids);
        } catch (InterruptedException stopped) {
            throw stopped;
        } catch (Exception | LinkageError failure) {
            return unavailable("session_inspection_failed");
        } finally {
            if (query != null && query.isAlive()) query.destroyForcibly();
        }
    }

    static List<String> parse(String text) {
        String[] lines = text.strip().split("\\R", -1);
        int first = switch (lines[0].strip()) {
            case "Authentication in the infobase is required to perform the operation" ->
                promptEnd(lines, "User:", "Password:", "Password for ");
            case "Для выполнения операции требуется аутентификация в информационной базе" ->
                promptEnd(lines, "Имя пользователя:", "Пароль:", "Пароль для '");
            default -> 0;
        };
        if (first < 0) return null;
        var ids = new TreeSet<String>();
        boolean record = false;
        for (int index = first; index < lines.length; index++) {
            String line = lines[index].strip();
            if (line.isEmpty()) {
                record = false;
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) return null;
            String key = line.substring(0, colon).strip();
            if ("session".equals(key)) {
                String value = line.substring(colon + 1).strip();
                try {
                    String canonical = UUID.fromString(value).toString();
                    if (!canonical.equalsIgnoreCase(value) || !ids.add(canonical)) return null;
                    record = true;
                } catch (IllegalArgumentException invalid) {
                    return null;
                }
            } else if (!record || !key.matches("[a-z][a-z0-9_-]*")) {
                return null;
            }
        }
        return List.copyOf(ids);
    }

    private static int promptEnd(String[] lines, String user, String password, String namedPrefix) {
        int index = 1;
        while (index < lines.length && lines[index].isBlank()) index++;
        if (index == lines.length) return -1;
        String part = lines[index].strip();
        if (part.equals(user)) {
            index++;
            while (index < lines.length && lines[index].isBlank()) index++;
            return index < lines.length && lines[index].strip().equals(password) ? index + 1 : -1;
        }
        if (part.startsWith(user) && part.substring(user.length()).strip().equals(password)) return index + 1;
        return part.startsWith(namedPrefix) && part.endsWith(":") && part.length() > namedPrefix.length() + 1
                ? index + 1 : -1;
    }

    private static Map<String, Object> unavailable(String reason) {
        return Map.of("state", "unavailable", "reason", reason);
    }
}

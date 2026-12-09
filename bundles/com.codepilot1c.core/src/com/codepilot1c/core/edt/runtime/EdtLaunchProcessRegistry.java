package com.codepilot1c.core.edt.runtime;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tracks background EDT launch processes and cleans them up on plugin stop.
 */
public final class EdtLaunchProcessRegistry {

    private static final EdtLaunchProcessRegistry INSTANCE = new EdtLaunchProcessRegistry();

    private final Map<String, Process> processes = new ConcurrentHashMap<>();
    private final Map<Path, YaxunitReservation> yaxunitReservations = new ConcurrentHashMap<>();
    private final LongFunction<Optional<ProcessHandle>> processLookup;

    private EdtLaunchProcessRegistry() {
        this(ProcessHandle::of);
    }

    EdtLaunchProcessRegistry(LongFunction<Optional<ProcessHandle>> processLookup) {
        this.processLookup = processLookup;
    }

    public static EdtLaunchProcessRegistry getInstance() {
        return INSTANCE;
    }

    public void register(String opId, Process process) {
        if (opId == null || opId.isBlank() || process == null) {
            return;
        }
        processes.put(opId, process);
        process.onExit().whenComplete((ignored, throwable) -> processes.remove(opId, process));
    }

    public Process get(String opId) {
        return opId == null ? null : processes.get(opId);
    }

    /** Reserves one infobase until both its operation and its owned process tree have ended. */
    public synchronized YaxunitReservation reserveYaxunit(File workspace, String baseKey, String opId) throws IOException {
        if (!opId.matches("yaxunit-run-[a-f0-9]+")) throw new IllegalArgumentException("Invalid YAxUnit operation identity");
        Path root = workspace.toPath().toRealPath();
        String digest = com.codepilot1c.core.edt.infobase.InfobasePaths.hash(baseKey);
        Path directory = root.resolve(".codepilot/yaxunit-reservations");
        Files.createDirectories(directory);
        Path file = directory.resolve(digest + ".json");
        YaxunitReservation previous = yaxunitReservations.get(file);
        if (previous == null && Files.exists(file)) {
            try {
                previous = new YaxunitReservation(file, root, JsonParser.parseString(Files.readString(file)).getAsJsonObject());
                yaxunitReservations.put(file, previous);
            } catch (IOException | RuntimeException invalid) {
                throw new EdtToolException(EdtToolErrorCode.PROCESS_STOP_FAILED,
                        "The previous YAxUnit reservation cannot be reconciled: " + file);
            }
        }
        if (previous != null && !releaseYaxunit(previous)) {
            EdtToolErrorCode code = previous.operationFinished ? EdtToolErrorCode.PROCESS_STOP_FAILED
                    : EdtToolErrorCode.INVALID_ARGUMENT;
            throw new YaxunitReservationException(code, previous.snapshot());
        }
        YaxunitReservation reservation = new YaxunitReservation(file, root, opId);
        reservation.persist();
        yaxunitReservations.put(file, reservation);
        return reservation;
    }

    private synchronized boolean releaseYaxunit(YaxunitReservation reservation) throws IOException {
        if (!reservation.operationFinished || !reservation.stopped()) return false;
        JsonObject proof = reservation.snapshot();
        proof.addProperty("reconciled_at", Instant.now().toString());
        proof.addProperty("owned_tree_stopped", true);
        Path directory = reservation.workspace.resolve(".codepilot/runs/yaxunit").resolve(reservation.operationId);
        Files.createDirectories(directory);
        atomicWrite(directory.resolve("reservation-reconciled.json"), proof);
        Files.deleteIfExists(reservation.file);
        yaxunitReservations.remove(reservation.file, reservation);
        return true;
    }

    public synchronized JsonObject pendingYaxunit(String operationId) {
        return yaxunitReservations.values().stream()
                .filter(value -> value.operationId.equals(operationId) && value.operationFinished)
                .findFirst().map(YaxunitReservation::snapshot).orElse(null);
    }

    /** Applies the existing architect state audit after checking every known live identity. */
    public synchronized void confirmYaxunitStopped(JsonObject proof) throws IOException {
        Path file = Path.of(proof.get("reservation_path").getAsString()).toAbsolutePath().normalize();
        Path directory = file.getParent();
        if (directory == null || !"yaxunit-reservations".equals(directory.getFileName().toString())
                || !".codepilot".equals(directory.getParent().getFileName().toString())
                || !file.getFileName().toString().matches("[a-f0-9]{64}\\.json")
                || !directory.toRealPath().equals(directory)) {
            throw new IOException("Unexpected native reservation location");
        }
        YaxunitReservation reservation = yaxunitReservations.get(file);
        if (reservation == null) {
            if (!Files.exists(file)) return;
            reservation = new YaxunitReservation(file, directory.getParent().getParent(),
                    JsonParser.parseString(Files.readString(file)).getAsJsonObject());
            yaxunitReservations.put(file, reservation);
        }
        if (!reservation.operationId.equals(proof.get("op_id").getAsString()) || !reservation.operationFinished) {
            throw new IOException("The native operation changed or is still active");
        }
        synchronized (reservation) {
            if (reservation.process != null && reservation.process.isAlive()
                    || reservation.descendants.entrySet().stream().anyMatch(entry ->
                            entry.getValue().isAlive() && !identityStopped(entry.getKey()))
                    || reservation.restoredIdentities.stream().anyMatch(identity -> !identityStopped(identity))) {
                throw new IOException("A known owned native process has not stopped");
            }
            reservation.observationFailed = false;
            if (reservation.process == null && reservation.restoredIdentities.isEmpty()) reservation.processStarted = false;
            reservation.launchAttempted = false;
            reservation.architectVerifiedAt = Instant.now().toString();
            reservation.persist();
            if (!releaseYaxunit(reservation)) throw new IOException("Native reservation remains unresolved");
        }
    }

    public static final class YaxunitReservationException extends EdtToolException {
        private final JsonObject reservation;

        private YaxunitReservationException(EdtToolErrorCode code, JsonObject reservation) {
            super(code, "A YAxUnit run is already active or requires state verification for this infobase: "
                    + reservation.get("op_id").getAsString());
            this.reservation = reservation;
        }

        public JsonObject reservation() {
            return reservation.deepCopy();
        }
    }

    private static void atomicWrite(Path file, JsonObject value) throws IOException {
        Path temporary = Files.createTempFile(file.getParent(), "yaxunit-", ".tmp");
        try {
            Files.writeString(temporary, new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(value),
                    StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Host-owned identities retained independently of the root process's onExit callback. */
    public final class YaxunitReservation {
        private final Path file;
        private final Path workspace;
        private final String operationId;
        private final Map<ProcessIdentity, ProcessHandle> descendants = new LinkedHashMap<>();
        private final List<ProcessIdentity> restoredIdentities = new ArrayList<>();
        private Process process;
        private ProcessIdentity rootIdentity;
        private boolean processStarted;
        private boolean launchAttempted;
        private boolean operationFinished;
        private boolean observationFailed;
        private String persistenceError;
        private String architectVerifiedAt;

        private YaxunitReservation(Path file, Path workspace, String operationId) {
            this.file = file;
            this.workspace = workspace;
            this.operationId = operationId;
        }

        private YaxunitReservation(Path file, Path workspace, JsonObject saved) {
            this(file, workspace, saved.get("op_id").getAsString());
            if (!operationId.matches("yaxunit-run-[a-f0-9]+")) throw new IllegalArgumentException("Invalid saved operation");
            processStarted = saved.get("process_started").getAsBoolean();
            launchAttempted = saved.has("launch_attempted") && saved.get("launch_attempted").getAsBoolean();
            observationFailed = saved.get("observation_failed").getAsBoolean();
            operationFinished = saved.get("operation_finished").getAsBoolean();
            architectVerifiedAt = saved.has("architect_verified_at") && !saved.get("architect_verified_at").isJsonNull()
                    ? saved.get("architect_verified_at").getAsString() : null;
            for (var item : saved.getAsJsonArray("identities")) {
                JsonObject identity = item.getAsJsonObject();
                restoredIdentities.add(new ProcessIdentity(identity.get("pid").getAsLong(),
                        identity.get("started_at").isJsonNull() ? null : identity.get("started_at").getAsString()));
            }
            long hostPid = saved.get("host_pid").getAsLong();
            String hostBirth = saved.get("host_started_at").isJsonNull() ? null : saved.get("host_started_at").getAsString();
            if (identityStopped(new ProcessIdentity(hostPid, hostBirth))) operationFinished = true;
        }

        public synchronized void started(Process owned) {
            process = owned;
            processStarted = true;
            try {
                rootIdentity = identity(owned.toHandle());
            } catch (RuntimeException unavailable) {
                rootIdentity = new ProcessIdentity(owned.pid(), null);
            }
            register(operationId, owned);
            observe();
        }

        public synchronized void launching() throws IOException {
            launchAttempted = true;
            persist();
        }

        public synchronized void failedToStart() {
            launchAttempted = false;
            persistQuietly();
        }

        public synchronized void observe() {
            if (process != null) {
                try {
                    process.descendants().forEach(handle -> descendants.putIfAbsent(identity(handle), handle));
                    for (var entry : new ArrayList<>(descendants.entrySet())) {
                        ProcessHandle owned = entry.getValue();
                        if (owned.isAlive() && sameLiveIdentity(entry.getKey())) {
                            owned.descendants().forEach(handle -> descendants.putIfAbsent(identity(handle), handle));
                        }
                    }
                } catch (RuntimeException unavailable) {
                    observationFailed = true;
                }
            }
            persistQuietly();
        }

        public boolean finish() {
            synchronized (EdtLaunchProcessRegistry.this) {
                synchronized (this) {
                    observe();
                    operationFinished = true;
                    persistQuietly();
                    try {
                        return releaseYaxunit(this);
                    } catch (IOException failed) {
                        persistenceError = failed.getClass().getSimpleName();
                        return false;
                    }
                }
            }
        }

        public synchronized JsonObject snapshot() {
            JsonObject value = new JsonObject();
            value.addProperty("schema_version", 1);
            value.addProperty("op_id", operationId);
            value.addProperty("host_pid", ProcessHandle.current().pid());
            value.addProperty("host_started_at", ProcessHandle.current().info().startInstant().map(Instant::toString).orElse(null));
            value.addProperty("process_started", processStarted);
            value.addProperty("launch_attempted", launchAttempted);
            value.addProperty("operation_finished", operationFinished);
            value.addProperty("observation_failed", observationFailed);
            value.addProperty("reservation_path", file.toString());
            value.addProperty("persistence_error", persistenceError);
            value.addProperty("architect_verified_at", architectVerifiedAt);
            JsonArray identities = new JsonArray();
            List<ProcessIdentity> known = new ArrayList<>(restoredIdentities);
            if (rootIdentity != null) known.add(rootIdentity);
            known.addAll(descendants.keySet());
            for (ProcessIdentity item : known) {
                JsonObject identity = new JsonObject();
                identity.addProperty("pid", item.pid());
                identity.addProperty("started_at", item.startedAt());
                identities.add(identity);
            }
            value.add("identities", identities);
            return value;
        }

        private boolean stopped() {
            if (!processStarted) return !launchAttempted;
            if (observationFailed) return false;
            if (process != null) {
                if (process.isAlive()) return false;
                for (var entry : descendants.entrySet()) {
                    if (entry.getValue().isAlive() && !identityStopped(entry.getKey())) return false;
                }
                return true;
            }
            return !restoredIdentities.isEmpty() && restoredIdentities.stream().allMatch(EdtLaunchProcessRegistry.this::identityStopped);
        }

        private void persist() throws IOException {
            atomicWrite(file, snapshot());
        }

        private void persistQuietly() {
            try {
                persist();
            } catch (IOException | RuntimeException failed) {
                persistenceError = failed.getClass().getSimpleName();
            }
        }
    }

    private record ProcessIdentity(long pid, String startedAt) { }

    private static ProcessIdentity identity(ProcessHandle handle) {
        return new ProcessIdentity(handle.pid(), handle.info().startInstant().map(Instant::toString).orElse(null));
    }

    private boolean identityStopped(ProcessIdentity identity) {
        try {
            Optional<ProcessHandle> current = processLookup.apply(identity.pid());
            if (current.isEmpty() || !current.get().isAlive()) return true;
            Optional<Instant> birth = current.get().info().startInstant();
            return identity.startedAt() != null && birth.isPresent()
                    && !identity.startedAt().equals(birth.get().toString());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean sameLiveIdentity(ProcessIdentity identity) {
        try {
            Optional<ProcessHandle> current = processLookup.apply(identity.pid());
            return identity.startedAt() != null && current.isPresent() && current.get().isAlive()
                    && current.get().info().startInstant().map(Instant::toString).filter(identity.startedAt()::equals).isPresent();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public void cleanupAll() {
        for (Map.Entry<String, Process> entry : processes.entrySet()) {
            Process process = entry.getValue();
            if (process == null) {
                continue;
            }
            try {
                process.getInputStream().close();
            } catch (Exception e) {
                // Ignore cleanup failures.
            }
            try {
                process.getErrorStream().close();
            } catch (Exception e) {
                // Ignore cleanup failures.
            }
            try {
                process.getOutputStream().close();
            } catch (Exception e) {
                // Ignore cleanup failures.
            }
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        for (YaxunitReservation reservation : yaxunitReservations.values()) {
            synchronized (reservation) {
                for (var entry : reservation.descendants.entrySet()) {
                    try {
                        if (entry.getValue().isAlive() && sameLiveIdentity(entry.getKey())) entry.getValue().destroyForcibly();
                    } catch (RuntimeException unavailable) {
                        reservation.observationFailed = true;
                    }
                }
                reservation.persistQuietly();
            }
        }
        processes.clear();
    }
}

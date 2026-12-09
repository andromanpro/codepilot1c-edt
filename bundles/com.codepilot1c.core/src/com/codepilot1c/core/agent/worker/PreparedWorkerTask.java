/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

import com.codepilot1c.runtime.agent.AgentMessage;
import com.codepilot1c.runtime.agent.AgentRequest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Gson;
import com.codepilot1c.core.tools.workspace.YaxunitRunContract;
import com.codepilot1c.core.tools.workspace.RunYaxunitTestsTool;
import com.codepilot1c.core.edt.development.SourceIdentity;
import com.codepilot1c.core.skills.SkillCatalog;

/** Architect-owned context and exact file/test permissions for a worker attempt. */
public final class PreparedWorkerTask {
    private final Path project;
    private final JsonObject assignment;
    private final Set<Path> readable;
    private final Set<Path> writable;
    private final Set<Path> initiallyAbsentWritable;
    private final boolean allowSupportedObjectEdit;
    private final Set<Path> protectedFiles;
    private final Set<String> tests;
    private final Set<String> tools;
    private final Map<String, Integer> testExecution;
    private final WorkerContextEvidence evidence;
    private final Set<Path> parentReadable;
    private final List<SkillCatalog.Material> knowledge;
    private final WorkerSemanticAccess semanticAccess;
    private final JsonObject uiExecution;
    private final Map<Path, String> discoveredSources = new LinkedHashMap<>();

    public PreparedWorkerTask(JsonObject specification) throws IOException {
        this(specification, null);
    }

    static PreparedWorkerTask forAcceptance(JsonObject specification, JsonObject hostVerification) throws IOException {
        return new PreparedWorkerTask(specification, hostVerification);
    }

    private PreparedWorkerTask(JsonObject specification, JsonObject hostVerification) throws IOException {
        project = Path.of(text(specification, "project_path")).toRealPath();
        if (!Files.isDirectory(project)) throw new IllegalArgumentException("Invalid worker project");
        JsonElement context = specification.get("assignment");
        if (context == null || !context.isJsonObject()) {
            throw new IllegalArgumentException("Prepared architect assignment required");
        }
        assignment = context.getAsJsonObject().deepCopy();
        JsonElement supportedEdit = assignment.get("allow_supported_object_edit");
        if (supportedEdit != null && (!supportedEdit.isJsonPrimitive()
                || !supportedEdit.getAsJsonPrimitive().isBoolean())) {
            throw new IllegalArgumentException("Architect supported-object permission must be a boolean");
        }
        allowSupportedObjectEdit = supportedEdit != null && supportedEdit.getAsBoolean();
        JsonElement version = assignment.get("schema_version");
        if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()
                || !Set.of(1, 2).contains(version.getAsBigDecimal().intValueExact())) {
            throw new IllegalArgumentException("Unsupported assignment version");
        }
        for (String field : Set.of("architecture", "configuration", "bsp", "rules", "acceptance_criteria")) {
            text(assignment, field);
        }
        if (assignment.toString().length() > 100_000) {
            throw new IllegalArgumentException("Assignment context is too large");
        }
        Set<Path> inputs = files(specification, "input_files", true);
        readable = files(assignment, "read_files", true);
        writable = files(assignment, "write_files", false);
        evidence = WorkerContextEvidence.parse(specification);
        parentReadable = new LinkedHashSet<>();
        if (evidence.parent() != null) {
            for (String name : strings(assignment.getAsJsonObject("parent_project"), "read_files", 100)) {
                parentReadable.add(resolveFile(evidence.parent(), name, true));
            }
        }
        protectedFiles = new LinkedHashSet<>(inputs);
        protectedFiles.removeAll(writable);
        protectedFiles.addAll(parentReadable);
        if (readable.isEmpty() || !inputs.containsAll(readable)) {
            throw new IllegalArgumentException("Readable files must have input snapshots");
        }
        Set<Path> absentAtDispatch = new LinkedHashSet<>(writable);
        absentAtDispatch.removeAll(inputs);
        boolean hasAbsenceEvidence = hostVerification != null && hostVerification.has("initially_absent_writable");
        Set<Path> witnessedAbsent = hasAbsenceEvidence
                ? files(hostVerification, "initially_absent_writable", false) : Set.of();
        if (hasAbsenceEvidence && !absentAtDispatch.equals(witnessedAbsent)) {
            throw new IllegalArgumentException("Initial writable-file evidence differs from the assignment");
        }
        for (Path file : writable) {
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !inputs.contains(file)
                    && !witnessedAbsent.contains(file)) {
                throw new IllegalArgumentException("Existing writable files must have input snapshots");
            }
        }
        initiallyAbsentWritable = Set.copyOf(absentAtDispatch);
        readable.addAll(writable);
        for (var source : evidence.sources()) {
            Set<Path> permitted = source.root().equals(project) ? readable : parentReadable;
            if (!permitted.contains(source.file()) || writable.contains(source.file())) {
                throw new IllegalArgumentException("Context sources require explicit read-only permission");
            }
        }
        if (!evidence.sources().stream().map(WorkerContextEvidence.Source::file).toList().containsAll(parentReadable)) {
            throw new IllegalArgumentException("Parent reads require context source hashes");
        }
        if (!evidence.matchesCurrent()) throw new IllegalArgumentException("Context source hash mismatch");
        for (Path file : writable) checkWritableFile(file);
        tests = strings(assignment, "tests", 500);
        tools = strings(specification, "allowed_tools", 30);
        semanticAccess = new WorkerSemanticAccess(assignment, project, parent() != null, tools, writable, initiallyAbsentWritable);
        uiExecution = WorkerUiRunTool.policy(assignment, tools, parent() != null);
        knowledge = readKnowledge();
        if (!tools.contains("ask_architect")) {
            throw new IllegalArgumentException("Architect clarification tool required");
        }
        if (tools.contains("run_yaxunit_tests") && tests.isEmpty()) {
            throw new IllegalArgumentException("Assigned exact tests required");
        }
        testExecution = new LinkedHashMap<>();
        if (assignment.has("test_execution")) {
            JsonElement policy = assignment.get("test_execution");
            if (!tools.contains("run_yaxunit_tests") || !policy.isJsonObject()
                    || policy.getAsJsonObject().size() == 0
                    || !Set.of("timeout_s", "startup_timeout_s").containsAll(policy.getAsJsonObject().keySet())
                    || policy.getAsJsonObject().entrySet().stream().anyMatch(entry ->
                            !entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isNumber())) {
                throw new IllegalArgumentException("Test execution requires assigned native tests and positive integer timeouts");
            }
            Map<String, Object> parameters = new Gson().fromJson(policy, Map.class);
            if (parameters.containsKey("timeout_s")) {
                testExecution.put("timeout_s", RunYaxunitTestsTool.executionTimeoutSeconds(parameters));
            }
            if (parameters.containsKey("startup_timeout_s")) {
                testExecution.put("startup_timeout_s", RunYaxunitTestsTool.startupTimeoutSeconds(parameters));
            }
        }
        if (assignment.has("expected_delivery")) {
            if (!tools.contains("run_yaxunit_tests") && !tools.contains("edt_ui_run")
                    || !assignment.get("expected_delivery").isJsonObject()) {
                throw new IllegalArgumentException("Expected delivery requires an assigned native test tool");
            }
            YaxunitRunContract.delivery(new Gson().fromJson(assignment.get("expected_delivery"), java.util.Map.class));
        }
        if (assignment.has("delivery")) {
            if (assignment.has("expected_delivery") || !assignment.get("delivery").isJsonObject()) {
                throw new IllegalArgumentException("Controlled delivery requires its own native delivery policy");
            }
            JsonObject delivery = assignment.getAsJsonObject("delivery");
            boolean configuration = "native_configuration".equals(text(delivery, "mode"));
            boolean extensionUiOnly = !configuration && uiExecution != null && tests.isEmpty()
                    && "parent".equals(text(uiExecution, "target"));
            if (!tools.contains("run_yaxunit_tests") && !extensionUiOnly) {
                throw new IllegalArgumentException("Controlled delivery requires YAxUnit or assigned parent UI cases for an extension");
            }
            SourceIdentity initial = SourceIdentity.read(delivery, "initial_source_sha256", "initial_source_identity").full();
            String sourceField = initial.legacy() ? "initial_source_sha256" : "initial_source_identity";
            if (!delivery.keySet().equals(configuration
                    ? Set.of("mode", "target_binding", sourceField, "initial_generation_id")
                    : Set.of("mode", "target_binding", sourceField))
                    || !Set.of("native_extension", "native_configuration").contains(text(delivery, "mode"))
                    || !text(delivery, "target_binding").matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("Invalid controlled native delivery");
            }
            if (configuration && (text(delivery, "initial_generation_id").isBlank()
                    || text(delivery, "initial_generation_id").length() > 4096)) {
                throw new IllegalArgumentException("An approved database generation checkpoint is required");
            }
            if (configuration && (evidence.parent() != null || !tools.contains("edt_diagnostics")
                    || tools.contains("edt_update_extension"))
                    || !configuration && (evidence.parent() == null || !tools.contains("edt_update_extension")
                            || tools.contains("edt_diagnostics"))) {
                throw new IllegalArgumentException("Native delivery tools and parent differ from its mode");
            }
        }
        if ((tools.contains("edt_update_extension") || tools.contains("edt_diagnostics")) && !assignment.has("delivery")) {
            throw new IllegalArgumentException("Native delivery requires architect authorization");
        }
        if ("explore".equals(text(specification, "profile"))
                && (!writable.isEmpty() || tools.contains("edit_file") || tools.contains("write_file")
                        || tools.contains("run_yaxunit_tests") || tools.contains("edt_diagnostics") || tools.contains("edt_ui_run")
                        || tools.stream().anyMatch(WorkerSemanticAccess.MUTATION_TOOLS::contains))) {
            throw new IllegalArgumentException("Explore task cannot authorize mutations");
        }
    }

    /** Creates the identical architect request for every execution backend. */
    public AgentRequest request(String jobId, JsonObject specification) {
        String instructions = "Follow the architect assignment and its configuration, BSP, rules and acceptance criteria."
                + " Use only assigned tools and files. File tools use workspace-relative project paths."
                + (knowledge.isEmpty() ? "" : " Use skill to read the assigned knowledge resources by name, resource and line range."
                        + " This tool serves the immutable architect-pinned snapshot and records actual reads."
                        + " Verify documented BSP API against the assigned consumer before using it.")
                + " The host applies an architect-approved allow_supported_object_edit only to assigned writable files."
                + (testExecution.isEmpty() ? ""
                        : " With assignment.test_execution, the host supplies its fixed timeouts when omitted."
                                + " Explicit values for its settings must match that policy.")
                + " Ask the architect before dependent changes if information is missing, sources conflict,"
                + " or the implementation would compromise the approved architecture."
                + " WORKER_CONTEXT_CHANGED requires an architect question before dependent actions."
                + " With an assigned delivery policy, call its assigned native delivery tool with an empty object after edits"
                + " and before tests. The host fixes its target and records a fresh delivery pin."
                + " WORKER_DELIVERY_REQUIRED means the current changes need this delivery first."
                + " Context source versions are architect assertions backed by file hashes."
                + " Check their meaning against the cited content and report contradictions."
                + " A successful tool call alone does not prove acceptance.\n" + context();
        String prompt = text(specification, "task");
        if (specification.has("architect_clarification")) {
            prompt += "\nPrevious architect question\n" + specification.get("architect_question")
                    + "\nRecorded architect reply\n"
                    + specification.getAsJsonObject("architect_clarification").get("message").getAsString();
        }
        return new AgentRequest(jobId, List.of(
                new AgentMessage.Text(AgentMessage.Role.SYSTEM, instructions),
                new AgentMessage.Text(AgentMessage.Role.USER, prompt)));
    }

    public Path project() { return project; }
    JsonObject uiExecution() { return uiExecution == null ? null : uiExecution.deepCopy(); }
    public JsonObject context() { return assignment.deepCopy(); }
    public Set<String> tools() { return Set.copyOf(tools); }
    public List<SkillCatalog.Material> knowledge() { return knowledge; }
    WorkerSemanticAccess semanticAccess() { return semanticAccess; }

    private List<SkillCatalog.Material> readKnowledge() throws IOException {
        if (!assignment.has("knowledge")) {
            if (tools.contains("skill")) throw new IllegalArgumentException("Worker skill access requires pinned knowledge");
            return List.of();
        }
        JsonElement entries = assignment.get("knowledge");
        if (!tools.contains("skill") || !entries.isJsonArray() || entries.getAsJsonArray().isEmpty()
                || entries.getAsJsonArray().size() > 64) {
            throw new IllegalArgumentException("Explicit bounded skill knowledge required");
        }
        SkillCatalog catalog = new SkillCatalog(project, Path.of(System.getProperty("user.home")));
        List<SkillCatalog.Material> materials = new java.util.ArrayList<>();
        Set<String> assigned = new LinkedHashSet<>();
        long total = 0;
        for (JsonElement element : entries.getAsJsonArray()) {
            if (!element.isJsonObject() || !element.getAsJsonObject().keySet().equals(Set.of("name", "resource", "sha256"))) {
                throw new IllegalArgumentException("Invalid pinned skill resource");
            }
            JsonObject entry = element.getAsJsonObject();
            String name = text(entry, "name");
            String resource = text(entry, "resource");
            if (!assigned.add(name + "/" + resource)) throw new IllegalArgumentException("Duplicate skill knowledge");
            SkillCatalog.Material material = catalog.readMaterial(name, resource, true);
            if (!material.sha256().equals(text(entry, "sha256"))) throw new IllegalArgumentException("Assigned skill bytes changed");
            total += material.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (total > 16 * 1024 * 1024) throw new IllegalArgumentException("Assigned skill knowledge exceeds its byte limit");
            materials.add(material);
        }
        return List.copyOf(materials);
    }
    public Set<String> tests() { return Set.copyOf(tests); }
    public Map<String, Integer> testExecution() { return Map.copyOf(testExecution); }
    public Path parent() { return evidence.parent(); }
    public Set<Path> writableFiles() { return Set.copyOf(writable); }
    Set<Path> initiallyAbsentWritableFiles() { return initiallyAbsentWritable; }
    public boolean allowsSupportedObjectEdit() { return allowSupportedObjectEdit; }
    public synchronized boolean contextIsCurrent() throws IOException {
        if (!evidence.matchesCurrent()) return false;
        for (var source : discoveredSources.entrySet()) {
            if (!source.getValue().equals(discoveredDigest(source.getKey()))) return false;
        }
        return true;
    }

    synchronized JsonObject discoveredContext() {
        JsonObject snapshot = new JsonObject();
        for (var source : discoveredSources.entrySet()) snapshot.addProperty(source.getKey().toString(), source.getValue());
        return snapshot;
    }

    synchronized boolean matchesDiscoveredContext(JsonObject snapshot) throws IOException {
        if (snapshot.size() > 100) return false;
        for (String source : snapshot.keySet()) {
            Path path = Path.of(source);
            Path root = path.startsWith(project) ? project : parent();
            if (!path.isAbsolute() || root == null || !path.startsWith(root)
                    || !semanticAccess.allowsModuleDiscovery(!root.equals(project))) return false;
            semanticModule(root, root.relativize(path).toString());
        }
        return snapshot.equals(discoveredContext());
    }
    public JsonObject expectedDelivery() {
        return assignment.has("expected_delivery") ? assignment.getAsJsonObject("expected_delivery").deepCopy() : null;
    }
    public JsonObject deliveryPolicy() {
        return assignment.has("delivery") ? assignment.getAsJsonObject("delivery").deepCopy() : null;
    }

    /** Rechecks existing ancestors at dispatch so changed links cannot widen the scope. */
    public Path file(String value, boolean write) throws IOException {
        return file(project, value, write);
    }

    public Path file(Path root, String value, boolean write) throws IOException {
        Set<Path> permitted;
        if (project.equals(root)) permitted = write ? writable : readable;
        else if (!write && root.equals(parent())) permitted = parentReadable;
        else throw new IllegalArgumentException("Project outside assigned scope");
        Path path = resolveFile(root, value, false);
        if (!permitted.contains(path)) {
            throw new IllegalArgumentException("File outside assigned scope");
        }
        if (write) checkWritableFile(path);
        return path;
    }

    synchronized Path semanticModule(Path root, String value) throws IOException {
        if (!semanticAccess.allowsModuleDiscovery(!project.equals(root))) return file(root, value, false);
        Path path = resolveFile(root, value, true);
        if (!path.startsWith(root.resolve("src")) || !path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".bsl")) {
            throw new IllegalArgumentException("Semantic module discovery requires a BSL file under src");
        }
        if (!writable.contains(path) && evidence.sources().stream().noneMatch(source -> source.file().equals(path))
                && !discoveredSources.containsKey(path)) {
            if (discoveredSources.size() >= 100) throw new IllegalArgumentException("Semantic context source limit exceeded");
            discoveredSources.put(path, discoveredDigest(path));
        }
        return path;
    }

    private String discoveredDigest(Path path) throws IOException {
        Path root = path.startsWith(project) ? project : parent();
        if (root == null) throw new IOException("Discovered source project is unavailable");
        resolveFile(root, root.relativize(path).toString(), true);
        try (var stream = Files.newInputStream(path)) {
            byte[] bytes = stream.readNBytes(10 * 1024 * 1024 + 1);
            if (bytes.length > 10 * 1024 * 1024) throw new IOException("Discovered module exceeds context byte limit");
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void checkWritableFile(Path file) throws IOException {
        Path existing = file;
        while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (!existing.equals(existing.toRealPath())) {
            throw new IllegalArgumentException("Writable file path contains an alias");
        }
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
        for (Path protectedFile : protectedFiles) {
            if (Files.exists(protectedFile, LinkOption.NOFOLLOW_LINKS) && Files.isSameFile(file, protectedFile)) {
                throw new IllegalArgumentException("Writable file aliases a read-only source");
            }
        }
    }

    private Set<Path> files(JsonObject source, String field, boolean requireExisting) throws IOException {
        Set<Path> result = new LinkedHashSet<>();
        for (String name : strings(source, field, 500)) {
            Path path = resolveFile(project, name, requireExisting);
            if (!result.add(path)) throw new IllegalArgumentException("Duplicate file permission");
        }
        return result;
    }

    static Path resolveFile(Path root, String value, boolean requireExisting) throws IOException {
        Path name = Path.of(value.replace('\\', '/'));
        Path path = root.resolve(name).normalize();
        if (name.isAbsolute() || !path.startsWith(root) || path.equals(root)) {
            throw new IllegalArgumentException("Project-relative file required");
        }
        Path existing = path;
        while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (!existing.toRealPath().startsWith(root)) {
            throw new IllegalArgumentException("File link outside project");
        }
        if (requireExisting && !Files.isRegularFile(path)
                || Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path)) {
            throw new IllegalArgumentException("File permission does not identify a regular file");
        }
        return path;
    }

    static Set<String> strings(JsonObject source, String field, int maximum) {
        JsonElement value = source.get(field);
        if (value == null || !value.isJsonArray() || value.getAsJsonArray().size() > maximum) {
            throw new IllegalArgumentException("Explicit bounded array required");
        }
        Set<String> result = new LinkedHashSet<>();
        for (JsonElement entry : value.getAsJsonArray()) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()
                    || entry.getAsString().isBlank() || entry.getAsString().length() > 4096
                    || !result.add(entry.getAsString())) {
                throw new IllegalArgumentException("Invalid or duplicate assignment entry");
            }
        }
        return result;
    }

    static String text(JsonObject source, String field) {
        JsonElement value = source.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank()) {
            throw new IllegalArgumentException("Required assignment field " + field);
        }
        return value.getAsString();
    }
}

/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.tools.workspace;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;

import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.infobase.OwnedFileBaseService;
import com.codepilot1c.core.edt.runtime.EdtProjectResolver;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.edt.runtime.EdtDeliveryStateService;
import com.codepilot1c.core.edt.runtime.EdtLaunchProcessRegistry;
import com.codepilot1c.core.edt.runtime.EdtLaunchProcessRegistry.YaxunitReservation;
import com.codepilot1c.core.edt.runtime.EdtToolErrorCode;
import com.codepilot1c.core.edt.runtime.EdtToolException;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.logging.VibeLogger;
import com.codepilot1c.core.qa.QaJUnitReport;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.codepilot1c.core.tools.diagnostics.InfobaseAccessParameterMasking;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Runs YAXUnit tests for a 1C:EDT project through the EDT runtime.
 */
@ToolMeta(
        name = "run_yaxunit_tests",
        category = "diagnostics",
        surfaceCategory = "testing",
        mutating = true,
        tags = {"workspace", "testing", "yaxunit"})
public class RunYaxunitTestsTool extends AbstractTool {

    public interface ProcessStarter {
        Process start(ProcessBuilder processBuilder) throws IOException;
    }

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(RunYaxunitTestsTool.class);
    private static final int DEFAULT_TIMEOUT_SECONDS = 300;
    private static final int DEFAULT_STARTUP_TIMEOUT_SECONDS = 60;
    private static final int MAX_FAILURE_DETAILS = 20;
    private static final int LOG_TAIL_LINES = 80;
    static final int LOG_BLOCK_BYTES = 256 * 1024;
    private static final Charset WINDOWS_1251 = Charset.forName("windows-1251");

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "project_name": {
                  "type": "string",
                  "description": "EDT project name"
                },
                "async": {
                  "type": "boolean",
                  "description": "Return a job id for progress and the terminal result. Defaults to false."
                },
                "filters": {
                  "type": "string",
                  "description": "YAXUnit test filters (comma-separated)"
                },
                "junit_xml_path": {
                  "type": "string",
                  "description": "Output JUnit XML file path (relative to workspace .codepilot/runs/yaxunit/)"
                },
                "tests": {
                  "type": "array", "minItems": 1, "uniqueItems": true,
                  "items": {"type": "string"},
                  "description": "Exact expected Module.Method or Module.Method(parameters) cases; derives registered method filters and verifies every executed case"
                },
                "expected_contexts": {
                  "type": "object",
                  "additionalProperties": {"type": "string", "enum": ["Сервер", "КлиентУправляемоеПриложение"]},
                  "description": "Optional exact case-to-context map; must cover every tests entry"
                },
                "expected_count": {
                  "type": "integer", "minimum": 1, "maximum": 2147483647,
                  "description": "Optional positive actual test count, at most 2147483647; must match the exact tests selection"
                },
                "allow_all_tests": {
                  "type": "boolean",
                  "description": "Explicitly authorize an unfiltered run; otherwise tests or a nonempty modules filter is required"
                },
                "timeout_s": {
                  "type": "integer", "minimum": 1, "maximum": 2147483647, "default": 300,
                  "description": "Positive timeout in seconds, at most 2147483647 (default: 300)"
                },
                "startup_timeout_s": {
                  "type": "integer", "minimum": 1, "maximum": 2147483647, "default": 60,
                  "description": "Seconds after process start to observe YAxUnit startup in its own log. Effective limit is min(startup_timeout_s, timeout_s)."
                },
                "update_database": {
                  "type": "boolean",
                  "description": "Update database before running tests (default: false)"
                },
                "expected_delivery": {
                  "type": "object", "additionalProperties": false,
                  "properties": {
                    "target_binding": {"type": "string", "pattern": "^[a-f0-9]{64}$"},
                    "generation_id": {"type": "string", "minLength": 1, "maxLength": 4096},
                    "source_sha256": {"type": "string", "pattern": "^[a-f0-9]{64}$"},
                    "source_identity": SOURCE_IDENTITY_SCHEMA
                  },
                  "required": ["target_binding", "generation_id"],
                  "oneOf": [{"required":["source_sha256"]},{"required":["source_identity"]}],
                  "description": "Pin this run to the assigned native delivery and complete source receipt. Requires update_database=false. Rechecked before launch and after the process exits."
                },
                "keep_connected": {
                  "type": "boolean",
                  "description": "Keep infobase connected after update (default: true)"
                }
              },
              "required": ["project_name"]
            }
            """; //$NON-NLS-1$

    private final EdtProjectResolver projectResolver;
    private final EdtRuntimeService runtimeService;
    private final ProcessStarter processStarter;
    private final EdtDeliveryStateService deliveryStateService;
    private final ThreadLocal<com.codepilot1c.core.edt.development.SourceReceipt.Control> sourceObservationControl = new ThreadLocal<>();

    public RunYaxunitTestsTool() {
        this(new EdtProjectResolver(), new EdtRuntimeService(), ProcessBuilder::start);
    }

    RunYaxunitTestsTool(EdtProjectResolver projectResolver, EdtRuntimeService runtimeService,
            ProcessStarter processStarter) {
        this(projectResolver, runtimeService, processStarter, new EdtDeliveryStateService());
    }

    RunYaxunitTestsTool(EdtProjectResolver projectResolver, EdtRuntimeService runtimeService,
            ProcessStarter processStarter, EdtDeliveryStateService deliveryStateService) {
        this.projectResolver = projectResolver;
        this.runtimeService = runtimeService;
        this.processStarter = processStarter;
        this.deliveryStateService = deliveryStateService;
    }

    @Override
    public String getDescription() {
        return "Runs YAXUnit tests, parses JUnit XML, and returns a Markdown report."; //$NON-NLS-1$
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA.replace("SOURCE_IDENTITY_SCHEMA", com.codepilot1c.core.edt.development.SourceIdentity.fullSchema());
    }

    @Override
    public boolean requiresConfirmation() {
        return true;
    }

    @Override
    public boolean isDestructive() {
        return true;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return doExecute(params, ToolExecutionContext.unscoped(), null);
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params, ToolExecutionContext context,
            CancellationToken cancellation) {
        if (params.getRaw() == null || !Boolean.TRUE.equals(params.getRaw().get("async"))) {
            return runTests(params, cancellation, null);
        }
        try {
            String id = BackgroundJobRegistry.getInstance().startJob("run_yaxunit_tests", publish -> {
                ToolResult result = runTests(params, cancellation, null, publish).join();
                if (!result.isSuccess()) {
                    throw new IllegalStateException(result.getErrorMessage());
                }
                return result.getContent();
            });
            JsonObject receipt = new JsonObject();
            receipt.addProperty("job_id", id);
            receipt.addProperty("state", "scheduled");
            UpdateInfobaseStatusTool.addPollCall(receipt, id);
            return CompletableFuture.completedFuture(ToolResult.success(pretty(receipt)));
        } catch (RuntimeException unavailable) {
            return CompletableFuture.completedFuture(ToolResult.failure("Could not schedule YAxUnit run"));
        }
    }

    CompletableFuture<ToolResult> runTests(ToolParameters params, CancellationToken cancellation,
            BslSnippetExchange snippet) {
        return runTests(params, cancellation, snippet, progress -> { });
    }

    private CompletableFuture<ToolResult> runTests(ToolParameters params, CancellationToken cancellation,
            BslSnippetExchange snippet, java.util.function.Consumer<Map<String, Object>> publish) {
        String opId = LogSanitizer.newId("yaxunit-run"); //$NON-NLS-1$
        long executionStartedAt = System.nanoTime();
        AtomicReference<YaxunitProcessDiagnostics> finalDiagnostics = new AtomicReference<>();
        return CompletableFuture.supplyAsync(() -> {
            Map<String, Object> parameters = params.getRaw();
            LOG.info("[%s] START run_yaxunit_tests", opId); //$NON-NLS-1$

            File workspaceRoot = getWorkspaceRoot();
            String projectName = asString(parameters == null ? null : parameters.get("project_name")); //$NON-NLS-1$
            String filters = asOptionalString(parameters == null ? null : parameters.get("filters")); //$NON-NLS-1$
            String junitXmlPath = asOptionalString(parameters == null ? null : parameters.get("junit_xml_path")); //$NON-NLS-1$
            boolean updateDatabase = parameters != null && Boolean.TRUE.equals(parameters.get("update_database")); //$NON-NLS-1$
            boolean keepConnected = parameters == null || !Boolean.FALSE.equals(parameters.get("keep_connected")); //$NON-NLS-1$

            File runDir = buildRunDirectory(workspaceRoot, opId);
            File logFile = new File(runDir, "yaxunit.log"); //$NON-NLS-1$
            File processOutputLog = new File(runDir, "process-output.log");
            File junitXmlFile = null;
            YaxunitReservation reservation = null;
            com.codepilot1c.core.edt.infobase.InfobaseWorkflow baseLease = null;
            Process process = null;
            String runtimeProject = null;
            long startTime = System.currentTimeMillis();
            YaxunitProcessDiagnostics processDiagnostics = new YaxunitProcessDiagnostics(
                    runDir, opId, new com.codepilot1c.core.edt.development.StartupTimeline(), publish);
            finalDiagnostics.set(processDiagnostics);
            JsonObject result = null;
            try {
                requireNotCancelled(cancellation);
                int timeoutSeconds = executionTimeoutSeconds(parameters);
                int startupTimeoutSeconds = startupTimeoutSeconds(parameters);
                int effectiveStartupTimeoutSeconds = Math.min(startupTimeoutSeconds, timeoutSeconds);
                var captureControl = com.codepilot1c.core.edt.development.SourceReceipt.Control.forToken(
                        cancellation == null ? CancellationToken.none() : cancellation, "yaxunit-delivery");
                YaxunitRunContract.Selection selection;
                YaxunitRunContract.Delivery expectedDelivery = null;
                try {
                    if ((filters == null || filters.isBlank()) && parameters.get("tests") == null
                            && !Boolean.TRUE.equals(parameters.get("allow_all_tests"))) {
                        throw new IllegalArgumentException("Provide exact tests, module filters, or explicit allow_all_tests=true");
                    }
                    if (parameters.containsKey("tests") && parameters.get("tests") == null) {
                        throw new IllegalArgumentException("tests cannot be null");
                    }
                    selection = YaxunitRunContract.selection(filters, parameters.get("tests"),
                            parameters.get("expected_contexts"), parameters.get("expected_count"));
                    if (parameters.containsKey("expected_delivery")) {
                        expectedDelivery = YaxunitRunContract.delivery(parameters.get("expected_delivery"));
                        captureControl = captureControl.withFormat(expectedDelivery.sourceIdentity().format());
                        if (updateDatabase) throw new IllegalArgumentException("Pinned delivery requires update_database=false");
                    }
                } catch (IllegalArgumentException error) {
                    throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, error.getMessage());
                }
                runtimeProject = projectResolver.resolveTestRuntimeProjectName(projectName, workspaceRoot);
                if (updateDatabase && !projectName.equals(runtimeProject)) {
                    throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                            "Deliver the child project artifacts explicitly and run tests with update_database=false");
                }
                InfobaseReference infobase = projectResolver.resolveInfobase(runtimeProject, workspaceRoot);
                String baseKey = infobase == null || infobase.getConnectionString() == null
                        ? String.valueOf(workspaceRoot) + "/" + runtimeProject : infobase.getConnectionString().asConnectionString();
                String baseIdentity = infobase == null || infobase.getConnectionString() == null ? baseKey
                        : com.codepilot1c.core.edt.development.ClientBindingVerifier.targetHash(baseKey);
                reservation = EdtLaunchProcessRegistry.getInstance().reserveYaxunit(workspaceRoot, baseIdentity, opId);
                baseLease = com.codepilot1c.core.edt.infobase.InfobaseWorkflow.useInfobase(runtimeProject, infobase);
                if (snippet != null) {
                    requireSnippetBase(snippet, runtimeProject, infobase);
                }
                var launchConfig = projectResolver.resolveRuntimeClientConfiguration(projectName, workspaceRoot);
                if (launchConfig == null && !projectName.equals(runtimeProject)) {
                    launchConfig = projectResolver.resolveRuntimeClientConfiguration(runtimeProject, workspaceRoot);
                }
                String versionMask = null;
                if (launchConfig != null && !launchConfig.runtimeInstallationUseAuto()) {
                    versionMask = launchConfig.runtimeVersion();
                    if (versionMask == null || versionMask.isBlank()) {
                        throw new EdtToolException(EdtToolErrorCode.RUNTIME_VERSION_NOT_FOUND,
                                "EDT launch configuration does not define runtime version"); //$NON-NLS-1$
                    }
                }
                junitXmlFile = snippet == null ? resolveJunitXmlFile(runDir, junitXmlPath)
                        : new File(runDir, BslSnippetExchange.JUNIT_NAME);
                ensureParentDirectory(junitXmlFile);
                if (junitXmlFile.exists()) {
                    throw new EdtToolException(EdtToolErrorCode.INVALID_PATH, "JUnit report already exists before launch");
                }

                if (updateDatabase) {
                    requireNotCancelled(cancellation);
                    requireSameTestTarget(projectName, runtimeProject, workspaceRoot, baseKey);
                    LOG.info("[%s] Updating infobase before YAXUnit run", opId); //$NON-NLS-1$
                    boolean updated = runtimeService.updateInfobase(projectName, infobase, keepConnected,
                            new NullProgressMonitor());
                    if (!updated) {
                        throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED,
                                "EDT update returned false for project: " + projectName); //$NON-NLS-1$
                    }
                }

                // Canonical YAxUnit launch: /C "RunUnitTests=<config.json>". The config carries
                // report path/format and the filter OBJECT ({modules:[...]}); the previous
                // ";Filter=<string>" startup parameter was merged into the launch parameters as a
                // plain string and crashed test loading inside ЮТФильтрацияСлужебный
                // ("Значение не является значением объектного типа"). The config file is NOT a
                // VAParams file, so nothing is passed to the Vanessa slot of the command builder.
                File paramsFile = writeParamsFile(runDir, filters, junitXmlFile);
                JsonObject config = com.google.gson.JsonParser.parseString(Files.readString(paramsFile.toPath())).getAsJsonObject();
                if (selection.filter().size() > 0) config.add("filter", selection.filter());
                JsonObject logging = new JsonObject();
                logging.addProperty("enable", true);
                // The platform reopens its debug log for each append. Observe the same
                // messages through the redirected console to avoid sharing violations.
                logging.addProperty("console", true);
                logging.addProperty("level", "debug");
                File debugLog = new File(runDir, "yaxunit-debug.log");
                logging.addProperty("file", debugLog.getAbsolutePath());
                config.add("logging", logging);
                Files.writeString(paramsFile.toPath(), pretty(config), StandardCharsets.UTF_8);
                // applyFeaturePlayerStartupOption=false: the platform builder APPENDS startup options,
                // so leaving the Vanessa "/C StartFeaturePlayer;..." in place produced a command line
                // with two /C parameters. The platform honours only the first, so the client started
                // FeaturePlayer and hung instead of running the tests (empty yaxunit.log, no junit.xml).
                RuntimeExecutionCommandBuilder commandBuilder = runtimeService.buildTestManagerCommand(
                        runtimeProject,
                        null,
                        null,
                        workspaceRoot,
                        false,
                        true,
                        false,
                        logFile,
                        versionMask,
                        null,
                        false);
                commandBuilder.startupOption(buildStartupOption(paramsFile));

                ProcessBuilder processBuilder = commandBuilder.toProcessBuilder();
                List<String> launchCommand = processBuilder.command();
                if (launchCommand.stream().noneMatch(value -> value.equalsIgnoreCase("/TESTMANAGER"))) launchCommand.add("/TESTMANAGER");
                if (launchCommand.stream().noneMatch(value -> value.equalsIgnoreCase("/RunModeManagedApplication"))) launchCommand.add("/RunModeManagedApplication");
                try {
                    YaxunitRunContract.validateCommand(launchCommand, paramsFile);
                } catch (IllegalArgumentException error) {
                    throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, error.getMessage());
                }
                requireSameTestTarget(projectName, runtimeProject, workspaceRoot, baseKey);
                processBuilder.directory(workspaceRoot);
                processBuilder.redirectErrorStream(true);
                processBuilder.redirectOutput(ProcessBuilder.Redirect.appendTo(processOutputLog));

                result = basePayload(opId, "running", projectName, workspaceRoot, runDir, //$NON-NLS-1$
                        paramsFile, junitXmlFile, logFile, processBuilder.command(), infobase);
                result.addProperty("runtime_project_name", runtimeProject);
                result.addProperty("timeout_s", timeoutSeconds); //$NON-NLS-1$
                result.addProperty("startup_timeout_s", startupTimeoutSeconds); //$NON-NLS-1$
                result.addProperty("effective_startup_timeout_s", effectiveStartupTimeoutSeconds); //$NON-NLS-1$
                result.addProperty("process_output_log_path", processOutputLog.getAbsolutePath());
                requireNotCancelled(cancellation);
                if (expectedDelivery != null) {
                    processDiagnostics.phase("checking_delivery");
                    result.add("expected_delivery", new com.google.gson.Gson().toJsonTree(parameters.get("expected_delivery")));
                    Map<String, Object> before = observeDelivery(projectName, captureControl.withPurpose("yaxunit-before"));
                    result.add("delivery_before", new com.google.gson.Gson().toJsonTree(before));
                    List<String> stale = YaxunitRunContract.verifyDelivery(expectedDelivery, before);
                    if (!stale.isEmpty()) {
                        result.addProperty("delivery_verified", false);
                        result.add("verification_errors", new com.google.gson.Gson().toJsonTree(stale));
                        throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                                "Assigned delivery is not current: " + String.join(", ", stale));
                    }
                }
                requireNotCancelled(cancellation);
                if (snippet != null) {
                    requireSameTestTarget(projectName, runtimeProject, workspaceRoot, baseKey);
                    requireSnippetBase(snippet, runtimeProject, projectResolver.resolveInfobase(runtimeProject, workspaceRoot));
                    snippet.writeRequest(runDir.toPath());
                }
                requireNotCancelled(cancellation);
                processDiagnostics.phase("starting_process");
                long startCallBegan = System.nanoTime();
                try {
                    reservation.launching();
                    process = processStarter.start(processBuilder);
                } catch (IOException | RuntimeException failedStart) {
                    reservation.failedToStart();
                    throw failedStart;
                }
                reservation.started(process);
                long startCallNanos = System.nanoTime() - startCallBegan;
                result.addProperty("pid", process.pid()); //$NON-NLS-1$

                boolean finished = false;
                boolean startupConfirmed = false;
                var startupLog = new StartupLogProbe();
                long processStartedAt = System.currentTimeMillis();
                processDiagnostics.started(process, startCallNanos);
                while (!(finished = awaitProcessExit(process, 1, TimeUnit.SECONDS))) {
                    reservation.observe();
                    if (cancellation != null && cancellation.isCancelled()) break;
                    if (!startupConfirmed && startupLog.poll(processOutputLog)) {
                        startupConfirmed = true;
                        processDiagnostics.startupObserved();
                    }
                    long elapsed = System.currentTimeMillis() - processStartedAt;
                    if (startupDeadlineExpired(startupConfirmed, elapsed, timeoutSeconds, effectiveStartupTimeoutSeconds)) {
                        terminateProcessTree(process, processDiagnostics, "startup_deadline");
                        result.addProperty("status", "startup_failed");
                        result.addProperty("message", "YAxUnit execution was not observed in its own log");
                        result.addProperty("startup_confirmed", false);
                        result.addProperty("error_code", EdtToolErrorCode.PROCESS_START_FAILED.name());
                        result.addProperty("duration_ms", System.currentTimeMillis() - startTime);
                        result.addProperty("tail_log", tailLog(logFile, LOG_TAIL_LINES));
                        addEmptyReport(result);
                        result.addProperty("markdown_report", buildMarkdownReport(result));
                        processDiagnostics.attach(result);
                        Files.writeString(new File(runDir, "result.json").toPath(), pretty(result), StandardCharsets.UTF_8);
                        return ToolResult.failure(pretty(result));
                    }
                    if (elapsed >= timeoutSeconds * 1000L) break;
                }
                long durationMs = System.currentTimeMillis() - startTime;
                if (cancellation != null && cancellation.isCancelled()) {
                    terminateProcessTree(process, processDiagnostics, "cancellation");
                    return failure(opId, projectName, runtimeProject, workspaceRoot, runDir, junitXmlFile, logFile,
                            EdtToolErrorCode.PROCESS_CANCELLED, "YAxUnit run was cancelled", startTime, processDiagnostics, result);
                }
                if (!finished) {
                    terminateProcessTree(process, processDiagnostics, "execution_timeout");
                    result.addProperty("status", "timeout"); //$NON-NLS-1$ //$NON-NLS-2$
                    result.addProperty("duration_ms", durationMs); //$NON-NLS-1$
                    result.addProperty("timeout_s", timeoutSeconds); //$NON-NLS-1$
                    result.addProperty("error_code", EdtToolErrorCode.PROCESS_TIMEOUT.name()); //$NON-NLS-1$
                    result.addProperty("message", "YAXUnit run timed out"); //$NON-NLS-1$ //$NON-NLS-2$
                    result.addProperty("tail_log", tailLog(logFile, LOG_TAIL_LINES)); //$NON-NLS-1$
                    addEmptyReport(result);
                    result.addProperty("startup_confirmed", startupConfirmed);
                    result.addProperty("markdown_report", buildMarkdownReport(result)); //$NON-NLS-1$
                    processDiagnostics.attach(result);
                    Files.writeString(new File(runDir, "result.json").toPath(), pretty(result), StandardCharsets.UTF_8);
                    return ToolResult.failure(pretty(result));
                }

                processDiagnostics.phase("reading_reports");
                int exitCode = process.exitValue();
                QaJUnitReport report = parseReport(junitXmlFile);
                addReport(result, report);
                result.addProperty("status", resolveStatus(exitCode, report)); //$NON-NLS-1$
                List<String> verificationErrors = new java.util.ArrayList<>(report == null
                        ? List.of("Fresh JUnit report is missing")
                        : YaxunitRunContract.verifyReport(junitXmlFile, selection, report.tests));
                if (expectedDelivery != null) {
                    Map<String, Object> after = observeDelivery(projectName, captureControl.withPurpose("yaxunit-after"));
                    result.add("delivery_after", new com.google.gson.Gson().toJsonTree(after));
                    List<String> deliveryErrors = YaxunitRunContract.verifyDelivery(expectedDelivery, after);
                    result.addProperty("delivery_verified", deliveryErrors.isEmpty());
                    verificationErrors.addAll(deliveryErrors);
                }
                if (snippet != null && report != null && exitCode == 0 && report.failures + report.errors == 0
                        && report.tests > report.skipped && verificationErrors.isEmpty()) {
                    try {
                        requireSameTestTarget(projectName, runtimeProject, workspaceRoot, baseKey);
                        requireSnippetBase(snippet, runtimeProject,
                                projectResolver.resolveInfobase(runtimeProject, workspaceRoot));
                        JsonObject receipt = snippet.readResult();
                        result.add("snippet_result", receipt);
                        result.addProperty("result", receipt.get("value").getAsString());
                    } catch (IOException | EdtToolException invalid) {
                        verificationErrors.add(invalid.getMessage());
                    }
                }
                JsonArray errors = new JsonArray();
                verificationErrors.forEach(errors::add);
                result.add("verification_errors", errors);
                boolean verified = report != null && exitCode == 0 && report.failures + report.errors == 0
                        && report.tests > report.skipped && verificationErrors.isEmpty();
                result.addProperty("tests_verified", verified);
                result.addProperty("startup_confirmed", startupConfirmed || (report != null && report.tests > 0));
                if (!verified) result.addProperty("status", "failed");
                result.addProperty("exit_code", exitCode); //$NON-NLS-1$
                result.addProperty("duration_ms", durationMs); //$NON-NLS-1$
                result.addProperty("tail_log", tailLog(logFile, LOG_TAIL_LINES)); //$NON-NLS-1$
                if (exitCode != 0) {
                    result.addProperty("error_code", EdtToolErrorCode.PROCESS_START_FAILED.name()); //$NON-NLS-1$
                    result.addProperty("message", "YAXUnit process exited with a non-zero code"); //$NON-NLS-1$ //$NON-NLS-2$
                } else if (report == null) {
                    result.addProperty("error_code", EdtToolErrorCode.INVALID_PATH.name()); //$NON-NLS-1$
                    result.addProperty("message", "JUnit XML report was not produced"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                result.addProperty("markdown_report", buildMarkdownReport(result)); //$NON-NLS-1$
                if (expectedDelivery != null) captureControl.check();
                processDiagnostics.attach(result);
                Files.writeString(new File(runDir, "result.json").toPath(), pretty(result), StandardCharsets.UTF_8);
                if (expectedDelivery != null) captureControl.check();
                return verified ? ToolResult.success(pretty(result), ToolResult.ToolResultType.CODE, result)
                        : ToolResult.failure(pretty(result));
            } catch (EdtToolException e) {
                processDiagnostics.failed(e);
                ToolResult failed = failure(opId, projectName, runtimeProject, workspaceRoot, runDir, junitXmlFile, logFile, e.getCode(),
                        e.getMessage(), startTime, processDiagnostics, result);
                return e instanceof EdtLaunchProcessRegistry.YaxunitReservationException blocked
                        ? withReservation(failed, blocked.reservation()) : failed;
            } catch (IOException e) {
                processDiagnostics.failed(e);
                return failure(opId, projectName, runtimeProject, workspaceRoot, runDir, junitXmlFile, logFile,
                        EdtToolErrorCode.PROCESS_START_FAILED, e.getMessage(), startTime, processDiagnostics, result);
            } catch (InterruptedException e) {
                processDiagnostics.failed(e);
                Thread.currentThread().interrupt();
                if (cancellation != null && cancellation.isCancelled()) {
                    return failure(opId, projectName, runtimeProject, workspaceRoot, runDir, junitXmlFile, logFile,
                            EdtToolErrorCode.PROCESS_CANCELLED, "YAxUnit run was cancelled", startTime, processDiagnostics, result);
                }
                return failure(opId, projectName, runtimeProject, workspaceRoot, runDir, junitXmlFile, logFile,
                        EdtToolErrorCode.PROCESS_TIMEOUT, "YAXUnit wait interrupted", startTime, processDiagnostics, result); //$NON-NLS-1$
            } catch (Exception e) {
                processDiagnostics.failed(e);
                LOG.error("[%s] run_yaxunit_tests failed: %s", opId, e.getMessage(), e); //$NON-NLS-1$
                return failure(opId, projectName, runtimeProject, workspaceRoot, runDir, junitXmlFile, logFile,
                        EdtToolErrorCode.PROCESS_START_FAILED, e.getMessage(), startTime, processDiagnostics, result);
            } finally {
                if (process != null && process.isAlive()) {
                    boolean restoreInterrupt = Thread.interrupted();
                    try {
                        terminateProcessTree(process, processDiagnostics, "final_cleanup");
                    } catch (InterruptedException cleanupInterrupted) {
                        processDiagnostics.failed(cleanupInterrupted);
                        process.descendants().forEach(ProcessHandle::destroyForcibly);
                        process.destroyForcibly();
                        restoreInterrupt = true;
                    } catch (EdtToolException cleanupFailed) {
                        processDiagnostics.failed(cleanupFailed);
                        LOG.error("[%s] Owned process cleanup failed: %s", opId, cleanupFailed.getMessage());
                    } finally {
                        if (restoreInterrupt) Thread.currentThread().interrupt();
                    }
                }
                try {
                    boolean released = reservation == null || reservation.finish();
                    processDiagnostics.finish(process, released);
                } finally {
                    if (baseLease != null) baseLease.close();
                }
            }
        }).thenApply(result -> finalizeResult(retainUnverifiedReservation(opId, result),
                executionStartedAt, finalDiagnostics.get(), snippet));
    }

    private static void requireSnippetBase(BslSnippetExchange snippet, String runtimeProject, InfobaseReference infobase) {
        try {
            new OwnedFileBaseService().requireActiveBase(snippet.ownedBaseId(), runtimeProject, infobase);
        } catch (IOException | IllegalArgumentException invalid) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, invalid.getMessage());
        }
    }

    private ToolResult finalizeResult(ToolResult result, long executionStartedAt,
            YaxunitProcessDiagnostics diagnostics, BslSnippetExchange snippet) {
        boolean requestRemoved = snippet == null || snippet.clearRequest();
        JsonObject body = result.getStructuredData();
        body = body == null ? com.google.gson.JsonParser.parseString(
                result.isSuccess() ? result.getContent() : result.getErrorMessage()).getAsJsonObject() : body.deepCopy();
        if (diagnostics != null) {
            JsonObject snapshot = diagnostics.snapshot();
            snapshot.addProperty("capture_scope", "after_final_cleanup");
            body.add("process_diagnostics", snapshot);
        }
        body.addProperty("duration_ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - executionStartedAt));
        if (snippet != null) {
            body.addProperty("snippet_input_removed", requestRemoved);
            if (!requestRemoved) {
                body.addProperty("status", "failed");
                body.addProperty("message", "Could not remove the snippet input from its run directory");
            }
        }
        body.addProperty("markdown_report", buildMarkdownReport(body));
        try {
            Files.writeString(Path.of(body.get("run_dir").getAsString()).resolve("result.json"),
                    pretty(body), StandardCharsets.UTF_8);
        } catch (IOException persistenceFailure) {
            LOG.warn("Failed to persist the final YAxUnit result", persistenceFailure);
            body.addProperty("final_result_persistence_error", persistenceFailure.getClass().getName());
            return ToolResult.failure(pretty(body), body);
        }
        JsonObject structured = snippet == null && result.getStructuredData() == null ? null : body;
        return result.isSuccess() && requestRemoved ? ToolResult.success(pretty(body), result.getType(), structured)
                : ToolResult.failure(pretty(body), structured);
    }

    private ToolResult retainUnverifiedReservation(String operationId, ToolResult result) {
        JsonObject pending = EdtLaunchProcessRegistry.getInstance().pendingYaxunit(operationId);
        if (pending == null) return result;
        return withReservation(result, pending);
    }

    private ToolResult withReservation(ToolResult result, JsonObject pending) {
        JsonObject body = result.getStructuredData();
        if (body == null) body = com.google.gson.JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        if (pending.get("operation_finished").getAsBoolean()) {
            body.addProperty("requires_state_verification", true);
            if (!body.has("error_code") || !"PROCESS_STOP_FAILED".equals(body.get("error_code").getAsString())) {
                if (body.has("error_code")) body.add("native_error_code", body.get("error_code").deepCopy());
                if (body.has("status")) body.add("native_status", body.get("status").deepCopy());
                body.addProperty("error_code", "PROCESS_STOP_FAILED");
                body.addProperty("status", "error");
                body.addProperty("message", "The owned native process tree has not been confirmed stopped");
            }
        }
        body.add("base_reservation", pending);
        try {
            Files.writeString(Path.of(body.get("run_dir").getAsString()).resolve("result.json"), pretty(body), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException failed) {
            body.addProperty("reservation_result_persistence_error", failed.getClass().getSimpleName());
        }
        return ToolResult.failure(pretty(body), body);
    }

    static boolean startupDeadlineExpired(boolean startupConfirmed, long elapsedMs, int timeoutSeconds) {
        return startupDeadlineExpired(startupConfirmed, elapsedMs, timeoutSeconds, DEFAULT_STARTUP_TIMEOUT_SECONDS);
    }

    static boolean startupDeadlineExpired(boolean startupConfirmed, long elapsedMs, int timeoutSeconds,
            int startupTimeoutSeconds) {
        return !startupConfirmed && elapsedMs >= Math.min(startupTimeoutSeconds, timeoutSeconds) * 1000L;
    }

    protected Map<String, Object> observeDelivery(String project) throws Exception {
        var control = sourceObservationControl.get();
        return deliveryStateService.observeWithSourceCheckpoint(project, java.util.Set.of(), control == null
                ? com.codepilot1c.core.edt.development.SourceReceipt.Control.none("legacy-yaxunit-observation") : control);
    }

    /** Preserve existing observer overrides while confining control to this synchronous observation. */
    private Map<String, Object> observeDelivery(String project,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws Exception {
        var previous = sourceObservationControl.get();
        sourceObservationControl.set(control);
        try {
            control.check();
            Map<String, Object> result = observeDelivery(project);
            control.check();
            return result;
        } finally {
            if (previous == null) sourceObservationControl.remove();
            else sourceObservationControl.set(previous);
        }
    }

    private static boolean awaitProcessExit(Process process, long timeout, TimeUnit unit)
            throws InterruptedException {
        // Native clients block without using a Java processor. Notify the common pool so
        // a low-core host can still admit another request and reject a busy infobase.
        class ProcessWait implements ForkJoinPool.ManagedBlocker {
            private boolean waited;
            private boolean finished;

            @Override
            public boolean block() throws InterruptedException {
                finished = process.waitFor(timeout, unit);
                waited = true;
                return true;
            }

            @Override
            public boolean isReleasable() {
                return waited;
            }
        }
        ProcessWait wait = new ProcessWait();
        ForkJoinPool.managedBlock(wait);
        return wait.finished;
    }

    protected File buildRunDirectory(File workspaceRoot, String opId) {
        File root = workspaceRoot == null
                ? new File(System.getProperty("java.io.tmpdir"), "codepilot1c-yaxunit/" + opId) //$NON-NLS-1$ //$NON-NLS-2$
                : new File(workspaceRoot, ".codepilot/runs/yaxunit/" + opId); //$NON-NLS-1$
        if (!YaxunitRunContract.isAscii(root.toPath())) {
            root = new File(System.getProperty("java.io.tmpdir"), "codepilot1c-yaxunit/" + opId);
        }
        if (!root.exists()) {
            root.mkdirs();
        }
        return root;
    }

    protected File getWorkspaceRoot() {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace() == null ? null : ResourcesPlugin.getWorkspace().getRoot();
        return root == null || root.getLocation() == null ? null : root.getLocation().toFile();
    }

    private void requireSameTestTarget(String projectName, String runtimeProject, File workspaceRoot, String baseKey) {
        InfobaseReference current = projectResolver.resolveInfobase(runtimeProject, workspaceRoot);
        String currentKey = current == null || current.getConnectionString() == null
                ? String.valueOf(workspaceRoot) + "/" + runtimeProject : current.getConnectionString().asConnectionString();
        if (!runtimeProject.equals(projectResolver.resolveTestRuntimeProjectName(projectName, workspaceRoot))
                || !baseKey.equals(currentKey)) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                    "The native parent or test infobase changed while the test run was being prepared");
        }
    }

    private static void requireNotCancelled(CancellationToken cancellation) {
        if (cancellation != null && cancellation.isCancelled()) {
            throw new EdtToolException(EdtToolErrorCode.PROCESS_CANCELLED, "YAxUnit run was cancelled");
        }
    }

    private ToolResult failure(String opId, String projectName, String runtimeProject, File workspaceRoot, File runDir, File junitXmlFile,
            File logFile, EdtToolErrorCode code, String message, long startTime, YaxunitProcessDiagnostics diagnostics,
            JsonObject observed) {
        JsonObject result = errorPayload(opId, projectName, workspaceRoot, runDir, junitXmlFile, logFile, code,
                message);
        if (observed != null) {
            for (String field : List.of("expected_delivery", "delivery_before", "delivery_after",
                    "delivery_verified", "verification_errors")) {
                if (observed.has(field)) result.add(field, observed.get(field).deepCopy());
            }
        }
        if (code == EdtToolErrorCode.PROCESS_CANCELLED) result.addProperty("status", "cancelled");
        if (code == EdtToolErrorCode.PROCESS_STOP_FAILED) result.addProperty("requires_state_verification", true);
        if (runtimeProject != null) result.addProperty("runtime_project_name", runtimeProject);
        result.addProperty("process_output_log_path", new File(runDir, "process-output.log").getAbsolutePath());
        result.addProperty("duration_ms", System.currentTimeMillis() - startTime); //$NON-NLS-1$
        result.addProperty("tail_log", tailLog(logFile, LOG_TAIL_LINES)); //$NON-NLS-1$
        addEmptyReport(result);
        diagnostics.attach(result);
        result.addProperty("markdown_report", buildMarkdownReport(result)); //$NON-NLS-1$
        try {
            Files.writeString(new File(runDir, "result.json").toPath(), pretty(result), StandardCharsets.UTF_8);
        } catch (IOException persistenceFailure) {
            LOG.warn("Failed to persist the YAxUnit error result", persistenceFailure);
        }
        return ToolResult.failure(pretty(result), result);
    }

    /**
     * Writes a canonical YAxUnit configuration file (the payload of
     * {@code /C "RunUnitTests=<path>"}). Keys follow the documented YAxUnit config format:
     * {@code filter} is an object with {@code modules} array (a raw comma-separated string
     * crashes ЮТФильтрацияСлужебный), report is described by {@code reportFormat}/{@code reportPath}.
     */
    private static File writeParamsFile(File runDir, String filters, File junitXmlFile)
            throws IOException {
        JsonObject config = new JsonObject();
        if (filters != null && !filters.isBlank()) {
            config.add("filter", buildFilterObject(filters)); //$NON-NLS-1$
        }
        config.addProperty("reportFormat", "jUnit"); //$NON-NLS-1$ //$NON-NLS-2$
        config.addProperty("reportPath", junitXmlFile.getAbsolutePath()); //$NON-NLS-1$
        config.addProperty("closeAfterTests", true); //$NON-NLS-1$
        config.addProperty("showReport", false); //$NON-NLS-1$
        File paramsFile = new File(runDir, "yaxunit-config.json"); //$NON-NLS-1$
        Files.writeString(paramsFile.toPath(), pretty(config), StandardCharsets.UTF_8);
        return paramsFile;
    }

    /**
     * Builds the YAxUnit {@code filter} object from a comma-separated list of test module names.
     */
    static JsonObject buildFilterObject(String filters) {
        JsonArray modules = new JsonArray();
        for (String part : filters.split(",")) { //$NON-NLS-1$
            String name = part.trim();
            if (!name.isEmpty()) {
                modules.add(name);
            }
        }
        JsonObject filter = new JsonObject();
        filter.add("modules", modules); //$NON-NLS-1$
        return filter;
    }

    static String buildStartupOption(File configFile) {
        return "RunUnitTests=" + configFile.getAbsolutePath(); //$NON-NLS-1$
    }

    private static File resolveJunitXmlFile(File runDir, String requestedPath) {
        if (runDir == null) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT, "run directory is unavailable"); //$NON-NLS-1$
        }
        if (requestedPath == null || requestedPath.isBlank()) {
            return new File(runDir, "junit.xml"); //$NON-NLS-1$
        }
        Path raw = Path.of(requestedPath);
        if (raw.isAbsolute()) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                    "junit_xml_path must be relative to the YAXUnit run directory"); //$NON-NLS-1$
        }
        Path runPath = runDir.toPath().toAbsolutePath().normalize();
        Path resolved = runPath.resolve(raw).normalize();
        if (!resolved.startsWith(runPath)) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                    "junit_xml_path must stay within the YAXUnit run directory"); //$NON-NLS-1$
        }
        if (BslSnippetExchange.JUNIT_NAME.equalsIgnoreCase(resolved.getFileName().toString())) {
            throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                    "The diagnostic snippet report name is reserved"); //$NON-NLS-1$
        }
        return resolved.toFile();
    }

    private static void ensureParentDirectory(File file) throws IOException {
        File parent = file == null ? null : file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory: " + parent.getAbsolutePath()); //$NON-NLS-1$
        }
    }

    private static QaJUnitReport parseReport(File junitXmlFile) {
        if (junitXmlFile == null || !junitXmlFile.isFile()) {
            return null;
        }
        try {
            return QaJUnitReport.parseDirectory(junitXmlFile.getParentFile(), MAX_FAILURE_DETAILS);
        } catch (IOException e) {
            LOG.warn("Failed to parse YAXUnit JUnit XML: %s", e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    private static String resolveStatus(int exitCode, QaJUnitReport report) {
        if (exitCode != 0 || report == null || report.failures + report.errors > 0) {
            return "failed"; //$NON-NLS-1$
        }
        return "completed"; //$NON-NLS-1$
    }

    private static void addReport(JsonObject result, QaJUnitReport report) {
        if (report == null) {
            addEmptyReport(result);
            return;
        }
        int failed = report.failures + report.errors;
        result.addProperty("tests_total", report.tests); //$NON-NLS-1$
        result.addProperty("tests_passed", Math.max(0, report.tests - failed - report.skipped)); //$NON-NLS-1$
        result.addProperty("tests_failed", failed); //$NON-NLS-1$
        result.addProperty("tests_skipped", report.skipped); //$NON-NLS-1$
        JsonArray violations = new JsonArray();
        if (report.failureDetails != null) {
            for (QaJUnitReport.FailureDetail detail : report.failureDetails) {
                JsonObject item = new JsonObject();
                item.addProperty("test", joinTestName(detail.className, detail.name)); //$NON-NLS-1$
                item.addProperty("type", safe(detail.type)); //$NON-NLS-1$
                item.addProperty("message", safe(detail.message)); //$NON-NLS-1$
                item.addProperty("file", safe(detail.file)); //$NON-NLS-1$
                item.addProperty("details", safe(detail.details)); //$NON-NLS-1$
                violations.add(item);
            }
        }
        result.add("violations", violations); //$NON-NLS-1$
        JsonArray files = new JsonArray();
        for (String file : report.files) {
            files.add(file);
        }
        result.add("junit_files", files); //$NON-NLS-1$
    }

    private static void addEmptyReport(JsonObject result) {
        result.addProperty("tests_total", 0); //$NON-NLS-1$
        result.addProperty("tests_passed", 0); //$NON-NLS-1$
        result.addProperty("tests_failed", 0); //$NON-NLS-1$
        result.addProperty("tests_skipped", 0); //$NON-NLS-1$
        result.add("violations", new JsonArray()); //$NON-NLS-1$
        result.add("junit_files", new JsonArray()); //$NON-NLS-1$
    }

    private static String buildMarkdownReport(JsonObject result) {
        StringBuilder markdown = new StringBuilder();
        markdown.append("# YAXUnit Test Report\n\n"); //$NON-NLS-1$
        markdown.append("- Status: ").append(jsonString(result, "status")).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
        markdown.append("- Project: ").append(jsonString(result, "project_name")).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
        markdown.append("- Duration: ").append(jsonLong(result, "duration_ms") / 1000.0).append(" s\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        markdown.append("- JUnit XML: ").append(jsonString(result, "junit_xml_path")).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        markdown.append("## Summary\n\n"); //$NON-NLS-1$
        markdown.append("| Total | Passed | Failed | Skipped |\n"); //$NON-NLS-1$
        markdown.append("| ---: | ---: | ---: | ---: |\n"); //$NON-NLS-1$
        markdown.append("| ")
                .append(jsonInt(result, "tests_total")).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(jsonInt(result, "tests_passed")).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(jsonInt(result, "tests_failed")).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(jsonInt(result, "tests_skipped")).append(" |\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonArray violations = result.has("violations") && result.get("violations").isJsonArray() //$NON-NLS-1$ //$NON-NLS-2$
                ? result.getAsJsonArray("violations") //$NON-NLS-1$
                : new JsonArray();
        if (!violations.isEmpty()) {
            markdown.append("## Failures\n\n"); //$NON-NLS-1$
            for (int i = 0; i < violations.size(); i++) {
                JsonObject violation = violations.get(i).getAsJsonObject();
                markdown.append("### ").append(jsonString(violation, "test")).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
                markdown.append("- Type: ").append(jsonString(violation, "type")).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
                markdown.append("- Message: ").append(jsonString(violation, "message")).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                String details = jsonString(violation, "details"); //$NON-NLS-1$
                if (!details.isBlank()) {
                    markdown.append("```text\n").append(truncate(details, 800)).append("\n```\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        return markdown.toString();
    }

    private static JsonObject basePayload(String opId, String status, String projectName, File workspaceRoot,
            File runDir, File paramsFile, File junitXmlFile, File logFile, List<String> command,
            InfobaseReference infobase) {
        JsonObject result = new JsonObject();
        result.addProperty("op_id", opId); //$NON-NLS-1$
        result.addProperty("status", status); //$NON-NLS-1$
        result.addProperty("project_name", projectName); //$NON-NLS-1$
        result.addProperty("workspace_root", workspaceRoot == null ? "" : workspaceRoot.getAbsolutePath()); //$NON-NLS-1$ //$NON-NLS-2$
        result.addProperty("run_dir", runDir == null ? "" : runDir.getAbsolutePath()); //$NON-NLS-1$ //$NON-NLS-2$
        result.addProperty("params_path", paramsFile == null ? "" : paramsFile.getAbsolutePath()); //$NON-NLS-1$ //$NON-NLS-2$
        result.addProperty("junit_xml_path", junitXmlFile == null ? "" : junitXmlFile.getAbsolutePath()); //$NON-NLS-1$ //$NON-NLS-2$
        result.addProperty("log_path", logFile == null ? "" : logFile.getAbsolutePath()); //$NON-NLS-1$ //$NON-NLS-2$
        if (infobase != null && infobase.getConnectionString() != null) {
            result.addProperty("infobase_connection", InfobaseAccessParameterMasking
                    .maskConnectionString(infobase.getConnectionString().asConnectionString())); //$NON-NLS-1$
        }
        result.add("command", toCommandJson(command)); //$NON-NLS-1$
        return result;
    }

    private static JsonObject errorPayload(String opId, String projectName, File workspaceRoot, File runDir,
            File junitXmlFile, File logFile, EdtToolErrorCode code, String message) {
        JsonObject result = basePayload(opId, "error", projectName, workspaceRoot, runDir, null, //$NON-NLS-1$
                junitXmlFile, logFile, List.of(), null);
        result.addProperty("error_code", code.name()); //$NON-NLS-1$
        result.addProperty("message", message == null ? "" : message); //$NON-NLS-1$ //$NON-NLS-2$
        return result;
    }

    private static JsonObject toCommandJson(List<String> command) {
        JsonObject obj = new JsonObject();
        if (command == null || command.isEmpty()) {
            return obj;
        }
        obj.addProperty("bin", command.get(0)); //$NON-NLS-1$
        JsonArray args = new JsonArray();
        for (int i = 1; i < command.size(); i++) {
            args.add(isSensitiveArgument(command, i) ? "<redacted>"
                    : InfobaseAccessParameterMasking.mask(command.get(i))); //$NON-NLS-1$
        }
        obj.add("args", args); //$NON-NLS-1$
        return obj;
    }

    private static boolean isSensitiveArgument(List<String> command, int index) {
        if (index <= 0 || index >= command.size()) {
            return false;
        }
        String previous = command.get(index - 1);
        return "/IBConnectionString".equalsIgnoreCase(previous) //$NON-NLS-1$
                || "/P".equalsIgnoreCase(previous); //$NON-NLS-1$
    }

    private static int extractTimeoutSeconds(Map<String, Object> parameters, String parameterName, int defaultValue) {
        Object value = parameters == null ? null : parameters.get(parameterName);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number number) {
            try {
                int timeout = new java.math.BigDecimal(number.toString()).intValueExact();
                if (timeout > 0) return timeout;
            } catch (NumberFormatException | ArithmeticException invalidNumber) {
                // Report the same structured argument error for fractions and overflow.
            }
        }
        throw new EdtToolException(EdtToolErrorCode.INVALID_ARGUMENT,
                parameterName + " must be a positive integer"); //$NON-NLS-1$
    }

    public static int executionTimeoutSeconds(Map<String, Object> parameters) {
        return extractTimeoutSeconds(parameters, "timeout_s", DEFAULT_TIMEOUT_SECONDS); //$NON-NLS-1$
    }

    public static int startupTimeoutSeconds(Map<String, Object> parameters) {
        return extractTimeoutSeconds(parameters, "startup_timeout_s", DEFAULT_STARTUP_TIMEOUT_SECONDS); //$NON-NLS-1$
    }

    private static void terminateProcessTree(Process process) throws InterruptedException {
        terminateProcessTree(process, null, "legacy");
    }

    private static void terminateProcessTree(Process process, YaxunitProcessDiagnostics diagnostics, String trigger)
            throws InterruptedException {
        if (process == null) {
            return;
        }
        List<ProcessHandle> descendants = process.descendants().toList();
        if (diagnostics != null) diagnostics.cleanup(trigger, "soft_stop_requested", process, descendants);
        for (ProcessHandle handle : descendants) {
            handle.destroy();
        }
        process.destroy();
        awaitProcessExit(process, 5, TimeUnit.SECONDS);
        if (diagnostics != null) diagnostics.cleanup(trigger, "soft_wait_finished", process, descendants);
        for (ProcessHandle handle : descendants) {
            if (handle.isAlive()) handle.destroyForcibly();
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
        if (diagnostics != null) diagnostics.cleanup(trigger, "forced_stop_requested", process, descendants);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ((process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive))
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        if (diagnostics != null) diagnostics.cleanup(trigger, "forced_wait_finished", process, descendants);
        if (process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive)) {
            throw new EdtToolException(EdtToolErrorCode.PROCESS_STOP_FAILED,
                    "The owned test process tree did not stop within the cleanup deadline");
        }
    }

    /** Reads the redirected process output without opening the platform's own log. */
    static final class StartupLogProbe {
        private static final String MARKER = "Загрузка тестовых сценариев";
        private static final byte[] UTF8_MARKER = MARKER.getBytes(StandardCharsets.UTF_8);
        private static final byte[] CP1251_MARKER = MARKER.getBytes(WINDOWS_1251);
        private static final int OVERLAP = Math.max(UTF8_MARKER.length, CP1251_MARKER.length) - 1;
        private long position;
        private byte[] overlap = new byte[0];

        boolean poll(File logFile) {
            try (var input = new RandomAccessFile(logFile, "r")) {
                long length = input.length();
                if (length < position) {
                    position = 0;
                    overlap = new byte[0];
                }
                int count = (int) Math.min(LOG_BLOCK_BYTES, length - position);
                if (count == 0) return false;

                byte[] buffer = Arrays.copyOf(overlap, overlap.length + count);
                input.seek(position);
                input.readFully(buffer, overlap.length, count);
                position += count;
                overlap = Arrays.copyOfRange(buffer, Math.max(0, buffer.length - OVERLAP), buffer.length);
                return contains(buffer, UTF8_MARKER) || contains(buffer, CP1251_MARKER);
            } catch (IOException unavailable) {
                // The file can be absent or temporarily locked by the Windows logger.
                return false;
            }
        }

        private static boolean contains(byte[] data, byte[] marker) {
            for (int start = 0; start <= data.length - marker.length; start++) {
                if (data[start] == marker[0]
                        && Arrays.equals(data, start, start + marker.length, marker, 0, marker.length)) {
                    return true;
                }
            }
            return false;
        }
    }

    static String tailLog(File logFile, int maxLines) {
        if (logFile == null || maxLines <= 0) return "";
        try (var input = new RandomAccessFile(logFile, "r")) {
            long length = input.length();
            int count = (int) Math.min(LOG_BLOCK_BYTES, length);
            byte[] buffer = new byte[count];
            input.seek(length - count);
            input.readFully(buffer);
            boolean clipped = length > count;
            int utf8Offset = 0;
            if (clipped) {
                while (utf8Offset < Math.min(3, count) && (buffer[utf8Offset] & 0xc0) == 0x80) {
                    utf8Offset++;
                }
            }
            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder().decode(
                        ByteBuffer.wrap(buffer, utf8Offset, count - utf8Offset)).toString();
            } catch (CharacterCodingException legacyEncoding) {
                text = new String(buffer, WINDOWS_1251);
            }
            List<String> lines = text.lines().toList();
            int first = Math.max(0, lines.size() - maxLines);
            String tail = String.join("\n", lines.subList(first, lines.size()));
            return clipped && first == 0 && !tail.isEmpty() ? "…" + tail : tail;
        } catch (IOException unavailable) {
            return ""; //$NON-NLS-1$
        }
    }

    private static String joinTestName(String className, String name) {
        if (className == null || className.isBlank()) {
            return safe(name);
        }
        if (name == null || name.isBlank()) {
            return className;
        }
        return className + "." + name; //$NON-NLS-1$
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return safe(value);
        }
        return value.substring(0, maxChars) + "..."; //$NON-NLS-1$
    }

    private static String jsonString(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                ? object.get(key).getAsString()
                : ""; //$NON-NLS-1$
    }

    private static int jsonInt(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                ? object.get(key).getAsInt()
                : 0;
    }

    private static long jsonLong(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                ? object.get(key).getAsLong()
                : 0L;
    }

    private static String safe(String value) {
        return value == null ? "" : value; //$NON-NLS-1$
    }

    private static String pretty(JsonObject object) {
        return new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(object);
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private static String asOptionalString(Object value) {
        if (value == null) {
            return null;
        }
        String raw = String.valueOf(value).trim();
        return raw.isEmpty() ? null : raw;
    }
}

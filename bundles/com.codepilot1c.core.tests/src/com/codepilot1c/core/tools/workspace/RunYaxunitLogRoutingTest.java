// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.workspace;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder.ThickClientMode;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.runtime.EdtProjectResolver;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.*;

/** Checks the actual ProcessBuilder seam without creating a native client. */
public class RunYaxunitLogRoutingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private File nativeLog;
    private File consoleLog;
    private boolean mergedError;
    private List<String> command;

    private ToolResult execute(boolean failBeforeProcess) throws Exception {
        File workspace = temporary.newFolder("native логи");
        EdtProjectResolver resolver = new EdtProjectResolver() {
            @Override public String resolveTestRuntimeProjectName(String project, File root) { return project; }
            @Override public InfobaseReference resolveInfobase(String project, File root) { return null; }
        };
        EdtRuntimeService runtime = new EdtRuntimeService() {
            @Override public RuntimeExecutionCommandBuilder buildTestManagerCommand(String project, File epf,
                    File va, File root, boolean show, boolean quiet, boolean clear, File log, String version,
                    AccessSettings access, boolean feature) {
                nativeLog = log;
                RuntimeExecutionCommandBuilder builder = new RuntimeExecutionCommandBuilder(
                    new File(root, "synthetic-1cv8.exe"), ThickClientMode.ENTERPRISE);
                builder.logTo(log, true);
                return builder;
            }
        };
        RunYaxunitTestsTool tool = new RunYaxunitTestsTool(resolver, runtime, builder -> {
            consoleLog = builder.redirectOutput().file();
            mergedError = builder.redirectErrorStream();
            command = List.copyOf(builder.command());
            if (failBeforeProcess) throw new IOException("Synthetic start failure without a process");
            String startup = command.get(command.indexOf("/C") + 1);
            File params = new File(startup.substring("RunUnitTests=".length()));
            JsonObject config = JsonParser.parseString(Files.readString(params.toPath())).getAsJsonObject();
            JsonObject logging = config.getAsJsonObject("logging");
            assertTrue("YAxUnit writes its startup marker to the console", logging.get("console").getAsBoolean());
            File debugLog = new File(logging.get("file").getAsString());
            assertEquals("yaxunit-debug.log", debugLog.getName());
            assertNotEquals(debugLog, consoleLog);
            Files.writeString(consoleLog.toPath(), "Загрузка тестовых сценариев", StandardCharsets.UTF_8);
            Files.writeString(new File(config.get("reportPath").getAsString()).toPath(),
                "<testsuite tests='1' failures='0' errors='0' skipped='0'>"
                + "<testcase classname='Tests.One' name='One' context='Сервер'/></testsuite>", StandardCharsets.UTF_8);
            return new Process() {
                public OutputStream getOutputStream() { throw new AssertionError("Unexpected process stream access"); }
                public InputStream getInputStream() { throw new AssertionError("Unexpected process stream access"); }
                public InputStream getErrorStream() { throw new AssertionError("Unexpected process stream access"); }
                private boolean exited;
                private boolean polled;
                public int waitFor() { exited = true; return 0; }
                public boolean waitFor(long timeout, TimeUnit unit) {
                    exited = polled;
                    polled = true;
                    return exited;
                }
                public int exitValue() { return 0; }
                public long pid() { return 321; }
                public ProcessHandle toHandle() { throw new UnsupportedOperationException("Synthetic process identity"); }
                public java.util.stream.Stream<ProcessHandle> descendants() { return java.util.stream.Stream.empty(); }
                public boolean isAlive() { return !exited; }
                public void destroy() { throw new AssertionError("Unit test attempted process cleanup"); }
            };
        }) {
            @Override protected File getWorkspaceRoot() { return workspace; }
        };
        return tool.doExecute(new ToolParameters(Map.of("project_name", "Synthetic", "tests", List.of("Tests.One"),
            "expected_contexts", Map.of("Tests.One", "Сервер"))), ToolExecutionContext.unscoped(),
            com.codepilot1c.runtime.agent.CancellationToken.none()).get(10, TimeUnit.SECONDS);
    }

    private void verifyRouting(JsonObject result) {
        assertTrue("Native /Out remains configured", command.stream().anyMatch(value -> value.equalsIgnoreCase("/Out")));
        assertEquals(nativeLog.getAbsolutePath(), result.get("log_path").getAsString());
        assertEquals("yaxunit.log", nativeLog.getName());
        assertNotEquals("Merged stdout/stderr must use a different file from native /Out", nativeLog, consoleLog);
        assertEquals("process-output.log", consoleLog.getName());
        assertEquals(consoleLog.getAbsolutePath(), result.get("process_output_log_path").getAsString());
        assertTrue(mergedError);
    }

    @Test public void successfulToolKeepsNativeLogAndSeparatesRedirectedOutput() throws Exception {
        ToolResult result = execute(false);
        assertTrue(result.getErrorMessage(), result.isSuccess());
        JsonObject body = result.getStructuredData();
        assertEquals(1, body.get("tests_total").getAsInt());
        assertTrue(body.getAsJsonObject("process_diagnostics").get("startup_observed").getAsBoolean());
        verifyRouting(body);
    }

    @Test public void failedStartKeepsBothLogPathsForDiagnostics() throws Exception {
        ToolResult result = execute(true);
        assertFalse(result.isSuccess());
        JsonObject body = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("PROCESS_START_FAILED", body.get("error_code").getAsString());
        verifyRouting(body);
    }

    @Test public void startupMarkerSurvivesThePollBoundaryInBothPlatformEncodings() throws Exception {
        for (var charset : List.of(StandardCharsets.UTF_8, Charset.forName("windows-1251"))) {
            File log = temporary.newFile();
            byte[] marker = "Загрузка тестовых сценариев".getBytes(charset);
            byte[] data = new byte[RunYaxunitTestsTool.LOG_BLOCK_BYTES + marker.length - 1];
            java.util.Arrays.fill(data, (byte) 'x');
            System.arraycopy(marker, 0, data, RunYaxunitTestsTool.LOG_BLOCK_BYTES - 1, marker.length);
            Files.write(log.toPath(), data);
            var probe = new RunYaxunitTestsTool.StartupLogProbe();
            assertFalse(probe.poll(log));
            assertTrue(probe.poll(log));
            Files.write(log.toPath(), marker, StandardOpenOption.TRUNCATE_EXISTING);
            assertTrue(probe.poll(log));
        }
    }

    @Test public void logTailKeepsTheLastLinesAndSupportsWindows1251() throws Exception {
        File log = temporary.newFile();
        Files.writeString(log.toPath(), "Ж".repeat(RunYaxunitTestsTool.LOG_BLOCK_BYTES) + "\r\nСтарт\r\nФиниш\r\n",
                Charset.forName("windows-1251"));
        assertEquals("Старт\nФиниш", RunYaxunitTestsTool.tailLog(log, 2));
        Files.writeString(log.toPath(), "Ж".repeat(RunYaxunitTestsTool.LOG_BLOCK_BYTES));
        String tail = RunYaxunitTestsTool.tailLog(log, 2);
        assertTrue(tail.startsWith("…Ж"));
        assertEquals(1 + RunYaxunitTestsTool.LOG_BLOCK_BYTES / 2, tail.length());
    }
}

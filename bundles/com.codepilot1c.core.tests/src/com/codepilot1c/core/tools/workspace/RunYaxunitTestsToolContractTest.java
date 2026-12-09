package com.codepilot1c.core.tools.workspace;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder.ThickClientMode;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.runtime.*;
import com.codepilot1c.core.tools.*;
import com.google.gson.*;

/** The real MCP tool must reject a plausible but wrong or empty successful process result. */
public class RunYaxunitTestsToolContractTest {
    /** Start an owned console process through the real tool, without starting 1C. */
    public static com.codepilot1c.core.tools.ITool ownedProcessTool(Path workspace, Path marker,
            java.util.concurrent.atomic.AtomicReference<Process> process) {
        EdtProjectResolver resolver = new EdtProjectResolver() {
            @Override public String resolveTestRuntimeProjectName(String project, File root) { return project; }
            @Override public InfobaseReference resolveInfobase(String project, File root) { return null; }
        };
        EdtRuntimeService runtime = new EdtRuntimeService() {
            @Override public RuntimeExecutionCommandBuilder buildTestManagerCommand(String project, File epf,
                    File va, File root, boolean show, boolean quiet, boolean clear, File log, String version,
                    AccessSettings access, boolean feature) {
                return new RuntimeExecutionCommandBuilder(new File(root, "synthetic-1cv8.exe"), ThickClientMode.ENTERPRISE);
            }
        };
        return new RunYaxunitTestsTool(resolver, runtime, builder -> {
            Files.writeString(builder.redirectOutput().file().toPath(),
                    "Загрузка тестовых сценариев", StandardCharsets.UTF_8);
            Path classes;
            try {
                classes = Path.of(RunYaxunitTestsToolContractTest.class.getProtectionDomain()
                        .getCodeSource().getLocation().toURI());
            } catch (java.net.URISyntaxException invalidLocation) {
                throw new IOException(invalidLocation);
            }
            String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
            Process child = new ProcessBuilder(java, "-cp", classes.toString(), OwnedProcess.class.getName(),
                    marker.toString()).redirectErrorStream(true)
                    .redirectOutput(marker.resolveSibling(marker.getFileName() + ".log").toFile()).start();
            process.set(child);
            return child;
        }) {
            @Override public String getName() { return "run_yaxunit_tests"; }
            @Override public boolean isMutating() { return true; }
            @Override protected File getWorkspaceRoot() { return workspace.toFile(); }
        };
    }

    public static class OwnedProcess {
        public static void main(String[] arguments) throws Exception {
            Path marker = Path.of(arguments[0]);
            if (arguments.length > 1) {
                Files.writeString(marker, Long.toString(ProcessHandle.current().pid()));
                Thread.sleep(30_000);
                return;
            }
            String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
            Process descendant = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                    OwnedProcess.class.getName(), marker + ".descendant", "child").start();
            Files.writeString(marker, ProcessHandle.current().pid() + "\n" + descendant.pid());
            try {
                Thread.sleep(30_000);
            } finally {
                descendant.destroyForcibly();
                descendant.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test public void cancelledInvocationCannotStartAProcess() throws Exception {
        Path marker = temporary.getRoot().toPath().resolve("must-not-start");
        java.util.concurrent.atomic.AtomicReference<Process> process = new java.util.concurrent.atomic.AtomicReference<>();
        com.codepilot1c.runtime.agent.CancellationSource token = new com.codepilot1c.runtime.agent.CancellationSource();
        token.cancel();
        ToolResult result = ownedProcessTool(temporary.getRoot().toPath(), marker, process)
                .execute(Map.of("project_name", "Synthetic", "tests", List.of("Tests.Example")),
                        ToolExecutionContext.unscoped(), token).get(5, TimeUnit.SECONDS);
        assertFalse(result.isSuccess());
        assertNull(process.get());
        assertFalse(Files.exists(marker));
        JsonObject json = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("cancelled", json.get("status").getAsString());
        assertEquals("PROCESS_CANCELLED", json.get("error_code").getAsString());
    }

    @Test public void normalYaxunitRunCannotSelectTheSnippetReportName() throws Exception {
        ToolResult result = run("", 0, Map.of(
                "project_name", "Synthetic", "tests", List.of("Tests.Example"),
                "junit_xml_path", "suite/" + BslSnippetExchange.JUNIT_NAME));
        assertFalse(started);
        assertFalse(result.isSuccess());
        JsonObject body = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("INVALID_ARGUMENT", body.get("error_code").getAsString());
        assertEquals("The diagnostic snippet report name is reserved", body.get("message").getAsString());
    }

    private static InfobaseReference infobase(String connection) {
        var value = proxy(com._1c.g5.v8.dt.platform.services.model.IConnectionString.class,
                Map.of("asConnectionString", connection));
        return proxy(InfobaseReference.class, Map.of("getConnectionString", value));
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        Object proxy = java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (instance, method, arguments) -> {
                    if (method.getName().equals("equals")) return instance == arguments[0];
                    if (method.getName().equals("hashCode")) return System.identityHashCode(instance);
                    if (method.getName().equals("toString")) return type.getSimpleName();
                    return values.get(method.getName());
                });
        return type.cast(proxy);
    }

    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private File workspace;
    private boolean started;
    private JsonObject capturedConfig;
    private CountDownLatch startedSignal;
    private CountDownLatch releaseSignal;
    private String previousFactory;
    private int suiteFailures;
    private boolean forceTimeout;
    private int finishAfterWaits;
    private boolean suppressConsoleStartupMarker;
    private boolean legacyStartupEncoding;
    private boolean interruptWait;
    private boolean unkillableChild;
    private com.codepilot1c.runtime.agent.CancellationSource cancellation;
    private InfobaseReference infobase;
    private boolean changeBinding;
    private boolean cancelAfterObservation;
    private long postDeliveryDelayMillis;
    private long cleanupDelayMillis;
    private boolean failAfterObservation;
    private com.codepilot1c.core.edt.runtime.EdtDeliveryStateService deliveryStateService;
    private boolean updateCalled;
    private InfobaseReference updatedInfobase;
    private Map<String, Object> deliveryBefore = deliverySnapshot();
    private Map<String, Object> deliveryAfter = deliverySnapshot();
    @Before public void setup() throws Exception {
        workspace=temporary.newFolder("workspace");
        previousFactory=System.getProperty("javax.xml.parsers.DocumentBuilderFactory");
        System.setProperty("javax.xml.parsers.DocumentBuilderFactory","com.sun.org.apache.xerces.internal.jaxp.DocumentBuilderFactoryImpl");
    }
    @After public void restoreFactory() {
        if(previousFactory==null) System.clearProperty("javax.xml.parsers.DocumentBuilderFactory");
        else System.setProperty("javax.xml.parsers.DocumentBuilderFactory",previousFactory);
    }
    private ToolResult run(String body, int actualCount, Map<String,Object> arguments) throws Exception {
        EdtProjectResolver resolver=new EdtProjectResolver() {
            private int bindingReads;
            @Override public String resolveTestRuntimeProjectName(String project,File root) {return project;}
            @Override public InfobaseReference resolveInfobase(String project,File root) {
                if (changeBinding && bindingReads++ > 0) {
                    return infobase("File=changed;");
                }
                return infobase;
            }
        };
        EdtRuntimeService runtime=new EdtRuntimeService() {
            @Override public boolean updateInfobase(String project, InfobaseReference target, boolean keep,
                    org.eclipse.core.runtime.IProgressMonitor monitor) {
                updateCalled = true;
                updatedInfobase = target;
                return true;
            }
            public RuntimeExecutionCommandBuilder buildTestManagerCommand(String project,File epf,File va,
                    File root,boolean show,boolean quiet,boolean clear,File log,String version,
                    AccessSettings access,boolean feature) {
                return new RuntimeExecutionCommandBuilder(new File(root,"1cv8.exe"),ThickClientMode.ENTERPRISE);
            }
        };
        RunYaxunitTestsTool tool=new RunYaxunitTestsTool(resolver,runtime,builder->{
            started=true;
            List<String> command=builder.command();
            String startup=command.get(command.indexOf("/C")+1);
            File config=new File(startup.substring("RunUnitTests=".length()));
            JsonObject json=JsonParser.parseString(Files.readString(config.toPath())).getAsJsonObject();
            capturedConfig=json;
            Files.writeString(new File(json.get("reportPath").getAsString()).toPath(),
                    "<testsuite tests='"+actualCount+"' failures='"+suiteFailures+"' errors='0' skipped='0'>"+body+"</testsuite>",StandardCharsets.UTF_8);
            if (interruptWait) {
                return new FinishedProcess() {
                    private boolean stopped;
                    @Override public boolean waitFor(long value, TimeUnit unit) throws InterruptedException {
                        if (stopped) return true;
                        cancellation.cancel();
                        throw new InterruptedException("Synthetic cancellation interruption");
                    }
                    @Override public boolean isAlive() { return cleanupDelayMillis > 0 && !stopped; }
                    @Override public void destroy() {
                        try { Thread.sleep(cleanupDelayMillis); }
                        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                        stopped = true;
                    }
                };
            }
            if (unkillableChild) {
                cancellation.cancel();
                ProcessHandle child = (ProcessHandle) java.lang.reflect.Proxy.newProxyInstance(
                        ProcessHandle.class.getClassLoader(), new Class<?>[] {ProcessHandle.class},
                        (proxy, method, values) -> switch (method.getName()) {
                            case "isAlive" -> true;
                            case "destroy", "destroyForcibly" -> false;
                            default -> throw new UnsupportedOperationException(method.getName());
                        });
                return new FinishedProcess() {
                    @Override public boolean waitFor(long value, TimeUnit unit) { return false; }
                    @Override public boolean isAlive() { return false; }
                    @Override public java.util.stream.Stream<ProcessHandle> descendants() {
                        return java.util.stream.Stream.of(child);
                    }
                };
            }
            if (forceTimeout) {
                Path markerLog = suppressConsoleStartupMarker
                        ? Path.of(json.getAsJsonObject("logging").get("file").getAsString())
                        : builder.redirectOutput().file().toPath();
                Files.writeString(markerLog, "Загрузка тестовых сценариев", legacyStartupEncoding
                        ? java.nio.charset.Charset.forName("windows-1251") : StandardCharsets.UTF_8);
                return new FinishedProcess() {
                    private boolean stopped;
                    private int waits;
                    @Override public boolean waitFor(long value,TimeUnit unit) throws InterruptedException {
                        if (!stopped) Thread.sleep(20);
                        if (finishAfterWaits > 0 && ++waits >= finishAfterWaits) stopped = true;
                        return stopped;
                    }
                    @Override public boolean isAlive() { return !stopped; }
                    @Override public void destroy() { stopped = true; }
                    @Override public java.util.stream.Stream<ProcessHandle> descendants() {
                        return java.util.stream.Stream.empty();
                    }
                };
            }
            if (startedSignal != null) {
                startedSignal.countDown();
                return new FinishedProcess() {
                    @Override public boolean waitFor(long value,TimeUnit unit) throws InterruptedException {
                        return releaseSignal.await(value,unit);
                    }
                    @Override public boolean isAlive() {return releaseSignal.getCount()>0;}
                };
            }
            return new FinishedProcess();
        }, deliveryStateService == null ? new com.codepilot1c.core.edt.runtime.EdtDeliveryStateService() : deliveryStateService) {
            @Override protected File getWorkspaceRoot() {return workspace;}
            private int deliveryReads;
            protected Map<String, Object> observeDelivery(String project) throws Exception {
                if (RunYaxunitTestsToolContractTest.this.deliveryStateService != null) return super.observeDelivery(project);
                if (deliveryReads > 0) {
                    if (postDeliveryDelayMillis > 0) Thread.sleep(postDeliveryDelayMillis);
                    if (failAfterObservation) {
                        throw new EdtToolException(EdtToolErrorCode.UPDATE_FAILED, "Synthetic post-delivery observation failure");
                    }
                }
                if (started && cancelAfterObservation) cancellation.cancel();
                return deliveryReads++ == 0 ? deliveryBefore : deliveryAfter;
            }
        };
        Map<String,Object> parameters=new LinkedHashMap<>(arguments);parameters.put("project_name","TestProject");
        return tool.doExecute(new ToolParameters(parameters), ToolExecutionContext.unscoped(), cancellation)
                .get(10,TimeUnit.SECONDS);
    }

    @Test public void interruptedCancellationKeepsItsCancellationResult() throws Exception {
        cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        interruptWait = true;
        ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One")));
        assertFalse(result.isSuccess());
        JsonObject body = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("PROCESS_CANCELLED", body.get("error_code").getAsString());
        assertEquals("cancelled", body.get("status").getAsString());
    }

    @Test public void cleanupStopsAnOwnedDescendantAfterItsParentHasExited() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean childAlive = new java.util.concurrent.atomic.AtomicBoolean(true);
        ProcessHandle child = (ProcessHandle) java.lang.reflect.Proxy.newProxyInstance(
                ProcessHandle.class.getClassLoader(), new Class<?>[] {ProcessHandle.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isAlive" -> childAlive.get();
                    case "destroy" -> false;
                    case "destroyForcibly" -> { childAlive.set(false); yield true; }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        Process parent = new FinishedProcess() {
            @Override public boolean isAlive() { return false; }
            @Override public java.util.stream.Stream<ProcessHandle> descendants() {
                return java.util.stream.Stream.of(child);
            }
        };
        var stop = RunYaxunitTestsTool.class.getDeclaredMethod("terminateProcessTree", Process.class);
        stop.setAccessible(true);
        stop.invoke(null, parent);
        assertFalse("A stopped parent must not hide a still-running owned descendant", childAlive.get());
    }

    @Test public void unconfirmedDescendantStopReturnsAndPersistsStructuredFailure() throws Exception {
        cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        unkillableChild = true;
        ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One")));
        assertFalse(result.isSuccess());
        JsonObject body = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("PROCESS_STOP_FAILED", body.get("error_code").getAsString());
        assertEquals("error", body.get("status").getAsString());
        Path saved = Path.of(body.get("run_dir").getAsString(), "result.json");
        assertEquals(body, JsonParser.parseString(Files.readString(saved)));
    }
    @Test public void exactSelectionIsVerifiedByActualTool() throws Exception {
        ToolResult result=run("<testcase classname='Tests.One' name='One' context='Сервер'/>",1,
                Map.of("tests",List.of("Tests.One"),"expected_contexts",Map.of("Tests.One","Сервер")));
        assertTrue(result.getErrorMessage(),result.isSuccess());
        assertTrue(started);
        assertEquals("Tests.One",capturedConfig.getAsJsonObject("filter").getAsJsonArray("tests").get(0).getAsString());
    }

    private static Map<String, Object> expectedDelivery() {
        return Map.of("target_binding", "b".repeat(64), "generation_id", "generation-one",
                "source_sha256", "a".repeat(64));
    }

    private static Map<String, Object> deliverySnapshot() {
        return new LinkedHashMap<>(Map.of("target_binding", "b".repeat(64), "generation_id", "generation-one",
                "configuration_synchronized", true, "snapshot_stable", true, "source_snapshot_stable", true,
                "source_receipt", Map.of("complete", true, "sha256", "a".repeat(64), "atomic", false)));
    }

    private com.codepilot1c.core.edt.runtime.EdtDeliveryStateService checkpointService(
            java.util.concurrent.atomic.AtomicInteger observations) {
        return new com.codepilot1c.core.edt.runtime.EdtDeliveryStateService() {
            @Override public Map<String, Object> observeWithSourceCheckpoint(String project, java.util.Set<Path> excluded,
                    com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws Exception {
                control.check();
                assertEquals("TestProject", project);
                assertTrue(excluded.isEmpty());
                int observation = observations.getAndIncrement();
                assertEquals(observation == 1, started);
                assertEquals(observation == 0 ? "yaxunit-before" : "yaxunit-after", control.purpose());
                return deliverySnapshot();
            }

            @Override public Map<String, Object> observeWithSources(String project, java.util.Set<Path> excluded,
                    com.codepilot1c.core.edt.development.SourceReceipt.Control control) {
                throw new AssertionError("Pinned tests must use the single-content checkpoint route");
            }
        };
    }

    @Test public void pinnedRunUsesTheSingleContentServiceBeforeAndAfterTheTestProcess() throws Exception {
        var observations = new java.util.concurrent.atomic.AtomicInteger();
        deliveryStateService = checkpointService(observations);
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertTrue(result.isSuccess());
        assertEquals(2, observations.get());
    }

    @Test public void sourceVerificationKeepsItsOwnBudgetAfterTheNativeProcessFinishes() throws Exception {
        postDeliveryDelayMillis = 1100;
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery(), "timeout_s", 1));
        assertTrue(result.getErrorMessage(), result.isSuccess());
        assertTrue(result.getStructuredData().get("delivery_verified").getAsBoolean());
    }

    @Test public void unpinnedRunDoesNotStartSourceObservation() throws Exception {
        var observations = new java.util.concurrent.atomic.AtomicInteger();
        deliveryStateService = checkpointService(observations);
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1, Map.of("tests", List.of("Tests.One")));
        assertTrue(result.isSuccess());
        assertEquals(0, observations.get());
    }

    @Test public void currentDeliveryIsRecordedWithTheActualTestResult() throws Exception {
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertTrue(result.getErrorMessage(), result.isSuccess());
        JsonObject report = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertTrue(report.has("delivery_verified"));
        assertTrue(report.get("delivery_verified").getAsBoolean());
        assertTrue(report.has("delivery_before"));
        assertTrue(report.has("delivery_after"));
    }

    @Test public void dirtyDeliveryFailureRetainsObservedStateWithoutStartingClient() throws Exception {
        deliveryBefore.put("configuration_synchronized", false);
        deliveryBefore.put("project_dirty", true);
        deliveryBefore.put("equality", "NOT_EQUAL");
        deliveryBefore.put("native_before", Map.of("projectDirty", true, "equality", "NOT_EQUAL",
                "connected", true, "hasSynchronizationInfo", true, "flowActive", false));
        deliveryBefore.put("native_after", deliveryBefore.get("native_before"));
        ToolResult result = run("", 0,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertFalse(result.isSuccess());
        assertFalse("ProcessStarter must remain uncalled for a dirty native delivery", started);
        JsonObject report = result.getStructuredData();
        assertNotNull("The error ToolResult must retain its structured evidence", report);
        assertEquals("INVALID_ARGUMENT", report.get("error_code").getAsString());
        assertEquals(new Gson().toJsonTree(expectedDelivery()), report.get("expected_delivery"));
        assertEquals(new Gson().toJsonTree(deliveryBefore), report.get("delivery_before"));
        assertFalse(report.has("delivery_after"));
        assertFalse(report.get("delivery_verified").getAsBoolean());
        assertEquals("Unverified delivery state: configuration_synchronized",
                report.getAsJsonArray("verification_errors").get(0).getAsString());
        assertEquals(0, report.get("tests_total").getAsInt());
        assertTrue(report.getAsJsonArray("junit_files").isEmpty());
        JsonObject saved = JsonParser.parseString(Files.readString(
                Path.of(report.get("run_dir").getAsString()).resolve("result.json"))).getAsJsonObject();
        assertEquals("Persisted failure must retain the same observed evidence", report, saved);
    }

    @Test public void staleDeliveryCannotStartTheTestClient() throws Exception {
        for (String key : List.of("generation_id", "target_binding", "configuration_synchronized",
                "snapshot_stable", "source_snapshot_stable", "source_receipt")) {
            deliveryBefore = deliverySnapshot();
            deliveryBefore.put(key, key.equals("source_receipt") ? Map.of("complete", false)
                    : key.endsWith("stable") || key.equals("configuration_synchronized") ? false : "changed");
            started = false;
            ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                    Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
            assertFalse("Stale delivery was accepted for " + key, result.isSuccess());
            assertFalse("Client started for " + key, started);
        }
    }

    @Test public void postTestSourceObservationCancellationCannotAcceptPassingJUnit() throws Exception {
        cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        cancelAfterObservation = true;
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertTrue(started);
        assertFalse(result.isSuccess());
        JsonObject body = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertFalse(body.has("tests_verified") && body.get("tests_verified").getAsBoolean());
    }

    @Test public void durationIncludesPostDeliveryVerificationOnSuccess() throws Exception {
        postDeliveryDelayMillis = 250;
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertTrue(result.isSuccess());
        assertEquals(ToolResult.ToolResultType.CODE, result.getType());
        JsonObject body = assertFinalResult(result, 200);
        assertEquals(body, result.getStructuredData());
        assertTrue(body.get("delivery_verified").getAsBoolean());
    }

    @Test public void durationIncludesPostDeliveryVerificationOnExpectedTestFailure() throws Exception {
        postDeliveryDelayMillis = 250;
        suiteFailures = 1;
        ToolResult result = run("<testcase classname='Tests.One' name='One'><failure message='expected red'/></testcase>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertFalse(result.isSuccess());
        assertNull(result.getStructuredData());
        JsonObject body = assertFinalResult(result, 200);
        assertEquals("failed", body.get("status").getAsString());
        assertEquals(1, body.get("tests_failed").getAsInt());
        assertTrue(body.get("delivery_verified").getAsBoolean());
    }

    @Test public void durationAndPrimaryAreFinalizedAfterPostDeliveryError() throws Exception {
        postDeliveryDelayMillis = 250;
        failAfterObservation = true;
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertFalse(result.isSuccess());
        JsonObject body = assertFinalResult(result, 200);
        assertEquals("UPDATE_FAILED", body.get("error_code").getAsString());
        assertEquals(body, result.getStructuredData());
    }

    @Test public void cancellationDurationIncludesFinalOwnedProcessCleanup() throws Exception {
        cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
        interruptWait = true;
        cleanupDelayMillis = 250;
        ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One")));
        assertFalse(result.isSuccess());
        JsonObject body = assertFinalResult(result, 200);
        assertEquals("PROCESS_CANCELLED", body.get("error_code").getAsString());
        assertFalse(body.getAsJsonObject("process_diagnostics").getAsJsonObject("final_process").get("alive").getAsBoolean());
    }

    private JsonObject assertFinalResult(ToolResult result, long minimumDurationMs) throws Exception {
        JsonObject body = JsonParser.parseString(result.isSuccess() ? result.getContent() : result.getErrorMessage())
                .getAsJsonObject();
        long duration = body.get("duration_ms").getAsLong();
        assertTrue("Full duration omitted verification or cleanup", duration >= minimumDurationMs);
        assertTrue(body.get("markdown_report").getAsString().contains("- Duration: " + duration / 1000.0 + " s\n"));
        assertEquals(body, JsonParser.parseString(Files.readString(Path.of(body.get("run_dir").getAsString(), "result.json"))));
        JsonObject diagnostics = body.getAsJsonObject("process_diagnostics");
        assertTrue(diagnostics.get("terminal").getAsBoolean());
        assertEquals("after_final_cleanup", diagnostics.get("capture_scope").getAsString());
        assertTrue(duration >= diagnostics.getAsJsonObject("timeline").get("elapsed_ms").getAsLong());
        return body;
    }

    @Test public void changedDeliveryCannotAcceptAnOtherwisePassingTest() throws Exception {
        deliveryAfter.put("generation_id", "generation-two");
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery()));
        assertTrue(started);
        assertFalse("A changed deployed generation must invalidate test acceptance", result.isSuccess());
        JsonObject report = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertFalse(report.get("delivery_verified").getAsBoolean());
        assertFalse(report.get("tests_verified").getAsBoolean());
        assertTrue(report.getAsJsonArray("verification_errors").size() > 0);
    }

    @Test public void malformedDeliveryOrImplicitRedeliveryCannotStartTheClient() throws Exception {
        for (Object invalid : List.of("generation-one", Map.of(), Map.of("generation_id", "generation-one"))) {
            ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                    Map.of("tests", List.of("Tests.One"), "expected_delivery", invalid));
            assertFalse("Malformed delivery must be rejected", result.isSuccess());
            assertFalse(started);
        }
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "expected_delivery", expectedDelivery(), "update_database", true));
        assertFalse(result.isSuccess());
        assertFalse(updateCalled);
        assertFalse(started);
    }

    @Test public void connectionPasswordIsMaskedInResponseAndPersistedResult() throws Exception {
        infobase = infobase("File=test;Pwd=synthetic-private;");
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1, Map.of("tests", List.of("Tests.One")));
        assertTrue(result.isSuccess());
        String response = result.getContent();
        assertFalse(response.contains("synthetic-private"));
        JsonObject json = JsonParser.parseString(response).getAsJsonObject();
        assertEquals("<redacted>", json.get("infobase_connection").getAsString());
        assertFalse(Files.readString(Path.of(json.get("run_dir").getAsString(), "result.json"))
                .contains("synthetic-private"));
    }

    @Test public void changedBindingIsRejectedBeforeDatabaseUpdate() throws Exception {
        infobase = infobase("File=initial;");
        changeBinding = true;
        ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One"), "update_database", true));
        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("INVALID_ARGUMENT"));
        assertFalse(updateCalled);
        assertFalse(started);
    }

    @Test public void databaseUpdateReceivesTheAlreadyResolvedInfobase() throws Exception {
        infobase = infobase("File=initial;");
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "update_database", true));
        assertTrue(result.isSuccess());
        assertTrue(updateCalled);
        assertSame(infobase, updatedInfobase);
    }

    @Test public void invalidTimeoutReturnsAStructuredArgumentError() throws Exception {
        for (Object invalid : List.of(0, 1.5, "invalid")) {
            ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One"), "timeout_s", invalid));
            assertFalse(result.isSuccess());
            JsonObject json = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
            assertEquals("INVALID_ARGUMENT", json.get("error_code").getAsString());
            assertFalse(started);
            assertTrue(Files.isRegularFile(Path.of(json.get("run_dir").getAsString(), "result.json")));
        }
    }

    @Test public void unobservedStartupDeadlineIncludesTheExactTimeoutBoundary() {
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(false, 999, 1));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 1000, 1));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 1001, 1));
    }

    @Test public void startupBudgetDefaultsToSixtySecondsInTheRealToolResult() throws Exception {
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One")));
        assertTrue(result.isSuccess());
        JsonObject json = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertEquals(300, json.get("timeout_s").getAsInt());
        assertEquals(60, json.get("startup_timeout_s").getAsInt());
        assertEquals(60, json.get("effective_startup_timeout_s").getAsInt());
    }

    @Test public void startupBudgetCanBeExtendedToThreeHundredSeconds() throws Exception {
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "timeout_s", 1200, "startup_timeout_s", 300));
        assertTrue(result.isSuccess());
        JsonObject json = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertEquals(300, json.get("startup_timeout_s").getAsInt());
        assertEquals(300, json.get("effective_startup_timeout_s").getAsInt());
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(false, 60000, 1200, 300));
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(false, 299999, 1200, 300));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 300000, 1200, 300));
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(true, 300000, 1200, 300));
    }

    @Test public void startupBudgetIsCappedByTheOverallTimeout() throws Exception {
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "timeout_s", 120, "startup_timeout_s", 300));
        assertTrue(result.isSuccess());
        JsonObject json = JsonParser.parseString(result.getContent()).getAsJsonObject();
        assertEquals(300, json.get("startup_timeout_s").getAsInt());
        assertEquals(120, json.get("effective_startup_timeout_s").getAsInt());
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(false, 119999, 120, 300));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 120000, 120, 300));
    }

    @Test public void realWaitLoopUsesTheExplicitStartupBudget() throws Exception {
        forceTimeout = true;
        suppressConsoleStartupMarker = true;
        finishAfterWaits = 75;
        ToolResult result = run("<testcase classname='Tests.One' name='One'/>", 1,
                Map.of("tests", List.of("Tests.One"), "timeout_s", 120, "startup_timeout_s", 1));
        assertFalse(result.isSuccess());
        JsonObject json = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("startup_failed", json.get("status").getAsString());
        assertEquals(1, json.get("effective_startup_timeout_s").getAsInt());
    }

    @Test public void invalidStartupBudgetFailsBeforeUpdatingOrStartingTheProcess() throws Exception {
        for (Object invalid : List.of(0, -1, 1.5, "invalid", 2147483648L, Long.MAX_VALUE, Double.POSITIVE_INFINITY)) {
            ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One"),
                    "startup_timeout_s", invalid, "update_database", true));
            assertFalse(result.isSuccess());
            JsonObject json = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
            assertEquals("INVALID_ARGUMENT", json.get("error_code").getAsString());
            assertTrue(json.get("message").getAsString().contains("startup_timeout_s"));
            assertFalse(started);
            assertFalse(updateCalled);
        }
    }

    @Test public void startupBudgetSchemaPublishesDefaultAndIntegerRange() {
        JsonObject properties = JsonParser.parseString(new RunYaxunitTestsTool().getParameterSchema())
                .getAsJsonObject().getAsJsonObject("properties").getAsJsonObject("startup_timeout_s");
        assertEquals("integer", properties.get("type").getAsString());
        assertEquals(1, properties.get("minimum").getAsInt());
        assertEquals(Integer.MAX_VALUE, properties.get("maximum").getAsInt());
        assertEquals(60, properties.get("default").getAsInt());
    }

    @Test public void startupDeadlineIncludesTheSixtySecondCeiling() {
        assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(false, 59999, 120));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 60000, 120));
        assertTrue(RunYaxunitTestsTool.startupDeadlineExpired(false, 60001, 120));
    }

    @Test public void observedStartupRetainsTheProcessTimeoutPathAtEveryBoundary() {
        for (long elapsed : new long[] {999, 1000, 1001, 59999, 60000, 60001}) {
            assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(true, elapsed, 1));
            assertFalse(RunYaxunitTestsTool.startupDeadlineExpired(true, elapsed, 120));
        }
    }

    @Test public void unobservedStartupProducesTheCompleteFailureReport() throws Exception {
        forceTimeout = true;
        suppressConsoleStartupMarker = true;
        ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One"), "timeout_s", 1,
                "startup_timeout_s", 300));
        JsonObject json = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("startup_failed", json.get("status").getAsString());
        assertFalse(json.get("startup_confirmed").getAsBoolean());
        assertEquals("PROCESS_START_FAILED", json.get("error_code").getAsString());
        assertEquals(0, json.get("tests_total").getAsInt());
        assertEquals(300, json.get("startup_timeout_s").getAsInt());
        assertEquals(1, json.get("effective_startup_timeout_s").getAsInt());
        assertTrue(json.has("markdown_report"));
    }

    @Test public void windows1251StartupMarkerIsRecognized() throws Exception {
        forceTimeout = true;
        legacyStartupEncoding = true;
        ToolResult result = run("", 0, Map.of("tests", List.of("Tests.One"), "timeout_s", 1));
        JsonObject json = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("timeout", json.get("status").getAsString());
        assertTrue(json.get("startup_confirmed").getAsBoolean());
    }
    @Test public void exitZeroWithWrongCaseIsToolFailure() throws Exception {
        ToolResult result=run("<testcase classname='Tests.Two' name='Two'/>",1,Map.of("tests",List.of("Tests.One")));
        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("Missing test: Tests.One"));
    }
    @Test public void exitZeroWithNoCasesIsToolFailure() throws Exception {
        ToolResult result=run("",0,Map.of("tests",List.of("Tests.One")));
        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("No tests executed"));
    }
    @Test public void skippedCaseIsToolFailure() throws Exception {
        assertFalse(run("<testcase classname='Tests.One' name='One'><skipped/></testcase>",1,
                Map.of("tests",List.of("Tests.One"))).isSuccess());
    }
    @Test public void failedCaseWithSuccessfulProcessIsToolFailure() throws Exception {
        assertFalse(run("<testcase classname='Tests.One' name='One'><failure message='synthetic'/></testcase>",1,
                Map.of("tests",List.of("Tests.One"))).isSuccess());
    }
    @Test public void failedAggregateWithPassingCasesIsToolFailure() throws Exception {
        suiteFailures=1;
        assertFalse(run("<testcase classname='Tests.One' name='One'/>",1,
                Map.of("tests",List.of("Tests.One"))).isSuccess());
    }
    @Test public void timeoutPersistsItsResultAndStartupState() throws Exception {
        forceTimeout=true;
        ToolResult result=run("<testcase classname='Tests.One' name='One'/>",1,
                Map.of("tests",List.of("Tests.One"),"timeout_s",1));
        assertFalse(result.isSuccess());
        JsonObject body=JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("timeout",body.get("status").getAsString());
        assertTrue(body.get("startup_confirmed").getAsBoolean());
        Path saved=Path.of(body.get("run_dir").getAsString()).resolve("result.json");
        assertEquals(body,JsonParser.parseString(Files.readString(saved)));
    }
    @Test public void invalidSelectionCannotStartClient() throws Exception {
        ToolResult result=run("",0,Map.of("tests",List.of("Tests.One","Tests.One")));
        assertFalse(result.isSuccess());assertFalse(started);
    }
    @Test public void implicitUnfilteredRunCannotStartClient() throws Exception {
        assertFalse(run("",0,Map.of()).isSuccess());assertFalse(started);
    }
    @Test public void failedRunReleasesItsInfobase() throws Exception {
        assertFalse(run("",0,Map.of("tests",List.of("Tests.One"))).isSuccess());
        assertTrue(run("<testcase classname='Tests.One' name='One'/>",1,Map.of("tests",List.of("Tests.One"))).isSuccess());
    }
    @Test public void secondRunInSameInfobaseCannotStart() throws Exception {
        startedSignal=new CountDownLatch(1);releaseSignal=new CountDownLatch(1);
        CompletableFuture<ToolResult> first=CompletableFuture.supplyAsync(()->{
            try {return run("<testcase classname='Tests.One' name='One'/>",1,Map.of("tests",List.of("Tests.One")));}
            catch(Exception error){throw new RuntimeException(error);}
        });
        try {
            assertTrue(startedSignal.await(5,TimeUnit.SECONDS));
            ToolResult second=run("",0,Map.of("tests",List.of("Tests.One")));
            assertFalse(second.isSuccess());
            assertTrue(second.getErrorMessage().contains("already active"));
        } finally {releaseSignal.countDown();}
        assertTrue(first.get(10,TimeUnit.SECONDS).isSuccess());
    }
    private static class FinishedProcess extends Process {
        @Override public java.util.stream.Stream<ProcessHandle> descendants() {
            return java.util.stream.Stream.empty();
        }
        public OutputStream getOutputStream(){return OutputStream.nullOutputStream();}
        public InputStream getInputStream(){return InputStream.nullInputStream();}
        public InputStream getErrorStream(){return InputStream.nullInputStream();}
        public int waitFor(){return 0;}
        public boolean waitFor(long value,TimeUnit unit) throws InterruptedException {return true;}
        public int exitValue(){return 0;}
        public long pid(){return 424242;}
        public void destroy(){}
    }
}

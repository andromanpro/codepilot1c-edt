// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.profiling;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.profiling.core.ILineProfilingResult;
import com._1c.g5.v8.dt.profiling.core.IProfilingResult;
import com._1c.g5.v8.dt.profiling.core.IProfilingTimeHolder;
import com.codepilot1c.core.edt.development.ClientBindingVerifier;

public class EdtProfilingAttributionTest {
    private static final UUID ONE = UUID.fromString("99d70fb2-1728-4b3f-bba5-7395b9170b61");
    private static final UUID TWO = UUID.fromString("a865427d-be17-472d-9d37-b1963228fe70");
    private static final String BASE_ONE = "Srvr=\"FixtureHost\";Ref=\"one\";";
    private static final String BASE_TWO = "Srvr=\"FixtureHost\";Ref=\"two\";";

    @Test
    public void combinesRunAndBaseFiltersAndKeepsOnlyLinesOfTheRequestedProject() throws Exception {
        IProfilingResult first = result(ONE, BASE_ONE + "Usr=\"fixture\";Pwd=\"secret\";",
                line(11, "First"), line(19, "Second"), line(40, null));
        IProfilingResult second = result(TWO, BASE_TWO, line(55, "First"));
        var scoped = read(Map.of("resultId", ONE.toString(), "projectName", "First",
                "baseIdentitySha256", ClientBindingVerifier.targetHash(BASE_ONE)), first, second);
        assertEquals(1, scoped.count());
        var run = scoped.results().get(0);
        assertEquals(1, run.totalLineCount());
        assertEquals(1, run.returnedLineCount());
        assertEquals(ONE, run.attribution().resultId());
        assertEquals(ClientBindingVerifier.targetHash(BASE_ONE), run.attribution().baseIdentitySha256());
        assertEquals("2026-11-22T12:00", run.attribution().sessionDateLocal());
        assertEquals(List.of("First", "Second"), run.attribution().projectNames());
        assertEquals(1, run.attribution().unattributedLineCount());
        assertEquals("full_native_result", run.attribution().totalDurabilityScope());
        assertEquals("First", run.attribution().selectedProject());
        assertEquals(11, run.modules().get(0).lines().get(0).line());
        assertEquals("First", run.modules().get(0).lines().get(0).projectName());
    }

    @Test
    public void unavailableOrForeignAttributionDoesNotMatchAndLegacyReadsStillWork() throws Exception {
        IProfilingResult unknown = result(ONE, "not an understood base", line(21, null));
        IProfilingResult foreign = result(TWO, BASE_TWO, line(44, "Second"));
        assertEquals(0, read(Map.of("baseIdentitySha256", ClientBindingVerifier.targetHash(BASE_ONE)),
                unknown, foreign).count());
        assertEquals(0, read(Map.of("projectName", "First"), unknown, foreign).count());
        var legacy = read(Map.of("moduleFilter", "Bench"), unknown, foreign);
        assertEquals(2, legacy.count());
        assertEquals(1, legacy.results().get(0).returnedLineCount());
        assertNull(legacy.results().get(0).attribution().baseIdentitySha256());
        assertNull(legacy.results().get(0).modules().get(0).lines().get(0).projectName());
    }

    @Test
    public void rejectsTheSameResultUuidWhenNativeHistorySuppliesMultipleMatches() {
        IProfilingResult first = result(ONE, BASE_ONE, line(31, "First"));
        IProfilingResult second = result(ONE, BASE_TWO, line(42, "Second"));
        var error = assertThrows(ProfilingException.class, () -> read(Map.of("resultId", ONE.toString()), first, second));
        assertEquals("AMBIGUOUS_PROFILING_RESULT", error.getCode());
    }

    @Test
    public void invalidExplicitFiltersDoNotBecomeGlobalReads() {
        for (var value : List.of(Map.<String, Object>of("resultId", "1-2-3-4-5"),
                Map.<String, Object>of("projectName", " "), Map.<String, Object>of("baseIdentitySha256", "wrong"))) {
            var error = assertThrows(ProfilingException.class, () -> GetProfilingResultsRequest.fromParameters(value));
            assertEquals("INVALID_PROFILING_FILTER", error.getCode());
        }
    }

    @Test
    public void explicitApplicationSelectorStillRequiresExactlyOneDebugTarget() {
        var first = new EdtProfilingService.ActiveDebugTarget("application", "first launch", new Object());
        var second = new EdtProfilingService.ActiveDebugTarget("application", "second launch", new Object());
        var targets = List.of(first, second);
        var error = assertThrows(ProfilingException.class, () -> EdtProfilingService.selectActiveTarget("application", targets));
        assertEquals("AMBIGUOUS_DEBUG_TARGET", error.getCode());
        assertEquals(second, EdtProfilingService.selectActiveTarget("second launch", targets));
    }

    private static ProfilingResultsResult read(Map<String, Object> arguments, IProfilingResult... results) throws Exception {
        return EdtProfilingService.readResults(GetProfilingResultsRequest.fromParameters(arguments), "fixture",
                List.of(results), IProfilingResult.class, ILineProfilingResult.class, IProfilingTimeHolder.class);
    }

    private static IProfilingResult result(UUID id, String connection, ILineProfilingResult... lines) {
        return proxy(IProfilingResult.class, Map.of("getUuid", id, "getConnectionString", connection,
                "getDateOfSession", LocalDateTime.of(2026, 11, 22, 12, 0), "getDebugTargets", Set.of(),
                "getProfilingResults", List.of(lines), "getTotalDurability", 1.0d, "getName", "fixture"));
    }

    private static ILineProfilingResult line(int number, String projectName) {
        var values = new java.util.HashMap<>(Map.<String, Object>of("getLineNo", number, "getFrequency", 1L,
                "getPercentage", 10.0d, "getDurability", 200L, "getPureDurability", 100L,
                "getLine", "Выполнение();", "getModuleName", "CommonModule.Bench", "getMethodSignature", "Выполнение()"));
        if (projectName != null) {
            values.put("getProject", proxy(IProject.class, Map.of("getName", projectName)));
        }
        return proxy(ILineProfilingResult.class, values);
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (instance, method, arguments) -> values.get(method.getName())));
    }
}

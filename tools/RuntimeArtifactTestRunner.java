/* SPDX-License-Identifier: AGPL-3.0-only */
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Records JUnit assumptions and ignored tests separately from successful tests. */
public final class RuntimeArtifactTestRunner {
    private static final String EQUINOX_LISTENER = "com.codepilot1c.core.harness.EquinoxTestRuntimeListener";

    public static void main(String[] args) throws Exception {
        Path report = Path.of(args[0]);
        List<Class<?>> tests = new ArrayList<>();
        for (int index = 1; index < args.length; index++) {
            tests.add(Class.forName(args[index], false, RuntimeArtifactTestRunner.class.getClassLoader()));
        }
        JsonArray skipped = new JsonArray();
        JUnitCore runner = new JUnitCore();
        if (Boolean.getBoolean("codepilot.test.equinox")) {
            runner.addListener(Class.forName(EQUINOX_LISTENER).asSubclass(RunListener.class)
                    .getConstructor().newInstance());
        }
        runner.addListener(new RunListener() {
            @Override public void testAssumptionFailure(Failure failure) {
                JsonObject entry = new JsonObject();
                entry.addProperty("test", failure.getDescription().toString());
                entry.addProperty("reason", failure.getMessage());
                skipped.add(entry);
            }

            @Override public void testIgnored(Description description) {
                JsonObject entry = new JsonObject();
                entry.addProperty("test", description.toString());
                entry.addProperty("reason", "JUnit @Ignore");
                skipped.add(entry);
            }
        });
        Result result = runTests(runner, tests.toArray(Class<?>[]::new));
        JsonObject receipt = new JsonObject();
        receipt.addProperty("tests_run", result.getRunCount());
        receipt.addProperty("tests_passed", result.getRunCount() - result.getFailureCount()
                - result.getAssumptionFailureCount());
        receipt.addProperty("tests_failed", result.getFailureCount());
        receipt.addProperty("tests_skipped", skipped.size());
        receipt.addProperty("duration_ms", result.getRunTime());
        receipt.add("skipped", skipped);
        JsonArray failures = new JsonArray();
        for (Failure failure : result.getFailures()) {
            failures.add(failure.getTrace());
        }
        receipt.add("failures", failures);
        Path temporary = Files.createTempFile(report.getParent(), "junit-", ".tmp");
        Files.writeString(temporary, new Gson().toJson(receipt), StandardCharsets.UTF_8);
        Files.move(temporary, report, StandardCopyOption.ATOMIC_MOVE);
        System.out.println(receipt);
        if (!result.wasSuccessful()) System.exit(1);
    }

    private static Result runTests(JUnitCore runner, Class<?>[] tests) throws ReflectiveOperationException {
        if (!Boolean.getBoolean("codepilot.test.swt")) {
            return runner.run(tests);
        }
        // Keep compilation independent of SWT for runtime-only suites.
        Class<?> display = Class.forName("org.eclipse.swt.widgets.Display");
        Object active = display.getMethod("getDefault").invoke(null);
        try {
            return runner.run(tests);
        } finally {
            display.getMethod("dispose").invoke(active);
        }
    }
}

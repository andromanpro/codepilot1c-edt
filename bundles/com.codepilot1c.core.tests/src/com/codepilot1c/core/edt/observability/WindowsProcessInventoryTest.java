package com.codepilot1c.core.edt.observability;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.codepilot1c.core.edt.observability.ProcessInventoryException.Reason;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.diagnostics.GetInfobaseLocksTool;
import com.codepilot1c.core.tools.diagnostics.GetOneCProcessesTool;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Fixed CIM protocol fixtures. Actual Windows collection is a separate native gate. */
public class WindowsProcessInventoryTest {
    private static final String BEGIN = "CODEPILOT_PROCESS_LIST_BEGIN\n";
    private static final String END = "CODEPILOT_PROCESS_LIST_END\t";

    @Test
    public void completeCimInventoryWorksWithoutProcessHandlesOrUnixCommands() {
        FakeRunner runner = new FakeRunner(ok(inventory(row(101, 1, "1cv8c.exe",
                "\"C:\\Program Files\\1cv8\\1cv8c.exe\" ENTERPRISE /F\"C:\\Базы\\Тест\""))));

        List<OneCProcessSnapshot> processes = service(runner).inspect();

        assertEquals(1, processes.size());
        assertEquals(101, processes.get(0).pid());
        assertEquals("session", processes.get(0).processType());
        assertEquals(List.of("C:\\Базы\\Тест"), processes.get(0).infobasePaths());
        assertEquals(Duration.ofSeconds(20), runner.inventoryTimeout);
        assertFalse(runner.commands.stream().anyMatch(command -> command.get(0).equals("ps")));
        assertTrue(runner.commands.get(0).get(4).contains("Get-CimInstance Win32_Process"));
        assertTrue(runner.commands.get(0).get(4).contains("'ibsrv*'"));
        assertTrue(runner.commands.get(0).get(4).contains("'ibcmd*'"));
    }

    @Test
    public void completeEmptyInventoryIsExplicitlyDifferentFromMissingOutput() {
        assertTrue(service(new FakeRunner(ok(inventory()))).inspect().isEmpty());
        assertFailure(ok(""), Reason.INCOMPLETE);
    }

    @Test
    public void timeoutCommandExitAndStderrRemainTypedFailures() {
        assertFailure(new CommandResult(-1, "", "timed out", true), Reason.TIMEOUT);
        ProcessInventoryException failed = assertFailure(new CommandResult(5, "", "CIM access denied", false),
                Reason.COMMAND_FAILED);
        assertEquals("CIM access denied", failed.errorOutput());
        assertFailure(new CommandResult(0, inventory(), "CIM warning or error", false), Reason.COMMAND_FAILED);
    }

    @Test
    public void truncatedOutputAndIncorrectDeclaredCountFailClosed() {
        assertFailure(ok(BEGIN), Reason.INCOMPLETE);
        assertFailure(ok(END + "0\n"), Reason.INCOMPLETE);
        assertFailure(ok(BEGIN + END + "1\n"), Reason.INCOMPLETE);
        assertFailure(ok(inventory() + "trailing junk\n"), Reason.INCOMPLETE);
    }

    @Test
    public void duplicatePidAndMalformedRowsFailClosed() {
        String process = row(101, 1, "1cv8.exe", "C:\\1cv8\\1cv8.exe ENTERPRISE");
        assertFailure(ok(inventory(process, process)), Reason.MALFORMED);
        assertFailure(ok(inventory("101\t1\t1cv8.exe")), Reason.MALFORMED);
        assertFailure(ok(inventory(row(0, 1, "1cv8.exe", "1cv8.exe"))), Reason.MALFORMED);
        assertFailure(ok(inventory(row(101, -1, "1cv8.exe", "1cv8.exe"))), Reason.MALFORMED);
        assertFailure(ok(inventory("101\t1\t1cv8.exe\t%%%")), Reason.MALFORMED);
        assertFailure(ok(inventory("101\t1\t1cv8.exe\t/w==")), Reason.MALFORMED);
    }

    @Test
    public void inaccessibleCommandLineCannotEstablishAnEmptyInventory() {
        assertFailure(ok(inventory(row(101, 1, "1cv8.exe", ""))), Reason.INCOMPLETE);
        assertFailure(ok(inventory(row(102, 1, "java.exe", ""))), Reason.INCOMPLETE);
    }

    @Test
    public void ibsrvIbcmdAndJavaStandaloneRowsUseExistingClassification() {
        List<OneCProcessSnapshot> processes = service(new FakeRunner(ok(inventory(
                row(101, 1, "ibsrv.exe", "C:\\1cv8\\ibsrv.exe C:\\TestBase"),
                row(102, 1, "ibcmd.exe", "C:\\1cv8\\ibcmd.exe config export"),
                row(103, 1, "java.exe", "C:\\Java\\java.exe -jar standalone-server.jar"))))).inspect();

        assertEquals(List.of("ibsrv", "ibcmd", "edt_standalone_server"),
                processes.stream().map(OneCProcessSnapshot::processType).toList());
    }

    @Test
    public void actualProcessToolSerializesCimRowsAndReportsInventoryFailure() {
        FakeRunner complete = new FakeRunner(ok(inventory(row(101, 1, "1cv8.exe",
                "C:\\1cv8\\1cv8.exe ENTERPRISE"))));
        ToolResult success = new GetOneCProcessesTool(service(complete)).execute(Map.of()).join();
        assertTrue(success.getErrorMessage(), success.isSuccess());
        JsonObject data = JsonParser.parseString(success.getContent()).getAsJsonObject().getAsJsonObject("data");
        assertEquals(101, data.getAsJsonArray("processes").get(0).getAsJsonObject().get("pid").getAsLong());

        ToolResult failure = new GetOneCProcessesTool(service(new FakeRunner(ok(""))))
                .execute(Map.of()).join();
        assertFalse(failure.isSuccess());
        assertTrue(failure.getErrorMessage().contains("PROCESS_INSPECTION_FAILED"));
    }

    @Test
    public void actualLockToolUsesCimEvidenceAndCannotHideInventoryFailure() {
        String base = Path.of("cim-lock-test-base").toAbsolutePath().normalize().toString();
        FakeRunner complete = new FakeRunner(ok(inventory(row(101, 1, "1cv8.exe",
                "C:\\1cv8\\1cv8.exe DESIGNER /F\"" + base + "\""))));
        InfobaseLockService locks = new InfobaseLockService(new EmptyGateway(), complete, service(complete));
        ToolResult success = new GetInfobaseLocksTool(locks)
                .execute(Map.of("path_or_connection", base)).join();
        assertTrue(success.getErrorMessage(), success.isSuccess());
        JsonObject data = JsonParser.parseString(success.getContent()).getAsJsonObject().getAsJsonObject("data");
        assertEquals("configuration", data.getAsJsonObject("lock").get("lock_kind").getAsString());

        FakeRunner incomplete = new FakeRunner(ok(""));
        ToolResult failure = new GetInfobaseLocksTool(new InfobaseLockService(
                new EmptyGateway(), incomplete, service(incomplete)))
                .execute(Map.of("path_or_connection", base)).join();
        assertFalse(failure.isSuccess());
        assertTrue(failure.getErrorMessage().contains("LOCK_INSPECTION_FAILED"));
    }

    @Test
    public void irrelevantSystemServiceCannotBlockSupportedClientInventory() {
        CommandRunner runner = (command, timeout) -> {
            if (!command.get(0).equals("powershell")) {
                return new CommandResult(-1, "", "Unix command unavailable", false);
            }
            String query = command.get(command.size() - 1);
            String owned = row(101, 1, "1cv8c.exe", "C:\\1cv8\\1cv8c.exe ENTERPRISE /F C:\\OwnedBase");
            // Emulate the original queried SYSTEM service with an inaccessible command line.
            if (query.contains("'ragent*'")) {
                return ok(inventory(owned, row(9280, 0, "ragent.exe", "")));
            }
            assertTrue(query.contains("$_.Name -eq '1cv8.exe'"));
            assertTrue(query.contains("$_.Name -eq '1cv8c.exe'"));
            assertTrue(query.contains("'ibsrv*'"));
            assertTrue(query.contains("'ibcmd*'"));
            assertTrue(query.contains("'java*'"));
            assertFalse(query.contains("'ragent*'"));
            assertFalse(query.contains("'rphost*'"));
            assertFalse(query.contains("'rmngr*'"));
            assertFalse(query.contains("'1c*'"));
            return ok(inventory(owned));
        };
        List<OneCProcessSnapshot> processes = new OneCProcessInspectionService(
                new EmptyGateway(), runner, () -> true).inspect();
        assertEquals(1, processes.size());
        assertEquals(101L, processes.get(0).pid());
        assertEquals("session", processes.get(0).processType());
    }

    @Test
    public void inaccessiblePotentialFileHolderCommandLinesStillFailClosed() {
        for (String name : List.of("1cv8.exe", "1cv8c.exe", "ibsrv.exe", "ibcmd.exe", "java.exe", "javaw.exe")) {
            assertFailure(ok(inventory(row(101, 1, name, ""))), Reason.INCOMPLETE);
        }
    }

    private static OneCProcessInspectionService service(FakeRunner runner) {
        return new OneCProcessInspectionService(new EmptyGateway(), runner, () -> true);
    }

    private static ProcessInventoryException assertFailure(CommandResult output, Reason reason) {
        try {
            service(new FakeRunner(output)).inspect();
            fail("Incomplete inventory must fail visibly");
            throw new AssertionError("unreachable");
        } catch (ProcessInventoryException failure) {
            assertEquals(reason, failure.reason());
            return failure;
        }
    }

    private static CommandResult ok(String stdout) {
        return new CommandResult(0, stdout, "", false);
    }

    private static String inventory(String... rows) {
        return BEGIN + (rows.length == 0 ? "" : String.join("\n", rows) + "\n") + END + rows.length + "\n";
    }

    private static String row(long pid, long parent, String name, String command) {
        return pid + "\t" + parent + "\t" + name + "\t"
                + Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
    }

    private static final class EmptyGateway extends EdtObservabilityGateway {
        @Override
        public List<ProcessHandle> allProcesses() {
            return List.of();
        }
    }

    private static final class FakeRunner implements CommandRunner {
        private final CommandResult inventory;
        private final List<List<String>> commands = new ArrayList<>();
        private Duration inventoryTimeout;

        FakeRunner(CommandResult inventory) {
            this.inventory = inventory;
        }

        @Override
        public CommandResult run(List<String> command, Duration timeout) {
            commands.add(List.copyOf(command));
            if (command.get(0).equals("powershell")) {
                inventoryTimeout = timeout;
                return inventory;
            }
            return new CommandResult(-1, "", "Unix command unavailable in this fixture", false);
        }
    }
}

package com.codepilot1c.core.tools.workspace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolParameters;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class BslSnippetExchangeTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test public void directMcpContextReachesValidationButMatchingWorkerProfileDoesNot() {
        var tool = new RunBslSnippetTool();
        var parameters = new ToolParameters(Map.of("unknown_option", true));
        var host = ToolExecutionContext.directMcpHost();
        var worker = new ToolExecutionContext(host.parentProfileId(), AgentCapability.MUTATING, 0);
        assertEquals(host, worker);
        assertEquals("Unsupported snippet parameter", tool.doExecute(parameters, host, null).join().getErrorMessage());
        assertEquals("Explicit snippet execution is unavailable in scoped worker tasks",
                tool.doExecute(parameters, worker, null).join().getErrorMessage());
    }

    @Test public void concurrentRunsCannotConsumeEachOthersReceipts() throws Exception {
        Path firstDir = folder.newFolder("first").toPath().toRealPath();
        Path secondDir = folder.newFolder("second").toPath().toRealPath();
        BslSnippetExchange first = exchange("Результат = 7;");
        BslSnippetExchange second = exchange("Результат = 8;");
        first.writeRequest(firstDir);
        second.writeRequest(secondDir);
        JsonObject firstReceipt = receipt(firstDir, "7");
        JsonObject secondReceipt = receipt(secondDir, "8");
        assertNotEquals(firstReceipt.get("request_id"), secondReceipt.get("request_id"));
        Files.writeString(secondDir.resolve(BslSnippetExchange.RESULT_NAME), firstReceipt.toString());
        assertThrows(IOException.class, second::readResult);
        Files.writeString(secondDir.resolve(BslSnippetExchange.RESULT_NAME), secondReceipt.toString());
        Files.writeString(firstDir.resolve(BslSnippetExchange.RESULT_NAME), firstReceipt.toString());
        assertEquals("7", first.readResult().get("value").getAsString());
        assertEquals("8", second.readResult().get("value").getAsString());
        assertTrue(first.clearRequest());
        assertFalse(Files.exists(firstDir.resolve(BslSnippetExchange.REQUEST_NAME)));
        assertTrue(Files.exists(secondDir.resolve(BslSnippetExchange.REQUEST_NAME)));
    }

    @Test public void refusesExistingOutputAndInvalidResultTypes() throws Exception {
        Path dir = folder.newFolder().toPath().toRealPath();
        BslSnippetExchange exchange = exchange("Результат = 7;");
        Path output = dir.resolve(BslSnippetExchange.RESULT_NAME);
        Files.writeString(output, "{}");
        assertThrows(IOException.class, () -> exchange.writeRequest(dir));
        assertFalse(Files.exists(dir.resolve(BslSnippetExchange.REQUEST_NAME)));
        Files.delete(output);
        exchange.writeRequest(dir);
        JsonObject receipt = receipt(dir, "7");
        receipt.addProperty("value", 7);
        Files.writeString(output, receipt.toString());
        assertThrows(IOException.class, exchange::readResult);
    }

    private static BslSnippetExchange exchange(String text) {
        return new BslSnippetExchange("12345678-1234-1234-1234-123456789abc", text);
    }

    private static JsonObject receipt(Path directory, String value) throws IOException {
        JsonObject body = JsonParser.parseString(Files.readString(directory.resolve(BslSnippetExchange.REQUEST_NAME)))
                .getAsJsonObject();
        body.remove("source");
        body.addProperty("value", value);
        return body;
    }
}

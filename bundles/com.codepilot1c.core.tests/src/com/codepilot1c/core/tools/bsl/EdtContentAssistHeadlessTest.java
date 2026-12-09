package com.codepilot1c.core.tools.bsl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.util.Map;

import org.eclipse.ui.PlatformUI;
import org.junit.Test;

import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class EdtContentAssistHeadlessTest {
    @Test
    public void headlessCallReportsWorkbenchRequirementAndAvailableAlternatives() {
        assumeFalse(PlatformUI.isWorkbenchRunning());
        EdtContentAssistTool tool = new EdtContentAssistTool();
        ToolResult result = tool.execute(Map.of(
                "projectName", "TestProject",
                "filePath", "CommonModules/TestModule/Module.bsl",
                "line", 1,
                "column", 1)).join();

        assertFalse(result.isSuccess());
        JsonObject error = JsonParser.parseString(result.getErrorMessage()).getAsJsonObject();
        assertEquals("EDT_SERVICE_UNAVAILABLE", error.get("error").getAsString());
        assertFalse(error.get("recoverable").getAsBoolean());
        assertTrue(error.get("message").getAsString().contains("running EDT workbench"));
        assertTrue(error.get("message").getAsString().contains("bsl_scope_members"));
        assertTrue(tool.getDescription().contains("inspect_platform_reference"));
    }
}

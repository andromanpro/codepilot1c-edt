package com.codepilot1c.core.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.codepilot1c.core.edt.ast.EdtAstErrorCode;
import com.codepilot1c.core.edt.ast.EdtAstException;
import com.codepilot1c.core.edt.ql.QlValidationRequest;
import com.codepilot1c.core.edt.ql.QlValidationService;
import com.codepilot1c.core.internal.HeadlessModeSignal;
import com.codepilot1c.core.tools.bsl.ValidateQueryTool;

public class ValidateQueryToolSchemaTest {

    private final ValidateQueryTool tool = new ValidateQueryTool();

    @Test
    public void exposesValidateQueryName() {
        assertEquals("validate_query", tool.getName()); //$NON-NLS-1$
    }

    @Test
    public void categorizedAsBslReadOnlyTool() {
        assertEquals("bsl", tool.getCategory()); //$NON-NLS-1$
        assertTrue(tool.getTags().contains("read-only")); //$NON-NLS-1$
        assertTrue(tool.getTags().contains("edt")); //$NON-NLS-1$
        assertFalse(tool.isMutating());
    }

    @Test
    public void schemaDeclaresQueryParameters() {
        String schema = tool.getParameterSchema();
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"queryText\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"dcsMode\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"required\"")); //$NON-NLS-1$
    }

    @Test
    public void hasDescription() {
        assertFalse(tool.getDescription().isBlank());
    }

    @Test
    public void headlessValidationRejectsBeforeAccessingTheWorkspace() {
        var headless = HeadlessModeSignal.activate();
        try {
            var error = assertThrows(EdtAstException.class, () -> new QlValidationService()
                    .validate(new QlValidationRequest("sample", "SELECT 1", false)));
            assertEquals(EdtAstErrorCode.EDT_SERVICE_UNAVAILABLE, error.getCode());
            assertTrue(error.getMessage().contains("requires the EDT workbench"));
        } finally {
            headless.restore();
        }
    }
}

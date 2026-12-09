package com.codepilot1c.core.tools.surface;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.Test;

import com.codepilot1c.core.mcp.host.McpHostConfig;
import com.codepilot1c.core.mcp.host.McpHostRequestRouter;
import com.codepilot1c.core.mcp.host.McpToolExposurePolicy;
import com.codepilot1c.core.mcp.host.prompt.IMcpPromptProvider;
import com.codepilot1c.core.mcp.host.session.McpHostSession;
import com.codepilot1c.core.mcp.model.McpMessage;
import com.codepilot1c.core.mcp.model.McpPrompt;
import com.codepilot1c.core.mcp.model.McpPromptResult;
import com.codepilot1c.core.model.ToolDefinition;
import com.codepilot1c.core.tools.ToolRegistry;
import com.google.gson.Gson;


public class ToolRegistryAugmentorRuntimeTest {

    @Test
    public void effectiveProfileSurfaceReachesToolRegistryAndMcpHost() {
        ToolRegistry toolRegistry = createIsolatedRegistry();
        toolRegistry.setAugmentor(new ToolSurfaceAugmentor(List.of(new ToolSurfaceContributor() {
            @Override
            public boolean supports(ToolSurfaceContext context) {
                return true;
            }

            @Override
            public void contribute(ToolSurfaceContext context, ToolDefinition.Builder builder) {
                builder.description(builder.getDescription() + " [profile=" //$NON-NLS-1$
                        + context.getProfile().getId() + "]"); //$NON-NLS-1$
            }
        })));
        toolRegistry.registerDynamicTool(new RuntimeTestTool());

        ToolDefinition expected = toolRegistry.getToolDefinitions(
                toolRegistry.createRuntimeSurfaceContext(null)).get(0);

        List<Map<String, Object>> tools;
        try (ToolRegistry.ScopedTestLease ignored = ToolRegistry.installScopedForTesting(toolRegistry)) {
            McpHostRequestRouter router = new McpHostRequestRouter(
                    new AllowAllExposurePolicy(),
                    List.of(),
                    new EmptyPromptProvider(),
                    McpHostConfig.MutationPolicy.ALLOW);
            McpMessage request = new McpMessage();
            request.setId("runtime-tool-list");
            request.setMethod("tools/list");
            request.setParams(Map.of("profile", "legacy"));
            McpMessage response = router.route(request, new McpHostSession("runtime-tool-contract"));
            assertFalse(response.isErrorResponse());
            Map<?, ?> listed = (Map<?, ?>) response.getResult();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> effectiveTools = (List<Map<String, Object>>) listed.get("tools");
            tools = effectiveTools;
        }

        assertFalse(tools.isEmpty());
        Map<String, Object> published = tools.stream()
                .filter(item -> expected.getName().equals(item.get("name"))) //$NON-NLS-1$
                .findFirst()
                .orElseThrow();
        assertEquals(expected.getDescription(), published.get("description")); //$NON-NLS-1$
        Map<?, ?> expectedSchema = new Gson().fromJson(expected.getParametersSchema(), Map.class);
        assertEquals(expectedSchema, published.get("inputSchema")); //$NON-NLS-1$
    }

    private static final class RuntimeTestTool implements com.codepilot1c.core.tools.ITool {
        @Override public String getName() { return "runtime_test_tool"; } //$NON-NLS-1$
        @Override public String getDescription() { return "Runtime tool"; } //$NON-NLS-1$
        @Override public String getParameterSchema() { return "{\"type\":\"object\"}"; } //$NON-NLS-1$
        @Override public CompletableFuture<com.codepilot1c.core.tools.ToolResult> execute(Map<String, Object> parameters) {
            return CompletableFuture.completedFuture(com.codepilot1c.core.tools.ToolResult.success("ok")); //$NON-NLS-1$
        }
    }

    private static final class AllowAllExposurePolicy implements McpToolExposurePolicy {
        @Override public boolean isExposed(String toolName) { return true; }
        @Override public boolean requiresConfirmation(String toolName, Map<String, Object> args) { return false; }
        @Override public boolean isDestructive(String toolName) { return false; }
    }

    private static final class EmptyPromptProvider implements IMcpPromptProvider {
        @Override public List<McpPrompt> listPrompts() { return Collections.emptyList(); }
        @Override public java.util.Optional<McpPromptResult> getPrompt(String name, Map<String, Object> arguments) {
            return java.util.Optional.empty();
        }
    }

    private static ToolRegistry createIsolatedRegistry() {
        return ToolRegistry.createDetached();
    }
}

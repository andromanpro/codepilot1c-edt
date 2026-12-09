// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.ui;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;

import com.codepilot1c.core.agent.profiles.BuildAgentProfile;
import com.codepilot1c.core.agent.profiles.CodeBuildProfile;
import com.codepilot1c.core.agent.profiles.ExploreAgentProfile;
import com.codepilot1c.core.agent.profiles.MetadataBuildProfile;
import com.codepilot1c.core.agent.profiles.ProfileToolAccess;
import com.codepilot1c.core.agent.profiles.QABuildProfile;
import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolRegistry;

/** Native contributions are checked through the registry and the real profile gate. */
public class NativeToolsChatRegistryTest {
    private static final List<String> MERGED_NATIVE_TOOLS = List.of(
            "edt_agent_metrics", "edt_bridge_status", "edt_data_assert",
            "edt_editor_capture_batch", "edt_editor_close", "edt_editor_list",
            "edt_infobase_bind", "edt_infobase_cleanup", "edt_infobase_refresh",
            "edt_merge_checkpoint", "edt_ready", "edt_result", "edt_runtime_prepare",
            "edt_task_batch", "edt_task_cleanup", "edt_task_session", "edt_task_step",
            "edt_task_wait", "edt_test_client", "edt_ui_run", "edt_update_control");

    @Test
    public void nativeExtensionToolsAreVisibleThroughTheExistingRegistry() throws Exception {
        ToolRegistry registry = ToolRegistry.createDetached();
        try (var lease = ToolRegistry.installScopedForTesting(registry)) {
            assertEquals(72, registerNativeTools(registry));
            for (String name : List.of("edt_check", "edt_form_state", "edt_form_action",
                    "edt_runtime_host", "edt_merge_plan", "edt_test_data")) {
                assertNotNull(name, registry.resolveTool(name).tool());
            }
            ITool capabilities = registry.resolveTool("edt_capabilities").tool();
            var result = capabilities.execute(Map.of("name_contains", "edt_form_")).get();
            assertTrue(result.getContent(), result.isSuccess());
            assertTrue(result.getContent().contains("edt_form_state"));
            assertTrue(result.getContent().contains("edt_form_action"));
        }
    }

    @Test
    public void fullDevelopmentProfileCanUseEveryNativeContribution() throws Exception {
        ToolRegistry registry = ToolRegistry.createDetached();
        try (var lease = ToolRegistry.installScopedForTesting(registry)) {
            registerNativeTools(registry);
            var profile = new BuildAgentProfile();
            for (var resolution : registry.getModelFacingToolResolutions()) {
                assertTrue(resolution.name(), ProfileToolAccess.allows(profile, resolution));
            }
        }
    }

    @Test
    public void mergedNativeWorkflowsRequireFullProfileUntilFocusedRolesAreReviewed() throws Exception {
        ToolRegistry registry = ToolRegistry.createDetached();
        try (var lease = ToolRegistry.installScopedForTesting(registry)) {
            registerNativeTools(registry);
            var full = new BuildAgentProfile();
            var focused = List.of(new CodeBuildProfile(), new MetadataBuildProfile(),
                    new QABuildProfile(), new ExploreAgentProfile());
            for (String name : MERGED_NATIVE_TOOLS) {
                assertNotNull(name, registry.resolveTool(name).tool());
                assertTrue(name, ProfileToolAccess.allows(full, name, registry));
                for (var profile : focused) {
                    assertFalse(profile.getId() + " must retain its reviewed scope for " + name,
                            ProfileToolAccess.allows(profile, name, registry));
                }
            }
        }
    }

    @Test
    public void focusedProfilesKeepTheirAssignedNativeCapabilities() throws Exception {
        ToolRegistry registry = ToolRegistry.createDetached();
        try (var lease = ToolRegistry.installScopedForTesting(registry)) {
            registerNativeTools(registry);
            assertTrue(ProfileToolAccess.allows(new CodeBuildProfile(), "edt_external_build", registry));
            assertFalse(ProfileToolAccess.allows(new CodeBuildProfile(), "edt_form_action", registry));
            assertFalse(ProfileToolAccess.allows(new CodeBuildProfile(), "edt_infobase_provision", registry));
            assertTrue(ProfileToolAccess.allows(new MetadataBuildProfile(), "edt_rename_metadata", registry));
            assertTrue(ProfileToolAccess.allows(new MetadataBuildProfile(), "edt_merge_apply", registry));
            assertFalse(ProfileToolAccess.allows(new MetadataBuildProfile(), "edt_test_data", registry));
            assertTrue(ProfileToolAccess.allows(new QABuildProfile(), "edt_check", registry));
            assertTrue(ProfileToolAccess.allows(new QABuildProfile(), "edt_form_action", registry));
            assertTrue(ProfileToolAccess.allows(new QABuildProfile(), "edt_runtime_host", registry));
            assertFalse(ProfileToolAccess.allows(new QABuildProfile(), "edt_rename_metadata", registry));
        }
    }

    @Test
    public void explorationCanObserveNativeStateAndCannotMutateIt() throws Exception {
        ToolRegistry registry = ToolRegistry.createDetached();
        try (var lease = ToolRegistry.installScopedForTesting(registry)) {
            registerNativeTools(registry);
            var profile = new ExploreAgentProfile();
            for (String name : List.of("edt_capabilities", "edt_infobase_state", "edt_operation_status")) {
                assertTrue(name, ProfileToolAccess.allows(profile, name, registry));
            }
            for (String name : List.of("edt_form_action", "edt_runtime_execute", "edt_merge_apply",
                    "edt_infobase_provision", "edt_window", "edt_editor_open")) {
                assertFalse(name, ProfileToolAccess.allows(profile, name, registry));
            }
        }
    }

    private static int registerNativeTools(ToolRegistry registry) throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("bundles/com.codepilot1c.core/plugin.xml"))) {
            root = root.getParent();
        }
        assertNotNull(root);
        var document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(root.resolve("bundles/com.codepilot1c.core/plugin.xml").toFile());
        var nodes = document.getElementsByTagName("tool");
        int count = 0;
        for (int index = 0; index < nodes.getLength(); index++) {
            String type = ((Element) nodes.item(index)).getAttribute("class");
            if (!type.startsWith("com.codepilot1c.core.tools.development.")
                    && !type.startsWith("com.codepilot1c.core.tools.editor.")
                    && !type.endsWith("EdtCreationDefaultsTool") && !type.endsWith("EdtDeletePreviewTool")) {
                continue;
            }
            ITool tool = (ITool) Class.forName(type).getConstructor().newInstance();
            registry.register(tool);
            assertTrue(tool.getName(), registry.isToolModelFacing(tool.getName()));
            count++;
        }
        return count;
    }
}

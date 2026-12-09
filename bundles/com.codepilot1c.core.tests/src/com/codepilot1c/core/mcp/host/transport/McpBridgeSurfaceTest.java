// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.mcp.host.transport;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;
import com.sun.net.httpserver.Headers;
import com.codepilot1c.core.mcp.host.McpHostConfig;

/** Full product bindings and the local MCP authentication contract. */
public class McpBridgeSurfaceTest {
    @Test
    public void registeredChatViewsHavePackagedImplementations() throws Exception {
        try (ZipFile bundle = uiBundle()) {
            var descriptor = descriptor(bundle);
            var views = descriptor.getElementsByTagName("view");
            boolean chatFound = false;
            for (int index = 0; index < views.getLength(); index++) {
                var view = (Element) views.item(index);
                String type = view.getAttribute("class");
                assertNotNull(type, bundle.getEntry(type.replace('.', '/') + ".class"));
                chatFound |= type.equals("com.codepilot1c.ui.views.ChatView");
            }
            assertTrue("The internal chat view is registered", chatFound);
        }
    }

    @Test
    public void accountProviderAndPromptSettingsArePackagedAndRegistered() throws Exception {
        try (ZipFile bundle = uiBundle()) {
            var pages = descriptor(bundle).getElementsByTagName("page");
            for (String type : List.of("AccountPreferencePage", "ProvidersPreferencePage", "PromptsPreferencePage")) {
                String fullName = "com.codepilot1c.ui.preferences." + type;
                boolean registered = false;
                for (int index = 0; index < pages.getLength(); index++) {
                    registered |= fullName.equals(((Element) pages.item(index)).getAttribute("class"));
                }
                assertTrue(type, registered);
                assertNotNull(type, bundle.getEntry(fullName.replace('.', '/') + ".class"));
            }
        }
    }

    @Test
    public void startupRetainsChatViewsAndNativeEditorCleanup() throws Exception {
        try (ZipFile bundle = uiBundle()) {
            String activator = new String(bundle.getInputStream(bundle.getEntry(
                    "com/codepilot1c/ui/internal/VibeUiPlugin.class")).readAllBytes(), StandardCharsets.ISO_8859_1);
            String startup = new String(bundle.getInputStream(bundle.getEntry(
                    "com/codepilot1c/ui/startup/McpHostStartup.class")).readAllBytes(), StandardCharsets.ISO_8859_1);
            assertFalse(activator.contains("BridgeWorkbenchMigration"));
            assertFalse(startup.contains("BridgeWorkbenchMigration"));
            assertTrue(activator.contains("SpreadsheetMergeUi"));
        }
    }

    @Test
    public void defaultPortAndAuthenticationRemainStable() {
        var config = McpHostConfig.defaults();
        assertEquals(8765, config.getPort());
        assertEquals(McpHostConfig.AuthMode.BEARER_ONLY, config.getAuthMode());
        assertFalse(config.isLlmEnabled());
    }

    @Test
    public void authenticationRejectsMissingInvalidAndRepeatedHeaders() {
        var auth = new McpHostOAuthService("127.0.0.1", 0, "bridge-test-token");
        var headers = new Headers();
        assertFalse(auth.isStaticBearerAuthorized(headers));
        headers.add("Authorization", "Bearer wrong");
        assertFalse(auth.isStaticBearerAuthorized(headers));
        headers.set("Authorization", "Bearer bridge-test-token");
        assertTrue(auth.isStaticBearerAuthorized(headers));
        headers.add("Authorization", "Bearer bridge-test-token");
        assertFalse(auth.isStaticBearerAuthorized(headers));
    }

    @Test
    public void fullProductPublishesAuthenticationMetadataAndProtectsMcp() throws Exception {
        var server = new McpHostHttpTransport("127.0.0.1", 0,
                new McpHostOAuthService("127.0.0.1", 0, "bridge-test-token"), null, McpHostConfig.AuthMode.BEARER_ONLY);
        server.start();
        try {
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            for (String path : List.of("/.well-known/openid-configuration", "/.well-known/oauth-protected-resource")) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getBoundPort() + path))
                        .timeout(Duration.ofSeconds(3)).build();
                assertEquals(path, 200, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            }
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getBoundPort() + "/mcp"))
                    .timeout(Duration.ofSeconds(3)).POST(HttpRequest.BodyPublishers.ofString("{}")).build();
            assertEquals(401, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            server.stop();
        }
    }

    private static ZipFile uiBundle() throws Exception {
        return new ZipFile(Path.of(System.getProperty("ui.bundle.path")).toFile());
    }

    private static org.w3c.dom.Document descriptor(ZipFile bundle) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(bundle.getInputStream(bundle.getEntry("plugin.xml")).readAllBytes()));
    }
}

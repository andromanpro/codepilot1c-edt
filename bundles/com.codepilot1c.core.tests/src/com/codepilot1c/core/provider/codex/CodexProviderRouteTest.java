/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.provider.codex;

import static org.junit.Assert.*;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.codepilot1c.core.model.LlmRequest;
import com.codepilot1c.core.provider.config.LlmProviderConfig;
import com.codepilot1c.core.provider.config.ProviderType;
import com.codepilot1c.core.mcp.auth.McpOAuthService;
import com.codepilot1c.core.mcp.auth.SecureTokenStore;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

public class CodexProviderRouteTest {
    @Test public void separateWorkerProvidersShareOneRefreshForTheSameStoredAccount() throws Exception {
        AtomicInteger refreshes = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CompletableFuture<Void> release = new CompletableFuture<>();
        CountDownLatch secondRead = new CountDownLatch(2);
        long now = java.time.Instant.now().getEpochSecond();
        AtomicReference<SecureTokenStore.OAuthToken> token = new AtomicReference<>(
                new SecureTokenStore.OAuthToken("old-access", "old-refresh", "Bearer", now + 30));
        SecureTokenStore store = new SecureTokenStore() {
            @Override public Optional<OAuthToken> read(String id) {
                OAuthToken current = token.get();
                secondRead.countDown();
                return Optional.of(current);
            }
            @Override public void save(String id, OAuthToken value) { token.set(value); }
        };
        HttpClient client = client(ProxySelector.of(new InetSocketAddress("127.0.0.1", 1)));
        try {
            McpOAuthService oauth = new McpOAuthService(client) {
                @Override public SecureTokenStore.OAuthToken refreshToken(String endpoint, String id, String refresh) {
                    refreshes.incrementAndGet();
                    entered.countDown();
                    try {
                        release.get(3, TimeUnit.SECONDS);
                    } catch (Exception failure) {
                        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                    }
                    return new SecureTokenStore.OAuthToken("next-access", "next-refresh", "Bearer", now + 3600);
                }
            };
            String profile = "synthetic-shared-" + java.util.UUID.randomUUID();
            var first = new CodexAuthProvider(store, oauth, profile).getAuthHeaders();
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            var second = new CodexAuthProvider(store, oauth, profile).getAuthHeaders();
            secondRead.await(300, TimeUnit.MILLISECONDS);
            release.complete(null);
            assertEquals("Bearer next-access", first.get(2, TimeUnit.SECONDS).get("Authorization"));
            assertEquals("Bearer next-access", second.get(2, TimeUnit.SECONDS).get("Authorization"));
            assertEquals(1, refreshes.get());
            assertEquals("next-refresh", token.get().refreshToken());
        } finally {
            release.complete(null);
            if (client instanceof AutoCloseable closeable) closeable.close();
        }
    }

    @Test public void modelRequestUsesTheHostProxyAndExistingResponsesParser() throws Exception {
        try (Endpoint target = new Endpoint(); Endpoint proxy = new Endpoint()) {
            HttpClient client = client(ProxySelector.of(proxy.server.getAddress()));
            try {
                var provider = provider(target.url(), client);
                var response = provider.complete(LlmRequest.builder().userMessage("synthetic task").model("requested-model").build())
                        .get(4, TimeUnit.SECONDS);
                assertEquals("done", response.getContent());
                assertEquals(5, response.getUsage().getTotalTokens());
                assertEquals(1, proxy.requests.get());
                assertEquals(0, target.requests.get());
                assertEquals("requested-model", proxy.body.get().get("model").getAsString());
                assertEquals("Bearer synthetic-oauth-token", proxy.authorization.get());
                provider.dispose();
            } finally {
                if (client instanceof AutoCloseable closeable) closeable.close();
            }
        }
    }

    @Test public void explicitDirectClientIgnoresAnyAmbientProxySelection() throws Exception {
        ProxySelector direct = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
            @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException failure) { }
        };
        try (Endpoint target = new Endpoint()) {
            HttpClient client = client(direct);
            try {
                var provider = provider(target.url(), client);
                assertEquals("done", provider.complete(LlmRequest.builder().userMessage("task").build())
                        .get(4, TimeUnit.SECONDS).getContent());
                assertEquals(1, target.requests.get());
                provider.dispose();
            } finally {
                if (client instanceof AutoCloseable closeable) closeable.close();
            }
        }
    }

    private HttpClient client(ProxySelector proxy) {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
                .version(HttpClient.Version.HTTP_1_1).proxy(proxy).build();
    }

    private CodexProvider provider(String endpoint, HttpClient client) {
        var configuration = new LlmProviderConfig("codex-fixture", "Synthetic Codex", ProviderType.OPENAI_CODEX,
                endpoint, "", "configured-model", 2048);
        CodexAuthProvider authentication = new CodexAuthProvider() {
            @Override public boolean isLoggedIn() { return true; }
            @Override public CompletableFuture<Map<String, String>> getAuthHeaders() {
                return CompletableFuture.completedFuture(Map.of("Authorization", "Bearer synthetic-oauth-token"));
            }
        };
        return new CodexProvider(configuration, client, authentication) {
            @Override protected int getRequestTimeout() { return 2; }
        };
    }

    private static final class Endpoint implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger requests = new AtomicInteger();
        final AtomicReference<JsonObject> body = new AtomicReference<>();
        final AtomicReference<String> authorization = new AtomicReference<>();

        Endpoint() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                requests.incrementAndGet();
                body.set(JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject());
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] content = ("data: {\"type\":\"response.output_text.delta\",\"delta\":\"done\"}\n\n"
                        + "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":3,\"output_tokens\":2,\"total_tokens\":5}}}\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, content.length);
                try (var output = exchange.getResponseBody()) { output.write(content); }
                exchange.close();
            });
            server.start();
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        @Override public void close() { server.stop(0); }
    }
}

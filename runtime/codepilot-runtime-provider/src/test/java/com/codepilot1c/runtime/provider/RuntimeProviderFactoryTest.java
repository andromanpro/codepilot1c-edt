/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.runtime.provider;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import com.sun.net.httpserver.HttpServer;

/** Tests host-vs-configuration ownership of HTTP transport policy. */
public class RuntimeProviderFactoryTest {

    @Test
    public void defaultFactoryUsesConfigurationConnectTimeout() {
        ProviderConfiguration configuration = configuration(Duration.ofSeconds(7));

        OpenAiCompatibleProvider provider = new RuntimeProviderFactory().create(configuration);

        assertEquals(Duration.ofSeconds(7), provider.httpClient().connectTimeout().orElseThrow());
    }

    @Test
    public void injectedClientOwnsConnectionPolicy() {
        HttpClient hostClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        OpenAiCompatibleProvider provider = new RuntimeProviderFactory(hostClient)
                .create(configuration(Duration.ofSeconds(7)));

        assertSame(hostClient, provider.httpClient());
        assertEquals(Duration.ofSeconds(3), provider.httpClient().connectTimeout().orElseThrow());
    }

    @Test
    public void endpointPreservesBasePathAndHandlesRootBaseUri() {
        assertEquals(URI.create("https://example.test/v1/chat/completions"), //$NON-NLS-1$
                configuration(Duration.ofSeconds(1)).chatCompletionsEndpoint());
        ProviderConfiguration root = ProviderConfiguration.builder()
                .id("root") //$NON-NLS-1$
                .displayName("Root") //$NON-NLS-1$
                .baseUri(URI.create("https://example.test/")) //$NON-NLS-1$
                .defaultModel("model") //$NON-NLS-1$
                .build();
        assertEquals(URI.create("https://example.test/chat/completions"), root.chatCompletionsEndpoint()); //$NON-NLS-1$
    }

    @Test
    public void explicitDirectClientBypassesTheJvmProxyAndPreservesTheDefaultRoute() throws Exception {
        AtomicInteger directCalls = new AtomicInteger();
        AtomicInteger proxyCalls = new AtomicInteger();
        HttpServer target = server(directCalls, 200);
        HttpServer proxy = server(proxyCalls, 502);
        ProxySelector previous = ProxySelector.getDefault();
        ProxySelector selected = ProxySelector.of(proxy.getAddress());
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { return selected.select(uri); }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { }
        });
        try (ProviderConfiguration configuration = localConfiguration(target)) {
            try (OpenAiCompatibleProvider defaultProvider = new RuntimeProviderFactory().create(configuration)) {
                assertEquals(502, defaultProvider.complete(request()).get(5, TimeUnit.SECONDS).statusCode());
            }
            HttpClient direct = HttpClient.newBuilder().proxy(ProxySelector.of(null)).build();
            try (OpenAiCompatibleProvider directProvider = new RuntimeProviderFactory(direct).create(configuration)) {
                assertEquals(200, directProvider.complete(request()).get(5, TimeUnit.SECONDS).statusCode());
            }
            assertEquals(1, directCalls.get());
            assertEquals(1, proxyCalls.get());
        } finally {
            ProxySelector.setDefault(previous);
            proxy.stop(0);
            target.stop(0);
        }
    }

    @Test
    public void explicitProxyReceivesTheRequestWhileTheDirectTargetRemainsUnused() throws Exception {
        AtomicInteger directCalls = new AtomicInteger();
        AtomicInteger proxyCalls = new AtomicInteger();
        HttpServer target = server(directCalls, 200);
        HttpServer proxy = server(proxyCalls, 503);
        try (ProviderConfiguration configuration = localConfiguration(target)) {
            HttpClient routed = HttpClient.newBuilder().proxy(ProxySelector.of(proxy.getAddress())).build();
            try (OpenAiCompatibleProvider provider = new RuntimeProviderFactory(routed).create(configuration)) {
                assertEquals(503, provider.complete(request()).get(5, TimeUnit.SECONDS).statusCode());
            }
            assertEquals(1, proxyCalls.get());
            assertEquals(0, directCalls.get());
        } finally {
            proxy.stop(0);
            target.stop(0);
        }
    }

    @Test
    public void unavailableExplicitProxyDoesNotFallBackToTheReachableTarget() throws Exception {
        AtomicInteger directCalls = new AtomicInteger();
        HttpServer target = server(directCalls, 200);
        InetSocketAddress unused;
        try (java.net.ServerSocket reserved = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            unused = new InetSocketAddress("127.0.0.1", reserved.getLocalPort());
        }
        try (ProviderConfiguration configuration = localConfiguration(target)) {
            HttpClient routed = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
                    .proxy(ProxySelector.of(unused)).build();
            try (OpenAiCompatibleProvider provider = new RuntimeProviderFactory(routed).create(configuration)) {
                assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> provider.complete(request()).get(5, TimeUnit.SECONDS));
            }
            assertEquals(0, directCalls.get());
        } finally {
            target.stop(0);
        }
    }

    private static HttpServer server(AtomicInteger calls, int status) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            byte[] response = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        return server;
    }

    private static ProviderConfiguration localConfiguration(HttpServer target) {
        return ProviderConfiguration.builder().id("routing-test").displayName("Synthetic routing test")
                .baseUri(URI.create("http://127.0.0.1:" + target.getAddress().getPort() + "/v1"))
                .defaultModel("synthetic").requestTimeout(Duration.ofSeconds(3)).build();
    }

    private static ChatCompletionRequest request() {
        return ChatCompletionRequest.builder().addMessage(new ChatMessage("user", "synthetic routing test")).build();
    }

    private static ProviderConfiguration configuration(Duration connectTimeout) {
        return ProviderConfiguration.builder()
                .id("test") //$NON-NLS-1$
                .displayName("Test") //$NON-NLS-1$
                .baseUri(URI.create("https://example.test/v1/")) //$NON-NLS-1$
                .defaultModel("model") //$NON-NLS-1$
                .connectTimeout(connectTimeout)
                .build();
    }
}

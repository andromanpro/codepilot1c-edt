package com.codepilot1c.core.provider.config;

import static org.junit.Assert.*;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import org.junit.Test;
import com.codepilot1c.core.workspace.ChatProjectCheck;
import com.codepilot1c.core.provider.LlmRequestCancellation;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ProjectConnectionTest {
    @Test public void cacheCounterMayBeAbsentOrZero() {
        assertFalse(OpenAiUsageParser.parse("{\"prompt_tokens\":1}").hasCacheReadCount());
        assertTrue(OpenAiUsageParser.parse("{\"prompt_tokens\":1,\"prompt_tokens_details\":{\"cached_tokens\":0}}").hasCacheReadCount());
        assertFalse(OpenAiUsageParser.parse("{\"prompt_tokens\":1,\"cache_read_input_tokens\":null}").hasCacheReadCount());
    }

    @Test public void checkCallsOnlyTheSelectedConfigurationReader() throws Exception {
        for (ProviderType type : new ProviderType[]{ProviderType.OPENAI_COMPATIBLE, ProviderType.OLLAMA,
                ProviderType.LOCAL_OPENAI, ProviderType.ANTHROPIC}) checkProtocol(type, false);
        checkProtocol(ProviderType.OPENAI_COMPATIBLE, true);
    }

    private static void checkProtocol(ProviderType type, boolean unexpectedTool) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicInteger reads = new AtomicInteger();
        String tool = unexpectedTool ? "other_tool" : "read_selected_configuration";
        server.createContext("/",exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = null;
            if (exchange.getRequestMethod().equals("GET")) {
                if (path.equals("/api/tags")) body = "{\"models\":[{\"name\":\"test\"}]}";
                if (path.equals("/v1/models") && (type != ProviderType.ANTHROPIC ||
                        "fixture".equals(exchange.getRequestHeaders().getFirst("x-api-key")))) body = "{\"data\":[{\"id\":\"test\"}]}";
            } else {
                JsonObject request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                if (request.has("tools") && request.getAsJsonArray("tools").size()==1) {
                    body = switch (path) {
                        case "/api/chat" -> "{\"done\":true,\"message\":{\"tool_calls\":[{\"function\":{\"name\":\""+tool+"\",\"arguments\":{}}}]}}";
                        case "/v1/messages" -> "{\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"id\":\"c1\",\"name\":\""+tool+"\",\"input\":{}}]}";
                        case "/v1/chat/completions" -> "{\"choices\":[{\"finish_reason\":\"tool_calls\",\"message\":{\"tool_calls\":[{\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\""+tool+"\",\"arguments\":\"{}\"}}]}}]}";
                        default -> null;
                    };
                }
            }
            byte[] data = (body==null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(body==null ? 400 : 200,data.length);
            exchange.getResponseBody().write(data);exchange.close();
        });
        server.start();
        try {
            String root = "http://127.0.0.1:"+server.getAddress().getPort()+(type==ProviderType.OLLAMA ? "" : "/v1");
            String key = type.requiresStaticApiKey() ? "fixture" : "";
            var list = new ModelFetchService(HttpClient.newHttpClient(),LlmProviderConfig::getApiKey)
                    .fetchModels(root,key,type).get(5,TimeUnit.SECONDS);
            assertTrue(type+": "+list.getError(),list.isSuccess());
            assertEquals("test",list.getModels().get(0).getId());
            var cfg = new LlmProviderConfig("probe","probe",type,root,key,"test",100);
            var connection = new DynamicLlmProvider(cfg,LlmProviderConfig::getApiKey,()->5);
            var check = ChatProjectCheck.check(connection,"probe",new LlmRequestCancellation(),()->{
                reads.incrementAndGet();return "Selected ERP";
            });
            if (unexpectedTool) {
                try {check.get(8,TimeUnit.SECONDS);fail("Unexpected tool accepted");}
                catch (java.util.concurrent.ExecutionException expected) {assertEquals(0,reads.get());}
            } else {assertEquals("Selected ERP",check.get(8,TimeUnit.SECONDS));assertEquals(1,reads.get());}
        } finally {server.stop(0);}
    }
}

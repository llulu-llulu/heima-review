package com.hmdp.ai.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.ai.client.impl.MockLlmClient;
import com.hmdp.ai.client.impl.OllamaLlmClient;
import com.hmdp.ai.dto.LlmRequest;
import com.hmdp.ai.dto.LlmResponse;
import com.hmdp.ai.log.AiCallLogger;
import com.hmdp.ai.service.LlmService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class OllamaLlmClientTest {

    private static final String OK = "{\"message\":{\"content\":\"营业到晚上九点\"},\"done\":true,"
            + "\"prompt_eval_count\":10,\"eval_count\":5}";
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @After
    public void stop() {
        server.stop(0);
    }

    @Test
    public void selectsExactlyOneAdapterAndUsesSceneBeforeKeywords() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(MockLlmClient.class, OllamaLlmClient.class)
                .withBean(ObjectMapper.class, () -> mapper);
        runner.run(context -> {
            LlmClient client = context.getBean(LlmClient.class);
            assertTrue(client instanceof MockLlmClient);
            LlmRequest request = request();
            request.setScene("shop-rag-qa");
            request.setSystemPrompt("店铺问答可参考评论");
            assertTrue(client.chat(request).getContent().contains("检索"));
        });
        runner.withPropertyValues("hmdp.ai.provider=ollama").run(context ->
                assertTrue(context.getBean(LlmClient.class) instanceof OllamaLlmClient));
    }

    @Test
    public void sendsRolesAndBoundedOptionsAndReadsTokenCounts() {
        AtomicReference<JsonNode> received = new AtomicReference<>();
        server.createContext("/api/chat", exchange -> {
            received.set(mapper.readTree(exchange.getRequestBody()));
            respond(exchange, 200, OK);
        });
        LlmRequest request = request();
        request.setSystemPrompt("只使用证据");
        request.setUserPrompt("证据：营业至21:00");
        request.setMaxTokens(Integer.MAX_VALUE);
        request.setModel("not-the-configured-model");
        LlmResponse response = service(5000).chat(request);
        assertTrue(response.getSuccess());
        assertEquals("营业到晚上九点", response.getContent());
        assertEquals(15L, response.getEstimatedTokens().longValue());
        JsonNode body = received.get();
        assertEquals("local-qwen", body.path("model").asText());
        assertTrue(body.path("stream").isBoolean());
        assertFalse(body.path("stream").asBoolean());
        assertEquals("system", body.at("/messages/0/role").asText());
        assertEquals("几点关门？\n证据：营业至21:00", body.at("/messages/1/content").asText());
        assertEquals(1024, body.at("/options/num_predict").asInt());
    }

    @Test
    public void masksErrorsAndReleasesPermitAfterInvalidResponse() {
        server.createContext("/api/chat", exchange -> respond(exchange, 503, "private failure details"));
        LlmService service = service(5000);
        assertFallback(service.chat(request()), "UNAVAILABLE");
        server.removeContext("/api/chat");
        server.createContext("/api/chat", exchange -> respond(exchange, 200, "{\"done\":true}"));
        assertFallback(service.chat(request()), "INVALID_RESPONSE");
        assertFallback(service.chat(new LlmRequest()), "INVALID_INPUT");
        server.removeContext("/api/chat");
        server.createContext("/api/chat", exchange -> respond(exchange, 200, OK));
        assertTrue(service.chat(request()).getSuccess());
    }

    @Test
    public void rejectsExcessWorkImmediatelyAndRecovers() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/api/chat", exchange -> {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, OK);
        });
        LlmService service = service(5000);
        CompletableFuture<LlmResponse> first = CompletableFuture.supplyAsync(() -> service.chat(request()));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertFallback(service.chat(request()), "BUSY");
        } finally {
            release.countDown();
        }
        assertTrue(first.get(6, TimeUnit.SECONDS).getSuccess());
        assertTrue(service.chat(request()).getSuccess());
    }

    @Test
    public void stalledBodyCannotHoldTheCallingThread() {
        server.createContext("/api/chat", exchange -> {
            exchange.sendResponseHeaders(200, 64);
            exchange.getResponseBody().flush();
            // Leave the body unfinished until the server stops in teardown.
        });
        LlmResponse response = service(300).chat(request());
        assertFallback(response, "TIMEOUT");
        assertTrue(response.getLatencyMs() >= 250);
    }

    private LlmService service(int timeout) {
        return new LlmService(new OllamaLlmClient(mapper, baseUrl, "local-qwen", timeout, 1), new AiCallLogger());
    }

    private LlmRequest request() {
        LlmRequest request = new LlmRequest();
        request.setPrompt("几点关门？");
        return request;
    }

    private void assertFallback(LlmResponse response, String code) {
        assertFalse(response.getSuccess());
        assertEquals("fallback", response.getModel());
        assertEquals(code, response.getErrorMessage());
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (java.io.OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}

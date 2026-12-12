package com.hmdp.ai.client.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdp.ai.client.LlmClient;
import com.hmdp.ai.client.LlmException;
import com.hmdp.ai.dto.LlmRequest;
import com.hmdp.ai.dto.LlmResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.hmdp.ai.client.LlmException.Reason.*;

@Component
@ConditionalOnProperty(name = "hmdp.ai.provider", havingValue = "ollama")
public class OllamaLlmClient implements LlmClient {

    private final ObjectMapper mapper;
    private final HttpClient http;
    private final URI endpoint;
    private final String model;
    private final int timeoutMs;
    private final Semaphore permits;

    public OllamaLlmClient(ObjectMapper mapper,
                           @Value("${hmdp.ai.ollama.base-url:http://127.0.0.1:11434}") String baseUrl,
                           @Value("${hmdp.ai.ollama.model:qwen3:8b}") String model,
                           @Value("${hmdp.ai.ollama.timeout-ms:30000}") int timeoutMs,
                           @Value("${hmdp.ai.ollama.max-concurrent:2}") int maxConcurrent) {
        Assert.hasText(model, "Ollama model is required");
        Assert.isTrue(timeoutMs > 0 && maxConcurrent > 0, "Ollama limits must be positive");
        this.endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/api/chat");
        Assert.isTrue(endpoint.getHost() != null && ("http".equals(endpoint.getScheme())
                || "https".equals(endpoint.getScheme())), "Invalid Ollama base URL");
        this.mapper = mapper;
        this.model = model;
        this.timeoutMs = timeoutMs;
        this.permits = new Semaphore(maxConcurrent);
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.min(3000, timeoutMs)))
                .version(HttpClient.Version.HTTP_1_1).build();
    }

    @Override
    public LlmResponse chat(LlmRequest request) {
        if (!permits.tryAcquire()) {
            throw new LlmException(BUSY);
        }
        try {
            long start = System.nanoTime();
            HttpRequest post = HttpRequest.newBuilder(endpoint)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload(request).toString()))
                    .build();
            HttpResponse<byte[]> result = execute(post);
            if (result.statusCode() != 200) {
                throw new LlmException(UNAVAILABLE);
            }
            JsonNode response = mapper.readTree(result.body());
            JsonNode content = response.path("message").path("content");
            if (response.has("error") || !response.path("done").asBoolean()
                    || !content.isTextual() || !StringUtils.hasText(content.textValue())) {
                throw new LlmException(INVALID_RESPONSE);
            }
            long tokens = response.path("prompt_eval_count").asLong() + response.path("eval_count").asLong();
            return LlmResponse.success(content.textValue(), model,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), tokens);
        } catch (IOException e) {
            throw new LlmException(INVALID_RESPONSE);
        } finally {
            permits.release();
        }
    }

    private ObjectNode payload(LlmRequest request) {
        String prompt = Stream.of(request.getPrompt(), request.getUserPrompt())
                .filter(StringUtils::hasText).collect(Collectors.joining("\n"));
        String system = request.getSystemPrompt() == null ? "" : request.getSystemPrompt();
        if (prompt.isEmpty() || prompt.length() + system.length() > 32768) {
            throw new LlmException(INVALID_INPUT);
        }
        // Model selection belongs to the server: a caller cannot load a different model.
        ObjectNode body = mapper.createObjectNode().put("model", model).put("stream", false).put("think", false);
        ArrayNode messages = body.putArray("messages");
        if (StringUtils.hasText(system)) {
            messages.addObject().put("role", "system").put("content", system);
        }
        messages.addObject().put("role", "user").put("content", prompt);
        int tokens = request.getMaxTokens() == null ? 512 : request.getMaxTokens();
        double temperature = request.getTemperature() == null ? 0.2 : request.getTemperature();
        if (!Double.isFinite(temperature)) {
            throw new LlmException(INVALID_INPUT);
        }
        body.putObject("options").put("num_predict", Math.max(1, Math.min(1024, tokens)))
                .put("temperature", Math.max(0, Math.min(2, temperature)));
        return body;
    }

    private HttpResponse<byte[]> execute(HttpRequest request) {
        // Apply one deadline to both response headers and the complete body.
        CompletableFuture<HttpResponse<byte[]>> pending =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return pending.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new LlmException(TIMEOUT);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new LlmException(INTERRUPTED);
        } catch (ExecutionException e) {
            throw new LlmException(e.getCause() instanceof java.net.http.HttpTimeoutException
                    ? TIMEOUT : UNAVAILABLE);
        }
    }
}

package com.hmdp.dining.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.ResourceAccessException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class BailianGateway {
    private static final String EMBEDDINGS = "/compatible-mode/v1/embeddings";
    private static final String RERANK = "/compatible-api/v1/reranks";
    private static final long EMBEDDING_TIMEOUT_MS = 620;
    private final RestTemplate http;
    private final ObjectMapper json;
    private final HttpClient bounded = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(250)).build();
    private final String host, key, model;

    public BailianGateway(RestTemplateBuilder builder,ObjectMapper json,@Value("${dining.ai.host:https://dashscope.aliyuncs.com}") String host,
            @Value("${dining.ai.key:}") String key,@Value("${dining.ai.model:qwen-plus}") String model) {
        this.json=json;
        http=builder.setConnectTimeout(Duration.ofSeconds(4)).setReadTimeout(Duration.ofSeconds(30)).build();
        this.host=host;
        this.key=key;
        this.model=model;
    }

    public boolean enabled() { return !key.isBlank(); }

    private JsonNode call(String path,Map<String,Object> payload) {
        if (!enabled()) throw new IllegalArgumentException("客服模型尚未配置");
        HttpHeaders headers=new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(key);
        return http.postForObject(host+path,new HttpEntity<>(payload,headers),JsonNode.class);
    }

    private JsonNode callBounded(String path, Map<String,Object> payload, long allowedMs) {
        if (!enabled()) throw new IllegalArgumentException("客服模型尚未配置");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(host + path))
                    .timeout(Duration.ofMillis(allowedMs))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
                    .build();
            CompletableFuture<HttpResponse<String>> response = bounded.sendAsync(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            try {
                // Bound the full response, including a body that arrives in small chunks.
                HttpResponse<String> result = response.get(allowedMs, TimeUnit.MILLISECONDS);
                if (result.statusCode() / 100 != 2) throw new IllegalStateException("百炼返回 HTTP " + result.statusCode());
                return json.readTree(result.body());
            } finally {
                if (!response.isDone()) response.cancel(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResourceAccessException("限时请求被中断", new java.io.IOException(e));
        } catch (ExecutionException | TimeoutException e) {
            throw new ResourceAccessException("限时请求不可用", new java.io.IOException(e));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("百炼 JSON 无法解析", e);
        }
    }

    public JsonNode chat(List<?> messages,List<?> tools) {
        Map<String,Object> body=new HashMap<>();
        body.put("model",model);
        body.put("messages",messages);
        body.put("temperature",0);
        if (!tools.isEmpty()) body.put("tools",tools);
        JsonNode message=call("/compatible-mode/v1/chat/completions",body).at("/choices/0/message");
        if (message.isMissingNode()) throw new IllegalStateException("百炼没有返回消息");
        return message;
    }

    public JsonNode embed(String text) {
        return embedding(call(EMBEDDINGS, embeddingRequest(text)));
    }

    public JsonNode embedBounded(String text) {
        return embedding(callBounded(EMBEDDINGS, embeddingRequest(text), EMBEDDING_TIMEOUT_MS));
    }

    private Map<String,Object> embeddingRequest(String text) {
        return Map.of("model","text-embedding-v3","input",text,"dimensions",1024);
    }

    private JsonNode embedding(JsonNode response) {
        JsonNode vector=response.at("/data/0/embedding");
        if (!vector.isArray() || vector.size()!=1024) throw new IllegalStateException("向量维数不匹配");
        return vector;
    }

    public JsonNode rerank(String query,List<String> candidates,int limit) {
        return ranking(call(RERANK, rerankRequest(query,candidates,limit)));
    }

    public JsonNode rerankBounded(String query, List<String> candidates, int limit, long allowedMs) {
        return ranking(callBounded(RERANK, rerankRequest(query,candidates,limit), allowedMs));
    }

    private Map<String,Object> rerankRequest(String query,List<String> candidates,int limit) {
        return Map.of("model","qwen3-rerank","query",query,"documents",candidates,
                "top_n",Math.min(limit,candidates.size()));
    }

    private JsonNode ranking(JsonNode response) {
        JsonNode result=response.path("results");
        if (!result.isArray()) throw new IllegalStateException("百炼没有返回排序结果");
        return result;
    }
}

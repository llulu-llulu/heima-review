package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.ResourceAccessException;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.annotation.PreDestroy;

@Component
public class BailianGateway {
    private static final String EMBEDDINGS = "/compatible-mode/v1/embeddings";
    private static final String RERANK = "/compatible-api/v1/reranks";
    private static final long EMBEDDING_TIMEOUT_MS = 620;
    private final RestTemplate http;
    private final RestTemplate boundedHttp;
    private final ExecutorService boundedRequests = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "bailian-retrieval");
                thread.setDaemon(true);
                return thread;
            });
    private final String host, key, model;

    public BailianGateway(RestTemplateBuilder builder,@Value("${dining.ai.host:https://dashscope.aliyuncs.com}") String host,
            @Value("${dining.ai.key:}") String key,@Value("${dining.ai.model:qwen-plus}") String model) {
        http=builder.setConnectTimeout(Duration.ofSeconds(4)).setReadTimeout(Duration.ofSeconds(30)).build();
        boundedHttp=builder.setConnectTimeout(Duration.ofMillis(250)).setReadTimeout(Duration.ofSeconds(1)).build();
        this.host=host;
        this.key=key;
        this.model=model;
    }

    public boolean enabled() { return !key.isBlank(); }

    private JsonNode call(String path,Map<String,Object> payload) {
        return call(http, path, payload);
    }

    private JsonNode call(RestTemplate client, String path, Map<String,Object> payload) {
        if (!enabled()) throw new IllegalArgumentException("客服模型尚未配置");
        HttpHeaders headers=new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(key);
        return client.postForObject(host+path,new HttpEntity<>(payload,headers),JsonNode.class);
    }

    private JsonNode callBounded(String path, Map<String,Object> payload, long allowedMs) {
        if (!enabled()) throw new IllegalArgumentException("客服模型尚未配置");
        try {
            Future<JsonNode> response = boundedRequests.submit(() -> call(boundedHttp, path, payload));
            try {
                return response.get(allowedMs, TimeUnit.MILLISECONDS);
            } finally {
                if (!response.isDone()) response.cancel(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResourceAccessException("限时请求被中断", new IOException(e));
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException) throw (RuntimeException)e.getCause();
            throw new IllegalStateException("限时请求不可用", e);
        } catch (TimeoutException | RejectedExecutionException e) {
            throw new ResourceAccessException("限时请求超时或已达到并发上限", new IOException(e));
        }
    }

    @PreDestroy
    void closeBoundedRequests() {
        boundedRequests.shutdownNow();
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

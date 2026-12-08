package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import java.time.Duration;
import java.util.*;

@Component
public class BailianGateway {
    private final RestTemplate http;
    private final RestTemplate boundedEmbedding;
    private final RestTemplateBuilder requests;
    private final String host, key, model;

    public BailianGateway(RestTemplateBuilder builder,@Value("${dining.ai.host:https://dashscope.aliyuncs.com}") String host,
            @Value("${dining.ai.key:}") String key,@Value("${dining.ai.model:qwen-plus}") String model) {
        requests=builder;
        http=builder.setConnectTimeout(Duration.ofSeconds(4)).setReadTimeout(Duration.ofSeconds(30)).build();
        boundedEmbedding=builder.setConnectTimeout(Duration.ofMillis(250))
                .setReadTimeout(Duration.ofMillis(440)).build();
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
        return embed(http, text);
    }

    public JsonNode embedBounded(String text) {
        return embed(boundedEmbedding, text);
    }

    private JsonNode embed(RestTemplate client, String text) {
        JsonNode vector=call(client,"/compatible-mode/v1/embeddings",Map.of("model","text-embedding-v3","input",text,"dimensions",1024))
                .at("/data/0/embedding");
        if (!vector.isArray() || vector.size()!=1024) throw new IllegalStateException("向量维数不匹配");
        return vector;
    }

    public JsonNode rerank(String query,List<String> candidates,int limit) {
        return rerank(http, query, candidates, limit);
    }

    public JsonNode rerankBounded(String query, List<String> candidates, int limit, long allowedMs) {
        return rerank(boundedClient(allowedMs), query, candidates, limit);
    }

    private RestTemplate boundedClient(long allowedMs) {
        long connectMs = Math.min(100, allowedMs / 3);
        return requests.setConnectTimeout(Duration.ofMillis(connectMs))
                .setReadTimeout(Duration.ofMillis(allowedMs - connectMs)).build();
    }

    private JsonNode rerank(RestTemplate client, String query, List<String> candidates, int limit) {
        JsonNode result=call(client,"/compatible-api/v1/reranks",Map.of("model","qwen3-rerank","query",query,"documents",candidates,
                "top_n",Math.min(limit,candidates.size()))).path("results");
        if (!result.isArray()) throw new IllegalStateException("百炼没有返回排序结果");
        return result;
    }
}

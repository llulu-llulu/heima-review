package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.hmdp.dining.DiningCatalog;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
@Slf4j
public class DiningKnowledge {
    private final Cache<Map.Entry<Long,String>,JsonNode> queryEmbeddings = Caffeine.newBuilder()
            .maximumSize(512).expireAfterWrite(Duration.ofMinutes(5)).build();
    private static final long RERANK_WINDOW_MS = 700;
    private final DiningCatalog catalog;
    private final JdbcTemplate db;
    private final BailianGateway model;
    private final RestTemplate qdrant;
    private final String collection;
    private final boolean indexEnabled;
    @Value("${dining.retrieval-mode:auto}")
    private String retrievalMode = "auto";

    public DiningKnowledge(DiningCatalog catalog,JdbcTemplate db,BailianGateway model,RestTemplateBuilder builder,
            @Value("${dining.qdrant:http://localhost:6333}") String url,@Value("${dining.index-enabled:false}") boolean indexEnabled) {
        this.catalog=catalog;
        this.db=db;
        this.model=model;
        this.indexEnabled=indexEnabled;
        this.collection=url+"/collections/dining_knowledge_v1";
        this.qdrant=builder.setConnectTimeout(Duration.ofSeconds(3)).setReadTimeout(Duration.ofSeconds(8)).build();
    }

    Map<String,String> corpus(long shop) {
        Map<String,String> docs=new LinkedHashMap<>();
        for(Map<String,Object> sku:catalog.menu(shop))
            add(docs,shop,"sku-"+sku.get("id"),menuText(sku));
        for(Map<String,Object> row:db.queryForList("SELECT id,kind,body FROM dining_knowledge WHERE shop_id=? ORDER BY id",shop))
            add(docs,shop,row.get("kind")+"-"+row.get("id"),row.get("body").toString());
        return docs;
    }

    private void add(Map<String,String> docs,long shop,String source,String text) {
        // Content-addressed points let reads exclude deleted or superseded policies immediately.
        docs.put(documentId(shop, source, text), text);
    }

    private String documentId(long shop, String source, String text) {
        return UUID.nameUUIDFromBytes((shop + "/" + source + "/" + text).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private String menuText(Map<String,Object> sku) {
        return sku.get("name") + "：" + sku.get("description") + " 售价（分）" + sku.get("price_cents");
    }

    Optional<DiningPolicyAnswer.Reply> policyAnswer(long shop, String question, String previousReply) {
        Map<String,Map<String,String>> evidence = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        Map<String,String> types = Map.of("漏送退款", "refund", "送错退款", "refund", "夜间配送", "delivery", "包间", "faq");
        for (Map<String,Object> row : db.queryForList(
                "SELECT id,kind,body FROM dining_knowledge WHERE shop_id=? AND kind IN ('refund','delivery','faq')", shop)) {
            String text = row.get("body").toString();
            int delimiter = text.indexOf('。');
            if (delimiter < 0) continue;
            String label = text.substring(0, delimiter);
            String kind = row.get("kind").toString();
            if (!kind.equals(types.get(label))) continue;
            String id = documentId(shop, kind + "-" + row.get("id"), text);
            if (evidence.put(label, Map.of("documentId", id, "text", text)) != null) ambiguous.add(label);
        }
        ambiguous.forEach(evidence::remove);
        Optional<DiningPolicyAnswer.Reply> policy = DiningPolicyAnswer.from(question, evidence)
                .or(() -> DiningPolicyAnswer.materialFollowUp(question, previousReply, evidence));
        if (policy.isPresent() || !DiningPolicyAnswer.asksMenuPrice(question)) return policy;
        List<Map<String,Object>> matches = catalog.menu(shop).stream()
                .filter(sku -> question.contains(sku.get("name").toString()))
                .limit(2).collect(Collectors.toList());
        if (matches.size() != 1) return Optional.empty();
        Map<String,Object> sku = matches.get(0);
        String text = menuText(sku);
        String id = documentId(shop, "sku-" + sku.get("id"), text);
        return Optional.of(DiningPolicyAnswer.menuPrice(sku.get("name").toString(),
                ((Number)sku.get("price_cents")).longValue(), Map.of("documentId", id, "text", text)));
    }

    @Scheduled(initialDelay=10000,fixedDelayString="${dining.index-interval-ms:600000}")
    public void index() {
        if (!indexEnabled || !model.enabled()) return;
        try {
            qdrant.getForObject(collection,JsonNode.class);
        } catch (HttpClientErrorException.NotFound e) {
            qdrant.put(collection,Map.of("vectors",Map.of("size",1024,"distance","Cosine")));
        }
        for(Long shop:db.queryForList("SELECT shop_id FROM dining_sku UNION SELECT shop_id FROM dining_knowledge",Long.class)) {
            Map<String,String> docs=corpus(shop);
            if(docs.isEmpty()) continue;
            JsonNode existing=qdrant.postForObject(collection+"/points",Map.of("ids",docs.keySet(),"with_vector",false,"with_payload",false),JsonNode.class);
            for(JsonNode point:existing.path("result")) docs.remove(point.path("id").asText());
            for(Map.Entry<String,String> doc:docs.entrySet()) {
                Map<String,Object> point=Map.of("id",doc.getKey(),"vector",model.embed(doc.getValue()),"payload",Map.of("shopId",shop));
                qdrant.put(collection+"/points?wait=true",Map.of("points",List.of(point)));
            }
        }
    }

    public Map<String,Object> search(long shop,String query) {
        return search(shop,query,retrievalMode,5);
    }

    public Map<String,Object> search(long shop,String query,String mode,int limit) {
        if (!List.of("auto","bm25","dense","hybrid","rerank","adaptive","budgeted","hybrid-budgeted","hybrid-budgeted-cached").contains(mode) || limit<1 || limit>20)
            throw new IllegalArgumentException("无效的检索策略或条数");
        if(query==null || query.isBlank() || query.length()>1000) throw new IllegalArgumentException("查询内容无效");
        long started = System.nanoTime();
        boolean budgeted = "budgeted".equals(mode);
        boolean cached = "hybrid-budgeted-cached".equals(mode);
        boolean budgetedHybrid = cached || "hybrid-budgeted".equals(mode);
        boolean boundedEmbedding = budgeted || budgetedHybrid;
        Map<String,Long> timing = new LinkedHashMap<>();
        Map<String,String> docs=corpus(shop);
        List<String> lexical=HybridRanking.bm25(query,docs);
        List<String> ranked=lexical;
        String method="bm25";
        String stageName="embedding";
        Map<String,String> failure=Map.of();
        boolean rerankAttempted=false;
        boolean embeddingCacheHit=false;
        if(!"bm25".equals(mode) && model.enabled() && !docs.isEmpty()) {
            try {
                Map<String,Object> filter=Map.of("must",List.of(Map.of("has_id",docs.keySet())));
                long stage = System.nanoTime();
                JsonNode vector;
                try {
                    if (cached) {
                        Map.Entry<Long,String> key = Map.entry(shop, query);
                        vector = queryEmbeddings.getIfPresent(key);
                        embeddingCacheHit = vector != null;
                        if (!embeddingCacheHit) {
                            vector = model.embedBounded(query);
                            queryEmbeddings.put(key, vector);
                        }
                    } else {
                        vector = boundedEmbedding ? model.embedBounded(query) : model.embed(query);
                    }
                } finally {
                    timing.put("embedding", elapsedMs(stage));
                }
                stage = System.nanoTime();
                stageName = "qdrant";
                JsonNode points;
                try {
                    points = qdrant.postForObject(collection+"/points/search",
                            Map.of("vector",vector,"limit",20,"filter",filter),JsonNode.class);
                } finally {
                    timing.put("qdrant", elapsedMs(stage));
                }
                List<String> dense=new ArrayList<>();
                for(JsonNode point:points.path("result")) dense.add(point.get("id").asText());
                if(!dense.isEmpty()) {
                    if ("dense".equals(mode)) {
                        ranked=dense;
                        method="dense";
                    } else {
                        ranked=HybridRanking.fuse(lexical,dense);
                        method="bm25+dense+rrf";
                        if ((budgeted || "adaptive".equals(mode)) && !lexical.isEmpty() && lexical.get(0).equals(dense.get(0))) {
                            method += "+agreement";
                        } else if (!budgetedHybrid && !"hybrid".equals(mode)) {
                            long remainingMs = RERANK_WINDOW_MS - elapsedMs(started);
                            if (budgeted && remainingMs < 50) {
                                method += "+budget";
                            } else {
                                int candidateCount = budgeted ? Math.min(ranked.size(), Math.max(10, limit)) : ranked.size();
                                List<String> candidates = ranked.subList(0, candidateCount).stream().map(docs::get).collect(Collectors.toList());
                                List<String> reranked = new ArrayList<>();
                                rerankAttempted = true;
                                stage = System.nanoTime();
                                stageName = "reranking";
                                try {
                                    JsonNode scores = budgeted ? model.rerankBounded(query, candidates, limit, remainingMs)
                                            : model.rerank(query, candidates, limit);
                                    for (JsonNode item : scores) {
                                        int index = item.path("index").asInt(-1);
                                        if (index < 0 || index >= candidateCount) throw new IllegalStateException("重排文档下标无效");
                                        reranked.add(ranked.get(index));
                                    }
                                    if (!reranked.isEmpty()) {
                                        ranked = reranked;
                                        method += "+rerank";
                                    }
                                } finally {
                                    timing.put("reranking", elapsedMs(stage));
                                }
                            }
                        }
                    }
                }
            } catch (RestClientException | IllegalStateException e) {
                if (boundedEmbedding && "bm25".equals(method) && canDegrade(e)) method += "+budget";
                failure=Map.of("stage",stageName,"exception",NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName());
                log.warn("Dining retrieval fallback: {}",e.getClass().getSimpleName());
            }
        }
        List<Map<String,String>> hits=ranked.stream().limit(limit).map(id->Map.of("documentId",id,"text",docs.get(id))).collect(Collectors.toList());
        return Map.of("strategy",method,"references",hits,"rerankAttempted",rerankAttempted,"stageMs",timing,
                "retrievalFailure",failure,"embeddingCacheHit",embeddingCacheHit);
    }

    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private static boolean canDegrade(RuntimeException failure) {
        return failure instanceof ResourceAccessException
                || failure instanceof HttpServerErrorException
                || (failure instanceof HttpClientErrorException
                    && ((HttpClientErrorException)failure).getStatusCode() == HttpStatus.TOO_MANY_REQUESTS);
    }
}

package com.hmdp.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdp.ai.dto.KnowledgeDocument;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Shop;
import com.hmdp.entity.Voucher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Immutable after construction. No database connections or per-visitor state. */
final class PublicCatalog {
    private final Map<Long, JsonNode> shops = new LinkedHashMap<>();
    private final List<JsonNode> vouchers = new ArrayList<>();
    private final List<JsonNode> blogs = new ArrayList<>();
    private final List<JsonNode> types = new ArrayList<>();
    private final ShopSearchIndex index;

    PublicCatalog(JsonNode data) {
        List<Shop> shopDocs = new ArrayList<>();
        List<Blog> notes = new ArrayList<>();
        List<Voucher> coupons = new ArrayList<>();
        for (JsonNode row : data.required("types")) {
            types.add(project(row, "id", "name"));
        }
        for (JsonNode row : data.required("shops")) {
            JsonNode shop = project(row, "id", "name", "typeId", "area", "address", "images", "x",
                    "y", "avgPrice", "score", "sold", "comments", "openHours");
            long id = shop.get("id").longValue();
            if (shops.put(id, shop) != null) throw new IllegalArgumentException("Duplicate shop");
            shopDocs.add(new Shop().setId(id).setTypeId(shop.get("typeId").longValue())
                    .setName(shop.get("name").asText()).setArea(shop.get("area").asText())
                    .setAddress(shop.get("address").asText()).setOpenHours(shop.get("openHours").asText())
                    .setScore(shop.get("score").intValue()).setAvgPrice(shop.get("avgPrice").longValue()));
        }
        for (JsonNode row : data.required("vouchers")) {
            JsonNode voucher = project(row, "id", "shopId", "title", "subTitle", "rules", "payValue",
                    "actualValue", "type");
            long shopId = voucher.get("shopId").longValue();
            if (voucher.get("type").intValue() != 0 || !shops.containsKey(shopId)) {
                throw new IllegalArgumentException("Only sample vouchers from the catalog are allowed");
            }
            vouchers.add(voucher);
            coupons.add(new Voucher().setId(voucher.get("id").longValue()).setShopId(shopId)
                    .setTitle(voucher.get("title").asText()).setSubTitle(voucher.get("subTitle").asText())
                    .setRules(voucher.get("rules").asText()));
        }
        for (JsonNode row : data.required("blogs")) {
            JsonNode blog = project(row, "id", "shopId", "name", "title", "content", "images",
                    "liked", "createTime");
            long shopId = blog.get("shopId").longValue();
            if (!shops.containsKey(shopId)) throw new IllegalArgumentException("Unknown blog shop");
            blogs.add(blog);
            notes.add(new Blog().setId(blog.get("id").longValue()).setShopId(shopId)
                    .setTitle(blog.get("title").asText()).setContent(blog.get("content").asText()));
        }
        index = new ShopSearchIndex(shopDocs, coupons, notes);
    }

    private static ObjectNode project(JsonNode row, String... keys) {
        ObjectNode result = ((ObjectNode) row).objectNode();
        for (String key : keys) result.set(key, row.required(key).requireNonNull());
        return result;
    }

    private static final Pattern SHOP = Pattern.compile("/api/shop/[1-9][0-9]{0,8}");
    private static final Pattern COUPONS = Pattern.compile("/api/voucher/list/[1-9][0-9]{0,8}");

    Object read(String path, Map<String, String> q) {
        if (SHOP.matcher(path).matches() || COUPONS.matcher(path).matches()) {
            long id = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
            if (!shops.containsKey(id)) throw new NoSuchElementException();
            if (path.startsWith("/api/shop/")) return shops.get(id);
            return vouchers.stream().filter(v -> v.get("shopId").longValue() == id).collect(Collectors.toList());
        }
        int page = Integer.parseInt(q.getOrDefault("current", "1"));
        if (page < 1 || page > 1000) throw new IllegalArgumentException();
        switch (path) {
            case "/api/shop-type/list": return types;
            case "/api/blog/hot": return blogs.stream().skip(10L * (page - 1)).limit(10).collect(Collectors.toList());
            case "/api/shop/of/name":
                String name = q.getOrDefault("name", "").trim().toLowerCase(Locale.ROOT);
                if (name.length() > 100) throw new IllegalArgumentException();
                return shops.values().stream().filter(s -> s.get("name").asText().toLowerCase(Locale.ROOT).contains(name))
                        .skip(10L * (page - 1)).limit(10).collect(Collectors.toList());
            case "/api/shop/of/type":
                int type = Integer.parseInt(q.getOrDefault("typeId", ""));
                if (type < 1 || type > 10) throw new IllegalArgumentException();
                List<JsonNode> results = shops.values().stream().filter(s -> s.get("typeId").intValue() == type)
                        .collect(Collectors.toList());
                if (q.containsKey("x") || q.containsKey("y")) {
                    double x = Double.parseDouble(q.getOrDefault("x", ""));
                    double y = Double.parseDouble(q.getOrDefault("y", ""));
                    if (!Double.isFinite(x) || !Double.isFinite(y) || Math.abs(x) > 180 || Math.abs(y) > 90) {
                        throw new IllegalArgumentException();
                    }
                    // Never put a visitor's coordinates or computed distances in the shared catalog.
                    results.replaceAll(shop -> ((ObjectNode) shop).deepCopy().put("distance", distance(shop, x, y)));
                    results.sort(Comparator.comparingDouble(s -> s.get("distance").doubleValue()));
                }
                return results.stream().skip(5L * (page - 1)).limit(5).collect(Collectors.toList());
            default: throw new NoSuchElementException();
        }
    }

    private static double distance(JsonNode shop, double x, double y) {
        double b = Math.toRadians(shop.get("y").doubleValue());
        double a = Math.toRadians(y);
        double d = Math.toRadians(shop.get("x").doubleValue() - x);
        double h = Math.pow(Math.sin((a - b) / 2), 2) + Math.cos(a) * Math.cos(b) * Math.pow(Math.sin(d / 2), 2);
        return 12742 * Math.asin(Math.sqrt(Math.min(1, h)));
    }

    private static int integer(JsonNode body, String key, int fallback, int max) {
        if (!body.has(key)) return fallback;
        JsonNode value = body.get(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1 || value.intValue() > max) {
            throw new IllegalArgumentException();
        }
        return value.intValue();
    }

    Object answer(boolean recommend, JsonNode body) {
        String input = recommend ? "query" : "question";
        String count = recommend ? "maxCandidates" : "limit";
        Set<String> keys = Set.of(input, count, "typeId");
        if (body == null || !body.isObject() || !body.path(input).isTextual()) throw new IllegalArgumentException();
        body.fieldNames().forEachRemaining(k -> {
            if (!keys.contains(k)) throw new IllegalArgumentException();
        });
        String question = body.get(input).textValue();
        if (question.isBlank() || question.length() > 300) throw new IllegalArgumentException();
        int limit = integer(body, count, 5, 20);
        int type = integer(body, "typeId", 0, 10);
        if (recommend) return recommend(question, type, limit);
        List<KnowledgeDocument> docs = index.search(question, type == 0 ? null : (long) type, limit);
        Map<String, String> evidence = new LinkedHashMap<>();
        docs.forEach(doc -> evidence.put(doc.getDocId(), doc.getContent()));
        return Map.of("answer", docs.isEmpty() ? "样例资料里没有匹配的信息。试试店名、商圈或优惠券名称。" :
                        "查到的首条资料为「" + docs.get(0).getTitle() + "」。\n" + docs.get(0).getContent(),
                "needMoreInfo", docs.isEmpty(), "references", evidence.keySet(), "evidence", evidence,
                "model", "本地索引 · 资料摘录");
    }

    private static final Pattern DINING = Pattern.compile("聚餐|约饭|吃饭|美食|早餐|午餐|晚餐|晚饭|餐厅|火锅|餐馆");

    private Map<String, Object> recommend(String question, int selectedType, int limit) {
        boolean dining = selectedType == 0 && DINING.matcher(question).find();
        int type = dining ? 1 : selectedType;
        boolean wantsCoupon = question.contains("优惠") || question.contains("券");
        Set<Long> couponIds = vouchers.stream().map(v -> v.get("shopId").longValue()).collect(Collectors.toSet());
        Set<Long> hits = index.search(question, type == 0 ? null : (long) type, 20).stream()
                .filter(doc -> "shop".equals(doc.getDocType())).map(KnowledgeDocument::getSourceId)
                .collect(Collectors.toSet());
        List<JsonNode> picks = shops.values().stream()
                .filter(s -> type == 0 || s.get("typeId").intValue() == type)
                .filter(s -> !wantsCoupon || couponIds.contains(s.get("id").longValue()))
                .filter(s -> hits.isEmpty() || hits.contains(s.get("id").longValue()))
                .sorted(Comparator.comparingInt((JsonNode s) -> s.get("score").intValue())
                        .thenComparingInt(s -> s.get("sold").intValue()).reversed())
                .limit(limit).collect(Collectors.toList());
        String scope = hits.isEmpty() ? (dining ? "按用餐场景筛选美食类店铺。" : "按当前分类筛选样例店铺。")
                : "根据匹配到的店铺资料筛选。";
        return Map.of("answer", picks.isEmpty() ? "当前条件下没有匹配的样例店铺。" :
                        scope + (wantsCoupon ? "仅展示有优惠券的店铺。" : "") + "按评分、销量从高到低排列。",
                "recommendedShops", picks, "model", "本地规则推荐");
    }
}

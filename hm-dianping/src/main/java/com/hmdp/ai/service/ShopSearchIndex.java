package com.hmdp.ai.service;

import com.hmdp.ai.dto.KnowledgeDocument;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Shop;
import com.hmdp.entity.Voucher;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A process-local inverted index. No database entity or mutable result escapes the snapshot. */
final class ShopSearchIndex {
    private static final Pattern WORD = Pattern.compile("\\p{IsHan}+|[a-z0-9]+");
    private static final Pattern FILLER = Pattern.compile(
            "请问|帮我|推荐|适合|附近|周边|晚上|吃饭|一家|一下|有没有|有哪些|哪里|哪家|怎么用|怎么样|怎么|多少|什么|可以|几点|[的呢吗啊]");
    private static final Pattern FIELD = Pattern.compile(
            "营业时间|营业|地址|评分|人均|代金券|优惠券|优惠|探店|笔记");

    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, List<Entry>> postings = new HashMap<>();

    ShopSearchIndex(List<Shop> shops, List<Voucher> vouchers, List<Blog> blogs) {
        Map<Long, Shop> byId = new HashMap<>();
        for (Shop shop : shops) {
            byId.put(shop.getId(), shop);
            add("shop", shop.getId(), shop, shop.getName(), join(shop.getName(), shop.getArea(),
                    label("地址", shop.getAddress()), label("营业时间", shop.getOpenHours()),
                    shop.getScore() == null ? null : "评分" + shop.getScore() / 10.0,
                    shop.getAvgPrice() == null ? null : "人均" + shop.getAvgPrice() + "元"), shop.getArea());
        }
        for (Voucher voucher : vouchers) {
            Shop shop = byId.get(voucher.getShopId());
            add("voucher", voucher.getId(), shop, voucher.getTitle(),
                    join(shop == null ? null : shop.getName(), "优惠券", voucher.getTitle(), voucher.getSubTitle(),
                            voucher.getRules()), "shop:" + voucher.getShopId(), "优惠");
        }
        for (Blog blog : blogs) {
            Shop shop = byId.get(blog.getShopId());
            add("blog", blog.getId(), shop, blog.getTitle(),
                    join(shop == null ? null : shop.getName(), "探店笔记", blog.getTitle(), blog.getContent()),
                    "shop:" + blog.getShopId(), "探店");
        }
    }

    private void add(String type, Long id, Shop shop, String title, String content, String... tags) {
        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setDocId(type + ":" + id);
        doc.setDocType(type);
        doc.setSourceId(id);
        doc.setTitle(title);
        doc.setContent(content);
        Long typeId = shop == null ? null : shop.getTypeId();
        List<String> labels = new ArrayList<>();
        labels.add(type);
        if (typeId != null) {
            labels.add("type:" + typeId);
        }
        Arrays.stream(tags).filter(ShopSearchIndex::hasText).forEach(labels::add);
        doc.setTags(labels);
        Entry entry = new Entry(doc, typeId);
        entries.add(entry);
        for (String token : terms(content)) {
            postings.computeIfAbsent(token, key -> new ArrayList<>()).add(entry);
        }
    }

    List<KnowledgeDocument> documents() {
        return entries.stream().map(entry -> entry.copy(null)).collect(Collectors.toList());
    }

    List<KnowledgeDocument> search(String question, Long typeId, int limit) {
        if (!hasText(question)) {
            return Collections.emptyList();
        }
        String query = FILLER.matcher(question).replaceAll(" ");
        Set<String> subject = terms(FIELD.matcher(query).replaceAll(" "));
        Set<String> tokens = new HashSet<>(subject);
        FIELD.matcher(query).results().forEach(field -> tokens.addAll(terms(field.group())));
        // Generic fields can rank a candidate, but cannot on their own match a named shop.
        if (subject.isEmpty()) {
            subject = tokens;
        }
        Map<Entry, Match> matches = new HashMap<>();
        int best = 0;
        for (String token : tokens) {
            for (Entry entry : postings.getOrDefault(token, Collections.emptyList())) {
                if (typeId != null && !typeId.equals(entry.typeId)) {
                    continue;
                }
                Match match = matches.computeIfAbsent(entry, key -> new Match());
                if (subject.contains(token)) {
                    best = Math.max(best, ++match.subjectHits);
                    match.score += entry.titleTerms.contains(token) ? 3 : 1;
                } else {
                    // Within the same subject, matching the requested field outranks any title bonus.
                    match.score += 3 * subject.size();
                }
            }
        }
        if (best == 0 || best * 2 < subject.size()) {
            return Collections.emptyList();
        }
        int requiredHits = best;
        return matches.entrySet().stream()
                .filter(hit -> hit.getValue().subjectHits == requiredHits)
                .map(hit -> hit.getKey().copy(hit.getValue().score))
                .sorted(Comparator.comparing(KnowledgeDocument::getScore).reversed()
                        .thenComparing(KnowledgeDocument::getDocId))
                .limit(Math.max(1, Math.min(limit, 20)))
                .collect(Collectors.toList());
    }

    private static Set<String> terms(String text) {
        Set<String> terms = new HashSet<>();
        if (text == null) {
            return terms;
        }
        Matcher matcher = WORD.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String word = matcher.group();
            if (word.charAt(0) < 128) {
                terms.add(word);
            } else {
                int[] codePoints = word.codePoints().toArray();
                for (int i = 1; i < codePoints.length; i++) {
                    terms.add(new String(codePoints, i - 1, 2));
                }
            }
        }
        return terms;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String join(String... values) {
        return Arrays.stream(values).filter(ShopSearchIndex::hasText).collect(Collectors.joining(" "));
    }

    private static String label(String field, String value) {
        return hasText(value) ? field + value : null;
    }

    private static final class Match {
        private int subjectHits;
        private double score;
    }

    private static final class Entry {
        private final KnowledgeDocument doc;
        private final Long typeId;
        private final Set<String> titleTerms;

        Entry(KnowledgeDocument doc, Long typeId) {
            this.doc = doc;
            this.typeId = typeId;
            this.titleTerms = terms(doc.getTitle());
        }

        KnowledgeDocument copy(Double score) {
            KnowledgeDocument result = new KnowledgeDocument();
            result.setDocId(doc.getDocId());
            result.setDocType(doc.getDocType());
            result.setSourceId(doc.getSourceId());
            result.setTitle(doc.getTitle());
            result.setContent(doc.getContent());
            result.setTags(new ArrayList<>(doc.getTags()));
            result.setScore(score);
            return result;
        }
    }
}

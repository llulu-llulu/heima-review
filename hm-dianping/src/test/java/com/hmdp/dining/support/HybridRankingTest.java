package com.hmdp.dining.support;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class HybridRankingTest {
    @Test public void ChineseMenuAndRefundIntentFindRelevantDocuments() {
        Map<String,String> docs=Map.of("menu","番茄鸡蛋饭含鸡蛋","policy","未支付订单可以取消退款");
        assertEquals("menu",HybridRanking.bm25("鸡蛋",docs).get(0));
        assertEquals("policy",HybridRanking.bm25("退款",docs).get(0));
        assertTrue(HybridRanking.bm25("火星",docs).isEmpty());
    }
    @Test public void sharedCandidateIsFusedOnce() {
        assertEquals(List.of("b","a","c"),HybridRanking.fuse(List.of("a","b"),List.of("b","c")));
    }
}

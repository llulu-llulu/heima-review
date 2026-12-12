package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.dining.DiningCatalog;
import com.hmdp.dining.DiningOrderService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class DiningAssistantTest {
    @Mock private BailianGateway model;
    @Mock private DiningKnowledge knowledge;
    @Mock private DiningCatalog catalog;
    @Mock private DiningOrderService orders;
    @Mock private StringRedisTemplate redis;
    @Mock private ListOperations<String,String> history;
    @Mock private RedissonClient locks;
    @Mock private RLock lock;
    private final ObjectMapper json = new ObjectMapper();
    private final JsonNode reply = json.createObjectNode().put("content", "请提供订单号。");
    private DiningAssistant assistant;

    @Before public void setup() {
        assistant = new DiningAssistant(model, knowledge, catalog, orders, json, redis, locks);
        when(model.enabled()).thenReturn(true);
        when(locks.getLock(anyString())).thenReturn(lock);
        when(lock.tryLock()).thenReturn(true);
        when(redis.opsForList()).thenReturn(history);
    }

    private Map<String,Object> call(String name, String arguments) {
        return Map.of("id", "opaque-call-id", "function", Map.of("name", name, "arguments", arguments));
    }

    @Test public void ordinaryChatKeepsTheOriginalResponseFields() {
        JsonNode lookup = json.valueToTree(Map.of("tool_calls", List.of(call("queryShop", "{}"))));
        when(model.chat(anyList(), anyList())).thenReturn(lookup, reply);
        Map<String,Object> data = assistant.chat(7, 1, "example", "门店在哪？");
        assertEquals(Set.of("answer", "references", "pendingReservations"), data.keySet());
        verify(catalog).slots(1);
    }

    @Test public void policyShortcutReportsZeroCalls() {
        ReflectionTestUtils.setField(assistant, "benchmarkEnabled", true);
        when(knowledge.policyAnswer(1, "价格", "")).thenReturn(Optional.of(
                DiningPolicyAnswer.menuPrice("米饭", 1800, Map.of("documentId", "menu"))));
        Map<String,Object> data = assistant.chat(7, 1, "example", "价格");
        assertEquals(Map.of("modelCalls", 0, "tools", List.of()), data.get("benchmark"));
        verify(model, never()).chat(anyList(), anyList());
    }

    @Test public void reportsOnlyDispatchedToolNamesAndCountsEachRoundWithinOneTurn() {
        ReflectionTestUtils.setField(assistant, "benchmarkEnabled", true);
        JsonNode first = json.valueToTree(Map.of("tool_calls", List.of(
                call("untrusted-name", "{}"), call("queryShop", "{"),
                call("queryMyOrder", "{\"orderId\":\"private-id\"}"))));
        JsonNode second = json.valueToTree(Map.of("tool_calls", List.of(
                call("queryShop", "{}"), call("searchKnowledge", "{\"query\":\"退款\"}"))));
        when(model.chat(anyList(), anyList())).thenReturn(first, second, reply, reply);
        when(orders.get(7, "private-id")).thenThrow(new IllegalArgumentException("订单不存在"));
        when(knowledge.search(1, "退款")).thenReturn(Map.of("references", List.of()));

        Map<String,Object> data = assistant.chat(7, 1, "example", "查单");
        assertEquals(Map.of("modelCalls", 3, "tools", List.of("queryMyOrder", "queryShop", "searchKnowledge")),
                data.get("benchmark"));
        verify(orders).get(7, "private-id");
        verify(catalog).slots(1);
        verify(knowledge).search(1, "退款");
        Map<String,Object> next = assistant.chat(7, 1, "example", "再查一次");
        assertEquals(Map.of("modelCalls", 1, "tools", List.of()), next.get("benchmark"));
    }
}

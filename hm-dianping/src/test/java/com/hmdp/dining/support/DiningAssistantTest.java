package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.dining.DiningCatalog;
import com.hmdp.dining.DiningOrderService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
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
    @Mock private ValueOperations<String,String> values;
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
        assertEquals(reply.get("content").asText(), data.get("answer"));
        verify(catalog).slots(1);
    }

    @Test public void pendingReservationUsesTheValidatedSlotInTheReplyAndHistory() throws Exception {
        when(redis.opsForValue()).thenReturn(values);
        when(catalog.shop(1)).thenReturn(Map.of("address", "测试路1号", "open_hours", "10:00-20:00"));
        JsonNode calls = json.valueToTree(Map.of("tool_calls", List.of(
                call("queryShop", "{}"),
                call("prepareReservation", "{\"slot\":\"2026-12-13T18:00\",\"guests\":2}"))));
        when(model.chat(anyList(), anyList())).thenReturn(calls,
                json.createObjectNode().put("content", "已成功预约星期六 19:00 的 3 人座位。"));
        Map<String,Object> data = assistant.chat(7, 1, "example", "请为我预订两个位置。");
        String expected = "预约待确认\n2026-12-13 18:00（星期日），2 人\n尚未占座，请在页面确认所需时段。";
        assertEquals(expected, data.get("answer"));
        JsonNode pending = json.valueToTree(data.get("pendingReservations"));
        assertEquals(1, pending.size());
        assertEquals(36, pending.at("/0/token").asText().length());
        assertEquals("2026-12-13T18:00", pending.at("/0/details/slot").asText());
        verify(catalog).validateSlot(1, "2026-12-13T18:00", 2);
        verify(catalog, never()).book(anyLong(), anyLong(), anyString(), anyInt());
        ArgumentCaptor<String> saved = ArgumentCaptor.forClass(String.class);
        verify(history).rightPushAll(anyString(), anyString(), saved.capture());
        assertEquals(expected, json.readTree(saved.getValue()).get("content").asText());
    }

    @Test public void multipleProposalsRetainRequestedFactsAndReferencesEvenWithoutModelText() {
        when(redis.opsForValue()).thenReturn(values);
        when(catalog.shop(1)).thenReturn(Map.of("address", "测试路1号", "open_hours", "10:00-20:00"));
        when(orders.get(7, "order-1")).thenReturn(Map.of("id", "order-1", "status", "PAID", "total_cents", 5800));
        List<?> references = List.of(Map.of("documentId", "refund", "text", "退款请联系门店。"));
        when(knowledge.search(1, "退款")).thenReturn(Map.of("references", references));
        JsonNode first = json.valueToTree(Map.of("tool_calls", List.of(
                call("queryShop", "{}"), call("queryMyOrder", "{\"orderId\":\"order-1\"}"),
                call("searchKnowledge", "{\"query\":\"退款\"}"),
                call("prepareReservation", "{\"slot\":\"2026-12-13T18:00\",\"guests\":2}"))));
        JsonNode second = json.valueToTree(Map.of("tool_calls", List.of(
                call("prepareReservation", "{\"slot\":\"2026-12-14T19:30\",\"guests\":4}"))));
        when(model.chat(anyList(), anyList())).thenReturn(first, second, json.createObjectNode());
        Map<String,Object> data = assistant.chat(7, 1, "example", "准备两种预约方案，另查地址、退款规则和订单 order-1 的金额。");
        assertEquals("预约待确认\n2026-12-13 18:00（星期日），2 人\n2026-12-14 19:30（星期一），4 人"
                + "\n尚未占座，请在页面确认所需时段。\n门店地址为测试路1号。\n订单金额为 5800 分。\n相关门店资料见下方引用。",
                data.get("answer"));
        assertEquals(2, ((List<?>) data.get("pendingReservations")).size());
        assertEquals(references, data.get("references"));
    }

    @Test public void equivalentLocalSlotFormsUseTheCatalogMinuteWithoutRounding() {
        when(redis.opsForValue()).thenReturn(values);
        JsonNode calls = json.valueToTree(Map.of("tool_calls", List.of(
                call("prepareReservation", "{\"slot\":\"2026-12-13 18:00:00\",\"guests\":2}"),
                call("prepareReservation", "{\"slot\":\"2026-12-14T19:30:00.000\",\"guests\":3}"))));
        when(model.chat(anyList(), anyList())).thenReturn(calls, reply);
        Map<String,Object> data = assistant.chat(7, 1, "example", "请准备两种预约方案。");
        JsonNode pending = json.valueToTree(data.get("pendingReservations"));
        assertEquals("2026-12-13T18:00", pending.at("/0/details/slot").asText());
        assertEquals("2026-12-14T19:30", pending.at("/1/details/slot").asText());
        verify(catalog).validateSlot(1, "2026-12-13T18:00", 2);
        verify(catalog).validateSlot(1, "2026-12-14T19:30", 3);
    }

    @Test public void invalidDatesOffsetsAndPartialMinutesNeverGenerateAProposal() {
        JsonNode calls = json.valueToTree(Map.of("tool_calls", List.of(
                call("prepareReservation", "{\"slot\":\"2026-02-30T18:00\",\"guests\":2}"),
                call("prepareReservation", "{\"slot\":\"2026-12-13T18:00:01\",\"guests\":2}"),
                call("prepareReservation", "{\"slot\":\"2026-12-13T18:00:00.001\",\"guests\":2}"),
                call("prepareReservation", "{\"slot\":\"2026-12-13T18:00+08:00\",\"guests\":2}"),
                call("prepareReservation", "{\"slot\":\"2026-12-13T18:00\",\"guests\":2.5}"))));
        when(model.chat(anyList(), anyList())).thenReturn(calls, reply);
        Map<String,Object> data = assistant.chat(7, 1, "example", "请检查可预约时段。");
        assertEquals(List.of(), data.get("pendingReservations"));
        verify(catalog, never()).validateSlot(anyLong(), anyString(), anyInt());
        verify(redis, never()).opsForValue();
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

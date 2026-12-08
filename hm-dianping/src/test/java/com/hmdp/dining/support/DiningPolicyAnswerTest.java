package com.hmdp.dining.support;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

public class DiningPolicyAnswerTest {
    private final String missing = "漏送退款。签收后120分钟内登记，提供订单号、纸质小票和开袋视频。";
    private final String wrong = "送错退款。核实后补送，可拆封拍照，但须保持餐品未食用。";
    private final Map<String,Map<String,String>> docs = Map.of(
            "漏送退款", Map.of("documentId", "missing", "text", missing),
            "送错退款", Map.of("documentId", "wrong", "text", wrong),
            "夜间配送", Map.of("documentId", "delivery", "text",
                    "夜间配送。周一至周五配送到19:50，周六、周日到20:20。"));

    @Test public void returnsVerbatimEvidenceForAfterSalesCases() {
        DiningPolicyAnswer.Reply missingReply = DiningPolicyAnswer.from("菜没送齐，除了录像和订单编号还要哪张纸？", docs).orElseThrow();
        assertEquals(missing, missingReply.answer);
        assertEquals("missing", missingReply.references.get(0).get("documentId"));
        assertEquals(wrong, DiningPolicyAnswer.from("错送餐品拍照前能先尝一口吗？", docs).orElseThrow().answer);
        assertEquals(wrong, DiningPolicyAnswer.from("收到的菜和订单对不上，核实以后有什么补救？", docs).orElseThrow().answer);
    }

    @Test public void asksForDayAndDoesNotConfuseOrderLookupWithPolicy() {
        assertTrue(DiningPolicyAnswer.from("今天配送几点截止？我问的是下次来吃这天。", docs)
                .orElseThrow().answer.contains("哪一天"));
        assertTrue(DiningPolicyAnswer.from("餐收到了有问题，售后最晚多久申请？", docs)
                .orElseThrow().answer.contains("漏送还是送错"));
        assertTrue(DiningPolicyAnswer.from("帮我查一下我的那单到哪一步了。", docs).isEmpty());
    }

    @Test public void materialFollowUpReusesOnlyTheCurrentOriginalPolicyEvidence() {
        Map<String,Map<String,String>> evidence = Map.of("漏送退款",
                Map.of("documentId", "new-document", "text", "漏送退款。须提供取餐码和外袋标签。"));
        String active = evidence.get("漏送退款").get("text");
        assertEquals("new-document", DiningPolicyAnswer.materialFollowUp("还需要我交取餐码吗？", active, evidence)
                .orElseThrow().references.get(0).get("documentId"));
        assertTrue(DiningPolicyAnswer.materialFollowUp("还需要我交取餐码吗？", "漏送退款。旧规则。", evidence).isEmpty());
        assertTrue(DiningPolicyAnswer.materialFollowUp("还需要我交照片吗？", active, evidence).isEmpty());
    }
}

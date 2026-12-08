package com.hmdp.dining.support;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DiningPolicyAnswer {
    private static final Pattern REFUND = Pattern.compile("售后|退款|退钱|退回|材料|凭证|申请|反馈|报备|登记|补救|哪张|照片|拍照|录像|视频|小票|多久|最晚|时限|多长时间");
    private static final Pattern MISSING_ITEM = Pattern.compile("漏送|少送|缺餐|漏掉|没送齐|没有送齐|没给|没送|少了|只收到");
    private static final Pattern WRONG_ITEM = Pattern.compile("送错|错送|给了别的|是别的菜|给成|送成|点.{1,12}却给|完全不同|菜.{0,5}和订单对不上|拍照前");
    private static final Pattern DELIVERY = Pattern.compile("配送|送餐|送到家|送上门|送餐上门|自提|取餐方式");
    private static final Pattern DELIVERY_RULE = Pattern.compile("截止|几点|最迟|最晚|最后|什么时候|什么时间|结束|晚上|夜间|自提|取餐方式");
    private static final Pattern PRIVATE_ROOM = Pattern.compile("包间|包厢|包房|独立.{0,4}房间");
    private static final Pattern FUTURE_DAY = Pattern.compile("下次|那天|当天");
    private static final Pattern DAY = Pattern.compile("周[一二三四五六日末]|星期[一二三四五六日天]|礼拜[一二三四五六日天]|工作日|[0-9]{1,2}月[0-9]{1,2}[日号]");
    private static final Pattern PRICE = Pattern.compile("多少钱|多少元|售价|单价|价格|怎么收费");
    private static final Pattern FOLLOW_UP_MATERIAL = Pattern.compile("(?:还|也)需要.{0,12}(取餐码|订单号|外袋标签|外封签|小票|照片|视频|打印单)");

    private DiningPolicyAnswer() {}

    static Optional<Reply> from(String question, Map<String,Map<String,String>> evidence) {
        boolean missing = MISSING_ITEM.matcher(question).find();
        boolean wrong = WRONG_ITEM.matcher(question).find();
        if ((missing || wrong || question.contains("售后")) && REFUND.matcher(question).find()) {
            if (missing == wrong) {
                return evidence.containsKey("漏送退款") || evidence.containsKey("送错退款")
                        ? Optional.of(new Reply("请问您遇到的是漏送还是送错？", List.of())) : Optional.empty();
            }
            return quote(evidence, missing ? "漏送退款" : "送错退款");
        }
        if (DELIVERY.matcher(question).find() && DELIVERY_RULE.matcher(question).find()) {
            Map<String,String> source = evidence.get("夜间配送");
            if (source != null && FUTURE_DAY.matcher(question).find() && !DAY.matcher(question).find()
                    && source.get("text").contains("周一至周五") && source.get("text").contains("周六")) {
                return Optional.of(new Reply("请问您下次是哪一天？工作日和周末的配送截止时间不同。", List.of(source)));
            }
            return quote(evidence, "夜间配送");
        }
        if (PRIVATE_ROOM.matcher(question).find()) return quote(evidence, "包间");
        return Optional.empty();
    }

    private static Optional<Reply> quote(Map<String,Map<String,String>> evidence, String label) {
        Map<String,String> source = evidence.get(label);
        if (source == null) return Optional.empty();
        return Optional.of(new Reply(source.get("text"), List.of(source)));
    }

    static Optional<Reply> materialFollowUp(String question, String previousReply, Map<String,Map<String,String>> evidence) {
        Matcher material = FOLLOW_UP_MATERIAL.matcher(question);
        if (!material.find()) return Optional.empty();
        for (String label : List.of("漏送退款", "送错退款")) {
            Map<String,String> source = evidence.get(label);
            if (source != null && previousReply.equals(source.get("text")) && source.get("text").contains(material.group(1))) {
                return quote(evidence, label);
            }
        }
        return Optional.empty();
    }

    static boolean asksMenuPrice(String question) {
        return PRICE.matcher(question).find() && !REFUND.matcher(question).find()
                && !DELIVERY.matcher(question).find() && !PRIVATE_ROOM.matcher(question).find();
    }

    static Reply menuPrice(String name, long cents, Map<String,String> evidence) {
        String yuan = BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
        return new Reply(name + "售价 " + yuan + " 元。", List.of(evidence));
    }

    static final class Reply {
        final String answer;
        final List<Map<String,String>> references;

        private Reply(String answer, List<Map<String,String>> references) {
            this.answer = answer;
            this.references = references;
        }
    }
}

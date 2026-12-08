package com.hmdp.dining;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class DiningRequest {
    public Long shopId;
    public String requestId;
    public String mode;
    public String destination;
    public List<Line> items;

    public static class Line {
        public long skuId;
        public int quantity;
    }

    Map<Long, Integer> quantities() {
        if (shopId == null || shopId <= 0 || requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("请提供门店和有效的请求编号");
        if (!"DINE_IN".equals(mode) && !"DELIVERY".equals(mode))
            throw new IllegalArgumentException("请选择堂食或外卖");
        if (destination == null || destination.trim().isEmpty() || destination.length() > 250)
            throw new IllegalArgumentException("请填写桌号或配送地址");
        if (items == null || items.isEmpty() || items.size() > 50)
            throw new IllegalArgumentException("每单需包含 1 至 50 项菜品");
        Map<Long,Integer> quantities = new TreeMap<>();
        for (Line line : items) {
            if (line == null || line.skuId <= 0 || line.quantity < 1 || line.quantity > 99
                    || quantities.merge(line.skuId, line.quantity, Integer::sum) > 99)
                throw new IllegalArgumentException("同一菜品每单限 1 至 99 份");
        }
        return quantities;
    }
}

package com.hmdp.service.order;

import com.hmdp.entity.VoucherOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import static com.hmdp.utils.RedisConstants.SECKILL_ORDER_KEY;
import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

@Component
@Slf4j
class RedisVoucherOrderQueue {
    enum Outcome { ACK, SOLD_OUT, RETRY, DEAD }

    private static final List<String> KEYS = List.of(
            "queue:order", "queue:order:processing", "queue:order:deadlines",
            "queue:order:owners", "queue:order:attempts", "queue:order:dead");
    private static final DefaultRedisScript<String> SCRIPT = new DefaultRedisScript<>();

    static {
        SCRIPT.setLocation(new ClassPathResource("order-queue.lua"));
        SCRIPT.setResultType(String.class);
    }

    private final StringRedisTemplate redis;

    RedisVoucherOrderQueue(StringRedisTemplate redis) {
        this.redis = redis;
    }

    String claim(String token) {
        return redis.execute(SCRIPT, KEYS, "CLAIM", token);
    }

    void finish(String token, String message, Outcome outcome, VoucherOrder order) {
        String status;
        if (outcome == Outcome.SOLD_OUT) {
            List<String> keys = new ArrayList<>(KEYS);
            keys.add(SECKILL_STOCK_KEY + order.getVoucherId());
            keys.add(SECKILL_ORDER_KEY + order.getVoucherId());
            status = redis.execute(SCRIPT, keys, outcome.name(), token, message, order.getUserId().toString());
        } else {
            status = redis.execute(SCRIPT, KEYS, outcome.name(), token, message);
        }
        if ("STALE".equals(status) || "DEAD".equals(status)) {
            log.warn("Voucher delivery status={}, orderId={}, token={}", status,
                    order == null ? null : order.getId(), token);
        }
    }
}

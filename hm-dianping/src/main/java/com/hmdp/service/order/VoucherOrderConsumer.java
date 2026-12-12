package com.hmdp.service.order;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.order.RedisVoucherOrderQueue.Outcome;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Component
@Slf4j
class VoucherOrderConsumer {
    private final RedisVoucherOrderQueue queue;
    private final IVoucherOrderService orders;
    private final RedissonClient redisson;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "voucher-order-consumer"));

    VoucherOrderConsumer(RedisVoucherOrderQueue queue, IVoucherOrderService orders, RedissonClient redisson) {
        this.queue = queue;
        this.orders = orders;
        this.redisson = redisson;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        worker.submit(this::run);
    }

    @PreDestroy
    public void stop() {
        worker.shutdownNow();
    }

    private void run() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    if (!consumeOne()) {
                        Thread.sleep(200);
                    }
                } catch (RuntimeException e) {
                    // An unavailable Redis or a failed ACK is recoverable through lease expiry.
                    log.error("Voucher queue unavailable", e);
                    Thread.sleep(1000);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    boolean consumeOne() throws InterruptedException {
        String token = UUID.randomUUID().toString();
        String message = queue.claim(token);
        if (message == null) {
            return false;
        }

        VoucherOrder order;
        try {
            JSONObject body = JSONUtil.parseObj(message);
            order = new VoucherOrder().setId(id(body, "id")).setUserId(id(body, "userId"))
                    .setVoucherId(id(body, "voucherId"));
        } catch (RuntimeException malformed) {
            queue.finish(token, message, Outcome.DEAD, null);
            return true;
        }

        Outcome outcome;
        try {
            outcome = persist(order);
        } catch (RuntimeException failure) {
            // Commit outcome can be unknown. Replay the same ID instead of releasing stock.
            log.warn("Voucher order persistence failed, orderId={}", order.getId(), failure);
            outcome = Outcome.RETRY;
        }
        queue.finish(token, message, outcome, order);
        return true;
    }

    private long id(JSONObject body, String field) {
        long value = Long.parseLong(body.getStr(field));
        if (value <= 0) {
            throw new IllegalArgumentException("Invalid order field " + field);
        }
        return value;
    }

    private Outcome persist(VoucherOrder order) throws InterruptedException {
        RLock lock = redisson.getLock("lock:order:" + order.getUserId());
        if (!lock.tryLock(1, TimeUnit.SECONDS)) {
            return Outcome.RETRY;
        }
        try {
            // Call the Spring transaction proxy. A successful return includes the commit.
            Result result = orders.createVoucherOrder(order);
            if (Boolean.FALSE.equals(result.getSuccess())) {
                return Outcome.SOLD_OUT;
            }
            // A different order ID for the same (user, voucher) requires reconciliation.
            return order.getId().equals(result.getData()) ? Outcome.ACK : Outcome.DEAD;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}

package com.hmdp.service.order;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.order.RedisVoucherOrderQueue.Outcome;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class VoucherOrderConsumerTest {
    private static final String BODY = "{\"id\":\"9007199254740993\",\"userId\":\"2\",\"voucherId\":\"8\"}";
    private final VoucherOrder order = new VoucherOrder().setId(9007199254740993L).setUserId(2L).setVoucherId(8L);
    private final RedisVoucherOrderQueue queue = mock(RedisVoucherOrderQueue.class);
    private final IVoucherOrderService orders = mock(IVoucherOrderService.class);
    private final RedissonClient redis = mock(RedissonClient.class);
    private final RLock lock = mock(RLock.class);
    private final VoucherOrderConsumer consumer = new VoucherOrderConsumer(queue, orders, redis);

    @Before
    public void setup() throws Exception {
        when(queue.claim(anyString())).thenReturn(BODY);
        when(redis.getLock("lock:order:2")).thenReturn(lock);
        when(lock.tryLock(1, TimeUnit.SECONDS)).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
    }

    @Test
    public void acknowledgesOnlyAfterCommitAndPreservesLargeIds() throws Exception {
        when(orders.createVoucherOrder(order)).thenReturn(Result.ok(order.getId()));
        assertTrue(consumer.consumeOne());
        InOrder sequence = inOrder(queue, orders);
        sequence.verify(orders).createVoucherOrder(order);
        sequence.verify(queue).finish(anyString(), eq(BODY), eq(Outcome.ACK), eq(order));
    }

    @Test
    public void ambiguousCommitRetriesWithoutReleasingStock() throws Exception {
        when(orders.createVoucherOrder(order)).thenThrow(new IllegalStateException("unknown commit"));
        consumer.consumeOne();
        verify(lock).unlock();
        verify(queue).finish(anyString(), eq(BODY), eq(Outcome.RETRY), eq(order));
    }

    @Test
    public void lockContentionDoesNotTouchDatabase() throws Exception {
        when(lock.tryLock(1, TimeUnit.SECONDS)).thenReturn(false);
        consumer.consumeOne();
        verifyNoInteractions(orders);
        verify(lock, never()).unlock();
        verify(queue).finish(anyString(), eq(BODY), eq(Outcome.RETRY), eq(order));
    }

    @Test
    public void distinguishesConfirmedStockFailureFromDuplicateConflict() throws Exception {
        when(orders.createVoucherOrder(order)).thenReturn(Result.fail("库存不足"), Result.ok(42L));
        consumer.consumeOne();
        consumer.consumeOne();
        verify(queue).finish(anyString(), eq(BODY), eq(Outcome.SOLD_OUT), eq(order));
        verify(queue).finish(anyString(), eq(BODY), eq(Outcome.DEAD), eq(order));
    }

    @Test
    public void quarantinesIncompleteMessagesBeforeLocking() throws Exception {
        when(queue.claim(anyString())).thenReturn("{}");
        consumer.consumeOne();
        verifyNoInteractions(orders, redis);
        verify(queue).finish(anyString(), eq("{}"), eq(Outcome.DEAD), isNull());
    }
}

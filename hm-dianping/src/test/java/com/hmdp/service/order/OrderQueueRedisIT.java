package com.hmdp.service.order;

import cn.hutool.json.JSONUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

/** Run explicitly with -Dtest=OrderQueueRedisIT -Dorder.redis.port=6379 against a local test Redis. */
public class OrderQueueRedisIT {
    private final String prefix = "order-it:" + UUID.randomUUID() + ":";
    private final String ready = prefix + "ready";
    private final String legacy = prefix + "processing";
    private final String deadlines = prefix + "deadlines";
    private final String dead = prefix + "dead";
    private final String stock = prefix + "stock";
    private final String buyers = prefix + "buyers";
    private final List<String> keys = List.of(ready, legacy, deadlines, prefix + "owners",
            prefix + "attempts", dead, stock, buyers);
    private final DefaultRedisScript<String> queue = new DefaultRedisScript<>();
    private final DefaultRedisScript<Long> seckill = new DefaultRedisScript<>();
    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;

    @Before
    public void setup() {
        int port = Integer.parseInt(System.getProperty("order.redis.port"));
        factory = new LettuceConnectionFactory("127.0.0.1", port);
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        queue.setLocation(new ClassPathResource("order-queue.lua"));
        queue.setResultType(String.class);
        seckill.setLocation(new ClassPathResource("seckill.lua"));
        seckill.setResultType(Long.class);
        redis.opsForValue().set(stock, "10");
    }

    @After
    public void teardown() {
        try {
            if (redis != null) {
                redis.delete(keys);
            }
        } finally {
            if (factory != null) {
                factory.destroy();
            }
        }
    }

    @Test
    public void expiredWorkerCannotAckOrReleaseANewerDelivery() {
        assertEquals(Long.valueOf(0), reserve("9007199254740993"));
        assertEquals(Long.valueOf(2), reserve("9007199254740994"));
        String message = execute("CLAIM", "a");
        assertEquals("9007199254740993", JSONUtil.parseObj(message).getStr("id"));
        assertNull(execute("CLAIM", "b"));
        expire(message);
        assertEquals(message, execute("CLAIM", "b"));
        assertEquals("STALE", execute("SOLD_OUT", "a", message, "2"));
        assertEquals("9", redis.opsForValue().get(stock));
        assertTrue(redis.opsForSet().isMember(buyers, "2"));
        assertEquals("ACK", execute("ACK", "b", message));
        assertEquals("STALE", execute("ACK", "b", message));
        assertClean();
    }

    @Test
    public void legacyMessageRetriesThenMovesToDeadLettersWithoutRestocking() {
        redis.opsForList().rightPush(legacy, "legacy-order");
        for (int i = 1; i <= 3; i++) {
            String token = String.valueOf(i);
            assertEquals("legacy-order", execute("CLAIM", token));
            assertEquals(i == 3 ? "DEAD" : "RETRY", execute("RETRY", token, "legacy-order"));
            if (i < 3) {
                assertNull(execute("CLAIM", "too-soon"));
                expire("legacy-order");
            }
        }
        assertEquals("legacy-order", redis.opsForList().leftPop(dead));
        assertEquals("10", redis.opsForValue().get(stock));
        assertClean();
    }

    @Test
    public void repeatedCrashesAlsoHaveABoundedDeliveryCount() {
        redis.opsForList().rightPush(ready, "order");
        for (int i = 1; i <= 3; i++) {
            assertEquals("order", execute("CLAIM", String.valueOf(i)));
            expire("order");
        }
        assertNull(execute("CLAIM", "fourth"));
        assertEquals("order", redis.opsForList().leftPop(dead));
        assertClean();
    }

    @Test
    public void confirmedStockFailureClearsReservationAndPreventsAnotherSale() {
        assertEquals(Long.valueOf(0), reserve("101"));
        String message = execute("CLAIM", "a");
        assertEquals("SOLD_OUT", execute("SOLD_OUT", "a", message, "2"));
        assertEquals("0", redis.opsForValue().get(stock));
        assertFalse(redis.opsForSet().isMember(buyers, "2"));
        assertEquals(Long.valueOf(1), reserve("102"));
        assertClean();
    }

    private Long reserve(String orderId) {
        return redis.execute(seckill, List.of(stock, buyers, ready), "8", "2", orderId);
    }

    private String execute(String... args) {
        return redis.execute(queue, keys, (Object[]) args);
    }

    private void expire(String message) {
        redis.opsForZSet().add(deadlines, message, 0);
    }

    private void assertClean() {
        for (String key : keys.subList(0, 6)) {
            assertFalse(key, redis.hasKey(key));
        }
    }
}

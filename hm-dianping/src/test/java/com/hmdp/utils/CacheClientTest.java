package com.hmdp.utils;

import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * CacheClient 单元测试
 * 覆盖：缓存命中、缓存未命中、空值缓存（NULL哨兵）、逻辑过期
 */
@RunWith(MockitoJUnitRunner.Silent.class)
public class CacheClientTest {

    @InjectMocks
    private CacheClient cacheClient;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Before
    public void setUp() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    // ==================== queryWithPassThrough 测试 ====================

    @Test
    public void queryWithPassThrough_cacheHit_shouldReturnCachedValue() {
        Shop shop = new Shop();
        shop.setId(1L);
        shop.setName("测试店铺");
        String cachedJson = JSONUtil.toJsonStr(shop);
        when(valueOperations.get("cache:shop:1")).thenReturn(cachedJson);

        Function<Long, Shop> dbFallback = id -> null;

        Shop result = cacheClient.queryWithPassThrough("cache:shop:", 1L, Shop.class, dbFallback, 30L, TimeUnit.SECONDS);

        assertNotNull(result);
        assertEquals("测试店铺", result.getName());
    }

    @Test
    public void queryWithPassThrough_cacheMiss_shouldQueryDB() {
        when(valueOperations.get("cache:shop:1")).thenReturn(null);

        Shop dbShop = new Shop();
        dbShop.setId(1L);
        dbShop.setName("DB店铺");
        Function<Long, Shop> dbFallback = id -> dbShop;

        Shop result = cacheClient.queryWithPassThrough("cache:shop:", 1L, Shop.class, dbFallback, 30L, TimeUnit.SECONDS);

        assertNotNull(result);
        assertEquals("DB店铺", result.getName());
        // 应将结果写入缓存
        verify(valueOperations).set(eq("cache:shop:1"), anyString(), eq(30L), eq(TimeUnit.SECONDS));
    }

    @Test
    public void queryWithPassThrough_nullSentinel_shouldReturnNullWithoutQueryDB() {
        when(valueOperations.get("cache:shop:1")).thenReturn("NULL");

        boolean[] dbCalled = {false};
        Function<Long, Shop> dbFallback = id -> {
            dbCalled[0] = true;
            return null;
        };

        Shop result = cacheClient.queryWithPassThrough("cache:shop:", 1L, Shop.class, dbFallback, 30L, TimeUnit.SECONDS);
        assertNull(result);
        assertFalse("命中 NULL 哨兵时不应调用 DB", dbCalled[0]);
    }

    @Test
    public void queryWithPassThrough_dbReturnsNull_shouldCacheNullSentinel() {
        when(valueOperations.get("cache:shop:999")).thenReturn(null);

        Function<Long, Shop> dbFallback = id -> null;

        Shop result = cacheClient.queryWithPassThrough("cache:shop:", 999L, Shop.class, dbFallback, 30L, TimeUnit.SECONDS);
        assertNull(result);
        // 应将 NULL 哨兵写入缓存
        verify(valueOperations).set("cache:shop:999", "NULL", 30L, TimeUnit.SECONDS);
    }

    // ==================== queryWithLogicalExpire 测试 ====================

    @Test
    public void queryWithLogicalExpire_notExpired_shouldReturnCachedValue() {
        Shop shop = new Shop();
        shop.setId(1L);
        shop.setName("未过期店铺");

        RedisData redisData = new RedisData();
        redisData.setData(shop);
        redisData.setExpireTime(java.time.LocalDateTime.now().plusHours(1));

        when(valueOperations.get("cache:shop:1")).thenReturn(JSONUtil.toJsonStr(redisData));

        Function<Long, Shop> dbFallback = id -> null;

        Shop result = cacheClient.queryWithLogicalExpire("cache:shop:", 1L, Shop.class, dbFallback, 30L, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals("未过期店铺", result.getName());
    }

    @Test
    public void queryWithLogicalExpire_blankCache_shouldReturnNull() {
        when(valueOperations.get("cache:shop:1")).thenReturn("");

        Function<Long, Shop> dbFallback = id -> null;

        Shop result = cacheClient.queryWithLogicalExpire("cache:shop:", 1L, Shop.class, dbFallback, 30L, TimeUnit.SECONDS);
        assertNull(result);
    }

    @Test
    public void queryWithLogicalExpire_nullCache_shouldReturnNull() {
        when(valueOperations.get("cache:shop:1")).thenReturn(null);

        Function<Long, Shop> dbFallback = id -> null;

        Shop result = cacheClient.queryWithLogicalExpire("cache:shop:", 1L, Shop.class, dbFallback, 30L, TimeUnit.SECONDS);
        assertNull(result);
    }

    // ==================== set 测试 ====================

    @Test
    public void set_shouldSerializeAndStore() {
        Shop shop = new Shop();
        shop.setId(1L);
        shop.setName("测试");

        cacheClient.set("key", shop, 30L, TimeUnit.SECONDS);

        verify(valueOperations).set(eq("key"), contains("测试"), eq(30L), eq(TimeUnit.SECONDS));
    }

    @Test
    public void setLogicalExpire_shouldStoreWithExpireTime() {
        Shop shop = new Shop();
        shop.setId(1L);
        shop.setName("逻辑过期测试");

        cacheClient.setLogicalExpire("key", shop, 30L, TimeUnit.SECONDS);

        verify(valueOperations).set(eq("key"), contains("逻辑过期测试"),
                longThat(ttl -> ttl >= 90 && ttl < 120), eq(TimeUnit.SECONDS));
    }
}

package com.hmdp.utils;

import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
public class CacheClientTest {
    private static final String KEY = "cache:shop:1";
    private static final List<String> KEYS = List.of(KEY, "lock:shop:1");
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final Function<Long, Shop> loader = mock(Function.class);
    private final ShopNearCache local = new ShopNearCache();
    private final CacheClient cache = new CacheClient(redis, local);

    @Before
    public void before() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(eq("lock:shop:1"), anyString(), eq(10L), eq(TimeUnit.SECONDS))).thenReturn(true);
        when(loader.apply(1L)).thenReturn(new Shop().setId(1L).setName("103茶餐厅"));
    }

    @After
    public void after() {
        cache.close();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    public void emptyRedisReadsThroughAndUsesAFiniteTtl() {
        assertEquals("103茶餐厅", cache.get(1L, loader).getName());
        verify(redis).execute(any(RedisScript.class), eq(KEYS), anyString(), contains("103茶餐厅"), matches("1[567][0-9]"));
    }

    @Test
    public void negativeCachePreventsRepeatedReadsAndUsesShortTtl() {
        when(loader.apply(1L)).thenReturn(null);
        assertNull(cache.get(1L, loader));
        verify(redis).execute(any(RedisScript.class), eq(KEYS), anyString(), eq(""), eq("120"));
        when(values.get(KEY)).thenReturn("");
        assertNull(cache.get(1L, loader));
        verify(loader, times(1)).apply(1L);
    }

    @Test
    public void secondReadAfterLeaseSeesPreviousOwnersWrite() {
        when(values.get(KEY)).thenReturn(null, entry(30));
        assertEquals("cached", cache.get(1L, loader).getName());
        verifyNoInteractions(loader);
    }

    @Test
    public void nearCacheReturnsIndependentObjectsAndObeysInvalidation() {
        when(values.get(KEY)).thenReturn(entry(30));
        cache.get(1L, loader).setName("client change");
        assertEquals("cached", cache.get(1L, loader).getName());
        verify(values, times(1)).get(KEY);
        long generation = local.generation();
        local.evict(KEY);
        local.put(KEY, "stale read", generation);
        assertNull(local.get(KEY));
        verifyNoInteractions(loader);
    }

    @Test
    public void staleValueCanBeServedWhileAnotherWorkerRefreshes() {
        when(values.get(KEY)).thenReturn(entry(-5));
        when(values.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class))).thenReturn(false);
        assertEquals("cached", cache.get(1L, loader).getName());
        assertNull(local.get(KEY));
        verifyNoInteractions(loader);
    }

    @Test
    public void ownerRefreshesExpiredValueAsynchronously() {
        when(values.get(KEY)).thenReturn(entry(-5));
        assertEquals("cached", cache.get(1L, loader).getName());
        verify(redis, timeout(2000)).execute(any(RedisScript.class), eq(KEYS), anyString(), contains("103茶餐厅"), anyString());
    }

    @Test
    public void evictOnlyAfterCommit() {
        local.put(KEY, "original", local.generation());
        TransactionSynchronizationManager.initSynchronization();
        cache.invalidateAfterCommit(1L);
        assertEquals("original", local.get(KEY));
        verifyNoInteractions(redis);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertNull(local.get(KEY));
        verify(redis).execute(any(RedisScript.class), eq(KEYS), eq("shop:invalidate"));
    }

    @Test
    public void rollbackKeepsPreviousValue() {
        local.put(KEY, "original", local.generation());
        TransactionSynchronizationManager.initSynchronization();
        cache.invalidateAfterCommit(1L);
        TransactionSynchronizationManager.getSynchronizations().forEach(
                callback -> callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertEquals("original", local.get(KEY));
        verifyNoInteractions(redis);
    }

    private String entry(int seconds) {
        RedisData data = new RedisData();
        data.setExpireTime(LocalDateTime.now().plusSeconds(seconds));
        data.setData(new Shop().setId(1L).setName("cached"));
        return JSONUtil.toJsonStr(data);
    }
}

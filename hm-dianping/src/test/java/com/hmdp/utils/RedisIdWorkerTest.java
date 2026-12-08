package com.hmdp.utils;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * RedisIdWorker 单元测试
 * 覆盖：ID 唯一性、key 过期设置、key 前缀修正
 */
@RunWith(MockitoJUnitRunner.class)
public class RedisIdWorkerTest {

    @InjectMocks
    private RedisIdWorker redisIdWorker;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Before
    public void setUp() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    public void nextId_shouldUseCorrectKeyPrefix() {
        // 第一次调用，count=1，应设置过期时间
        when(valueOperations.increment(anyString())).thenReturn(1L);

        redisIdWorker.nextId("order");

        // 验证 key 前缀是 "incr:" 而不是 "icr:"
        verify(valueOperations).increment(argThat(key -> key.startsWith("incr:")));
    }

    @Test
    public void nextId_firstCall_shouldSetExpire() {
        when(valueOperations.increment(anyString())).thenReturn(1L);

        redisIdWorker.nextId("order");

        // 第一次调用 (count=1) 应设置 key 过期时间为 2 天
        verify(stringRedisTemplate).expire(anyString(), eq(2L), eq(TimeUnit.DAYS));
    }

    @Test
    public void nextId_subsequentCall_shouldNotSetExpire() {
        when(valueOperations.increment(anyString())).thenReturn(5L);

        redisIdWorker.nextId("order");

        // 后续调用 (count>1) 不应再设置过期时间
        verify(stringRedisTemplate, never()).expire(anyString(), anyLong(), any(TimeUnit.class));
    }

    @Test
    public void nextId_differentPrefixes_shouldGenerateDifferentKeys() {
        when(valueOperations.increment(anyString())).thenReturn(1L);

        redisIdWorker.nextId("order");
        redisIdWorker.nextId("blog");

        // 验证不同前缀生成不同的 Redis key
        verify(valueOperations).increment(argThat(key -> key.contains(":order:")));
        verify(valueOperations).increment(argThat(key -> key.contains(":blog:")));
    }

    @Test
    public void nextId_shouldReturnPositiveId() {
        when(valueOperations.increment(anyString())).thenReturn(1L);

        long id = redisIdWorker.nextId("order");

        // ID 应为正数（时间戳左移 + 序列号）
        assertTrue("ID 应为正数", id > 0);
    }

    @Test
    public void nextId_multipleCalls_shouldGenerateUniqueIds() {
        // 模拟序列号递增
        when(valueOperations.increment(anyString()))
                .thenReturn(1L)
                .thenReturn(2L)
                .thenReturn(3L);

        long id1 = redisIdWorker.nextId("order");
        long id2 = redisIdWorker.nextId("order");
        long id3 = redisIdWorker.nextId("order");

        // 同一批次内的 ID 应该不同
        assertNotEquals(id1, id2);
        assertNotEquals(id2, id3);
        assertNotEquals(id1, id3);
    }
}

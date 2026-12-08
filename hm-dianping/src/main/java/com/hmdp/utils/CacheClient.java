package com.hmdp.utils;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.hmdp.utils.RedisConstants.*;

@Slf4j
@Component
public class CacheClient {
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private static final ExecutorService CACHE_REBUILDER_EXCUTER= Executors.newFixedThreadPool(10);

    public void set(String key, Object value, Long expireTime, TimeUnit timeUnit) {
        // 转换为字符串
        String valueStr = JSONUtil.toJsonStr(value);
        stringRedisTemplate.opsForValue().set(key, valueStr, expireTime, timeUnit);
    }

    public void setLogicalExpire(String key, Object value, Long expireTime, TimeUnit timeUnit) {
        // 转换为字符串
        String valueStr = JSONUtil.toJsonStr(value);
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(timeUnit.toSeconds(expireTime)));
        long logicalSeconds = Math.max(1, timeUnit.toSeconds(expireTime));
        long physicalSeconds = logicalSeconds * 3 + java.util.concurrent.ThreadLocalRandom.current().nextLong(logicalSeconds);
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData), physicalSeconds, TimeUnit.SECONDS);
    }

    private static final String NULL_SENTINEL = "NULL";

    public <R,ID>R queryWithPassThrough(String keyPrefix, ID id, Class<R> clazz, Function<ID,R> dbFallback, Long expireTime, TimeUnit timeUnit) {
        // 从redis中查询
        String key = keyPrefix + id;
        String valueStr = stringRedisTemplate.opsForValue().get(key);
        if (StrUtil.isNotEmpty(valueStr)) {
            // 命中空值哨兵，说明数据库中不存在
            if (NULL_SENTINEL.equals(valueStr)) {
                return null;
            }
            // 如果redis中有有效数据，直接返回
            R r = JSONUtil.toBean(valueStr, clazz);
            return r;
        }

        // valueStr 为 null 说明缓存未命中
        // 从数据库中查询
        R r = dbFallback.apply(id);
        if (r == null) {
            // 将空值哨兵写入redis，防止缓存穿透
            stringRedisTemplate.opsForValue().set(key, NULL_SENTINEL, expireTime, timeUnit);
            return null;
        }

        // 将查询到的数据写入redis（需要序列化）
        this.set(key, r, expireTime, timeUnit);
        return r;
    }

    public <R,ID>R queryWithLogicalExpire(String keyPrefix, ID id, Class<R> clazz, Function<ID,R> dbFallback, Long expireTime, TimeUnit timeUnit) {
        // 从redis中查询
        String key = keyPrefix + id;
        String valueStr = stringRedisTemplate.opsForValue().get(key);

        // 缓存未命中：回源数据库并写入缓存（含 null sentinel 防穿透）
        if (StrUtil.isBlank(valueStr)) {
            R r = dbFallback.apply(id);
            if (r == null) {
                // 空值哨兵，防止缓存穿透
                stringRedisTemplate.opsForValue().set(key, NULL_SENTINEL, CACHE_NULL_TTL, TimeUnit.MINUTES);
                return null;
            }
            // 写入逻辑过期缓存
            this.setLogicalExpire(key, r, expireTime, timeUnit);
            return r;
        }

        // 命中空值哨兵
        if (NULL_SENTINEL.equals(valueStr)) {
            return null;
        }

        // 4.1.命中，需要先把json反序列化为对象
        RedisData redisData = JSONUtil.toBean(valueStr, RedisData.class);
        R r = JSONUtil.toBean((JSONObject) (redisData.getData()), clazz);
        LocalDateTime expireTimenew = redisData.getExpireTime();
        //5.判断是否过期
        //5.1.未过期，直接返回店铺信息
        if (expireTimenew.isAfter(LocalDateTime.now())) {
            return r;
        }

        //5.2.已过期，需要缓存重建
        //6.缓存重速
        //6.1.获取互斥锁
        String lockKey = LOCK_SHOP_KEY + id;
        String token = java.util.UUID.randomUUID().toString();
        boolean isLock = tryLock(lockKey, token);

        //6.2.判断是否获取锁成功
        if (isLock) {
            //6.3.成功，开启独立线程，实现缓存重建
            CACHE_REBUILDER_EXCUTER.submit(() -> {
                try {
                    //查询数据库
                    R r1 = dbFallback.apply(id);
                    if (r1 == null) {
                        // 数据已删除，写入空值哨兵
                        stringRedisTemplate.opsForValue().set(key, NULL_SENTINEL, CACHE_NULL_TTL, TimeUnit.MINUTES);
                    } else {
                        //写入redis
                        this.setLogicalExpire(key, r1, expireTime, timeUnit);
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }finally {
                    // 释放锁
                    unlock(lockKey, token);
                }
            });
            return r;
        }
        //6.4.返回过期的商铺信息
        return r;
    }

    // 供缓存预热使用：主动填充逻辑过期缓存
    public <ID> void warmUpLogicalExpire(String keyPrefix, ID id, Object value, Long expireTime, TimeUnit timeUnit) {
        String key = keyPrefix + id;
        this.setLogicalExpire(key, value, expireTime, timeUnit);
    }

    //互斥锁
    private boolean tryLock(String key, String token) {
        // 尝试获取锁
        Boolean lock = stringRedisTemplate.opsForValue().setIfAbsent(key, token, LOCK_SHOP_TTL, TimeUnit.MINUTES);
        // 返回是否获取到锁
        return BooleanUtil.isTrue(lock);
    }

    // 释放锁
    private void unlock(String key, String token) {
        String lua = "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1]) end return 0";
        stringRedisTemplate.execute(new org.springframework.data.redis.core.script.DefaultRedisScript<>(lua, Long.class),
                java.util.Collections.singletonList(key), token);
    }

}

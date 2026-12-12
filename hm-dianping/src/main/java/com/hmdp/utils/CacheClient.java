package com.hmdp.utils;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationAdapter;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Function;

import static com.hmdp.utils.RedisConstants.*;

/** Shop cache. Only the owner of the current Redis lease can publish a database read. */
@Slf4j
@Component
public class CacheClient {
    static final String CHANNEL = "shop:invalidate";
    private static final DefaultRedisScript<Long> STORE = script("shop-cache-store.lua");
    private static final DefaultRedisScript<Long> INVALIDATE = script("shop-cache-invalidate.lua");
    private static final DefaultRedisScript<Long> UNLOCK = script("unlock.lua");
    private final StringRedisTemplate redis;
    private final ShopNearCache local;
    private final ThreadPoolExecutor refresh = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), task -> new Thread(task, "shop-cache-refresh"));

    public CacheClient(StringRedisTemplate redis, ShopNearCache local) {
        this.redis = redis;
        this.local = local;
    }

    private static DefaultRedisScript<Long> script(String name) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(name));
        script.setResultType(Long.class);
        return script;
    }

    public Shop get(Long id, Function<Long, Shop> loader) {
        String key = CACHE_SHOP_KEY + id;
        long generation = local.generation();
        String value = local.get(key);
        if (value != null) {
            return decode(value);
        }
        for (int attempt = 0; attempt < 10; attempt++) {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                if (cached.isEmpty()) {
                    return null;
                }
                JSONObject envelope = JSONUtil.parseObj(cached);
                LocalDateTime expiry = envelope.getLocalDateTime("expireTime", null);
                if (expiry != null && envelope.get("data") != null) {
                    String payload = envelope.getJSONObject("data").toString();
                    if (expiry.isAfter(LocalDateTime.now())) {
                        local.put(key, payload, generation);
                    } else {
                        refreshAsync(id, cached, loader);
                    }
                    return decode(payload);
                }
                // An older deployment may have left a plain Shop or an empty envelope.
            }
            String token = acquire(id);
            if (token != null) {
                return load(id, token, cached, loader);
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for shop cache", e);
            }
        }
        // Bound the wait. An unlocked read must never overwrite a concurrent update.
        return loader.apply(id);
    }

    private Shop decode(String payload) {
        return JSONUtil.toBean(payload, Shop.class);
    }

    private String acquire(Long id) {
        String token = UUID.randomUUID().toString();
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(
                LOCK_SHOP_KEY + id, token, LOCK_SHOP_TTL, TimeUnit.SECONDS)) ? token : null;
    }

    private void refreshAsync(Long id, String stale, Function<Long, Shop> loader) {
        String token = acquire(id);
        if (token == null) {
            return;
        }
        try {
            refresh.execute(() -> {
                try {
                    load(id, token, stale, loader);
                } catch (RuntimeException e) {
                    log.warn("Shop cache refresh failed for {}", id, e);
                }
            });
        } catch (RejectedExecutionException rejected) {
            unlock(id, token);
            log.debug("Shop cache refresh queue full for {}", id);
        }
    }

    private Shop load(Long id, String token, String observed, Function<Long, Shop> loader) {
        String key = CACHE_SHOP_KEY + id;
        try {
            // Recheck after the lease is acquired. A prior owner may have finished in between.
            String current = redis.opsForValue().get(key);
            if (current != null && !current.equals(observed)) {
                if (current.isEmpty()) {
                    return null;
                }
                JSONObject data = JSONUtil.parseObj(current).getJSONObject("data");
                if (data != null) {
                    return JSONUtil.toBean(data, Shop.class);
                }
            }
            Shop shop = loader.apply(id);
            String json = "";
            long ttl = TimeUnit.MINUTES.toSeconds(CACHE_NULL_TTL);
            if (shop != null) {
                RedisData envelope = new RedisData();
                envelope.setData(shop);
                envelope.setExpireTime(LocalDateTime.now().plusSeconds(CACHE_SHOP_TTL));
                json = JSONUtil.toJsonStr(envelope);
                ttl = CACHE_SHOP_TTL + 120 + ThreadLocalRandom.current().nextInt(30);
            }
            redis.execute(STORE, List.of(key, LOCK_SHOP_KEY + id), token, json, Long.toString(ttl));
            return shop;
        } finally {
            unlock(id, token);
        }
    }

    private void unlock(Long id, String token) {
        redis.execute(UNLOCK, List.of(LOCK_SHOP_KEY + id), token);
    }

    public void invalidateAfterCommit(Long id) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            invalidate(id);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronizationAdapter() {
            @Override
            public void afterCommit() {
                invalidate(id);
            }
        });
    }

    private void invalidate(Long id) {
        String key = CACHE_SHOP_KEY + id;
        try {
            redis.execute(INVALIDATE, List.of(key, LOCK_SHOP_KEY + id), CHANNEL);
        } catch (DataAccessException e) {
            // MySQL is already committed. Physical TTL limits staleness if Redis is unavailable.
            log.warn("Could not evict shop {} after commit", id, e);
        } finally {
            local.evict(key);
        }
    }

    @PreDestroy
    public void close() {
        refresh.shutdownNow();
    }
}

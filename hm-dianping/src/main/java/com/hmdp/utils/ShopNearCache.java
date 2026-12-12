package com.hmdp.utils;

import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Store serialized values, never mutable Shop instances shared across requests. */
@Component
public class ShopNearCache {
    private final Map<String, Entry> items = new LinkedHashMap<>(128, .75f, true);
    private long generation;

    @Bean
    public RedisMessageListenerContainer shopInvalidationListener(RedisConnectionFactory factory) {
        RedisMessageListenerContainer listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(factory);
        listener.addMessageListener((message, pattern) ->
                evict(new String(message.getBody(), StandardCharsets.UTF_8)), new ChannelTopic(CacheClient.CHANNEL));
        return listener;
    }

    synchronized long generation() {
        return generation;
    }

    synchronized String get(String key) {
        Entry entry = items.get(key);
        if (entry == null) {
            return null;
        }
        if (System.nanoTime() - entry.expiresAt >= 0) {
            items.remove(key);
            return null;
        }
        return entry.value;
    }

    synchronized void put(String key, String value, long observedGeneration) {
        // A concurrent invalidation may have arrived while Redis was answering this request.
        if (observedGeneration == generation) {
            items.put(key, new Entry(value));
            if (items.size() > 2048) {
                items.remove(items.keySet().iterator().next());
            }
        }
    }

    synchronized void evict(String key) {
        generation++;
        items.remove(key);
    }

    private static final class Entry {
        final String value;
        final long expiresAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);

        Entry(String value) {
            this.value = value;
        }
    }
}

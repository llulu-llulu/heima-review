package com.hmdp.dining;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.hmdp.entity.Shop;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.List;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;

@Configuration
public class ShopCacheLayers {
    private static final String CHANNEL="dining:shop:invalidate";
    private static final String READY="dining:shop:index-ready";
    private final Cache<Long,Shop> local=Caffeine.newBuilder().maximumSize(4000).expireAfterWrite(12,TimeUnit.SECONDS).build();
    private final Cache<Long,List<Map<String,Object>>> menus=Caffeine.newBuilder().maximumSize(2000).expireAfterWrite(12,TimeUnit.SECONDS).build();
    private final ObjectMapper json;
    private final java.util.concurrent.atomic.LongAdder menuReads = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder menuRedisHits = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder menuDbReads = new java.util.concurrent.atomic.LongAdder();
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final RBloomFilter<Long> known;

    public ShopCacheLayers(JdbcTemplate db,StringRedisTemplate redis,RedissonClient client,ObjectMapper json) {
        this.json=json;
        this.db=db;
        this.redis=redis;
        known=client.getBloomFilter("dining:shop:ids");
    }

    public Shop get(long id,Function<Long,Shop> loader) {
        return local.get(id,key->{
            if (Boolean.TRUE.equals(redis.hasKey(READY)) && !known.contains(key)) return null;
            return loader.apply(key);
        });
    }

    public void registering(long id) {
        known.tryInit(1000000,0.01);
        known.add(id);
    }

    @Scheduled(initialDelay=1000,fixedDelay=60000)
    public void populateFilter() {
        if (Boolean.TRUE.equals(redis.hasKey(READY))) return;
        known.tryInit(1000000,0.01);
        db.queryForList("SELECT id FROM tb_shop",Long.class).forEach(known::add);
        redis.opsForValue().set(READY,"1",24,TimeUnit.HOURS);
    }

    public void changed(long id) {
        db.update("INSERT INTO dining_cache_event(shop_id) VALUES(?)",id);
    }

    public List<Map<String,Object>> menu(long id,Function<Long,List<Map<String,Object>>> loader) {
        menuReads.increment();
        return menus.get(id,shop->{
            String key="dining:menu:"+shop;
            String cached=redis.opsForValue().get(key);
            try {
                if (cached!=null) {
                    menuRedisHits.increment();
                    return json.readValue(cached,new TypeReference<List<Map<String,Object>>>() {});
                }
                menuDbReads.increment();
                List<Map<String,Object>> rows=loader.apply(shop);
                redis.opsForValue().set(key,json.writeValueAsString(rows),
                        120+java.util.concurrent.ThreadLocalRandom.current().nextInt(30),TimeUnit.SECONDS);
                return rows;
            } catch(com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
        });
    }

    private void invalidateLocal(long shop) {
        local.invalidate(shop);
        menus.invalidate(shop);
    }

    public Map<String,Long> menuCounts() {
        return Map.of("requests",menuReads.sum(),"l2",menuRedisHits.sum(),"db",menuDbReads.sum());
    }

    @Scheduled(fixedDelay=500)
    public void invalidate() {
        for (Map<String,Object> e:db.queryForList("SELECT id,shop_id FROM dining_cache_event ORDER BY id LIMIT 100")) {
            long shop=((Number)e.get("shop_id")).longValue();
            redis.delete(List.of(CACHE_SHOP_KEY+shop,"dining:menu:"+shop));
            invalidateLocal(shop);
            redis.convertAndSend(CHANNEL,Long.toString(shop));
            db.update("DELETE FROM dining_cache_event WHERE id=?",e.get("id"));
        }
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
            name="dining.cache-listener-enabled", havingValue="true", matchIfMissing=true)
    public RedisMessageListenerContainer shopCacheListener(RedisConnectionFactory factory) {
        RedisMessageListenerContainer listener=new RedisMessageListenerContainer();
        listener.setConnectionFactory(factory);
        listener.addMessageListener((msg,pattern)->invalidateLocal(Long.parseLong(new String(msg.getBody(),StandardCharsets.UTF_8))),new ChannelTopic(CHANNEL));
        return listener;
    }
}

package com.hmdp.service;

import com.hmdp.entity.Shop;
import com.hmdp.service.impl.ShopServiceImpl;
import com.hmdp.utils.CacheClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;
import static com.hmdp.utils.RedisConstants.CACHE_SHOP_TTL;

/**
 * 应用启动时预热商铺缓存，避免逻辑过期方案在缓存为空时无法回源。
 */
@Slf4j
@Service
public class CacheWarmUpService {

    @Resource
    private ShopServiceImpl shopService;

    @Resource
    private CacheClient cacheClient;

    @PostConstruct
    public void warmUp() {
        CompletableFuture.runAsync(() -> {
            try {
                // 等待数据库就绪
                Thread.sleep(5000);
                List<Shop> shops = shopService.list();
                for (Shop shop : shops) {
                    cacheClient.warmUpLogicalExpire(
                            CACHE_SHOP_KEY,
                            shop.getId(),
                            shop,
                            CACHE_SHOP_TTL,
                            TimeUnit.SECONDS
                    );
                }
                log.info("商铺缓存预热完成，共 {} 条", shops.size());
            } catch (Exception e) {
                log.warn("商铺缓存预热失败: {}", e.getMessage());
            }
        });
    }
}

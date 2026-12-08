package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.RedisData;
import com.hmdp.utils.SystemConstants;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.*;

@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private CacheClient cacheClient;

    @Resource
    private com.hmdp.dining.ShopCacheLayers layers;

    @Override
    @Transactional
    public boolean save(Shop shop) {
        boolean saved = super.save(shop);
        if (saved) {
            layers.registering(shop.getId());
            layers.changed(shop.getId());
        }
        return saved;
    }

    private static final double GEO_QUERY_RADIUS_KILOMETERS = 5;

    @Override
    public Result queryById(Long id) {
        // 使用逻辑过期方案查询店铺缓存，避免热点 key 在过期瞬间被大量请求击穿。
        Shop shop = layers.get(id, key -> cacheClient.queryWithLogicalExpire(
                CACHE_SHOP_KEY,
                key,
                Shop.class,
                this::getById,
                CACHE_SHOP_TTL,
                TimeUnit.SECONDS
        ));
        if (shop == null) {
            return Result.fail("店铺不存在");
        }
        return Result.ok(shop);
    }

    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        // 未传入坐标时，保持原来的按类型分页查询逻辑。
        if (x == null || y == null) {
            Page<Shop> page = query()
                    .eq("type_id", typeId)
                    .page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
            return Result.ok(page.getRecords());
        }

        int from = (current - 1) * SystemConstants.DEFAULT_PAGE_SIZE;
        int end = current * SystemConstants.DEFAULT_PAGE_SIZE;
        String key = SHOP_GEO_KEY + typeId;

        // Redis GEO 只支持按距离取前 N 条，所以先取到当前页末尾，再在内存里跳过上一页。
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = stringRedisTemplate.opsForGeo().radius(
                key,
                new Circle(new Point(x, y), new Distance(GEO_QUERY_RADIUS_KILOMETERS, Metrics.KILOMETERS)),
                RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                        .includeDistance()
                        .sortAscending()
                        .limit(end)
        );
        if (results == null) {
            return Result.ok(Collections.emptyList());
        }

        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> list = results.getContent();
        if (list.size() <= from) {
            return Result.ok(Collections.emptyList());
        }

        // 记录当前页店铺 id，同时保存 Redis 返回的距离，后续回填给前端展示。
        List<Long> ids = new ArrayList<>(list.size());
        Map<String, Distance> distanceMap = list.stream()
                .skip(from)
                .peek(result -> ids.add(Long.valueOf(result.getContent().getName())))
                .collect(Collectors.toMap(
                        result -> result.getContent().getName(),
                        GeoResult::getDistance
                ));

        // MySQL 查询默认不保证 in 条件顺序，这里用 FIELD 保持 Redis GEO 的距离排序。
        // 对 id 做安全校验，确保均为合法正整数
        String idStr = ids.stream()
                .filter(shopId -> shopId != null && shopId > 0)
                .map(String::valueOf)
                .collect(Collectors.joining(","));
        if (idStr.isEmpty()) {
            return Result.ok(Collections.emptyList());
        }
        List<Shop> shops = query()
                .in("id", ids)
                .last("ORDER BY FIELD(id," + idStr + ")")
                .list();
        shops.forEach(shop -> {
            Distance distance = distanceMap.get(shop.getId().toString());
            if (distance != null) {
                shop.setDistance(distance.getValue());
            }
        });
        return Result.ok(shops);
    }

    @Override
    public Result loadShopDataToGeo() {
        List<Shop> shops = list();
        Map<Long, List<Shop>> shopMap = shops.stream().collect(Collectors.groupingBy(Shop::getTypeId));

        for (Map.Entry<Long, List<Shop>> entry : shopMap.entrySet()) {
            String key = SHOP_GEO_KEY + entry.getKey();
            stringRedisTemplate.delete(key);
            for (Shop shop : entry.getValue()) {
                // GEO 的 member 保存店铺 id，坐标使用 x=经度、y=纬度。
                stringRedisTemplate.opsForGeo().add(
                        key,
                        new Point(shop.getX(), shop.getY()),
                        shop.getId().toString()
                );
            }
        }
        return Result.ok();
    }

    public void saveShop2RedisCache(Long id, Long expireTimeSeconds) {
        Shop shop = getById(id);
        RedisData redisData = new RedisData();
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(expireTimeSeconds));
        redisData.setData(shop);
        String key = CACHE_SHOP_KEY + id;
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }

    @Override
    @Transactional
    public Result update(Shop shop) {
        Long id = shop.getId();
        if (id == null) {
            return Result.fail("店铺 id 不能为空");
        }
        if (!updateById(shop)) return Result.fail("门店不存在");
        layers.changed(id);
        return Result.ok();
    }
}

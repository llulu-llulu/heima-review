# 店铺缓存与 Redis 数据结构

冷启动时 Redis 可以是空的。访问 `GET /shop/1`，会由 [ShopServiceImpl](../hm-dianping/src/main/java/com/hmdp/service/impl/ShopServiceImpl.java) 调用 [CacheClient](../hm-dianping/src/main/java/com/hmdp/utils/CacheClient.java)，最终由 MySQL 判断店铺是否存在。

## 读取路径

| 状态 | 当前请求 | 后续动作 |
| --- | --- | --- |
| [JVM 近端缓存](../hm-dianping/src/main/java/com/hmdp/utils/ShopNearCache.java)命中 | 从 JSON 恢复独立对象 | LRU 最多 2,048 条，写入后 2 秒到期 |
| Redis 正常命中 | 返回店铺 | 仅未过期的正值可进入本地缓存 |
| Redis 空字符串 | 提示店铺不存在 | 空值保留 2 分钟 |
| Redis 逻辑过期 | 返回旧值 | 取到租约的线程异步查库。线程池有 2–4 个工作线程、64 个排队位置，队满时释放租约 |
| Redis 无记录 | 获得租约后再查一次 Redis。如果仍然缺失，同步回源 | 等待者最多轮询 10 次，每次间隔 25 毫秒，仍未命中时直接读库，跳过回填 |

正常值的逻辑有效期为 30 秒，Redis 物理有效期为 150–179 秒。不同键随机错开到期时间。Redis 连接失败与键缺失是两种状态，当前实现需要可访问的 Redis 服务。持续的慢查询或缓存大范围失效仍会给 MySQL 带来压力。

## 写后失效

假设请求 A 查库得到旧店名，请求 B 此时提交了新店名。如果 A 在 B 清理缓存之后才写回，用户就可能继续读到旧店名。

1. A 以随机令牌获得 `lock:shop:{id}`，租期 10 秒。
2. B 的新增或修改事务提交后，[失效脚本](../hm-dianping/src/main/resources/shop-cache-invalidate.lua) 同时删除缓存和回填锁，向 `shop:invalidate` 发布键名。事务回滚不会触发失效。
3. A 使用[回填脚本](../hm-dianping/src/main/resources/shop-cache-store.lua)检查令牌。锁已被删除或换了持有者时，脚本拒绝写回。释放锁同样检查令牌。
4. 每个应用实例收到消息后清理本地条目。进程内版本号可阻止失效前开始的 Redis 读取把旧值写回本地。

Redis Pub/Sub 无离线补发。订阅者漏收时，本地缓存由短 TTL 兜底。若数据库已提交但删除 Redis 失败，应用记录告警，旧数据可能保留至下次重建或物理过期。当前没有持久化重试表。上述机制提供最终一致性，不能保证跨实例写后立刻可读。

## 其他键

| 场景 | 键 | 结构 |
| --- | --- | --- |
| 登录 | `login:code:{phone}`、`login:token:{token}` | 验证码 String、公开用户资料 Hash |
| 店铺 | `cache:shop:{id}`、`shop:type:list`、`shop:geo:{typeId}` | 详情和分类 JSON、经纬度 GEO |
| 秒杀 | `seckill:stock:{voucherId}`、`seckill:order:{voucherId}` | 库存计数、已预扣用户 Set |
| [异步订单](seckill-design.md) | `queue:order`、`queue:order:deadlines`、`queue:order:dead` | 待消费 List、租约与重试 ZSet、死信 List |
| 探店 | `blog:liked:{blogId}`、`follow:{userId}`、`feed:{userId}` | 点赞和动态 ZSet、关注关系 Set |
| 签到和访问量 | `sign:{userId}:{yyyyMM}`、`uv:{yyyyMMdd}` | Bitmap、HyperLogLog |

## 运行检查

用[本地演示环境](quickstart.md)连续访问两次 `http://127.0.0.1:8080/api/shop/1`，在仓库根目录执行下列命令。第一次访问后可看到店铺 JSON 和有限的物理 TTL。键过期后再次访问会重新生成。

```sh
docker compose exec redis redis-cli GET cache:shop:1
docker compose exec redis redis-cli TTL cache:shop:1
mvn -f hm-dianping/pom.xml -Dtest=CacheClientTest test
```

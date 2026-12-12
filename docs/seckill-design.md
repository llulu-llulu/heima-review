# 秒杀订单如何从预扣走到落库

`POST /voucher-order/seckill/{id}` 返回的订单号表示请求已被 Redis 接收。订单是否创建成功，以 MySQL 的 `tb_voucher_order` 记录为准。当前没有支付、超时取消或订单状态轮询接口。

## 请求与消费

```mermaid
flowchart TD
    A["校验秒杀券与活动时间"] --> B["Lua 校验库存与用户资格"]
    B -->|通过| C["预扣库存、记录用户、写入 List"]
    C --> D["返回订单 ID"]
    C --> E["消费者领取 30 秒租约"]
    E --> F["用户锁 + MySQL 事务"]
    F -->|提交成功或同 ID 已落库| G["ACK，清理租约"]
    F -->|确认库存不足| H["校正 Redis 库存，解除本次用户标记"]
    F -->|锁冲突或提交结果不明| I["延迟重试"]
    I -->|仍有次数| E
    I -->|已尝试 3 次| J["进入死信队列，核对订单"]
    E -->|进程退出，租约过期| I
```

1. [订单服务](../hm-dianping/src/main/java/com/hmdp/service/impl/VoucherOrderServiceImpl.java) 先从 MySQL 查询活动时间，再生成订单 ID。入口仍有一次数据库读取。
2. [预扣脚本](../hm-dianping/src/main/resources/seckill.lua) 检查 `seckill:stock:{voucherId}` 和 `seckill:order:{voucherId}`，预扣并向 `queue:order` 执行 `RPUSH`。消息中的 ID 用十进制字符串保存，避免 Lua 浮点数丢失精度。
3. [消费者](../hm-dianping/src/main/java/com/hmdp/service/order/VoucherOrderConsumer.java) 每个实例启动一个工作线程。通过 [队列脚本](../hm-dianping/src/main/resources/order-queue.lua) 优先领取到期任务，再处理旧版 processing 队列，最后从主队列 `LPOP`。空闲时每 200 毫秒轮询一次。
4. 消费者获取 `lock:order:{userId}` 后，经 Spring 事务代理查询用户与券的已有订单。新订单在同一事务内执行 `stock = stock - 1 WHERE voucher_id = ? AND stock > 0` 并插入订单。插入影响行数为 0 会抛出异常，回滚库存扣减。
5. 事务提交后再确认消息。相同 ID 重投直接确认，其他 ID 命中同一用户与券时进入死信，避免把另一个订单号误报为成功。

## 故障处理

| 场景 | 处理方式 |
| --- | --- |
| 数据库已提交，ACK 前进程退出 | 30 秒租约到期后重新领取，按已有订单 ID 去重 |
| 旧消费者延迟返回 | 每次领取都会更换随机令牌，过期持有者无法确认或补偿新持有者的任务 |
| 获取锁失败、数据库异常或事务结果未知 | 保留预扣，首次失败后等待 1 秒，第二次失败后等待 2 秒，第三次失败转死信 |
| 连续三次进程崩溃 | 领取时已记入尝试次数，第三次租约到期后转死信 |
| MySQL 条件扣减失败 | 同一脚本将残留正库存校正为零、移除用户标记并清理租约，避免反复发放虚假库存 |
| 消息缺失 ID、ID 非正数或格式异常 | 直接转死信，跳过数据库写操作 |

### 运行时检查

以下命令在 Redis CLI 中执行。死信和待处理任务都需要监控，尤其要关注持续增长的队列。

```text
LLEN queue:order
ZCARD queue:order:deadlines
LLEN queue:order:dead
LRANGE queue:order:dead 0 4
```

`queue:order:deadlines` 保存处理租约和待重试消息，分数是按 Redis 时钟计算的下一次可领取时间（毫秒）。`queue:order:owners` 与 `queue:order:attempts` 分别记录令牌和尝试次数。

处理死信时，先用消息中的订单 ID 和用户、券组合核对数据库。已提交的订单无需补库存。未提交的订单需核对活动时间、用户标记和两侧库存，再决定是否按原 ID 重放或人工撤销预扣。不要直接清空死信队列或批量增加库存。

## 升级与验证

1. 暂停旧消费者和秒杀入口，备份数据库。已有环境先检查用户与券组合的重复记录并人工核实，禁止直接覆盖现有数据库。
2. 新环境先导入原始建表数据。接着在目标数据库执行一次 [唯一索引迁移](../hm-dianping/src/main/resources/db/upgrade-voucher-order.sql)，建立 `uk_user_voucher (user_id, voucher_id)`。应用启动时不会自动执行该脚本。
3. 启动新版本。保留原有 `queue:order` 和 `queue:order:processing`，新消费者会继续处理其中的消息。避免新旧版本同时消费。
4. 在 `hm-dianping` 目录执行测试。第二条命令需在本机启动专用测试 Redis，测试使用随机前缀并只清理自身创建的键。

```bash
mvn -Dtest=VoucherOrderConsumerTest test
mvn -Dorder.redis.port=6379 -Dtest=OrderQueueRedisIT test
```

当前实现面向单机 Redis，建议使用 Redis 7。多键 Lua 脚本未适配 Redis Cluster 跨槽执行。租约解决消费者中断后的恢复，Redis 实例自身的数据丢失仍取决于持久化、复制和淘汰配置。生产部署还需单独建立告警、对账和死信处理流程。

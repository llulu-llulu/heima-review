# 本地生活点评平台 · 外卖与堂食

基于黑马点评课程项目扩展。用户可以用原有账号浏览门店、点餐、查看历史订单和咨询门店客服。商家可以维护授权门店的菜单。外卖保存配送地址快照，堂食记录桌号。支付仅供本地模拟，尚未接入支付渠道或骑手调度。

[点餐与客服接口](docs/dining.md) · [演示步骤](docs/dining-demo-interview.md) · [故障恢复与检索验证](docs/dining-release-validation.md) · [交易压测记录](docs/dining-benchmark-2026-12-08.md)

## 项目架构

下图对应默认 Docker Compose 部署。点评、餐饮和客服运行在同一个 Java 11 / Spring Boot 应用中。虚线表示可选的模型与向量检索调用。

```mermaid
flowchart TB
    Browser["点餐页 · 点评站点"] --> Web["Nginx<br/>静态资源与 /api 代理"]
    Web --> App["Spring MVC<br/>登录态与接口路由"]
    App --> Trade["餐饮交易<br/>菜单、下单、订单历史"]
    App --> Local["本地生活<br/>点评、秒杀、商家助手"]
    App --> Support["门店客服<br/>知识检索、查单、预约"]
    Trade <-->|建单与延迟关单| MQ["RocketMQ"]
    Trade --> Store["MySQL + Redis<br/>业务数据、缓存与会话"]
    Local --> Store
    Support --> Store
    Support -.-> AI["百炼 + Qdrant<br/>对话、向量检索与重排"]
    classDef entry fill:#f3f5f6,stroke:#849b9b,color:#203738
    classDef service fill:#e3f4eb,stroke:#478768,color:#173f30
    classDef infra fill:#fff2dc,stroke:#bd9043,color:#654209
    class Browser,Web,App entry
    class Trade,Local,Support service
    class MQ,Store,AI infra
```

| 从哪里读代码 | 核心实现 |
| --- | --- |
| [餐饮订单](hm-dianping/src/main/java/com/hmdp/dining/DiningOrderService.java) | MySQL 保存订单和待处理事件，Redis Lua 整单预留库存。[事件派发器](hm-dianping/src/main/java/com/hmdp/dining/DiningJobs.java)重试投递并扫描超时单。 |
| [菜单与门店缓存](hm-dianping/src/main/java/com/hmdp/dining/ShopCacheLayers.java) | Caffeine 本地缓存、Redis 共享缓存，门店更新后用失效事件和广播清理缓存。 |
| [餐饮客服](hm-dianping/src/main/java/com/hmdp/dining/support) | 默认支持 BM25 关键词检索。配置百炼后可对话、查本人订单、发起预约。确认预约时才扣减座位。 |
| [点评与秒杀](hm-dianping/src/main/java/com/hmdp/service/impl) | 保留附近门店、博客、点赞、关注、Feed 和签到。优惠券秒杀由 [Lua](hm-dianping/src/main/resources/seckill.lua) 校验库存与一人一单，通过 Redis Stream 异步落库。 |
| [原点评 AI 模块](hm-dianping/src/main/java/com/hmdp/ai) | `/ai/**` 下的[商家助手](docs/ai-merchant-copilot.md)、[店铺问答](docs/shop-rag-design.md)和[店铺推荐](docs/lightweight-agent-design.md)使用 `MockLlmClient`。餐饮客服单独使用 `/dining/support/**`。 |

## 在本地下一笔外卖单

安装支持 `--wait` 的 Docker Compose v2，在含 [dining.html](nginx/dining.html) 的餐饮分支根目录执行。默认映射端口为 8080、8081、3307、6380。示例数据库和 Redis 配置仅适合本地隔离环境。

```sh
docker compose up -d --build --wait --wait-timeout 240
docker compose ps
```

1. 打开 [登录页](http://localhost:8080/login.html)，使用测试手机号 `13800007801` 点击“发送验证码”。本地演示不发送短信，在两分钟内运行下方命令读取六位验证码。

   ```sh
   docker compose exec -T redis redis-cli --raw GET login:code:13800007801
   ```

2. 完成登录后，在**同一标签页**打开 [门店点餐](http://localhost:8080/dining.html)。在门店 1 选两份番茄鸡蛋饭和一份香菇鸡肉饭，选择外卖并填写示例地址，提交订单。按初始菜单计算，合计 **58 元**。
3. “订单详情”会自动查询建单进度。进入“待支付”后取消，在“我的订单”里按“已取消”筛选。刷新页面后仍能从历史记录打开详情。
4. 在“门店客服”中输入“退款”，点击“搜索知识库”查看本店条款和引用。下单、查单与关键词搜索无需模型密钥。模拟支付和“询问客服”的配置见[餐饮模块说明](docs/dining.md)。

[点评首页](http://localhost:8080/)和[商家助手](http://localhost:8080/ai.html)共用同一套服务。体验结束后用 `docker compose down` 停止服务并保留数据卷。

## 开发与测试

使用 JDK 11 和 Maven 运行后端测试。订单测试采用 H2 的 MySQL 兼容模式和模拟 Redis 脚本结果。前端语法检查需要 Node.js。

```sh
mvn -B -f hm-dianping/pom.xml verify
node --check nginx/dining.js
docker compose config --quiet
```

只调试 Java 后端时，可在未启动整套服务的环境中单独启动 MySQL 和 Redis。以下命令使用 Compose 默认端口和 POSIX shell。应用读取仓库中的 [application.yaml](hm-dianping/src/main/resources/application.yaml)，通过环境变量覆盖连接参数。

```sh
docker compose up -d --wait mysql redis
DB_PORT=3307 REDIS_PORT=6380 mvn -f hm-dianping/pom.xml spring-boot:run
```

此时直接访问 `http://localhost:8081/shop-type/list` 检查服务，后端路径省略 `/api`。默认由本地任务处理订单事件。要验证 Nginx、RocketMQ、Qdrant 和模型接口联动，按[临时环境验证步骤](docs/dining.md#开发验证)运行 [CI 冒烟测试](.github/workflows/dining-check.yml)。在全新测试栈上可用 `python3 scripts/dining-smoke.py --browser` 加测手机和桌面布局下的下单、取消和历史翻页，需要 Playwright 与 Chromium。

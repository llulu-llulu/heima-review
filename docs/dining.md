# 餐饮点餐与门店客服

代码沿用黑马点评的登录、门店和 Spring Boot 应用。点餐支持单店多 SKU，堂食保存桌号，外卖保存配送地址快照。订单金额来自服务端价格快照，单位为分。当前支付入口用于本地模拟，配送记录到地址，未连接真实支付渠道或骑手平台。

## 启动和体验

在仓库根目录执行 `docker compose up -d --build`。打开 `http://localhost:8080/dining.html`，使用原项目账号登录后回到点餐页。门店 1 有两道示例菜、配送和退款规则、标明来源为示例的问答，以及一个次日预约时段。启动时会在现有数据库上创建餐饮表；初始化脚本重跑保留现有库存和订单。

| 配置 | 用途 |
|---|---|
| `DINING_DEMO_PAYMENT=true` | 开放本地模拟支付。默认关闭。 |
| `DASHSCOPE_API_KEY` | Docker Compose 将环境中的百炼密钥传入应用。 |
| `DASHSCOPE_HOST` | 可按百炼地域或工作空间设置服务地址。 |
| `DINING_AI_MODEL` | 支持工具调用的聊天模型，默认为 qwen-plus。 |
| `DINING_INDEX_ENABLED=true` | 启动后台文档向量化，调用百炼会产生模型用量。 |
| `DINING_TRANSPORT` | Compose 配置为 rocketmq。直接运行 Java 时默认 local，通过同一个事件表执行履约。设置 sync 可在请求内完成建单。 |

启用百炼并打开索引开关后，重新执行 `docker compose up -d app`。后台将新增或变更的文档写入 Qdrant。未配置模型时仍可点餐、取消和使用关键词检索。修改示例菜品需在 `dining_manager` 中明确授权用户和门店；普通用户只能读取菜单。

## HTTP 入口

Nginx 使用 `/api` 前缀，后端直连使用表内路径。所有餐饮接口沿用项目的 `authorization` 登录请求头。

| 请求 | 功能 |
|---|---|
| GET /dining/shops/1/menu | 查询门店菜单 |
| PUT /dining/shops/1/menu/101 | 更新菜名、说明、价格、上架状态，提交后通知各实例清缓存 |
| POST /dining/orders | 提交订单并返回订单 ID、状态和行项目 |
| GET /dining/orders/{id} | 查询本人的订单 |
| POST /dining/orders/{id}/pay 或 /cancel | 模拟支付或取消 |
| GET /dining/support/search?shopId=1&query=退款 | 检索本店文档，返回来源 ID 和实际使用的检索策略 |
| POST /dining/support/chat | 传入 shopId、sessionId 和 question |
| POST /dining/support/reservations/{token}/confirm | 当前登录用户确认预约后扣减余位 |

下单示例

```json
{"requestId":"lunch-001","shopId":1,"mode":"DINE_IN","destination":"A12","items":[{"skuId":101,"quantity":2},{"skuId":102,"quantity":1}]}
```

相同账号重试同一请求编号时返回原单。相同编号更换菜品、桌号或地址会返回冲突。外卖使用 `DELIVERY` 和配送地址。

## 一致性和故障恢复

- MySQL 先保存可重放的订单意图和事件。库存预留在有序 SKU 行锁下取得数据库库存快照，通过 Lua 一次校验整单、登记各菜品的临时占用。Redis 存的是尚未结转的预留量。接口中断后调度器接续未完成的事件。
- RocketMQ 消费方持有订单行锁，校验状态，完成所有 SKU 的条件扣减，原子转为待支付。数据库事务提交时登记释放 Redis 预留和发送延迟消息的事件。释放脚本按订单执行一次。
- 创建订单的消息重复到达时检查当前状态。发送方保留失败事件并退避重试，消费方按 RocketMQ 的重试策略进入 `%DLQ%dining-fulfillment`。排查时可按订单 ID 对照 `dining_order`、`dining_line` 和 `dining_event`。死信重放前检查订单是否已超时。
- 待支付订单到期后由延迟消息触发关闭，数据库定时扫描补处理超期订单。支付与取消锁定相同订单。已支付订单收到超时事件时保留已支付状态，已取消订单再次收到取消事件时保留现有库存。
- 门店与菜单更新使用同事务失效事件；派发器先删 Redis，再广播清理 Caffeine。短 TTL 限制断线实例读取旧值的时间。带逻辑过期的热点门店缓存另设随机物理 TTL。

## 客服数据流

静态资料来自上架菜品与 `dining_knowledge`。以门店、资料来源和内容生成版本化文档 ID。查询仅在本店当前文档 ID 范围内召回。中文单字、双字和英文词项用于 BM25；百炼 text-embedding-v3 提供 1024 维向量。RRF 合并两个候选列表，qwen3-rerank 排序。检索返回实际使用的策略，云端不可用时可返回已有的召回结果。示例资料可替换为获得授权、已脱敏的历史问答。

模型读取本次会话的上下文，将指代改写为独立查询后调用检索工具。查询订单由服务端绑定当前用户，只把状态、订单编号和金额交给模型。门店预约先返回包含时段和人数的待确认提案；确认时再次检查余位，在一个事务中创建预约和扣减座位。Redis 按用户、门店和会话保存限长历史，30 分钟过期。

## 开发验证

GitHub Actions 另起临时 Compose 环境运行 `scripts/dining-smoke.py`。该用例访问 Nginx 和 Spring Boot 的正式 HTTP 入口，经过真实 MySQL、Redis、RocketMQ 和 Qdrant。百炼使用确定性的 HTTP 测试服务，验证请求格式、引用和工具调用，避免产生云端用量。该脚本依赖全新的示例库存，只用于临时环境。

`mvn -f hm-dianping/pom.xml test` 运行回归测试。订单单元测试使用 H2 MySQL 模式和模拟的 Redis 脚本返回值。独立压测在 Docker 中启动 MySQL、Redis 和 RocketMQ，记录客户端下单耗时并核对每种菜品的库存。缓存命中、订单对账及 200 题检索基线见[本轮实测报告](dining-benchmark-2026-12-08.md)。

设计参考采用 [DineFlow-AI](https://github.com/du-labs1/DineFlow-AI) 的餐饮助手业务边界，以及 [macrozheng/mall 的订单服务](https://github.com/macrozheng/mall/blob/master/mall-portal/src/main/java/com/macro/mall/portal/service/impl/OmsPortalOrderServiceImpl.java) 的超时关单与库存处理场景。

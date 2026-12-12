# 餐饮点餐与门店客服

从[架构图与本地登录](../README.md)开始。点餐页位于 [nginx/dining.html](../nginx/dining.html)，交互逻辑位于 [nginx/dining.js](../nginx/dining.js)。每单限一家门店，支持多种菜品。金额由服务端根据下单时的单价计算，单位为分。外卖保存配送地址快照，堂食保存桌号。当前版本仅模拟支付，尚未接入实际配送。

## 启动和体验

首次使用空数据卷时，MySQL 容器会导入点评基础数据。应用启动时执行 [dining.sql](../hm-dianping/src/main/resources/db/dining.sql)，建表并补充门店 1 的示例菜单、配送规则、退款规则、问答和次日 18 点的预约时段。重复启动会保留现有库存和订单。

| 环境变量 | 用途 |
| --- | --- |
| `DINING_DEMO_PAYMENT=true` | 开启本地模拟支付，默认关闭。 |
| `DASHSCOPE_API_KEY`、`DASHSCOPE_HOST` | Compose 将密钥和服务地址传给应用。直接启动 Java 时使用 `DINING_AI_KEY`、`DINING_AI_HOST`。 |
| `DINING_AI_MODEL` | 支持工具调用的聊天模型，默认为 `qwen-plus`。 |
| `DINING_INDEX_ENABLED=true` | 启用后台向量索引，需配置百炼和 Qdrant。索引、模型对话及在线检索均可能产生用量。 |
| `DINING_RETRIEVAL_MODE` | 默认 `auto`。无密钥时只做本地关键词检索。具体策略见[客服数据流](#客服数据流)。 |
| `DINING_TRANSPORT` | Compose 文件指定 `rocketmq`。直接启动 Java 时默认 `local`，由定时任务消费事件表。设置 `sync` 可在请求内建单。 |

### 演示路径

开启模拟支付后启动完整服务。若已在运行，重新创建 `app` 容器即可应用配置变更。密钥只在本机环境中设置，避免写入仓库。

```sh
# POSIX shell
DINING_DEMO_PAYMENT=true docker compose up -d --build --wait --wait-timeout 240
```

```powershell
# PowerShell
$env:DINING_DEMO_PAYMENT = 'true'
docker compose up -d --build --wait --wait-timeout 240
```

1. 按 [README 登录步骤](../README.md#在本地下一笔外卖单)进入点餐页。登录令牌保存在当前标签页的 `sessionStorage`。如遇 HTTP 401，在同一标签页重新登录。
2. 打开门店 1，先下堂食单并填写桌号。查询至待支付，点击“模拟支付”。再下一笔外卖单，填写示例配送地址，待支付后取消。
3. 进入“我的订单”，分别筛选已支付和已取消，再查看全部订单。选择历史记录可重新查询详情，无需保存订单号。菜单切换门店后，订单历史仍覆盖本人所有门店。
4. 未配置模型时，可搜索“取消”查看退款政策和文档 ID。已配置百炼时，可向客服发送“查询订单”及本人订单号。演示预约时先询问可用时段，选定时间和人数后，在页面确认预约。

完整演示和历史压测数据见[演示与面试说明](dining-demo-interview.md)。

## HTTP 入口

通过 Nginx 请求时在表中路径前加 `/api`，如 `http://localhost:8080/api/dining/orders`。直连 Spring Boot 使用 `http://localhost:8081/dining/orders`。所有餐饮接口都要求 `authorization` 请求头，值为登录接口返回的原始令牌。业务失败时检查 `success` 和 `errorMsg`。

| 请求 | 功能 |
| --- | --- |
| `GET /dining/shops/1/menu` | 查询门店的上架菜单 |
| `PUT /dining/shops/1/menu/101` | 修改菜名、说明、价格及上架状态。需在 `dining_manager` 授予对应门店的管理权限 |
| `POST /dining/orders` | 提交单店订单，返回订单 ID、状态和明细 |
| `GET /dining/orders` | 分页查询本人订单，可按状态筛选 |
| `GET /dining/orders/{id}` | 查询本人订单详情，包括配送地址或桌号与到期时间 |
| `POST /dining/orders/{id}/pay` | 模拟支付未过期的待支付订单 |
| `POST /dining/orders/{id}/cancel` | 取消已受理、已预留或待支付的订单 |
| `GET /dining/support/search?shopId=1&query=退款` | 搜索当前门店，返回来源 ID 与实际检索策略 |
| `POST /dining/support/chat` | 传入 `shopId`、`sessionId` 和 `question`，获得回答、引用和待确认预约 |
| `POST /dining/support/reservations/{token}/confirm` | 确认本人的预约提案并扣减座位 |

### 提交外卖订单

以下请求体使用初始菜单，合计 `5800` 分。改为堂食时将 `mode` 设为 `DINE_IN`，并用桌号替换 `destination`。

```json
{
  "requestId": "lunch-001",
  "shopId": 1,
  "mode": "DELIVERY",
  "destination": "示例园区 1 号楼前台",
  "items": [{"skuId": 101, "quantity": 2}, {"skuId": 102, "quantity": 1}]
}
```

- 每次新下单使用新 `requestId`，允许 1 至 64 位英文字母、数字、下划线和连字符。相同账号重试相同内容与编号会返回原单。复用编号修改门店、就餐方式、桌号或地址、菜品或数量时，服务端拒绝请求。
- 每单可提交 1 至 50 个明细项，同一菜品合并后限 1 至 99 份。客户端只提交编号与数量，价格以服务端快照为准。
- 异步建单时，提交成功后可能仍在预留阶段。点餐页每隔 2 秒自动查询当前订单，最多重试 6 次。切换订单或修改订单号会停止旧订单的自动查询。仍在处理时可手动查询，进入 `PENDING_PAYMENT` 后才可模拟支付。

### 查询我的订单

服务端按登录身份查询本人在所有门店的订单。结果按创建时间倒序，同一秒按订单 ID 倒序。列表保留下单时的价格、菜名和数量，省略配送地址和桌号。选择订单后可通过详情接口读取这些信息。

| 查询参数 | 可选值与行为 |
| --- | --- |
| `limit` | 每页 1 至 50 单，默认为 10 |
| `status` | 省略时查询所有状态。支持 `ACCEPTED`、`RESERVED`、`PENDING_PAYMENT`、`PAID`、`CANCELLED`、`REJECTED` |
| `cursor` | 首页省略。下一页传上次返回的 `data.nextCursor`，保留原筛选条件。缺少该字段时已到末页 |

点餐页每次加载 5 单。`created_at` 使用数据库本地时间，格式为 `YYYY-MM-DDTHH:mm:ss`。

先以 `GET /api/dining/orders?limit=1&status=PAID` 查询已支付订单。如果还有下一页，在相同路径后追加 `&cursor=<nextCursor>`。游标是本页最后一笔订单的 UUID，该订单状态发生变化后仍可继续翻页。切换筛选条件时从第一页重新查询。无效或属于其他用户的游标均会得到“无效的订单游标”。

返回的 `data.orders` 为数组，每项包含 `id`、`shop_id`、`mode`、`status`、`total_cents`、`created_at` 和 `items`。每个明细项包含 `sku_id`、`name`、`unit_cents` 和 `quantity`。没有匹配记录时返回空数组。`created_at` 使用数据库当地时间，格式为 `2026-12-08T12:30:00`。

## 一致性和故障恢复

```mermaid
flowchart TD
    Start["已受理 ACCEPTED"] -->|Redis 整单预留| Held["已预留 RESERVED"]
    Start -->|库存不足| Rejected["已拒绝 REJECTED"]
    Held -->|复核库存不足| Rejected
    Held -->|MySQL 扣减成功| Pending["待支付<br/>PENDING_PAYMENT"]
    Pending -->|到期前模拟支付| Paid["已支付 PAID"]
    Start -->|取消或超时| Cancel["已取消 CANCELLED"]
    Held -->|取消或超时| Cancel
    Pending -->|取消或超时，返还库存| Cancel
    classDef active fill:#e3f4eb,stroke:#478768,color:#173f30
    classDef closed fill:#f3f5f6,stroke:#849b9b,color:#203738
    class Start,Held,Pending active
    class Rejected,Cancel closed
    style Paid fill:#226548,stroke:#174834,color:#fff
```

- **接单与预留**。MySQL 在同一事务写入订单、菜品快照和 `RESERVE` 事件。预留时按 SKU 顺序加行锁获取库存快照，Lua 一次校验整单并登记临时占用。接口中断后调度器可接续处理。
- **建单与释放**。Redis 预留成功后登记 `CREATE` 事件。Compose 中派发器发布到 RocketMQ 的 `DiningOrders` 主题。消费方锁定订单，校验状态和库存，整单扣减后进入待支付，同时登记 `EXPIRE` 和 `RELEASE` 事件。释放脚本按订单幂等撤销临时占用。
- **重试与排查**。投递失败时事件留表并退避重试。消费失败超过重试次数后进入 `%DLQ%dining-fulfillment`。按订单 ID 对照 `dining_order`、`dining_line`、`dining_event`，重放前检查状态和到期时间。
- **关闭订单**。下单起 30 分钟到期。延迟消息触发关单，定时任务每轮结束后间隔 15 秒扫描超期订单。支付、取消与关单锁定同一订单，只有待支付订单取消时才返还已扣减的 MySQL 库存。重复取消不会重复返还。
- **更新菜单**。门店与菜单更新在同一事务写入缓存失效事件。派发器删除 Redis 缓存并广播清理 Caffeine，本地缓存 12 秒后过期。

## 客服数据流

静态资料来自上架菜品与 `dining_knowledge`。门店、来源和内容共同决定文档 ID。检索只允许返回当前门店有效的文档。示例资料可替换为获得授权、已脱敏的历史问答。

1. **召回**。BM25 使用中文单字、双字和英文词项。启用百炼并打开索引开关后，后台将新增或变更的文档用 `text-embedding-v3` 转为 1024 维向量，写入 Qdrant。检索时用 RRF 合并关键词与向量候选，按策略决定是否调用 `qwen3-rerank`。
2. **对话与引用**。客服优先尝试按门店政策原文和菜价回答，其他问题交给模型调用工具。Redis 按用户、门店和会话保存最近 12 条消息，30 分钟过期。查单工具根据登录身份查询，只把状态、订单编号和金额交给模型。
3. **预约**。工具按门店本地时间核对开放时段，将 `18:00:00` 和 `18:00` 识别为同一分钟，拒绝非零秒、带时区的时间和非整数人数。待确认提案有效期 5 分钟，服务端直接从已校验的时段生成年月日、星期、时间和人数。当前用户确认后，服务端再次检查时段和余位，在同一事务中创建预约并扣减座位。

在 `dining_knowledge` 中使用明确的政策标题，例如 `漏送退款。` 后接正文，对应 `kind=refund`。也支持 `送错退款。`、`夜间配送。` 和 `包间。`，分别使用 `refund`、`delivery` 和 `faq`。命中时返回本店规则并附文档 ID，日期条件不明确时追问。重复标题交给通用检索处理。询价时若完整菜名只匹配一道在售菜品，可直接返回菜单价与引用。

### 检索策略

| `DINING_RETRIEVAL_MODE` | 行为 |
| --- | --- |
| `bm25` / `dense` | 单独使用关键词或向量候选。无可用向量时保留关键词结果 |
| `hybrid` / `auto` / `rerank` | `hybrid` 返回 RRF 排序。其余两种在双路召回后尝试全量重排 |
| `adaptive` / `budgeted` | 两路首选一致时跳过重排。`budgeted` 另按剩余时间限制重排 |
| `hybrid-budgeted` / `hybrid-budgeted-cached` | 限时向量召回后直接返回 RRF 排序。后者在同一门店复用相同查询的向量，仍检索当前文档 |

三种限时策略共用每实例最多 16 个工作线程的执行池，向量生成最多等待 620 毫秒。该限制不包含后续 Qdrant 查询。向量服务超时、限流或不可用时保留 BM25 结果，重排失败时保留融合结果。检查响应的 `strategy`、`stageMs` 和 `retrievalFailure` 区分实际路径。

## 开发验证

[百炼在线验收](../.github/workflows/dining-live-check.yml)在全新的容器中运行，使用合成顾客、模拟订单和[三家门店的固定资料](../scripts/bench/dining-holdout.json)。执行会消耗聊天、向量化和重排额度。工作流进入默认分支后可手动运行。在 `codex/dining-order-history` 上，只有改动该工作流文件且提交消息包含 `[live-dining]` 的推送才会自动执行。若同时包含 `[reservation-only]`，只验证一次预约对话并关闭后台索引。

| 验收项 | 通过条件 |
| --- | --- |
| 退款、同名饮品与追问 | 引用本店原文，区分两店的价格、温度和配料。跨店复用会话编号 |
| 营养数据缺失与地址 | 缺少蛋白质含量时明确说明，不编造克数。地址和门牌号须正确 |
| 订单归属 | 缺订单号时追问。本人查到已取消及 5800 分，换账号后查不到金额和状态 |
| 预约 | 只生成两人待确认提案，核对日期、星期、时间、人数和确认令牌，座位数和预约记录不变 |
| 三店向量检索与重排 | 三家店各查一次同名商品。命中本店首条，核对 Qdrant 召回和百炼重排实际完成，降级单列为失败 |

前四项共 10 回合，以 BM25 提供知识，每回合最多调用 4 次聊天模型。仅开启 `DINING_BENCHMARK_ENABLED=true` 时，聊天响应中的 `benchmark` 才返回成功模型调用次数及已分派的工具名。工具名包括被业务拒绝的查询。快捷答复计为零次，无法通过在线验收。额外的 3 个检索用例单独评估向量路径。请勿在生产环境开启评测接口。

### 2026-12-12 在线抽测记录

[首轮客服与检索](https://github.com/llulu-llulu/heima-review/actions/runs/48927065331)的 10 个回合共完成 19 次对话模型调用，单回合耗时中位数 2.11 秒，范围 0.84 至 3.54 秒。三店的 3 次检索均完成向量召回与重排，首位命中本店目标文档。该样本只验证固定案例，无法估计线上准确率。

| 预约检查 | 观察与处理 |
| --- | --- |
| 首轮 | 原检查通过。人工复核发现回复误称 2026-12-13 是星期六。收紧断言，改由服务端按提案计算星期 |
| [首次专项复测](https://github.com/llulu-llulu/heima-review/actions/runs/48927594563) | 工具被调用但未生成提案，测试失败。日志没有保留参数，无法确定该次失败的具体输入。另行复现并修复了等价时间格式不匹配 |
| [修复后专项复测](https://github.com/llulu-llulu/heima-review/actions/runs/48927909426) | 依次调用 `queryShop` 和 `prepareReservation`。服务端返回星期日 18:00、2 人、待确认。座位和预约记录无变化 |

### 本地交易与页面回归

2026-12-12 在四个全新数据卷上各执行一轮。每轮运行浏览器回归和并发脚本，合计 68 笔并发测试订单，数量不含单独的页面和冒烟订单。最终构建的 Maven 测试 113 项通过，无跳过。支付为模拟支付，模型由本地 HTTP 服务模拟。

| 场景 | 四轮观察 |
| --- | --- |
| 并发重试与越权 | 每轮 8 次同请求只建一单，3 种改动被拒。其他账号访问详情、翻页、取消和支付均被拒 |
| 双商品库存竞争 | 每轮均为 4 单待支付、4 单拒绝，余量 60 和 0。取消后恢复为 100 和 80 |
| 支付和取消竞争 | 每轮 8 组，成功支付数依次为 5、4、5、5。每组只有一个动作成功，重复执行获胜动作未重复扣减 |
| 对账与界面 | 每轮库存与已付明细一致，Redis 预留与待派发事件归零。Chromium 在 390 和 1200 像素宽度下检查订单历史 |

[功能检查工作流](../.github/workflows/dining-check.yml)先用 JDK 11、Maven 运行后端测试并构建 JAR，再启动临时容器。订单测试使用 H2 的 MySQL 兼容模式和模拟的 Redis 脚本结果。仅做单元测试可运行 `mvn -f hm-dianping/pom.xml test`。

完整 HTTP 验证需要 Docker Compose v2、Python 3、Node.js 及**全新、独立的测试环境**。脚本假定初始库存为 100 和 80，且会写入订单与预约。测试栈共用默认端口和固定容器名，先在原开发环境运行 `docker compose down` 停止服务并保留数据卷。以下命令在仓库根目录的 POSIX shell 中执行，每次用独立项目名创建新卷。测试配置用本地 HTTP 服务模拟百炼，无需云端密钥。

```sh
(
  set -e
  mvn -B -f hm-dianping/pom.xml verify
  node --check nginx/dining.js
  docker compose config --quiet
  export COMPOSE_PROJECT_NAME="dining-check-$(date +%s)"
  trap 'docker compose -f docker-compose.yml -f scripts/dining-ci.compose.yml down' EXIT
  docker compose -f docker-compose.yml -f scripts/dining-ci.compose.yml up -d --build --wait --wait-timeout 240
  python3 -m pip install aiohttp==3.11.18
  python3 scripts/dining-smoke.py
  python3 scripts/bench/dining_order_checks.py
)
```

[冒烟脚本](../scripts/dining-smoke.py)通过 Nginx 调用后端，使用真实 MySQL、Redis、RocketMQ 和 Qdrant。测试栈的 `Dockerfile.ci` 直接复制本机打包的 JAR，更改 Java 代码后需重新执行 `verify`。子 Shell 退出时会停止测试服务，保留测试卷供排查。

[订单并发测试](../scripts/bench/dining_order_checks.py)在冒烟检查之后运行，使用 8 个独立账号。它核对重复提交、跨账号访问、双商品库存争抢、支付与取消互斥，以及订单列表与实际归属。检查等待事件表清空，再核对 Redis 预留和 MySQL 库存。支付采用模拟接口，可能留下已支付测试订单。每次重跑须用新测试卷。

如需一并验证页面，先用 `python3 -m pip install playwright` 与 `python3 -m playwright install chromium` 准备浏览器。将上述子 Shell 中的冒烟命令替换为 `python3 scripts/dining-smoke.py --browser`。脚本使用另一个测试账号下单并取消 6 次，在 390 和 1200 像素宽度下检查自动查单、详情、状态筛选、翻页和空列表。可用 `CHROMIUM_PATH` 指向已安装的 Chromium。若通过 Compose 覆盖了 Nginx 的宿主机端口，设置 `DINING_TEST_PORT` 与之匹配。

- [发布验证报告](dining-release-validation.md)记录 Broker 故障、死信重放、双实例缓存失效和跨门店多轮引用测试。
- [交易与检索基线](dining-benchmark-2026-12-08.md)列出测试环境、库存对账及 200 题检索结果。
- 复跑[并发降级](dining-release-validation.md#单实例并发降级与恢复)或[向量缓存对照](dining-release-validation.md#重复查询的向量缓存)时，按[检索评测工作流](../.github/workflows/dining-rag-eval.yml)准备独立评测栈、依赖和百炼配置。分别运行 `python3 scripts/bench/rag.py --concurrency-sweep` 或 `python3 scripts/bench/rag.py --cache-sweep`，每次使用新测试数据卷。

设计参考采用 [DineFlow-AI](https://github.com/du-labs1/DineFlow-AI) 的餐饮助手业务边界，以及 [macrozheng/mall 的订单服务](https://github.com/macrozheng/mall/blob/master/mall-portal/src/main/java/com/macro/mall/portal/service/impl/OmsPortalOrderServiceImpl.java) 的超时关单与库存处理场景。

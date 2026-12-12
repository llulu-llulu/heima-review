# 店铺问答如何找到证据

以示例库中的“103茶餐厅的代金券怎么用？”为例。店名同时出现在店铺、优惠券和探店笔记中。先匹配店名，再给命中“代金券”的内容加分。因此，即使只取一条证据，排在首位的也是包含使用规则的 `voucher:1`。

## 试一次问答

通过 Nginx 请求时，路径前加 `/api`。直接请求后端可用以下命令，`TOKEN` 填登录接口返回的令牌。

```bash
curl -sS http://localhost:8081/ai/shop/ask \
  -H "authorization: $TOKEN" -H "Content-Type: application/json" \
  -d '{"question":"103茶餐厅的代金券怎么用？","typeId":1,"limit":1}'
```

重点看 `data.references` 和 `data.needMoreInfo`。下表按仓库自带的 [示例数据](../hm-dianping/src/main/resources/db/hmdp.sql) 和 `limit=1` 列出预期结果。

| 问题 | typeId | 首条引用 | 读者可以核对的内容 |
| --- | --- | --- | --- |
| 103茶餐厅的代金券怎么用？ | 1 | `voucher:1` | 券规则中有“仅限堂食” |
| 103茶餐厅几点营业？ | 1 | `shop:1` | 营业时间为 10:00–22:00 |
| 运河上街有哪些火锅店？ | 1 | `shop:9` | 店名同时命中商圈和品类 |
| 火星基地的优惠券 | 1 | 无 | 只有“优惠券”命中，缺少对应商户证据 |

## 请求经过哪些环节

1. [KnowledgeIndexService](../hm-dianping/src/main/java/com/hmdp/ai/service/KnowledgeIndexService.java) 首次检索时读取店铺、优惠券和探店博客，生成一份进程内快照。后续请求复用索引。
2. [ShopSearchIndex](../hm-dianping/src/main/java/com/hmdp/ai/service/ShopSearchIndex.java) 归一化全半角和大小写，去掉部分问句用语。连续中文按相邻两字建索引，例如“茶餐厅”拆成“茶餐”和“餐厅”。英文和数字按连续词匹配。
3. 只遍历命中词的倒排列表。若指定 `typeId`，三种来源都按所属店铺类型过滤。券和博客通过 `shopId` 关联商户，无法确定类型的文档不参与限定类型查询。
4. 检索区分主体词和“营业时间”“代金券”等属性词。至少命中一半主体词，且仅保留主体命中数最高的文档。主体命中标题计 3 分，正文计 1 分。同等主体覆盖下优先匹配所问属性，分数相同时按文档编号排序。默认取 5 条，范围为 1–20。
5. [ShopRagService](../hm-dianping/src/main/java/com/hmdp/ai/service/ShopRagService.java) 用命中文档构造上下文，同时将文档编号放入 `references`，在 `evidence` 中返回各来源前 180 个字符的摘录。若有店铺文档，按命中的店铺 ID 批量读取详情。无证据时返回 `needMoreInfo=true` 和空引用，跳过模型调用。

默认使用 Mock，可按[本地模型说明](local-model.md)切换到 Ollama。引用表示提供给模型的检索材料，不能逐句证明生成内容。`confidence` 是启发式提示，不能当作正确率。

## 刷新与故障处理

| 场景 | 行为 |
| --- | --- |
| 冷启动或快照已满 5 分钟 | 由第一个请求同步构建。并发请求等待同一轮更新，打分在锁外进行 |
| 普通查询自动刷新失败 | 保留上一份完整快照，30 秒后再尝试。快照满 15 分钟后停止回退 |
| 首次加载失败或手动重建失败 | 将异常向上抛出，保留已有快照，避免把部分结果当成完整索引 |
| 更新数据库后需要立即验证 | 带登录令牌调用下方接口，成功时返回本实例索引中的文档数 |

```bash
curl -sS -X POST http://localhost:8081/ai/shop/reindex -H "authorization: $TOKEN"
```

每个实例独立维护快照，重启后会重新加载。返回文档和标签按请求复制，单次检索分数不会写回索引。三次读取之间没有跨表一致性保证。该实现适合本地演示数据量，完整重建的成本随数据量增长。它只处理字面匹配，缺少向量语义检索、地理距离计算和库存实时校验。

## 回归测试

在 `hm-dianping` 目录运行 `mvn -Dtest=KnowledgeIndexServiceTest test`。测试覆盖中文问句排序、跨来源类型过滤、无关问题、并发冷启动、结果隔离、过期重试和手动重建。

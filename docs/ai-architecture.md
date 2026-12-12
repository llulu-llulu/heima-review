# AI 请求如何使用业务数据

用户询问「103茶餐厅的代金券怎么用？」时，Java 先根据店名找到相关资料，再把券规则、店铺信息和探店笔记随问题交给模型。返回的 `references` 由检索结果生成，用户可用它核对原始记录。

## 调用路径

```mermaid
flowchart TD
    A["登录校验"] --> B["店铺问答"]
    A --> C["智能推荐"]
    A --> D["商家运营"]
    A --> E["自由对话"]
    B --> F["中文倒排检索"]
    F -->|无命中| G["提示补充信息"]
    F -->|有命中| H["组织提示词和引用"]
    C --> I["选取候选、排序、查询券和笔记"]
    I --> H
    D --> H
    E --> J["LlmService"]
    H --> J
    J --> K["Mock 或 Ollama"]
    K -->|调用失败| L["返回降级文案"]
```

后端在启动时选择 `LlmClient` 实现。检索、排序、业务查询及数据写入权限由 Java 代码控制。模型不接收数据库连接信息，也没有执行 SQL 或创建订单的工具。

## 接口速查

均使用 `POST` 和 `authorization: <token>`。下表列出直连后端的路径，通过 Nginx 请求时在前面加 `/api`。获取登录令牌的方式见[本地运行指南](quickstart.md)。

| 路径 | 最小示例或操作 | 关键返回值 |
| --- | --- | --- |
| `/ai/shop/ask` | `{"question":"103茶餐厅几点营业？"}` | `answer`、`references`、`evidence`、`needMoreInfo` |
| `/ai/shop/reindex` | 无请求体，立即刷新当前实例的索引 | 索引内文档总数 |
| `/ai/agent/recommend-shop` | `{"query":"推荐餐厅","typeId":1,"maxCandidates":3}` | `shops`、`usedTools`、`reasons` |
| `/ai/merchant/copywriting` | `{"shopId":1,"activityType":"到店优惠"}` | `title`、`content`、`references` |
| `/ai/merchant/review-summary` | `{"shopId":1}` | `positiveSummary`、`commonKeywords` |
| `/ai/merchant/operation-advice` | `{"shopId":1,"businessGoal":"提升复购"}` | `adviceList` |
| `/ai/llm/chat` | `{"prompt":"给周末聚会起一个标题"}` | `content`、`model`、`success`、`latencyMs` |

## 阅读代码

- [店铺问答](shop-rag-design.md) 使用中文相邻双字词和英文数字词做字面检索。只把检索命中的记录交给模型。引用表示提供给模型的资料，不能用引用数量衡量回答的真实度。
- [智能推荐](../hm-dianping/src/main/java/com/hmdp/ai/service/RecommendationAgentService.java) 由固定的 Java 工具调用顺序构成。先按类型与评分取候选，再按评分和销量排序，补充店铺详情、优惠和笔记。自然语言需求用于生成解说，候选查询没有计算地理距离。
- [商家运营](../hm-dianping/src/main/java/com/hmdp/ai/service/MerchantCopilotService.java) 从店铺、券和探店博客中组装上下文。评论摘要中的部分建议和关键词使用固定模板，不能视作用户评论的统计结果。
- [模型调用](../hm-dianping/src/main/java/com/hmdp/ai/service/LlmService.java) 负责异常降级和耗时记录。可在[本地模型配置](local-model.md)中调整超时、最大并发和模型名。外层 `Result.success` 表示请求处理状态，直接调用对话接口时还应检查 `data.success`。

开发时可从[页面使用说明](frontend-ai-entry.md)进入四个常用工具。演示环境没有商户级别的细分授权，部署前应限制商家运营和手动重建入口的权限。

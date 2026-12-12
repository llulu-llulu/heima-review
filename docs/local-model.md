# 在本地使用 Ollama

默认模式适合试跑检索和订单流程。切到 Ollama 后，应用通过 `POST /api/chat` 将提示词和检索结果发送至配置的模型地址。无需购买 API 额度。请只连接自己信任的服务。

## 启用推理

1. 在运行 Ollama 的机器上执行 `ollama list`，确认已安装模型的完整名称。下文使用 `qwen3:8b`。
2. 按[运行指南](quickstart.md)完成首次启动。在仓库根目录的 `.env` 保留数据库密码，增加以下配置。

   ```dotenv
   HMDP_AI_PROVIDER=ollama
   OLLAMA_BASE_URL=http://host.docker.internal:11434
   OLLAMA_MODEL=qwen3:8b
   OLLAMA_TIMEOUT_MS=30000
   OLLAMA_MAX_CONCURRENT=2
   ```

3. 执行 `docker compose up -d --wait`。在 [AI 助手](http://127.0.0.1:8080/ai.html) 登录后切换到「自由对话」，输入简短问题。展开「查看接口响应」，确认 `data.success` 为 `true` 且 `data.model` 与配置一致。
4. 切回「店铺问答」，输入「103茶餐厅的代金券怎么用？」。参考来源应当包含 `voucher:1`。将回答与资料里的堂食规则逐项核对。

在宿主机直接运行 Java 时，默认模型地址为 `http://127.0.0.1:11434`，请在启动 Java 的终端设置相同的环境变量。Compose 中的 `127.0.0.1` 指向 API 容器自身。若容器无法访问宿主机，先检查 Ollama 的监听地址与私有网络访问范围。不要将未鉴权的推理端口开放到公网。

## 超时与回退

[OllamaLlmClient](../hm-dianping/src/main/java/com/hmdp/ai/client/impl/OllamaLlmClient.java) 使用 Java 11 HTTP 客户端，按配置限定单实例并发。前端默认等待 45 秒，Nginx 读取超时为 60 秒。若需延长冷启动等待时间，三个超时应一并检查。

| 对话接口的 `data.errorMessage` | 建议检查 |
| --- | --- |
| `BUSY` | 同一实例默认允许 2 次并发调用，超出时立即返回。等已有请求结束后再试 |
| `TIMEOUT` | 整个响应是否能在 30 秒内完成。可先加载模型，缩短输入或换用更小模型 |
| `UNAVAILABLE` | 网络连通性、服务状态与模型名称 |
| `INVALID_INPUT` | 提示词为空或合计超过 32,768 个 Java 字符 |
| `INVALID_RESPONSE` | 响应是否为完整 JSON，包含 `done=true` 和非空 `message.content` |
| `INTERRUPTED` | 请求线程被中断或应用正在关闭 |

直接对话接口发生降级时，`data.model` 为 `fallback`，`data.success` 为 `false`。店铺问答仍保留已检索到的资料片段。调用日志包含场景、模型、耗时、用量与错误分类。模型由服务端选择，用户不能在请求体里指定其他模型。

要切回演示模式，将 `HMDP_AI_PROVIDER` 改为 `mock` 并重新执行启动命令。运行 `mvn -f hm-dianping/pom.xml -Dtest=OllamaLlmClientTest test` 可在没有模型的机器上使用本地 HTTP 测试服务验证请求、并发、超时和降级行为。

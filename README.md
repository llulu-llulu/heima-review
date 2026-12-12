<h1 align="center">黑马点评 · 杭州探店指南</h1>

<p align="center">逛探店笔记，找附近好店。问 AI 一张代金券怎么用，点开原文核对答案。</p>

<p align="center">
  <a href="https://github.com/llulu-llulu/heima-review/actions/workflows/verify.yml"><img src="https://github.com/llulu-llulu/heima-review/actions/workflows/verify.yml/badge.svg?branch=main" alt="构建与集成测试"></a>
  <img src="https://img.shields.io/badge/Java-11-203346?labelColor=344758" alt="Java 11">
  <img src="https://img.shields.io/badge/Spring_Boot-2.3-34735a?labelColor=344758" alt="Spring Boot 2.3">
  <img src="https://img.shields.io/badge/Redis-7.4-d94a2e?labelColor=344758" alt="Redis 7.4">
  <img src="https://img.shields.io/badge/MySQL-8.0-157095?labelColor=344758" alt="MySQL 8.0">
  <img src="https://img.shields.io/badge/Ollama-optional-705cb5?labelColor=344758" alt="可选本地模型 Ollama">
</p>

<p align="center">
  <a href="#快速启动"><b>快速启动</b></a>　·　
  <a href="docs/public-demo.md"><b>公网演示部署</b></a>　·　
  <a href="#系统架构"><b>系统架构</b></a>　·　
  <a href="#试一次店铺问答"><b>问答示例</b></a>　·　
  <a href="docs/assets/discover-mobile.jpg"><b>手机预览</b></a>　·　
  <a href="#验证与测试"><b>验证与测试</b></a>
</p>

<picture>
  <source media="(max-width: 520px)" srcset="docs/assets/discover-mobile.jpg">
  <img width="100%" alt="黑马点评发现页，杭州探店摄影封面、十类本地服务与热门笔记" src="docs/assets/discover.jpg">
</picture>

**从一篇笔记开始。** 在[发现页](http://127.0.0.1:8080/)左右滑动切换封面，打开笔记看相册，或按 `/` 搜索「103茶餐厅」。进入店铺后可以查看营业时间、展开用券规则，或带着店名跳转到 AI 助手。游客可以浏览公开笔记，收藏保存在当前浏览器。

<details>
<summary><b>看看前端怎么做</b> · WebGL 转场、交互光带和小屏适配</summary>

- [发现页](nginx-1.18.0/html/hmdp/js/discover.js)支持手势、键盘和缩略图切换。[WebGL 转场](nginx-1.18.0/html/hmdp/js/cover-fx.js)不可用时仍可看原图。手机保留底部导航，笔记支持网格和列表。
- [AI 助手](nginx-1.18.0/html/hmdp/js/filament.js)将三维曲线投影到 Canvas，随指针和工具切换变化。页面离开视野后暂停绘制。首页与助手都遵循系统的减少动态效果设置。
- [桌面端首页](docs/assets/discover.jpg) · [手机端首页](docs/assets/discover-mobile.jpg) · [桌面端助手](docs/assets/assistant-desktop.png) · [手机端助手](docs/assets/assistant-mobile.png)

</details>

这个项目从黑马点评课程的登录、探店、附近商户和优惠券功能出发，围绕三个问题扩展了 Java 后端。**缓存为空时怎么查店？消费者中断后怎样补单？模型回答的优惠规则从哪来？** 下方可以沿着每条请求找到实现、测试和可复现的例子。

## 系统架构

![店铺详情通过两级缓存回源，优惠券预扣后异步落库，店铺问答检索证据后调用模型](docs/assets/architecture.svg)

Nginx 提供静态页面，把 `/api/` 请求转发到同一个 Spring Boot 应用。MySQL 保存业务记录，Redis 承担共享缓存、会话和异步队列。推荐、问答与商家文案复用业务服务，模型只接收服务端整理过的上下文。

| 入口 | 关键决策 | 源码与设计 |
| --- | --- | --- |
| **查店** | JVM 热点缓存保留 2 秒。Redis 未命中时查库，逻辑过期时先返回旧值。更新提交后删除缓存及回填锁，阻止较早的查询把旧值写回来。 | [缓存实现](hm-dianping/src/main/java/com/hmdp/utils/CacheClient.java) · [一致性边界](docs/redis-design.md) |
| **抢券** | Lua 一次完成库存校验、预扣、用户去重和入队。消费者拿到 30 秒租约，事务提交后才确认。连续失败 3 次转入死信队列。 | [消费逻辑](hm-dianping/src/main/java/com/hmdp/service/order/VoucherOrderConsumer.java) · [异常恢复](docs/seckill-design.md) |
| **问店** | 中文倒排索引将店铺、券和笔记关联起来。检索结果随问题变化，无相关证据时直接提示补充信息，跳过推理。 | [检索排序](hm-dianping/src/main/java/com/hmdp/ai/service/ShopSearchIndex.java) · [检索示例](docs/shop-rag-design.md) |

> 返回秒杀订单号表示已受理。最终落库由 MySQL 条件扣减和 `(user_id, voucher_id)` 唯一索引共同约束。**已有数据库升级**请先查看[迁移步骤](docs/seckill-design.md#升级与验证)，原始示例 SQL 含删表语句。

## 快速启动

**给面试官演示**可在仓库根目录执行 `docker compose -f compose.public.yaml up -d --build --wait`，访问[只读演示](http://127.0.0.1:18083/)。访客可以搜店、看笔记、查证据和试用规则推荐，无需登录或模型密钥。镜像只带示例数据。[域名、HTTPS、验收与回滚](docs/public-demo.md)

**完整开发版**保留写入与登录功能，仅供本机联调。下方命令启动这个版本。

安装支持 Linux 容器的 Docker Compose v2。首次启动会构建后端、创建独立数据卷，并导入示例数据。默认使用 Mock，无需模型密钥。

```bash
git clone https://github.com/llulu-llulu/heima-review.git
cd heima-review
```

在仓库根目录生成一次本地密码并启动，已有 `.env` 时请确认其中设置了 `HMDP_DB_PASSWORD`。

**PowerShell**

```powershell
if (!(Test-Path .env)) {
    Set-Content .env ("HMDP_DB_PASSWORD=" + [guid]::NewGuid().ToString("N")) -Encoding ascii
}
docker compose up -d --build --wait
```

<details>
<summary><b>macOS / Linux / Git Bash</b></summary>

```bash
test -f .env || (umask 077; echo "HMDP_DB_PASSWORD=$(openssl rand -hex 24)" > .env)
docker compose up -d --build --wait
```

</details>

打开[发现页](http://127.0.0.1:8080/)浏览示例笔记，或访问 [第一家店的接口](http://127.0.0.1:8080/api/shop/1) 检查服务。看到「103茶餐厅」即可确认查店链路可用。[端口调整、数据保留和故障排查 →](docs/quickstart.md)

## 试一次店铺问答

<picture>
  <source media="(max-width: 520px)" srcset="docs/assets/assistant-mobile.png">
  <img width="100%" alt="黑马点评 AI 生活助手，提供店铺问答、智能推荐、商家文案和自由对话" src="docs/assets/assistant-desktop.png">
</picture>

1. 在[登录页](http://127.0.0.1:8080/login.html)输入演示号码 `13800000000`，点击发送验证码。演示环境不会发送真实短信。
2. 在仓库根目录运行 `docker compose exec redis redis-cli GET login:code:13800000000`。两分钟内将验证码填回页面。
3. 登录后，在**同一标签页**打开 [AI 生活助手](http://127.0.0.1:8080/ai.html)。先问营业时间，再问代金券，比较「参考来源」里的第一条。

| 输入问题 | 首条引用 | 可以核实的内容 |
| --- | --- | --- |
| 103茶餐厅的营业时间是几点？ | `shop:1` | 10:00–22:00 |
| 103茶餐厅的代金券怎么用？ | `voucher:1` | 50 元代金券，仅限堂食 |
| 火星基地的优惠券 | 无 | 返回 `needMoreInfo=true`，不调用模型 |

**默认模式**会实际检索数据库中的样例，回答使用 Mock 文案。要生成自然语言回答，可在 `.env` 中加入 `HMDP_AI_PROVIDER=ollama`，接入本地模型，默认模型名为 `qwen3:8b`。[本地推理配置](docs/local-model.md) · [四种工具的使用说明](docs/frontend-ai-entry.md) · [AI 接口](docs/ai-architecture.md)

## 验证与测试

[GitHub Actions](https://github.com/llulu-llulu/heima-review/actions/workflows/verify.yml) 分开执行后端测试和容器联调。下列命令均在仓库根目录运行。

| 验证范围 | 命令 |
| --- | --- |
| Java 单元与接口契约测试，无需外部服务 | `mvn -B -f hm-dianping/pom.xml verify` |
| 真实 Redis 队列测试，需独立 Redis 7 测试实例 | `mvn -f hm-dianping/pom.xml "-Dorder.redis.port=6379" -Dtest=OrderQueueRedisIT test` |
| 已启动的 Compose 演示环境，检查查店、游客笔记、登录、问答和空结果 | `python scripts/smoke.py` |

在一次性的测试环境中，`python scripts/smoke.py --order` 还会创建测试券、重复提交抢购并核对数据库。预期只生成一笔匹配订单，库存从 2 变为 1。该命令会写入数据。

<details>
<summary><b>更多接口与项目边界</b></summary>

- [附近商户与店铺查询](hm-dianping/src/main/java/com/hmdp/controller/ShopController.java) 支持按分类分页，传入经纬度后按 Redis GEO 距离排序。
- [探店笔记和关注动态](hm-dianping/src/main/java/com/hmdp/service/impl/BlogServiceImpl.java) 提供点赞、排行与 Feed 滚动分页。
- [推荐服务](hm-dianping/src/main/java/com/hmdp/ai/service/RecommendationAgentService.java) 由 Java 编排工具，按评分和销量排序，附上优惠与笔记。模型负责组织表述。
- 完整开发版用于本地开发和教学演示。数据按单机 Redis 设计，知识索引按应用实例刷新。管理接口权限、死信对账和生产告警仍需补充。请勿直接暴露到公网。

</details>

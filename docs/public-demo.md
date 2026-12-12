# 将黑马点评作为只读演示展示

这个版本适合把网址发给面试官。访客可以浏览 15 家样例店铺、3 篇探店笔记和 3 张演示券，按名称、分类、距离查店，直接体验问答与推荐。数据为展示用途，价格、地址、评分和优惠都不能用于真实消费。

| 用途 | 启动入口 | 对外边界 |
| --- | --- | --- |
| 公开演示 | 仓库根目录的 `compose.public.yaml` | 宿主机仅发布 `127.0.0.1:18083`，需要时在前面加独立 HTTPS 域名 |
| 本地开发与联调 | 原有 `compose.yaml` | 保留登录、写入、上传、异步抢券和模型功能，限开发环境使用 |

两套配置使用不同的 Compose 项目。**单独指定 `-f compose.public.yaml`**，不要把它与开发版叠加。无需导入 SQL、复制开发环境的 `.env`、填写账号或配置模型密钥。

## 第一步 · 本机验收

建议用 Docker Engine 28 或更新版本、Compose v2、Python 3.9+。Windows 使用 Linux 容器。以下命令在仓库根目录运行。

```sh
docker compose -f compose.public.yaml config -q
docker compose -f compose.public.yaml up -d --build --wait --wait-timeout 100
docker compose -f compose.public.yaml ps
python3 scripts/public_smoke.py
```

Windows 可把 `python3` 换成 `python`。访问 [首页](http://127.0.0.1:18083/) 或 [直接问店](http://127.0.0.1:18083/ai.html)。如果端口已被占用，先在当前终端设置 `GUIDE_PORT`，并同步修改验收命令的 `--port` 和 Caddy 上游端口。

1. 搜索「103茶餐厅」，打开店铺详情，点「问问 AI」。
2. 问「103茶餐厅的营业时间是几点？」。首条引用是 `shop:1`，含 10:00–22:00。
3. 改问「103茶餐厅的代金券怎么用？」。首条引用变为 `voucher:1`，能查到「仅限堂食」。
4. 问「火星基地的优惠券」。没有匹配资料时提示补充信息。切换到规则推荐，试试「周末和朋友聚餐」。

## 第二步 · 将来接入域名

单机可以同时放点评和研策罗盘。为它们分别设置域名，避免同源的浏览器存储、Cookie 和路径相互干扰。先用本机回环地址验收，再配置宿主机上的 Caddy。以下均为示例，仓库不会自动修改 DNS、防火墙或证书。

| 域名示例 | 宿主机上游 | 配置来源 |
| --- | --- | --- |
| `guide.example.com` | `127.0.0.1:18083` | [点评 Caddy 配置](../deploy/public/Caddyfile) |
| `research.example.com` | `127.0.0.1:18082` | 研策罗盘仓库的 `docker/public-demo.Caddyfile` |

- 将实际域名的 A 记录指向服务器。如配置 AAAA，确认 IPv6 也能访问同一台服务器。检查样例图片、文字的公开使用权及所在地的上线要求。
- 对访客开放 TCP 80、443。管理通道单独限制来源，保留原来可用的登录方式。无需对外放行 18082、18083、开发版端口、数据库或模型端口。
- 将 [Caddyfile](../deploy/public/Caddyfile) 中的站点块加入已有的宿主机配置，保留其他站点。把域名和端口替换为实际值，也可以在 **Caddy 服务的环境** 中设置 `GUIDE_DOMAIN` 与 `GUIDE_PORT`。示例假设 Caddy 在宿主机上，直接接收访客连接。
- 用 `caddy validate --config /etc/caddy/Caddyfile` 校验实际配置，备份旧文件后按服务器原有方式平滑重载。确认 HTTPS 正常、首页与问答可用、`/healthz` 返回 200、`/login.html` 和 `/api/user/me` 返回 404。
- 如果使用 CDN，先根据提供商的地址范围和可信代理配置核对访客 IP。默认配置用 Caddy 直连客户端的地址做限流，经过多层代理可能把所有访客算成同一人。

## 展示版到底运行了什么

- [独立 Java 入口](../deploy/public/src/com/hmdp/ai/service/GuideServer.java)只加载[精选目录](../deploy/public/catalog.json)。它复用原项目的 [ShopSearchIndex](../hm-dianping/src/main/java/com/hmdp/ai/service/ShopSearchIndex.java)，对问题做本地检索并返回原文证据。推荐按条件筛选，再按评分、销量排序。没有模型请求。
- 镜像只打包五个页面和选定资源。公开版不包含原应用的 Spring 控制器、用户表、SQL、Redis、上传目录或后台消费者。HTTP 层没有登录、下单、改库存、上传、发笔记或管理接口。收藏只存在访问者浏览器中，问题不写入服务端存储。
- [Nginx](../deploy/public/nginx.conf)只转发列出的浏览接口和两条查询型 POST，限制 4 KiB 请求体。单个访客浏览 API 每秒 12 次、提问和推荐共用每秒 2 次，两者还受全局每秒 45 次约束，允许短时突发，超过后返回 429。问答上限为 300 个 UTF-16 单元，最多返回 20 条。代理不向 Java 转发 Cookie、令牌或来源地址，默认关闭访问日志。
- 页面只使用本站资源。两个店铺页保留旧版 Vue 2 运行时模板编译，对这两页单独放宽脚本策略。不要把用户输入拼进模板。替换素材时同步核验 [构建白名单](../deploy/public/Dockerfile.dockerignore)、前端打包脚本和目录，避免打入用户数据。
- Web、Java 容器使用非 root 用户和只读根文件系统，内存上限分别为 64 MiB、224 MiB。上限不等于实测内存或并发能力。小规格机器建议错峰构建，用 `docker stats --no-stream` 核对实际占用，观察内存和健康状态再放量。部署前复查镜像和依赖更新。

## 更新和回滚

每次上线前记录当前 Git 提交，保留旧版本目录以及反向代理配置。可在另一个干净目录用独立项目名和端口启动候选版本。确认验收通过后，才把 Caddy 上游切到新端口。

```sh
# Linux shell，在候选版本目录运行。按实际剩余内存决定是否并行启动。
export GUIDE_PORT=18183
docker compose -p heima-candidate -f compose.public.yaml up -d --build --wait
python3 scripts/public_smoke.py --port 18183
```

回滚时把 Caddy 上游切回原端口并重载，确认旧版本可用后在候选目录执行 `docker compose -p heima-candidate -f compose.public.yaml down`。停止默认演示用 `docker compose -f compose.public.yaml down`，先移除对应的反向代理入口。演示没有业务卷，不需要执行数据库降级。

排障先看 `docker compose -f compose.public.yaml ps` 和 `docker compose -f compose.public.yaml logs --tail=60`。本地验收通过但公网不通时，再检查实际域名、证书和反向代理上游。

参考 [Docker 端口发布](https://docs.docker.com/engine/network/port-publishing/)、[Caddy 自动 HTTPS](https://caddyserver.com/docs/automatic-https)、[反向代理请求头](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy) 和 [Nginx 流量限制](https://nginx.org/en/docs/http/ngx_http_limit_req_module.html)。

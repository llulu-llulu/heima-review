# 本地运行与验收

启动后，用测试账号向 [AI 助手](http://127.0.0.1:8080/ai.html) 提问「103茶餐厅几点开门」，就能检查从登录、资料检索到来源展示的完整流程。默认模式会检索数据库中的样例资料，并使用 Mock 生成演示文本。

## 1. 启动四个服务

安装 Docker Desktop 或带 Compose v2 和 BuildKit 的 Docker Engine，切到 Linux 容器。在包含 `compose.yaml` 的仓库根目录执行命令。首次构建需下载容器镜像和 Maven 依赖。

任选对应终端的命令生成本地数据库密码。已有 `.env` 时命令会跳过，请确认其中已设置 `HMDP_DB_PASSWORD`。保留此文件供后续启动使用。

**PowerShell**

```powershell
if (!(Test-Path .env)) {
    Set-Content .env ("HMDP_DB_PASSWORD=" + [guid]::NewGuid().ToString("N")) -Encoding ascii
}
```

**Bash**

```bash
test -f .env || (umask 077; echo "HMDP_DB_PASSWORD=$(openssl rand -hex 24)" > .env)
```

在同一目录启动并等待健康检查完成。

```sh
docker compose config -q
docker compose up -d --build --wait
docker compose ps
```

| 入口 | 检查内容 |
| --- | --- |
| [网页首页](http://127.0.0.1:8080/) | Nginx 提供前端静态资源 |
| [经过 Nginx 的店铺接口](http://127.0.0.1:8080/api/shop/1) | 返回 `success: true`，店名为「103茶餐厅」 |
| [直连后端](http://127.0.0.1:8081/shop/1) | 与代理接口的店铺 ID 一致 |

MySQL 和 Redis 只在 Compose 网络内提供服务。网页和 API 仅绑定本机回环地址。若端口被占用，可在 `.env` 里添加 `WEB_PORT=18080` 和 `API_PORT=18081` 后重新启动，访问链接时换成对应端口。

## 2. 登录并检查问答引用

1. 打开 [验证码登录页](http://127.0.0.1:8080/login.html)，输入演示号码 `13800000000`，点「发送验证码」。本机演示不会发送真实短信。
2. 在项目目录执行下方命令，读取本次生成的六位验证码，**两分钟内**填回页面。若查不到，请确认号码一致并重新发送。

   ```sh
   docker compose exec redis redis-cli GET login:code:13800000000
   ```

3. 登录后在**同一标签页、同一地址**打开 `/ai.html`，选择「店铺问答」，输入「103茶餐厅几点开门」。在「参考来源」中查看「店铺 #1」（接口返回 `shop:1`），并与 [店铺详情](http://127.0.0.1:8080/api/shop/1) 中的 `openHours` 核对。示例数据为 `10:00-22:00`。

页面将令牌保存在 `sessionStorage`。若提示需要登录，请确认没有在 `localhost` 和 `127.0.0.1` 之间切换。若要试用「附近商户」，可在新环境执行一次 `curl -X POST http://127.0.0.1:8080/api/shop/geo/load`，把样例店铺坐标写入 Redis GEO。该操作会重建各类别的地理索引。

## 3. 可选接入本地 Ollama

先在宿主机准备好模型，确保 API 容器能访问推理服务。在 `.env` 追加以下设置，模型名称应与本机 `ollama list` 一致。

```dotenv
HMDP_AI_PROVIDER=ollama
OLLAMA_MODEL=qwen3:8b
OLLAMA_BASE_URL=http://host.docker.internal:11434
```

执行 `docker compose up -d --wait` 应用配置。若宿主机服务只监听自身回环地址，Linux 容器可能无法访问它，请改用容器可达的私有地址。超时、并发限制和回退行为见 [本地模型说明](local-model.md)。

## 数据保留与排查

- **停止服务**可用 `docker compose down`。数据库、Redis AOF 和新增图片分别保存在命名卷里，普通停止会保留这些数据。仓库自带的示例图片由 Nginx 从只读静态目录提供。
- **首次初始化**只在空 MySQL 数据卷上执行 [课程数据](../hm-dianping/src/main/resources/db/hmdp.sql) 和 [订单唯一索引迁移](../hm-dianping/src/main/resources/db/upgrade-voucher-order.sql)。原始脚本含 `DROP TABLE`，不要对已有业务库重复执行。Compose 为旧脚本中的零日期保留兼容设置。
- **已有数据库**应先备份并检查 `tb_voucher_order`。若缺少 `uk_user_voucher`，先执行迁移中的查询，核对并处理重复记录后再执行一次建索引语句。MySQL 健康检查会验证该索引，缺失时 API 暂不启动。修改 `.env` 中的密码不会同步修改已有数据库账号。
- **启动异常**先执行 `docker compose ps`，再用 `docker compose logs --tail=80 api web` 检查失败的服务。MySQL 首次启动日志含随机生成的管理员密码，请勿公开日志、验证码或 `.env`。此配置面向本地开发，数据库连接未开启 TLS。

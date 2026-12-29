# CUDX Agent 基础设施部署配置

本目录按环境拆分为 **本地开发环境（`local`）** 与 **SIT 联调/测试环境（`sit`）**，公共初始化脚本与共享配置统一复用根目录下的 `postgres/` 与 `searxng/`。

## 目录结构

```text
deploy/
├── quickstart/                    # 5 分钟零 JDK 本地快速体验全栈（仅限本地评估，不适合直接公网/生产部署）
│   ├── docker-compose.yml
│   ├── .env.example
│   └── README.md
├── local/                         # 本地开发环境（开箱即用默认凭证，127.0.0.1 绑定，Redis 默认开启认证，Derby Nacos）
│   ├── docker-compose.yml
│   └── .env.example
├── sit/                           # SIT 环境（强制强密码，高位端口，127.0.0.1 绑定，外接 PG Nacos）
│   ├── docker-compose.yml         # 基础设施（PostgreSQL / Redis / Nacos / MinIO / SearXNG）
│   ├── docker-compose.backend.yml # 全部 12 个后端微服务编排（Jib 镜像）
│   ├── docker-compose.frontend.yml# 前端 Caddy HTTPS 与反向代理编排
│   ├── .env.example
│   ├── caddy/
│   │   └── Caddyfile              # 自动 HTTPS、SPA 静态托管、网关与 SSE 零缓冲反代
│   └── nacos/
│       ├── application.properties # Nacos 3.3.0 PostgreSQL 完整配置（通过环境变量注入密码）
│       └── custom.properties      # 备用参考配置
├── postgres/
│   └── init.sql                   # 公共幂等数据库初始化脚本（11 Schema / 47 表 / 种子数据）
└── searxng/
    └── settings.yml               # 公共 SearXNG 搜索引擎配置
```

## 环境差异对比

| 维度 | `local`（本地开发） | `sit`（SIT 测试环境） |
| :--- | :--- | :--- |
| Compose 项目名 | `cudx-local` | `cudx-sit` |
| 监听绑定地址 | 默认仅回环 `BIND_ADDR=127.0.0.1` | 默认仅回环 `BIND_ADDR=127.0.0.1` |
| 密码与启动策略 | 允许默认开发凭证，无需 `.env` 即可启动 | 强制在 `.env` 配置全部密钥；缺失或默认密钥时服务拒绝启动（`prod` 同时禁用演示账号） |
| PostgreSQL 端口 | `5432` | `25432` |
| Redis 端口 / 鉴权 | `6379`（默认启用 `--requirepass` 认证） | `26379`（强制 `--requirepass` 强密码） |
| Nacos 端口（HTTP / gRPC / Console） | `8848` / `9848` / `8080` | `28848` / `29848` / `28080` |
| Nacos 存储后端 | 内嵌 Derby | 外接 PostgreSQL（`./nacos/custom.properties`） |
| MinIO 端口（API / Console） | `9000` / `9001` | `29000` / `29001` |
| SearXNG 端口 | `8088` | `28088` |
| Rerank 精排端口（`bge-reranker-v2-m3`） | `8082`（`cpu-latest`） | `28082`（`cpu-arm64-latest`） |
| Crawl4AI 端口（`crawl` profile） | `11235` | `31235` |
| SkyWalking 端口（`skywalking` profile） | `11800` / `12800` / `18080` | `31800` / `32800` / `38080` |
| Docker 网络 | Compose 默认网络 | 专用桥接网络 `cudx-net` |

## 启动方式

### 1. 本地开发环境（`local`）

```bash
cd deploy/local
# 可选：如需自定义端口或凭据
# cp .env.example .env

docker compose up -d cudx-postgres cudx-redis cudx-nacos cudx-minio cudx-searxng cudx-rerank

# 可选扩展组件
# docker compose --profile crawl up -d cudx-crawl4ai
# docker compose --profile skywalking up -d
```

### 2. SIT 环境（`sit`）

```bash
cd deploy/sit
cp .env.example .env
# 编辑 .env，填写全部必填强密码、Nacos Base64 密钥（openssl rand -base64 48）、后端密钥与站点域名

# 2.1 启动数据库与缓存中间件，初始化 Nacos PostgreSQL 表结构
docker compose up -d cudx-postgres cudx-redis cudx-minio cudx-searxng cudx-rerank
docker exec cudx-postgres psql -U cudx -d postgres -c "CREATE DATABASE nacos;"
docker run --rm --entrypoint cat nacos/nacos-server:v3.3.0 /home/nacos/conf/pg-schema.sql \
  | docker exec -i cudx-postgres psql -U cudx -d nacos -v ON_ERROR_STOP=1

# 2.2 启动 Nacos 并初始化管理员密码（需同步写入 .env 的 NACOS_PASSWORD）
docker compose up -d cudx-nacos
# curl -X POST "http://127.0.0.1:28080/v3/auth/user/admin" -d "password=<强密码>"

# 2.3 拉取最新后端镜像，强制执行单事务幂等数据库迁移（失败即回滚并阻断启动），再启动全部 12 个后端微服务
docker compose --env-file .env -f docker-compose.backend.yml pull
docker compose --env-file .env -f docker-compose.backend.yml up --force-recreate --exit-code-from cudx-db-migrate cudx-db-migrate \
  && docker compose --env-file .env -f docker-compose.backend.yml up -d --no-recreate cudx-db-migrate \
  && docker compose --env-file .env -f docker-compose.backend.yml up -d

# 2.4 启动前端 Caddy HTTPS 反向代理（提前将 cudx-agent-web 构建产物同步至 WEB_DIST_DIR）
docker compose --env-file .env -f docker-compose.frontend.yml up -d

# 可选扩展组件
# docker compose --profile crawl up -d cudx-crawl4ai
# docker compose --profile skywalking up -d
```

> **注意事项**：
> 1. `nacos/nacos-server:v3.3.0` 已内置 PostgreSQL 数据源插件与驱动，直接挂载 `nacos/application.properties` 即可，**不要**将空目录挂载到 `/home/nacos/plugins`，也不要将容器名填入 `NACOS_SERVER_IP`。
> 2. 定时任务调度中心（`CUDX_JOB_ACCESS_TOKEN`）与执行器端（`CUDX_JOB_EXECUTOR_ACCESS_TOKEN`）已通过 `docker-compose.backend.yml` 公共环境变量保持一致，避免内部调度返回 `403`。
> 3. 在 Windows 构建并压缩前端 `dist/` 上传到 Linux 时，请使用 `tar` 或确保解压脚本将 `\` 转换为 `/`，避免 `assets/` 子目录被展开为平铺文件名。

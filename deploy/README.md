# CUDX Agent 基础设施部署配置

本目录按环境拆分为 **本地开发环境（`local`）** 与 **SIT 联调/测试环境（`sit`）**，公共初始化脚本与共享配置统一复用根目录下的 `postgres/` 与 `searxng/`。

## 目录结构

```text
deploy/
├── local/                         # 本地开发环境（开箱即用，标准端口，Derby Nacos，Redis 免密）
│   ├── docker-compose.yml
│   └── .env.example
├── sit/                           # SIT 环境（强制强密码，高位端口，127.0.0.1 绑定，外接 PG Nacos）
│   ├── docker-compose.yml
│   ├── .env.example
│   └── nacos/
│       ├── custom.properties      # Nacos PostgreSQL 数据源配置（通过环境变量注入密码）
│       └── plugins/               # 可选放置 postgresql-42.7.x.jar 驱动
├── postgres/
│   └── init.sql                   # 公共幂等数据库初始化脚本（11 Schema / 47 表 / 种子数据）
└── searxng/
    └── settings.yml               # 公共 SearXNG 搜索引擎配置
```

## 环境差异对比

| 维度 | `local`（本地开发） | `sit`（SIT 测试环境） |
| :--- | :--- | :--- |
| Compose 项目名 | `cudx-local` | `cudx-sit` |
| 监听绑定地址 | 默认全网卡（`0.0.0.0`） | 默认仅回环 `BIND_ADDR=127.0.0.1` |
| 密码策略 | 均提供默认开发密码，无需 `.env` 即可启动 | 强制在 `.env` 配置 PostgreSQL / Redis / MinIO / Nacos 密钥 |
| PostgreSQL 端口 | `5432` | `25432` |
| Redis 端口 / 鉴权 | `6379`（免密） | `26379`（强制 `--requirepass`） |
| Nacos 端口（HTTP / gRPC / Console） | `8848` / `9848` / `8080` | `28848` / `29848` / `28080` |
| Nacos 存储后端 | 内嵌 Derby | 外接 PostgreSQL（`./nacos/custom.properties`） |
| MinIO 端口（API / Console） | `9000` / `9001` | `29000` / `29001` |
| SearXNG 端口 | `8088` | `28088` |
| Crawl4AI 端口（`crawl` profile） | `11235` | `31235` |
| SkyWalking 端口（`skywalking` profile） | `11800` / `12800` / `18080` | `31800` / `32800` / `38080` |
| Docker 网络 | Compose 默认网络 | 专用桥接网络 `cudx-net` |

## 启动方式

### 1. 本地开发环境（`local`）

```bash
cd deploy/local
# 可选：如需自定义端口或凭据
# cp .env.example .env

docker compose up -d cudx-postgres cudx-redis cudx-nacos cudx-minio cudx-searxng

# 可选扩展组件
# docker compose --profile crawl up -d cudx-crawl4ai
# docker compose --profile skywalking up -d
```

### 2. SIT 环境（`sit`）

```bash
cd deploy/sit
cp .env.example .env
# 编辑 .env，填写全部必填强密码与 Nacos Base64 密钥（openssl rand -base64 48）

docker compose up -d cudx-postgres cudx-redis cudx-nacos cudx-minio cudx-searxng

# 可选扩展组件
# docker compose --profile crawl up -d cudx-crawl4ai
# docker compose --profile skywalking up -d
```

> **提示**：SIT 环境中 Nacos 使用外接 PostgreSQL，首次启动前请确保已在 `cudx-postgres` 中创建 `nacos` 数据库并导入 Nacos 对应版本的 PostgreSQL 建表脚本；如 Nacos 镜像未内置 PostgreSQL JDBC 驱动，请将 `postgresql-42.7.x.jar` 放入 `deploy/sit/nacos/plugins/` 目录。

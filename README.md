<div align="center">

# CUDX Agent

**企业级微服务通用自主 AI Agent 平台**

[![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.0-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2025.1.0-6DB33F?logo=spring&logoColor=white)](https://spring.io/projects/spring-cloud)
[![Spring AI Alibaba](https://img.shields.io/badge/Spring%20AI%20Alibaba-2.1.0.1-FF6A00)](https://github.com/alibaba/spring-ai-alibaba)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18%20%2B%20pgvector-336791?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Vue](https://img.shields.io/badge/Vue-3.5%20%2B%20Element%20Plus%20X-4FC08D?logo=vue.js&logoColor=white)](https://vuejs.org/)

[核心特性](#核心特性) · [系统架构](#系统架构) · [快速启动](#快速启动) · [Docker 部署](#docker-镜像构建与运行) · [研发规范](docs/DEVELOPMENT_STANDARDS.md)

</div>

---

## 项目简介

**CUDX Agent** 是一套面向企业生产场景设计的微服务自主 AI Agent 平台。项目基于 **Java 21 + Spring Boot 4.2 + Spring Cloud / Alibaba 2025.1 + Spring Security 7 OAuth2 + Spring AI Alibaba 2.1 + MyBatis-Plus 3.5 + PostgreSQL 18 (`pgvector`) + Redis 7 + MinIO + Vue 3 (`vue-element-plus-x`)** 构建，将多模型统一治理、混合检索知识库（RAG）、实时联网搜索、受控技能（Skill）授权、标准 OAuth2/OIDC 认证中心、统一对象存储、站内信实时通知中心、精细化 RBAC 权限体系与合规级审计中心整合为开箱即用的完整产品。

> 📘 **研发必读**：新增功能与代码提交请严格遵循 [《CUDX Agent 产品前后端开发规范》](docs/DEVELOPMENT_STANDARDS.md)。

---

## 核心特性

### 1. 自主 Agent 对话工作台
- **多轮上下文与流式体验**：内置多轮对话上下文窗口、SSE 流式输出与签收回执（`ack`）、深度思考（Thinking）过程分离展示、实时中断取消。
- **会话与模型控制**：支持会话置顶/重命名/删除、运行时动态切换对话模型、使用 `/` 快捷挂载已授权的 Agent 技能（自动同步标签与上下文）。

### 2. 多模型统一接入与治理
- **多协议兼容**：统一管理 OpenAI 兼容协议模型与本地 Ollama 服务，支持按供应商/模型维度配置默认模型与上下文窗口。
- **能力自动探测**：一键同步本地 Ollama 模型清单并自动探测 `tools` / `thinking` / `embedding` 等能力标记，运行期统一向 Agent 引擎下发配置。

### 3. 混合检索知识库（RAG）与联网搜索
- **多格式解析与切块**：支持 PDF / Markdown / TXT / HTML 文档解析，内置递归、Markdown 结构、分句、自定义分隔符等多种切块策略。
- **RRF 混合检索**：基于 PostgreSQL 18 `pgvector` + `tsvector` + `pg_trgm` 实现语义向量与关键词倒数排名融合（RRF）检索。
- **自托管联网搜索**：集成 SearXNG 搜索引擎与可选 Crawl4AI 无头浏览器抓取（无浏览器环境自动降级为 Jsoup）。

### 4. 标准 OAuth2 / OIDC 认证、多组织任职 RBAC 与字段级加解密
- **标准 OAuth2 / OIDC 授权中心**：基于 Spring Security 7 独立建设 `cudx-auth-service`，支持 `authorization_code`（PKCE）、`refresh_token`、`client_credentials` 及前端兼容登录；采用 **RS256 非对称签名 + JWKS 公钥发现**，结合 Redis 托管令牌与在线会话状态，支持单点即时登出与管理员强制踢下线；前端内置双 Token 静默无感刷新与 `/oauth2/callback` PKCE 回调页。
- **身份/组织切换模式与五级数据权限**：引入 `sys_user_assignment`（用户 × 组织 × 角色/岗位）任职模型与 `sys_role_org_scope`，支持一人多组织任职并在顶栏通过 `POST /api/v1/auth/switch-org` 实时切换激活组织（立即撤销旧 `jti` 并重签绑定目标组织的 RS256 Token，同时持久化 `last_active_org_id` 以便下次登录默认恢复；若原组织被撤销则自动回退至首个有效组织，无组织时平滑引导至 `/no-org` 提示页）；功能权限与五级数据权限（`ALL` / `ORG_AND_CHILD` / `CUSTOM` / `ORG` / `SELF`）按激活组织精确生效，并随网关可信头零 RPC 透传至各下游微服务。
- **统一字段级请求加解密**：前端基于 Axios 拦截器与 Web Crypto API（`RSA-OAEP-256`，超长明文自动切换 `RSA-OAEP + AES-256-GCM` 混合加密），接口仅需声明 `X-Encrypt-Fields` 请求头即可自动加密敏感字段（密码、API Key 等）；网关层基于 Redis 共享密钥对自动透明解密并在密钥轮转时自动重试，下游业务代码零感知。
- **动态路由、组织树与受控技能隔离**：完整覆盖用户、角色、菜单树、按钮权限与多级组织树（`parent_ids` 祖先路径 + Redis 负责人名称缓存）；按角色粒度对 Agent 技能赋权，前端对终端用户完全屏蔽 Nacos 等底层基础设施细节。

### 5. 统一对象存储、站内信通知中心与合规级审计中心
- **统一文件中心（MinIO）**：独立 `cudx-file-service` 提供服务端中转上传、预签名 PUT 客户端直传与 SHA-256 秒传、预签名下载、公开文件免登录预览与元数据治理；内置 `file_biz_relation` 业务关联中间表与内部声明式 `FileBizRelationClient`（支持增量绑定、全量替换、解绑、单查与批量防 N+1 查询）。
- **可插拔站内信通知中心（Redis Stream + SSE）**：独立 `cudx-notify-service`（`8099`）与 `cudx-notify-api` 提供传输层解耦的 `NoticeSender` 抽象，默认基于 **Redis Stream**（`XADD` / `XREADGROUP` / `XACK` 消费组 + `biz_event_id` 幂等去重）异步削峰，支持一键降级为 `@HttpExchange` 同步直连，并预留无缝切换 RocketMQ / RabbitMQ / Kafka 扩展点；结合 **SSE 长连接** 与 **Redis Pub/Sub 跨实例广播**，在前端顶栏 `BizNotifyBell` 实现实时未读数推送、通知弹窗、抽屉收件箱与定向发送（支持按用户 / 组织 / 角色 / 全员投递）。
- **防篡改审计存储**：采用 Append-Only（仅追加）设计与 SHA-256 哈希链校验，屏蔽常规增删改入口，支持冷热归档与带水印的 CSV/JSON 合规导出。
- **数据变更审计（AOP 极简注解 + MyBatis SQL 拦截联动）**：业务方法只需标注 `@DataChangeAudit("变更原因")` 即可按需启用，未标注方法拦截器直接零开销跳过；底层 `AuditSqlCaptureInterceptor` 自动提取业务表名、操作类型、主键、影响行数及脱敏后的完整执行 SQL（脱敏词表外置至 `cudx.audit.sanitizer.*` 配置），高敏操作支持 `snapshot = true` 在同一事务内按需补采变更前后行快照与字段级 Diff，事务 `afterCommit` 后经虚拟线程异步上报并绑定 `trace_id` / 客户端 IP / 操作主体。
- **Agent 全链路轨迹**：按 `session_id → turn_id → step_id` 追踪推理过程、工具/MCP 调用、模型 Token 消耗与成本、Prompt 与 ToolCall 双入口风险分级、护栏拦截及实时异常告警。

### 6. 生产级工程与可观测性
- **多级 Maven 分层与域内 API 契约解耦**：后端按 `cudx-framework`（基础组件）/ `cudx-gateway`（统一网关）/ `cudx-platform`（平台底座）/ `cudx-ai`（AI 核心）/ `cudx-biz`（外围业务扩展）清晰分层，三大业务域各自内聚 `cudx-platform-api`、`cudx-ai-api`、`cudx-biz-api` 契约聚合模块（共 **25 个 Maven 模块**），严格锁死单向依赖方向；采用 Maven CI-Friendly `${revision}` + `flatten-maven-plugin` 统一管理全模块版本号。
- **统一公共 Starter、全栈东八区与 P6Spy SQL 日志**：沉淀 `cudx-common` 与 `cudx-common-mybatis`，统一响应封装、全局异常处理（含 Servlet SSE 断连静默保护 + WebFlux）、全局 `Asia/Shanghai` 东八区时区与 Jackson 3 / PostgreSQL `TIMESTAMPTZ` 统一 `+08:00` 处理、配置化审计脱敏（`cudx.audit.sanitizer.*`）、五级数据权限辅助器（`DataScopeHelper` / `DataScopeValidator`）、分页、`UUID` 类型处理与 `AuditSqlCaptureInterceptor`；开发态通过 `@Profile("!prod")` 注入 **P6Spy 3.9** 无侵入输出完整参数与执行耗时的 SQL 日志，生产态零代理开销。
- **声明式服务调用与外置配置化网关**：内部微服务间全面采用 Spring Framework 7 原生 `@HttpExchange` + `@ImportHttpServices`（统一扫描 `com.cudx.cloud.**.client` 并自动挂载 LoadBalancer）；网关请求白名单与内网禁止路径完全外置到 `cudx.auth.whitelist` / `cudx.auth.blocked-internal-paths` 配置。
- **现代 PostgreSQL 18 实践**：全库零物理外键，全量 **8 个 Schema / 27 张表**统一采用 PostgreSQL 18 原生 `uuidv7()` 与应用层 `UuidV7Util` 时间有序主键，单文件幂等 [init.sql](deploy/postgres/init.sql) 一步完成初始化。
- **规范化前端工作台**：布局拆分为 `LayoutSidebar` / `LayoutHeader` / `LayoutMain` 并内置 `fade-transform` 路由切换动画；沉淀 `CudxPage`、`CudxTable`、`CudxDialog`、`CudxDrawer`、`CudxUpload` 平台组件与 `BizUserSelector`、`BizNotifyBell` 业务组件，全站采用零全局滚动条 Flex 架构。
- **全链路 TraceId 与可选 SkyWalking**：网关透传真实客户端 IP 与 TraceId；挂载 SkyWalking Agent 时自动输出真实 TraceId，未挂载时自动降级为 Hutool 雪花算法 TraceId，贯穿全部微服务日志与审计记录。

---

## 系统架构

采用 **「1 统一网关 + 8 平台与 AI 微服务 + 3 域内 API 契约层 + 2 公共 Starter + 1 Vue 3 工作台」** 多级分层架构：

```mermaid
flowchart LR
    Web["cudx-agent-web :5173<br/>Vue 3 + Element Plus X + Axios"] --> GW["cudx-gateway :8090<br/>RS256 JWKS / RSA 解密 / TraceId / RealIP / Knife4j"]

    subgraph Platform["cudx-platform (平台基础服务层)"]
        AUTH["cudx-auth-service :8098<br/>OAuth2 / OIDC / JWKS"]
        SYS["cudx-system-service :8095<br/>RBAC / 动态菜单 / 组织机构"]
        FILE["cudx-file-service :8097<br/>MinIO 统一文件存储"]
        AUDIT["cudx-audit-service :8096<br/>数据审计 / Agent 轨迹 / 告警"]
        NOTIFY["cudx-notify-service :8099<br/>站内信 / Redis Stream / SSE"]
    end

    subgraph AI["cudx-ai (AI 核心服务层)"]
        ADMIN["cudx-platform-admin :8091<br/>模型供应商 / Ollama 同步"]
        RT["cudx-agent-runtime :8092<br/>Agent 引擎 / 会话 / SSE / 技能"]
        RAG["cudx-retrieval-service :8093<br/>知识库 / 混合检索 / 联网搜索"]
    end

    GW --> AUTH
    GW --> SYS
    GW --> FILE
    GW --> AUDIT
    GW --> NOTIFY
    GW --> ADMIN
    GW --> RT
    GW --> RAG

    AUTH -. "@HttpExchange" .-> SYS
    RT -. "@HttpExchange" .-> ADMIN
    RT -. "@HttpExchange" .-> SYS
    RT -. "@HttpExchange" .-> RAG
    SYS & ADMIN & RT & RAG -. "异步上报" .-> AUDIT
    SYS & AUDIT & RT -. "Redis Stream / MQ" .-> NOTIFY

    subgraph Infra["基础设施 (Docker Compose)"]
        PG[("PostgreSQL 18<br/>pgvector + 8 Schemas")]
        RD[("Redis 7<br/>Cache / Stream / PubSub")]
        NC["Nacos 3.3"]
        MINIO[("MinIO")]
        SX["SearXNG / Crawl4AI"]
        SW["SkyWalking 10 (可选)"]
    end
```

### 应用模块说明

| 模块 | 端口 | Schema | 职责 |
| :--- | :---: | :--- | :--- |
| `cudx-gateway` | `8090` | - | Spring Cloud Gateway 统一网关、RS256 JWKS 验签 + Redis 活跃会话校验、RSA/AES 字段级请求解密、配置化白名单与内网拦截、组织与数据权限头透传、真实 IP / TraceId、Knife4j 聚合文档、SSE 无缓冲透传 |
| `cudx-auth-service` | `8098` | `auth_center` | 标准 OAuth2 / OIDC 授权中心（Spring Security 7）：`authorization_code` (PKCE) / `refresh_token` / `client_credentials` / 密码模式、RS256 JWKS、在线组织切换重签（`switch-org`）与 Redis 令牌撤销 |
| `cudx-system-service` | `8095` | `system_admin` | 用户管理、多组织岗位任职（`sys_user_assignment`）、角色功能与五级数据权限（`sys_role_org_scope`）、动态菜单与按钮权限树、角色技能赋权、组织机构树、Redis 用户名缓存 |
| `cudx-file-service` | `8097` | `file_storage` | 基于 MinIO 的统一对象存储服务：服务端中转上传、预签名 PUT 直传与 SHA-256 秒传、预签名下载、公开文件免登录预览、文件元数据与业务单据关联（`file_biz_relation`）治理 |
| `cudx-audit-service` | `8096` | `audit_center` | Append-Only 数据变更（脱敏执行 SQL / 影响行数 / 可选前后快照与字段 Diff）审计、Agent 全链路轨迹审计、SHA-256 哈希链防篡改、实时异常告警、冷热归档与带水印导出 |
| `cudx-notify-service` | `8099` | `notify_center` | 站内信通知中心：Redis Stream 消费组异步消费（预留 MQ 切换）、`biz_event_id` 幂等去重、多维度收件人展开（支持指定用户 / 全体成员）、SSE 实时推送 + Redis Pub/Sub 跨实例广播、收件箱已读/删除治理 |
| `cudx-platform-admin` | `8091` | `platform_admin` | OpenAI 兼容 / 本地 Ollama 供应商与模型定义管理、Ollama 能力自动探测同步、运行期模型配置下发 |
| `cudx-agent-runtime` | `8092` | `agent_runtime` | Agent 执行引擎、多轮对话上下文窗口、按激活组织隔离的会话持久化、SSE 流式输出与思考过程分离、受控技能与工具调用 |
| `cudx-retrieval-service` | `8093` | `retrieval` | 知识库管理（按数据权限隔离）、多格式文档解析与切块、`pgvector` + `tsvector`/`pg_trgm` 混合检索、SearXNG/Crawl4AI 联网检索 |
| `cudx-platform-api` / `cudx-ai-api` / `cudx-biz-api` | - | - | 三域对称的内部接口契约聚合层：含 `cudx-system-api`、`cudx-file-api`、`cudx-audit-api`（含 `@DataChangeAudit` 注解与 AOP 切面）、`cudx-notify-api`、`cudx-platform-admin-api`、`cudx-retrieval-api`，统一托管 `@HttpExchange` 声明式客户端、可插拔 `NoticeSender` 与跨服务 DTO |
| `cudx-common` | - | - | 统一响应（`R`、`PageResult`）、全局异常（含 SSE 保护）、鉴权与权限拦截、数据权限校验、全局东八区与配置化审计脱敏（`AuditSanitizer`）、`AuditSqlCaptureContext`、公共枚举常量、双入口风险评估、`UuidV7Util`、`CudxBeanUtil`、`CudxTraceIdConverter`、OpenAPI 自动装配 |
| `cudx-common-mybatis` | - | - | 公共持久层 Starter（PostgreSQL 分页拦截器、`AuditSqlCaptureInterceptor` 数据变更 SQL 自动采集、`DataScopeHelper` 数据权限查询辅助、`UUID` / 东八区 `OffsetDateTime` 类型处理器、HikariCP 时区初始化、`@Profile("!prod")` P6Spy 完整 SQL + 耗时日志） |
| `cudx-agent-web` | `5173` | - | Vue 3 + TypeScript + Element Plus + `vue-element-plus-x` 前端工作台（拆分式 Layout + 路由过渡动画、Axios 自动字段加密、顶栏组织切换与 `BizNotifyBell` 实时站内信、双 Token 无感刷新、OAuth2 PKCE 回调与 `Cudx*` / `Biz*` 通用组件） |

### 基础设施端口一览

| 组件 | 镜像 | 默认端口 | 说明 |
| :--- | :--- | :---: | :--- |
| PostgreSQL 18 | `pgvector/pgvector:pg18` | `5432` | 默认库 `cudx_agent`，账号 `cudx / cudx123456` |
| Redis 7 | `redis:7-alpine` | `6379` | AOF 持久化，用于用户名缓存、令牌会话托管、RSA 密钥共享、站内信 Redis Stream 队列与 Pub/Sub 实时广播 |
| Nacos 3.3 | `nacos/nacos-server:v3.3.0` | `8848` / `9848` / `8080` | 服务注册发现、配置中心与 AI Skill Registry |
| MinIO | `minio/minio:latest` | `9000` / `9001` | 对象存储服务（API `9000` / 控制台 `9001`，默认账号 `cudxadmin / cudx123456`） |
| SearXNG | `searxng/searxng:latest` | `8088` | 自托管隐私聚合搜索引擎 |
| Crawl4AI（可选） | `unclecode/crawl4ai:latest` | `11235` | `--profile crawl` 启用，重 JS 网页抓取 |
| SkyWalking（可选） | `apache/skywalking-oap-server:10.1.0` | `11800` / `12800` / `18080` | `--profile skywalking` 启用，UI 默认 `http://localhost:18080` |

---

## 技术栈

| 类别 | 技术选型与版本 |
| :--- | :--- |
| **后端核心** | Java 21、Spring Boot `4.2.0`、Spring Cloud `2025.1.0`、Spring Cloud Alibaba `2025.1.0.0` |
| **安全与认证** | Spring Security `7.2.0`（OAuth2 Authorization Server / OIDC）、Nimbus JOSE+JWT `10.9.1`（RS256 + JWKS）、RSA-OAEP-256 / AES-256-GCM 字段级加解密、Redis 在线会话托管 |
| **AI 引擎** | Spring AI `2.1.0`、Spring AI Alibaba `2.1.0.1`、Nacos `3.3.0` AI Registry |
| **数据与存储** | PostgreSQL `18`（`pgvector` + `pg_trgm` + 原生 `uuidv7()`）、MyBatis-Plus `3.5.18.1`、P6Spy `3.9.1`、Redis `7`、MinIO `8.5.17` |
| **前端工作台** | Vue `3.5.13`、TypeScript `5.8.2`、Vite `6.2.5`、Pinia `3.0.1`、Axios `1.22.0`、Element Plus `2.9.8`、vue-element-plus-x `1.3.0` |
| **工程与观测** | Hutool Core `5.8.35`、Maven CI-Friendly `${revision}` + `flatten-maven-plugin`、SpringDoc `3.1.1` + Knife4j `4.5.0`、Logback（生产按天归档 365 天）、SkyWalking Toolkit `9.4.0` |

---

## 快速启动

### 环境要求

- **JDK 21**（需确保 `JAVA_HOME` 指向 JDK 21）
- **Maven 3.9+**
- **Node.js 20+** 与 **pnpm**
- **Docker & Docker Compose**

### 1. 启动基础设施

`cudx-postgres` 首次初始化时会自动执行统一幂等脚本 [deploy/postgres/init.sql](deploy/postgres/init.sql)，一次性完成扩展、**8 个 Schema、27 张表**、索引及初始种子数据（含默认账号、多组织任职关系、菜单权限、站内信发通知权限与 OAuth2 客户端）写入：

```bash
cd deploy
docker compose up -d cudx-postgres cudx-redis cudx-nacos cudx-minio cudx-searxng

# 可选：启用无头浏览器网页抓取（Crawl4AI）
# docker compose --profile crawl up -d cudx-crawl4ai

# 可选：启用 SkyWalking OAP 与 UI（http://localhost:18080）
# docker compose --profile skywalking up -d
```

### 2. 编译并启动后端微服务

在仓库根目录执行编译安装（将 `cudx-framework` 公共 Starter 与各域 `*-api` 契约模块安装到本地 Maven 仓库）：

```bash
mvn -B clean install -DskipTests
```

随后按顺序启动各微服务（IDE 启动或 `java -jar`）：

1. `CudxSystemApplication` (`8095`)
2. `CudxAuthApplication` (`8098`)
3. `CudxAuditApplication` (`8096`)
4. `CudxFileApplication` (`8097`)
5. `CudxNotifyApplication` (`8099`)
6. `CudxPlatformAdminApplication` (`8091`)
7. `CudxRetrievalApplication` (`8093`)
8. `CudxAgentRuntimeApplication` (`8092`)
9. `CudxGatewayApplication` (`8090`)

> - **聚合接口文档（Knife4j）**：`http://localhost:8090/doc.html`
> - **OAuth2 / OIDC 端点**（经网关暴露）：`http://localhost:8090/.well-known/openid-configuration`、`http://localhost:8090/oauth2/jwks`、`http://localhost:8090/oauth2/authorize`、`http://localhost:8090/oauth2/token`（内置客户端：`cudx-web`、`cudx-service-client`）
> - **开发模式（默认）**：通过 P6Spy 在控制台自动打印带完整参数与耗时的可执行 SQL 日志（含 `[TID:...]`）。
> - **生产模式**：启动时追加 `--spring.profiles.active=prod`，启用按天切分、留存 365 天的文件日志并自动关闭 P6Spy SQL 代理。

### 3. 启动前端工作台

```bash
cd cudx-agent-web
pnpm install
pnpm run dev
```

浏览器访问 `http://localhost:5173`，使用内置演示账号登录：

| 账号 | 密码 | 默认组织 / 角色 | 说明（支持顶栏在线切换组织） |
| :--- | :--- | :--- | :--- |
| `admin` | `admin123` | `CUDX 智能科技总部` / `ADMIN`（`ALL`） | 兼任 `研发中心 / DEVELOPER`，可在顶栏实时切换体验权限与数据范围变化 |
| `dev` | `dev123` | `研发中心` / `DEVELOPER`（`ORG_AND_CHILD`） | 兼任 `AI 实验室 / DEVELOPER`，具备对话工作台、知识库管理与已赋权技能 |
| `guest` | `guest123` | `运维保障部` / `GUEST`（`SELF`） | 普通访客：仅查看本人数据，使用对话工作台与已赋权技能 |

---

## Docker 镜像构建与运行

### 1. 构建后端服务镜像

请在**仓库根目录**执行（Docker 构建上下文需包含根 `pom.xml`、`cudx-framework` 及各分组聚合 `pom.xml`）：

```bash
docker build -f cudx-gateway/Dockerfile -t cudx-gateway:latest .
docker build -f cudx-platform/cudx-auth-service/Dockerfile -t cudx-auth-service:latest .
docker build -f cudx-platform/cudx-system-service/Dockerfile -t cudx-system-service:latest .
docker build -f cudx-platform/cudx-audit-service/Dockerfile -t cudx-audit-service:latest .
docker build -f cudx-platform/cudx-file-service/Dockerfile -t cudx-file-service:latest .
docker build -f cudx-ai/cudx-platform-admin/Dockerfile -t cudx-platform-admin:latest .
docker build -f cudx-ai/cudx-agent-runtime/Dockerfile -t cudx-agent-runtime:latest .
docker build -f cudx-ai/cudx-retrieval-service/Dockerfile -t cudx-retrieval-service:latest .
```

### 2. 运行容器示例

镜像默认以 `SPRING_PROFILES_ACTIVE=prod` 启动，文件日志输出至容器内 `/app/logs`（按天切分、留存 365 天）：

```bash
docker run -d --name cudx-system-service -p 8095:8095 \
  -v /data/cudx/logs:/app/logs \
  -e POSTGRES_HOST=host.docker.internal \
  -e REDIS_HOST=host.docker.internal \
  -e NACOS_SERVER_ADDR=host.docker.internal:8848 \
  cudx-system-service:latest
```

### 3. 可选启用 SkyWalking 链路追踪

- **默认模式（未挂载 Agent）**：网关通过 Hutool 雪花算法自动生成全链路 TraceId 并透传至下游微服务，`CudxTraceIdConverter` 自动在日志 `[TID:...]` 中打印该 TraceId，便于跨服务与审计轨迹关联检索。
- **SkyWalking 模式**：挂载 `skywalking-agent` 目录并开启 `SKYWALKING_ENABLED=true` 后，日志 `[TID:...]` 自动切换为 SkyWalking 真实 TraceId：

```bash
docker run -d --name cudx-system-service -p 8095:8095 \
  -v /data/cudx/logs:/app/logs \
  -v /opt/skywalking-agent:/opt/skywalking-agent:ro \
  -e SKYWALKING_ENABLED=true \
  -e SW_AGENT_COLLECTOR_BACKEND_SERVICES=host.docker.internal:11800 \
  -e POSTGRES_HOST=host.docker.internal \
  -e REDIS_HOST=host.docker.internal \
  -e NACOS_SERVER_ADDR=host.docker.internal:8848 \
  cudx-system-service:latest
```

---

## 目录结构

```text
cudx-agent/
├── cudx-framework/                    # 公共基础组件层（仅作为公共依赖库，不独立启动）
│   ├── cudx-common/                   # 公共契约、鉴权、东八区时区、配置化审计脱敏、SQL 采集上下文、UuidV7Util、TraceId 转换器
│   └── cudx-common-mybatis/           # 公共 MyBatis-Plus Starter（PG 分页 / AuditSqlCaptureInterceptor / DataScopeHelper / UUID & 时区 / P6Spy）
├── cudx-gateway/                      # 统一网关（RS256 JWKS / RSA 字段解密 / 外置白名单 / TraceId / RealIP / WebFlux 异常处理）
├── cudx-platform/                     # 平台基础服务层（跨业务通用底座）
│   ├── cudx-platform-api/             # 平台底座内部 API 聚合（cudx-system-api / cudx-file-api / cudx-audit-api / cudx-notify-api）
│   ├── cudx-auth-service/             # 标准 OAuth2 / OIDC 授权中心（RS256 JWKS + 在线组织切换 + Redis 令牌撤销）
│   ├── cudx-system-service/           # 系统管理与多组织 RBAC（用户任职 / 角色五级数据权限 / 菜单 / 组织机构 / 技能授权）
│   ├── cudx-file-service/             # 统一文件存储服务（MinIO 中转上传 / 预签名直传秒传 / 业务单据关联治理）
│   ├── cudx-audit-service/            # 合规审计中心（数据变更 Diff / Agent 轨迹 / 告警 / 归档导出）
│   └── cudx-notify-service/           # 站内信通知中心（Redis Stream 异步消费 / SSE 实时推送 / Redis Pub/Sub 广播）
├── cudx-ai/                           # AI 核心服务层
│   ├── cudx-ai-api/                   # AI 核心内部 API 聚合（cudx-platform-admin-api / cudx-retrieval-api）
│   ├── cudx-platform-admin/           # 模型供应商与模型定义管理（含 Ollama 自动发现同步）
│   ├── cudx-agent-runtime/            # Agent 执行引擎、SSE 流式输出与按组织隔离的会话持久化
│   └── cudx-retrieval-service/        # 知识库解析、RRF 混合检索与联网搜索
├── cudx-biz/                          # 外围业务服务层（垂直领域与自定义业务微服务扩展目录）
│   └── cudx-biz-api/                  # 外围业务服务内部 API 聚合（承接后续 cudx-xxx-api）
├── cudx-agent-web/                    # Vue 3 + Element Plus X 前端工作台（拆分式 Layout / Cudx* & Biz* 组件 / Axios 加密拦截器）
├── deploy/
│   ├── docker-compose.yml             # PostgreSQL 18 / Redis 7 / Nacos 3.3 / MinIO / SearXNG / Crawl4AI / SkyWalking
│   ├── postgres/init.sql              # 统一幂等数据库初始化脚本（8 Schema / 27 表 / 种子数据）
│   └── searxng/settings.yml           # SearXNG 引擎配置
└── docs/
    └── DEVELOPMENT_STANDARDS.md       # 前后端研发规范与交付自检清单
```

---

## 常见问题

- **重新初始化数据库**：PostgreSQL 容器仅在数据卷为空时执行 `init.sql`。如需重置库表与种子数据，可在 `deploy/` 目录执行 `docker compose down -v && docker compose up -d cudx-postgres`（注意该操作会清空本地持久化数据）。
- **从 PostgreSQL 17 升级到 PostgreSQL 18**：`pgvector/pgvector:pg18` 数据卷挂载路径已调整为 `/var/lib/postgresql`，不可直接复用旧版 PG 17 数据卷，请使用全新数据卷重新初始化。
- **本地模型接入**：在「模型管理」中配置本地 Ollama 地址（如 `http://localhost:11434`）后点击「同步模型」，即可自动拉取模型列表与能力标记并在对话工作台右上角选择使用。

<div align="center">

# CUDX Agent

**企业级微服务自主 AI Agent 平台**

[![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.0-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2025.1.0-6DB33F?logo=spring&logoColor=white)](https://spring.io/projects/spring-cloud)
[![Spring AI Alibaba](https://img.shields.io/badge/Spring%20AI%20Alibaba-2.1.0.1-FF6A00)](https://github.com/alibaba/spring-ai-alibaba)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18%20%2B%20pgvector-336791?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Vue](https://img.shields.io/badge/Vue-3.5%20%2B%20Element%20Plus%20X-4FC08D?logo=vue.js&logoColor=white)](https://vuejs.org/)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[核心特性](#核心特性) · [RAG 基准评测](#rag-基准评测) · [系统架构](#系统架构) · [测试与质量门禁](#测试与质量门禁) · [安全基线](#安全基线与分环境治理) · [演进路线](docs/ENTERPRISE_ROADMAP.md) · [快速启动](#快速启动) · [Docker 部署](#docker-镜像构建与运行) · [研发规范](docs/DEVELOPMENT_STANDARDS.md) · [贡献指南](CONTRIBUTING.md) · [安全策略](SECURITY.md)

</div>

---

## 项目简介

**CUDX Agent** 是一套面向企业生产场景设计的微服务自主 AI Agent 平台。项目基于 **Java 21 + Spring Boot 4.2 + Spring Cloud / Alibaba 2025.1 + Spring Security 7 OAuth2 + Spring AI Alibaba 2.1 + MyBatis-Plus 3.5 + PostgreSQL 18 (`pgvector`) + Redis 7 + MinIO + Vue 3 (`vue-element-plus-x` / `@xyflow/vue`)** 构建，将 **多 Agent 应用管理与不可变发布、Prompt 工坊全链路消费、统一无状态 AI 执行引擎、长期语义记忆与富结构对话工作台、多模型全生命周期治理、安全异步多格式 Hybrid RAG（含独立 `bge-reranker-v2-m3` 精排容器）** 与 **八大企业级平台底座**（OAuth2/OIDC 认证、多组织五级数据权限 RBAC、统一对象存储、站内信实时通知、合规防篡改审计、PG 行锁高可用分布式定时任务、统一 DAG 工作流与 AI 节点 SPI 引擎、外部接口多协议集成中心）深度融合为开箱即用的完整产品。

> 📘 **研发必读**：新增功能与代码提交请严格遵循 [《CUDX Agent 产品前后端开发规范》](docs/DEVELOPMENT_STANDARDS.md) 及顶层约束入口 [AGENTS.md](AGENTS.md)。新手学习 RAG 模块推荐阅读 [《RAG 架构与设计思想学习指南》](docs/RAG_LEARNING_GUIDE.md)。

---

## 核心特性

### 1. 多 Agent 应用工作台、Prompt 工坊与三级记忆闭环
- **多 Agent 应用管理与不可变发布**：控制面支持创建与配置多个垂直领域 Agent 应用（绑定对话模型、Prompt 模板版本、知识库集合、受控技能、记忆与联网开关、开场白与推荐问题），采用 **草稿编排 + 不可变版本发布** 机制，并支持按租户/组织可见性与角色白名单（`role_asset_grant`）精确授权；对话工作台顶栏可一键切换已发布 Agent 应用。
- **Prompt 工坊全链路消费**：提供 Prompt 模板目录、系统/用户提示词编辑器、`{{variable}}` 变量自动识别与在线渲染预览、不可变版本历史及一键发布/回滚；已全链路打通 Agent 应用、对话工作台与工作流 `AI_LLM` 节点（支持引用 Prompt 工坊模板或自定义编写）。
- **外部接口动态工具与统一 AI 执行引擎**：`cudx-integration-service` 纳管的外部 REST / SOAP 业务接口支持动态转换为 Agent `ToolCallback` 工具并参与对话调用（内置工具幂等防重与执行恢复）；通过 `cudx-agent-runtime-api` 提供统一无状态 AI 执行契约，支持工作流与外部业务通过 SPI 统一调用大模型、RAG 检索与 Agent 推理。
- **长期语义记忆与富结构落库**：激活 `long_term_memory` 与会话 `rolling_summary`，支持对话前按用户与 Agent 自动召回相关记忆、对话后异步提炼高价值偏好/事实；前端提供「我的记忆」透明可控抽屉（随时查看、编辑或遗忘）；消息流式结束时将 `thought_steps`（思考链）与 `citations`（引用来源）完整落库，刷新页面 100% 还原。
- **流式交互体验**：内置多轮上下文窗口、SSE 签收回执（`ack`）与断线重连恢复、深度思考（Thinking）过程分离展示、实时中断取消（带归属鉴权防越权中止）、会话置顶/重命名/删除与 `/` 快捷挂载受控技能。

### 2. 模型控制面全生命周期治理与单价计量
- **全生命周期管理与静态加密**：统一纳管 OpenAI 兼容协议与本地 Ollama 供应商及模型（`CHAT` / `EMBEDDING` / `RERANK`），支持增删改查、启停开关、连通性探活（自动刷新 `UP`/`DOWN` 状态与响应延迟）、一键设为同用途默认模型；API Key 采用 **AES-256-GCM 静态加密**落库，内部配置接口收敛于 `/api/v1/models/internal/**` 并由网关阻断外部访问。
- **远程清单导入与单价计费**：支持 OpenAI 兼容与本地 Ollama 供应商远程拉取并勾选导入模型清单，自动探测 `tools` / `thinking` / `embedding` 能力标记；支持配置输入/输出/缓存单价（每千 Token）、币种及 RPM/TPM 限流，运行期依据真实单价精准核算对话成本并上报审计轨迹。

### 3. 企业级安全异步 Hybrid RAG、独立精排容器与联网搜索
- **多格式异步解析与动态向量/精排模型**：基于 Apache PDFBox + Apache POI 支持 **PDF / Word (`.docx`) / Excel (`.xlsx`) / PPT (`.pptx`) / Markdown / HTML / 纯文本** 解析，提供递归、父子分块（Parent-Child）、Markdown 结构、段落/自定义分隔符、固定滑窗 5 种切片策略；知识库上传默认进入虚拟线程异步解析管线（`PENDING → PARSING → READY/FAILED`），支持 768/1024/1536 维 HNSW 局部向量索引自适应、`cudx-file-service` 原件关联，并按知识库配置动态绑定 `EMBEDDING` / `RERANK` 模型（兼容 OpenAI `/v1/embeddings`、Ollama `/api/embed`、TEI `/rerank` 与 `/v1/rerank`）。
- **开箱即用 `bge-reranker-v2-m3` 精排容器**：`deploy/` 内置基于 HuggingFace Text Embeddings Inference（TEI）的 `cudx-rerank` 容器（本地默认 `cpu-latest`，SIT 默认 `cpu-arm64-latest`，配置 `--max-batch-tokens` 与 `--auto-truncate` 适配纯 CPU 快速预热与精排）。
- **权限强隔离混合检索**：基于 PostgreSQL 18 `pgvector` + `tsvector` + `pg_trgm` 实现语义与关键词并行召回及 RRF 融合精排；SQL 层与 Service 层强制校验 `tenant_id` 与五级数据权限（`DataScopeValidator`），杜绝跨租户/跨组织检索越权。
- **受控联网搜索与三重 SSRF 防护**：内置隐私聚合搜索引擎与可选无头浏览器抓取，全部外部地址、自定义 Rerank 与模型端点均通过 `UrlSafetyValidator` 执行严格 SSRF 校验并禁止重定向绕过。

### 4. 企业级八大平台底座（`cudx-platform`）
- **标准 OAuth2 / OIDC 认证与字段级加解密（`cudx-auth-service`）**：基于 Spring Security 7 实现 `authorization_code`（PKCE）/ `refresh_token` / `client_credentials`、RS256 + JWKS 公钥发现、Redis 在线会话托管与强踢下线；全站支持 `X-Encrypt-Fields` 声明式字段级前端加密（RSA-OAEP-256 + AES-256-GCM）与网关透明解密。
- **多组织任职 RBAC 与五级数据权限（`cudx-system-service`）**：支持一人多组织任职（`sys_user_assignment`）与顶栏实时切换组织（`switch-org` 重签 Token），五级数据权限（`ALL` / `ORG_AND_CHILD` / `CUSTOM` / `ORG` / `SELF`）零 RPC 透传下游；覆盖用户、角色、动态菜单/按钮树、组织机构树与系统字典。
- **统一 DAG 工作流引擎（`cudx-workflow-service`）**：基于 `@xyflow/vue` v2 可视化流程设计器与动态表单，支持业务审批流（会签/或签/加签/抄送/转办）与 AI 节点（`AI_LLM` / `AI_RAG` / `AI_AGENT`）混合编排；通过 `WorkflowAiInvoker` SPI 插件接口解耦 AI 执行，内置 `WorkflowEventListener` 跨服务事件监听与回调日志（`wf_listener_log`）。
- **外部接口多协议集成中心（`cudx-integration-service`）**：统一纳管企业外部 REST / SOAP 系统接口、凭据鉴权代理与全量调用日志（`int_invoke_log`），并支持动态暴露为 Agent `ToolCallback` 工具。
- **分布式定时任务中心（`cudx-job-service`）**：基于 PostgreSQL 18 `FOR UPDATE SKIP LOCKED` 与数据库权威时钟 `CURRENT_TIMESTAMP` 实现多实例无锁竞争抢占，支持空闲期自适应休眠与变更即时唤醒、超时巡检 CAS 局部更新防并发覆盖、滚动发布优雅停机排空，以及 Cron/路由/分片调度与执行日志追踪。
- **统一文件中心（`cudx-file-service`）**：基于 MinIO 提供中转上传、预签名 PUT 直传与 SHA-256 秒传、预签名下载、公开预览与业务单据关联（`FileBizRelationClient`）。
- **可插拔站内信通知中心（`cudx-notify-service`）**：默认基于 Redis Stream 消费组异步削峰 + `biz_event_id` 幂等去重 + SSE 实时推送与 Redis Pub/Sub 跨实例广播，前端顶栏 `BizNotifyBell` 实时提醒。
- **防篡改合规审计中心（`cudx-audit-service`）**：Append-Only 存储 + SHA-256 哈希链校验、`@DataChangeAudit` + `AuditSqlCaptureInterceptor` 自动采集脱敏 SQL 与前后快照 Diff、Agent 全链路轨迹与风险告警、冷热归档与带水印导出。

### 5. 生产级工程规范与公共底座
- **两级 Maven 聚合与单向依赖**：全仓 **33 个 Maven 模块**，按 `cudx-framework` / `cudx-gateway` / `cudx-platform` / `cudx-ai` / `cudx-biz` 清晰分层，采用 CI-Friendly `${revision}` + `flatten-maven-plugin` 统一管理版本，配合强类型枚举/常量类与并发场景局部更新（`mapper.update(LambdaUpdateWrapper)`）约束。
- **三大公共框架组件**：`cudx-common`、`cudx-mybatis-spring-boot-starter` 与 `cudx-export-spring-boot-starter` 统一封装 `R` / `PageResult`、鉴权与跨线程上下文透传（`UserContextHolder`）、`SecretCryptoUtil`、`UrlSafetyValidator`、`PostgresJsonbTypeHandler`、`AuditSqlCaptureInterceptor`、`DataScopeHelper`、P6Spy 开发态 SQL 日志以及统一带水印数据导出能力。
- **现代 PostgreSQL 18 实践**：全库零物理外键，全量 **11 个 Schema / 53 张表**统一采用 PostgreSQL 18 原生 `uuidv7()` 与 `UuidV7Util` 主键，单文件幂等 [init.sql](deploy/postgres/init.sql) 一步完成初始化与增量同步。
- **规范化前端工作台**：沉淀 `CudxPage`、`CudxTable`、`CudxDialog`、`CudxDrawer`、`CudxUpload` 与 `Biz*` 业务组件，全站零全局滚动条 Flex 架构，对终端用户严格屏蔽底层基础设施词汇。

---

## RAG 基准评测

CUDX Agent RAG 系统（`qllama/bge-m3:latest` 1024 维向量 + 置信度调制加权 RRF + `BAAI/bge-reranker-v2-m3` 精排 + 轻量级查询路由）已完成 **100% 纯 HTTP API 黑盒评测**，覆盖三大国际/中文权威公开基准，共 **1,532 篇/段多领域语料（约 3,248 个切片）**、**314 道正负评测题**、**1,700+ 次检索调用**，三基准综合均分达到 **`97.58 / 100`（全部 S+，20 个细分场景零退化）**：

| 评测基准 | 语料规模与题量 | 基线得分 | **最新得分（V2）** | 评级 | 核心量化亮点 |
| :--- | :---: | :---: | :---: | :---: | :--- |
| **[BCEmbedding](https://github.com/netease-youdao/BCEmbedding)**（多语学术 PDF + 跨语言） | 8 篇（558 切片）<br>42 题 | 96.10 | **97.85 / 100** | **S+** | `Hit@5=100%`、`Hit@1=91.67%`、`MRR@5=95.83%`、`NDCG@5=98.97%`；跨语言 `zh↔en` 双 `100% Hit@1`；`P50=183ms` |
| **[FlagEmbedding C-MTEB](https://github.com/FlagOpen/FlagEmbedding/tree/master/C_MTEB)**（中文 8 大垂类混池） | 1,044 段落（1,793 切片）<br>136 题 | 95.12 | **95.78 / 100** | **S+** | `NDCG@10=92.66%`、`MRR@10=93.04%`、`Hit@5=97.50%`；电商短词路由调优 `+0.88pp`；OOD 100% 拒识 |
| **[IAAR-Shanghai CRUD-RAG](https://github.com/IAAR-Shanghai/CRUD_RAG)**（长新闻多跳 + CRUD） | 480 篇 / 31.5 万字（897 切片）<br>136 题 | 98.54 | **99.12 / 100** | **S+** | `NDCG@10=99.40%`、`Hit@1=99.17%`；2-Docs/3-Docs 多跳 `Full-Recall@10=100%`；续写与幻觉纠错双 `100%`；CRUD 零残留 |
| **三基准综合均分** | **1,532 文档/段落 · 314 题** | **96.59** | **97.58 / 100** | **S+** | **全线正向跃升，20 个细分任务零退化** |

**生产级专项实测亮点**：
- **GPU 精排并发压测**：单卡 RTX 5080（每请求 15 条中文候选）在 `≤ 20 QPS` 下保持 **`P99 < 80ms`**，算力饱和上限 **`48.58 QPS`**（~729 docs/s），全压测 100% 成功率。
- **双层防幻觉防线（LLM-as-a-Judge）**：Far-OOD 由精排阈值 `0.05` 实现 **100% 拒识**；高危 Near-OOD 配合生成侧严控拒答约束实现 **100% 拒答率、0% 幻觉率、平均忠实度 `10.0 / 10`**。
- **7 格式企业复杂文档回归**：覆盖双栏学术 PDF 坐标重排、奇偶页眉去噪、XLSX/DOCX/HTML 合并表格无损 HTML 化与图片锚点，受支持能力达成 **13/13（100%）`Hit@1`**。
- **5 万切片 `pgvector` HNSW 扩容摸底**：底库扩大 **472 倍**（106 → 50,106 切片）下线上 API `Hit@1 / MRR@10 / Recall@10` 保持 **0.00pp 零衰减**，推荐 `hnsw.ef_search = 80`（`ANN Recall@10 = 99.50%`、`Top-1 = 100%`、`P99 = 51ms`）。

> 📘 **延伸阅读**：
> - **新手入门指南**：想从零理解本项目的 RAG 架构、核心算法与源码阅读路线，请参阅 [《CUDX Agent RAG 架构与设计思想学习指南》](docs/RAG_LEARNING_GUIDE.md)。
> - **完整测试报告**：查看详细消融实验、各垂类细项数据、压测曲线与生产参数基线，请参阅独立报告 [《CUDX Agent RAG 系统优化后复测综合评测报告（V2）》](docs/RAG_EVALUATION_REPORT_V2.md)（基线演进记录归档于 [docs/RAG_EVALUATION_REPORT.md](docs/RAG_EVALUATION_REPORT.md)）。

---

## 系统架构

采用 **「1 统一网关 + 8 平台底座微服务 + 3 AI 核心微服务 + 3 域内 API 契约聚合层 + 3 公共框架组件 + 1 Vue 3 工作台」** 架构：

```mermaid
flowchart LR
    Web["cudx-agent-web :5173<br/>Vue 3 + Element Plus X + Vue Flow"] --> GW["cudx-gateway :8090<br/>RS256 JWKS / RSA 解密 / 内网拦截 / TraceId / Knife4j"]

    subgraph AI["cudx-ai (AI 核心服务层)"]
        ADMIN["cudx-platform-admin :8091<br/>模型治理 / Agent 应用 / Prompt 工坊 / 角色资产授权"]
        RT["cudx-agent-runtime :8092<br/>Agent 执行引擎 / 会话 / 长期记忆 / 富结构落库 / SSE"]
        RAG["cudx-retrieval-service :8093<br/>权限隔离 Hybrid RAG / 异步多格式解析 / 联网搜索"]
    end

    subgraph Platform["cudx-platform (企业级平台底座)"]
        AUTH["cudx-auth-service :8098<br/>OAuth2 / OIDC / JWKS"]
        SYS["cudx-system-service :8095<br/>多组织 RBAC / 菜单 / 字典"]
        FILE["cudx-file-service :8097<br/>MinIO 统一文件中心"]
        AUDIT["cudx-audit-service :8096<br/>防篡改审计 / Agent 轨迹"]
        NOTIFY["cudx-notify-service :8099<br/>站内信 / Redis Stream / SSE"]
        JOB["cudx-job-service :8100<br/>分布式定时任务"]
        WF["cudx-workflow-service :8110<br/>统一 DAG 工作流引擎"]
        INT["cudx-integration-service :8111<br/>外部 API 多协议集成"]
    end

    GW --> AI
    GW --> Platform

    RT -. "@HttpExchange" .-> ADMIN
    RT -. "@HttpExchange" .-> RAG
    RT -. "@HttpExchange / 动态工具" .-> INT
    WF -. "WorkflowAiInvoker SPI" .-> RT
    RAG -. "@HttpExchange" .-> ADMIN
    RAG -. "@HttpExchange" .-> FILE
    AI -. "@HttpExchange / 异步上报" .-> SYS & AUDIT & NOTIFY

    subgraph Infra["基础设施 (Docker Compose)"]
        PG[("PostgreSQL 18<br/>pgvector + 11 Schemas")]
        RD[("Redis 7<br/>Cache / Stream / PubSub")]
        NC["Nacos 3.3"]
        MINIO[("MinIO")]
        RERANK["TEI Reranker<br/>bge-reranker-v2-m3"]
        SX["SearXNG / Crawl4AI"]
        SW["SkyWalking 10 (可选)"]
    end
```

### 应用模块说明

| 模块 | 端口 | Schema | 职责 |
| :--- | :---: | :--- | :--- |
| `cudx-gateway` | `8090` | - | Spring Cloud Gateway 统一网关、RS256 JWKS 验签 + Redis 活跃会话校验、RSA/AES 字段级请求解密、配置化白名单与内部路径阻断（`blocked-internal-paths`）、组织与数据权限头透传、Knife4j 聚合文档、SSE 无缓冲透传 |
| `cudx-auth-service` | `8098` | `auth_center` | 标准 OAuth2 / OIDC 授权中心（Spring Security 7）：`authorization_code` (PKCE) / `refresh_token` / `client_credentials`、RS256 JWKS、在线组织切换重签（`switch-org`）与 Redis 令牌撤销 |
| `cudx-system-service` | `8095` | `system_admin` | 用户管理、多组织任职（`sys_user_assignment`）、角色功能与五级数据权限、动态菜单与按钮权限树、角色技能赋权、组织机构树与系统字典 |
| `cudx-file-service` | `8097` | `file_storage` | 基于 MinIO 的统一对象存储服务：中转上传、预签名 PUT 直传与 SHA-256 秒传、预签名下载、公开预览与业务单据关联治理 |
| `cudx-audit-service` | `8096` | `audit_center` | Append-Only 数据变更审计（脱敏 SQL / 快照 Diff）、Agent 全链路轨迹审计、SHA-256 哈希链防篡改、实时异常告警、冷热归档与带水印导出 |
| `cudx-notify-service` | `8099` | `notify_center` | 站内信通知中心：Redis Stream 消费组异步消费、`biz_event_id` 幂等去重、SSE 实时推送 + Redis Pub/Sub 跨实例广播 |
| `cudx-job-service` | `8100` | `job_center` | 分布式定时任务调度中心：PG18 `SKIP LOCKED` + DB 权威时钟抢占、自适应休眠与即时唤醒、超时巡检 CAS、优雅停机排空与执行器自动发现 |
| `cudx-workflow-service` | `8110` | `workflow_center` | 统一 DAG 工作流引擎：`@xyflow/vue` v2 审批流与 `AI_LLM` / `AI_RAG` / `AI_AGENT` 节点编排、`WorkflowAiInvoker` SPI 插件解耦与 `WorkflowEventListener` 回调 |
| `cudx-integration-service` | `8111` | `integration_center` | 外部接口集成中心：统一配置外部 REST/SOAP 端点、多鉴权方式代理调用、动态暴露为 Agent 工具与全量调用日志留痕 |
| `cudx-platform-admin` | `8091` | `platform_admin` | AI 控制面：模型供应商/定义全生命周期治理（AES-256-GCM 加密、远程拉取导入、探活、单价、限流）、Agent 应用与版本发布、Prompt 工坊与不可变版本、统一角色资产授权（`role_asset_grant`） |
| `cudx-agent-runtime` | `8092` | `agent_runtime` | AI 运行时引擎：多 Agent 配置加载、统一无状态 AI 执行接口、多轮上下文、SSE 流式输出与思考分离、长期语义记忆召回/提炼/管理、富结构落库、真实单价计费与动态外部工具调用 |
| `cudx-retrieval-service` | `8093` | `retrieval` | 企业级安全 Hybrid RAG：租户与五级数据权限强隔离检索、PDF/Office(docx/xlsx/pptx)/MD/HTML 异步解析切块、多维 HNSW 索引、动态绑定 Embedding/Rerank 模型与受控联网搜索 |
| `cudx-platform-api` / `cudx-ai-api` / `cudx-biz-api` | - | - | 三域对称的内部契约聚合层：含 `system` / `file` / `audit` / `notify` / `job` / `workflow` / `integration` / `platform-admin` / `retrieval` / `agent-runtime` 共 10 个 `*-api` 模块，统一托管 `@HttpExchange` 客户端、强类型枚举与跨服务 DTO |
| `cudx-framework`（3 个公共组件） | - | - | `cudx-common`（统一响应、鉴权、加密、SSRF 校验、`UuidV7Util`）、`cudx-mybatis-spring-boot-starter`（PG 分页、JSONB/UUID 映射、数据权限与审计 SQL 拦截、P6Spy）、`cudx-export-spring-boot-starter`（统一带水印 Excel/CSV 导出引擎） |
| `cudx-agent-web` | `5173` | - | Vue 3 + TypeScript + Element Plus + `vue-element-plus-x` + Vue Flow 前端工作台 |

### 基础设施端口一览

| 组件 | 镜像 | 默认端口 | 说明 |
| :--- | :--- | :---: | :--- |
| PostgreSQL 18 | `pgvector/pgvector:pg18` | `127.0.0.1:5432` | 默认库 `cudx_agent`，本地默认账号 `cudx / cudx123456` |
| Redis 7 | `redis:7-alpine` | `127.0.0.1:6379` | AOF 持久化，默认启用 `--requirepass` 认证（本地默认 `cudx_redis_local_2026`） |
| Nacos 3.3 | `nacos/nacos-server:v3.3.0` | `127.0.0.1:8848` / `9848` / `8080` | 服务注册发现、配置中心与 AI Registry |
| MinIO | `cgr.dev/chainguard/minio:latest` | `127.0.0.1:9000` / `9001` | 对象存储服务（API `9000` / 控制台 `9001`，本地默认账号 `cudxadmin / cudx123456`） |
| SearXNG | `searxng/searxng:latest` | `127.0.0.1:8088` | 自托管隐私聚合搜索引擎 |
| TEI Reranker | `ghcr.io/huggingface/text-embeddings-inference:cpu-latest` | `127.0.0.1:8082` | 独立精排容器（默认 `BAAI/bge-reranker-v2-m3`，SIT 环境默认 `cpu-arm64-latest` / `28082`） |
| Crawl4AI（可选） | `unclecode/crawl4ai:latest` | `127.0.0.1:11235` | `--profile crawl` 启用，重 JS 网页抓取 |
| SkyWalking（可选） | `apache/skywalking-oap-server:10.1.0` | `127.0.0.1:11800` / `12800` / `18080` | `--profile skywalking` 启用，UI 默认 `http://127.0.0.1:18080` |

---

## 技术栈

| 类别 | 技术选型与版本 |
| :--- | :--- |
| **后端核心** | Java 21、Spring Boot `4.2.0`、Spring Cloud `2025.1.0`、Spring Cloud Alibaba `2025.1.0.0` |
| **安全与认证** | Spring Security `7.2.0`（OAuth2 / OIDC）、Nimbus JOSE+JWT `10.9.1`（RS256 + JWKS）、RSA-OAEP-256 / AES-256-GCM 加解密、SSRF 校验与 Redis 会话托管 |
| **AI 与文档解析** | Spring AI `2.1.0`、Spring AI Alibaba `2.1.0.1`、Nacos `3.3.0` AI Registry、Apache PDFBox `3.0.4`、Apache POI `5.4.1`、Jsoup `1.18.3` |
| **数据与存储** | PostgreSQL `18`（`pgvector` + `pg_trgm` + 原生 `uuidv7()`）、MyBatis-Plus `3.5.18.1`、P6Spy `3.9.1`、Redis `7`、MinIO `8.5.17` |
| **前端工作台** | Vue `3.5`、TypeScript `5.8`、Vite `6`、Pinia `3`、Axios、Element Plus、`vue-element-plus-x`、`@xyflow/vue` v2 |
| **测试与工程治理** | JUnit 5、Mockito、Testcontainers（PostgreSQL 18）、JaCoCo `0.8.13`、Vitest `5.1`、Playwright `1.66`、`vue-tsc`、ESLint + Prettier、Maven CI-Friendly `${revision}` + Jib `3.4.4`、SpringDoc `3.1.1` + Knife4j `4.5.0`、SkyWalking Toolkit `9.4.0` |

---

## 测试与质量门禁

项目已建立覆盖 **单元测试 → 专项高危回归 → 真实数据库集成 → 前端 E2E → 零 Mock 全栈联调** 的多层自动化质量防线，并集成于 GitHub Actions（[.github/workflows/ci.yml](.github/workflows/ci.yml) 与 [.github/workflows/e2e-fullstack.yml](.github/workflows/e2e-fullstack.yml)）：

| 测试层级 | 覆盖范围与核心验证 | 执行命令 |
| :--- | :--- | :--- |
| **后端单元测试与专项回归** | 全仓 15 个后端服务/Starter 模块均已接入 JaCoCo 覆盖率采集（8 个核心模块行覆盖率达 `80%+`：`file` 93.9%、`retrieval` 89.9%、`mybatis-starter` 87.3%、`integration` 86.6%、`notify` 85.2%、`workflow` 84.9%、`export-starter` 81.4%、`agent-runtime` 80.1%），专项覆盖 **多租户越权、Agent 执行恢复、工具幂等、SSE 中断重连、RAG 检索回归、工作流多实例高并发、跨服务 `@HttpExchange` 契约集成** | `mvn -B test` |
| **PostgreSQL 18 持久层集成测试** | 基于 Testcontainers（PostgreSQL 18）验证 **多租户 SQL 条件、五级数据权限拦截器、JSONB/UUIDv7 类型映射、事务回滚、行锁并发更新、数据库分页与排序、全量幂等 DDL 迁移** | `mvn -B test -pl cudx-framework/cudx-mybatis-spring-boot-starter -am` |
| **前端类型检查、规范与单测** | `vue-tsc --noEmit` 全量 TypeScript 零错误门禁、ESLint / Prettier 代码风格检查、Vitest + Vue Test Utils 组件与工具单元测试 | `pnpm --dir cudx-agent-web run typecheck && pnpm --dir cudx-agent-web run lint && pnpm --dir cudx-agent-web run test:unit` |
| **前端业务流程 E2E（Mock）** | 基于 Playwright 覆盖登录、AI 对话工作台、知识库、工作流、权限与核心后台页面交互回归（CI 自动运行） | `pnpm --dir cudx-agent-web run test:e2e` |
| **零 Mock 全栈联调 E2E** | 面向真实 SIT / 本地完整后端环境的 Playwright 冒烟套件，支持 `workflow_dispatch` 手动触发 | `pnpm --dir cudx-agent-web run test:e2e:fullstack` |

> CI 每次 Push / PR 自动执行 **Java 通配符导入 (`import *`) 阻断检查**、后端全量编译与单测、**JaCoCo 覆盖率自动汇总上报至 GitHub Step Summary**，以及前端 `typecheck` / `lint` / `test:unit` / `build` / Playwright E2E 校验。

---

## 安全基线与分环境治理

为兼顾本地开箱即用体验与生产级安全合规，项目严格实施分环境安全基线：

1. **本地开发默认可用**：`local` / `dev` 环境允许使用预置默认凭证快速拉起并调试。
2. **SIT 与生产环境强密钥门禁**：`sit` / `prod` 环境启动时自动校验全部核心密钥（主加密密钥、内部签名密钥、Redis/DB/MinIO 密码等），**缺失或沿用默认弱密钥时直接拒绝启动**。
3. **本地基础设施默认回环绑定**：`deploy/local/` 与 `deploy/quickstart/` 的全部基础设施端口默认仅绑定 `127.0.0.1`，防止局域网/公网意外暴露。
4. **Redis 默认启用认证**：全环境 Redis 均默认开启 `--requirepass` 密码认证，杜绝无鉴权裸奔。
5. **生产环境禁止演示账号与弱口令**：`prod` Profile 自动拦截演示账号（`dev` / `guest`）及默认弱口令（如 `admin123`）登录。
6. **Quickstart 仅限本地评估**：`deploy/quickstart/` 明确标注为本地 5 分钟体验环境，**严禁直接公网部署或用于生产业务**。

---

## 快速启动

> ⚡ **5 分钟零本地 JDK 快速体验（仅限本地评估，不适合直接公网/生产部署）**：如果不想在本机安装 JDK 21 / Maven 并逐个启动 12 个微服务，可直接使用一键 Quickstart 编排（内置预构建多架构镜像，仅绑定 `127.0.0.1`）：
> ```bash
> cd deploy/quickstart && cp .env.example .env && docker compose up -d
> ```
> ⚠️ Quickstart 使用预置演示账号与默认开发密钥，**严禁直接暴露至公网或用于生产部署**；详见 [deploy/quickstart/README.md](deploy/quickstart/README.md)。若需本地源码调试开发，请继续按以下步骤启动。

### 环境要求

- **JDK 21**（需确保 `JAVA_HOME` 指向 JDK 21）
- **Maven 3.9+**
- **Node.js 20+** 与 **pnpm**
- **Docker & Docker Compose**

### 1. 启动基础设施

`cudx-postgres` 首次初始化时会自动执行统一幂等脚本 [deploy/postgres/init.sql](deploy/postgres/init.sql)，一次性完成扩展、**11 个 Schema、53 张表**、索引及初始种子数据（含默认账号、多组织任职关系、菜单权限、工作流示例与 OAuth2 客户端）写入：

```bash
cd deploy/local
docker compose up -d cudx-postgres cudx-redis cudx-nacos cudx-minio cudx-searxng cudx-rerank

# 可选：启用无头浏览器网页抓取（Crawl4AI）
# docker compose --profile crawl up -d cudx-crawl4ai

# 可选：启用 SkyWalking OAP 与 UI（http://127.0.0.1:18080）
# docker compose --profile skywalking up -d
```

> 如需部署 **SIT 测试环境**（强制强密码、高位端口与 Nacos 外接 PostgreSQL），请切换至 `deploy/sit/` 目录，复制 `.env.example` 为 `.env` 并填写密钥后启动，详见 [deploy/README.md](deploy/README.md)。

### 2. 编译并启动后端微服务

在仓库根目录执行编译安装（将 `cudx-framework` 公共 Starter 与各域 `*-api` 契约模块安装到本地 Maven 仓库）：

```bash
mvn -B clean install -DskipTests
```

随后按顺序启动各微服务（IDE 启动或 `java -jar`）：

1. 平台底座：`CudxSystemApplication` (`8095`) → `CudxAuthApplication` (`8098`) → `CudxAuditApplication` (`8096`) → `CudxFileApplication` (`8097`) → `CudxNotifyApplication` (`8099`) → `CudxJobApplication` (`8100`) → `CudxWorkflowApplication` (`8110`) → `CudxIntegrationApplication` (`8111`)
2. AI 核心：`CudxPlatformAdminApplication` (`8091`) → `CudxRetrievalApplication` (`8093`) → `CudxAgentRuntimeApplication` (`8092`)
3. 统一网关：`CudxGatewayApplication` (`8090`)

> - **聚合接口文档（Knife4j）**：`http://localhost:8090/doc.html`
> - **OAuth2 / OIDC 端点**（经网关暴露）：`http://localhost:8090/.well-known/openid-configuration`、`http://localhost:8090/oauth2/jwks`、`http://localhost:8090/oauth2/authorize`、`http://localhost:8090/oauth2/token`
> - **开发模式（默认）**：通过 P6Spy 在控制台自动打印带完整参数与耗时的可执行 SQL 日志（含 `[TID:...]`）。
> - **生产模式**：启动时追加 `--spring.profiles.active=prod`，启用按天切分、留存 365 天的文件日志并自动关闭 P6Spy SQL 代理；强制校验全部关键密钥并拦截演示账号与默认弱口令登录。

### 3. 启动前端工作台

```bash
cd cudx-agent-web
pnpm install
pnpm run dev
```

浏览器访问 `http://localhost:5173`，使用内置演示账号登录（仅限本地/非生产环境）：

| 账号 | 密码 | 默认组织 / 角色 | 说明（支持顶栏在线切换组织） |
| :--- | :--- | :--- | :--- |
| `admin` | `admin123` | `CUDX 智能科技总部` / `ADMIN`（`ALL`） | 兼任 `研发中心 / DEVELOPER`，可在顶栏实时切换体验权限与数据范围变化 |
| `dev` | `dev123` | `研发中心` / `DEVELOPER`（`ORG_AND_CHILD`） | 兼任 `AI 实验室 / DEVELOPER`，具备对话工作台、知识库管理与已赋权技能 |
| `guest` | `guest123` | `运维保障部` / `GUEST`（`SELF`） | 普通访客：仅查看本人数据，使用对话工作台与已赋权技能 |

---

## Docker 镜像构建与运行

### 1. 构建并推送后端服务镜像

#### 方式 A：Maven Jib 一键构建推送（推荐，无需本地 Docker Daemon）

全部 12 个后端微服务均已集成 `jib-maven-plugin`，可直接跨架构构建 ARM64 / AMD64 镜像并推送至镜像仓库：

```bash
# 示例：仅构建推送单个服务（自动安装其上游依赖模块）
mvn -B install jib:build -DskipTests -pl cudx-platform/cudx-job-service -am

# 在 SIT 服务器拉取最新镜像并滚动重建
cd deploy/sit
docker compose --env-file .env -f docker-compose.backend.yml pull
docker compose --env-file .env -f docker-compose.backend.yml up -d
```

#### 方式 B：本地 Dockerfile 手动构建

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
docker run -d --name cudx-platform-admin -p 8091:8091 \
  -v /data/cudx/logs:/app/logs \
  -e POSTGRES_HOST=host.docker.internal \
  -e REDIS_HOST=host.docker.internal \
  -e REDIS_PASSWORD=your-strong-redis-password \
  -e NACOS_SERVER_ADDR=host.docker.internal:8848 \
  -e CUDX_SECRET_MASTER_KEY=your-strong-32byte-master-key \
  cudx-platform-admin:latest
```

### 3. 可选启用 SkyWalking 链路追踪

- **默认模式（未挂载 Agent）**：网关通过 Hutool 雪花算法自动生成全链路 TraceId 并透传至下游微服务，`CudxTraceIdConverter` 自动在日志 `[TID:...]` 中打印该 TraceId，便于跨服务与审计轨迹关联检索。
- **SkyWalking 模式**：挂载 `skywalking-agent` 目录并开启 `SKYWALKING_ENABLED=true` 后，日志 `[TID:...]` 自动切换为 SkyWalking 真实 TraceId。

---

## 目录结构

```text
cudx-agent/
├── .github/workflows/                 # GitHub Actions CI（后端单测+JaCoCo / 前端 typecheck+E2E）与全栈联调工作流
├── cudx-framework/                    # 公共基础组件层（不独立启动）
│   ├── cudx-common/                   # 统一响应、鉴权与跨线程上下文透传、AES-GCM 加密、SSRF 校验、审计脱敏、UuidV7Util
│   ├── cudx-mybatis-spring-boot-starter/   # MyBatis-Plus Starter（PG 分页 / JSONB & UUID 处理器 / 审计 SQL 拦截 / DataScopeHelper / P6Spy）
│   └── cudx-export-spring-boot-starter/    # 统一带水印数据导出引擎（Excel / CSV）
├── cudx-gateway/                      # 统一网关（RS256 JWKS / RSA 字段解密 / 内网路径阻断 / TraceId / Knife4j 聚合）
├── cudx-platform/                     # 企业级平台底座服务层
│   ├── cudx-platform-api/             # 底座内部 API 聚合（system / file / audit / notify / job / workflow / integration）
│   ├── cudx-auth-service/             # 标准 OAuth2 / OIDC 授权中心
│   ├── cudx-system-service/           # 多组织 RBAC、动态菜单、组织机构与字典
│   ├── cudx-file-service/             # MinIO 统一文件存储与业务单据关联
│   ├── cudx-audit-service/            # 防篡改数据审计、Agent 轨迹与告警导出
│   ├── cudx-notify-service/           # Redis Stream + SSE 实时站内信通知中心
│   ├── cudx-job-service/              # 分布式定时任务调度中心
│   ├── cudx-workflow-service/         # 统一 DAG 审批流与 AI 节点编排引擎
│   └── cudx-integration-service/      # 外部 REST/SOAP 接口代理与调用日志中心
├── cudx-ai/                           # AI 核心服务层
│   ├── cudx-ai-api/                   # AI 核心内部 API 聚合（cudx-platform-admin-api / cudx-retrieval-api / cudx-agent-runtime-api）
│   ├── cudx-platform-admin/           # AI 控制面（模型全生命周期治理 / Agent 应用与发布 / Prompt 工坊 / 角色资产授权）
│   ├── cudx-agent-runtime/            # AI 运行时（多 Agent 执行 / 统一无状态 AI 执行 / 三级记忆 / 富结构落库 / SSE / 动态外部工具）
│   └── cudx-retrieval-service/        # 企业级安全 Hybrid RAG（权限强隔离 / 异步多格式解析 / 多维 HNSW / 动态 Embedding & Rerank / 联网搜索）
├── cudx-biz/                          # 外围业务服务层（垂直领域微服务扩展目录）
│   └── cudx-biz-api/                  # 外围业务内部 API 聚合
├── cudx-agent-web/                    # Vue 3 + Element Plus X + @xyflow/vue v2 前端工作台（含 Vitest / Playwright 测试）
├── deploy/
│   ├── quickstart/                    # 5 分钟零本地 JDK 快速体验编排（仅限本地评估，127.0.0.1 绑定）
│   ├── local/                         # 本地开发环境 Compose 与环境变量模板（标准端口 / 内嵌 Nacos / TEI Reranker）
│   ├── sit/                           # SIT 全栈 Compose（基础设施 + 12 后端服务 + Caddy HTTPS 前端托管）与 Nacos PG 配置
│   ├── postgres/init.sql              # 统一幂等数据库初始化脚本（11 Schema / 53 表 / 种子数据）
│   └── searxng/settings.yml           # SearXNG 引擎配置
├── docs/
│   ├── DEVELOPMENT_STANDARDS.md       # 前后端研发规范与交付自检清单
│   ├── ENTERPRISE_ROADMAP.md          # 现阶段差距分析与企业级演进功能计划表（Wave 1~4 TODO）
│   ├── RAG_LEARNING_GUIDE.md          # RAG 架构、设计思想、技术选型与新手源码学习指南
│   ├── RAG_EVALUATION_REPORT_V2.md    # RAG 三大权威基准复测报告与生产级专项压测（最新）
│   └── RAG_EVALUATION_REPORT.md       # RAG 基线评测与 V1→V3 优化演进归档报告
├── LICENSE                            # MIT 开源协议
└── AGENTS.md                          # AI Coding Agent 顶层强制约束入口
```

---

## 演进路线图

> 📋 **完整差距分析与详细 TODO 清单**：请参阅 [《CUDX Agent 企业级演进功能计划表（TODO）》](docs/ENTERPRISE_ROADMAP.md)。

### 已完成里程碑
- [x] **Phase 0（安全与越权底座）**：模型密钥静态加密与内网隔离、三重 SSRF 防护、RAG 检索期租户/组织强隔离、会话防 IDOR、分环境强密钥启动校验与生产弱口令拦截
- [x] **Phase 1（企业级多 Agent 核心闭环）**：模型编辑/探活/单价治理、安全异步多格式 RAG 与动态向量/精排模型、多 Agent 应用与不可变版本发布、Prompt 工坊、长期语义记忆与富结构落库
- [x] **Phase 1.5（全栈自动化测试与质量门禁）**：后端 15 模块 JaCoCo 覆盖率治理与 7 类高危专项回归、PostgreSQL 18 Testcontainers 全量持久层集成测试、前端 `vue-tsc` + Vitest + Playwright Mock/全栈双套 E2E

### 下一阶段企业级演进计划（Wave 1 ~ Wave 4）
- [ ] **Wave 1（P0 · 观测与评测底座）**：**Agent Trace Explorer**（层级化 Span 树、TTFT/工具成功率/RAG 命中率/模型错误率大盘）→ **Agent Eval 评测中心**（9 维指标、数据集批量导入、LLM-as-a-Judge、人工评分、多模型对比与发布前回归门禁）
- [ ] **Wave 2（P1 · 运行时硬实力）**：`cudx-agent-runtime` 内置 **独立可治理 MCP Client 运行时**（协议握手、`tools/list`、`tools/call`、Resources/Prompts、OAuth 凭据与权限审计）；**模型智能路由与统一 AI Gateway**（按任务/成本/延迟/能力路由、Fallback 切换、LLM 专属熔断恢复与分级重试）；**Agent 安全护栏与 Docker + gVisor 隔离沙箱**（Agent 独立身份、直接/RAG 间接 Prompt Injection 防护、PII 脱敏、受限容器执行）
- [ ] **Wave 3（P2 · 规模化与多 Agent 协作）**：**FinOps 成本运营与预算治理**（8 维成本账单、日/月预算与单次成本上限、多级预警与超限自动降级）；**多 Agent 协作体系**（Supervisor 任务拆解调度、Handoff 移交、Agent Registry、Shared State、Agent Message、失败恢复与 `@xyflow/vue` 可视化协作图）
- [ ] **Wave 4（P2 · 开放生态与发布晋级）**：**标准开放接口**（OpenAI 兼容 API、标准 Agent Invoke API、Webhook、嵌入式 Chat Widget、SDK、API Key 与 App 级限流）与 **`DEV → SIT → UAT → PROD` 发布晋级体系**（版本 Diff、审批流、灰度分流与一键回滚）

---

## 常见问题

- **本地已有旧数据卷，如何增量同步最新表结构与菜单？**
  PostgreSQL 容器仅在数据卷为空时自动执行 `init.sql`。因为 [deploy/postgres/init.sql](deploy/postgres/init.sql) 已全量支持幂等执行，可直接运行以下命令将新增表、字段与菜单权限安全同步至现有数据库（不丢数据）：
  ```powershell
  Get-Content -Raw -Encoding UTF8 deploy\postgres\init.sql | docker exec -i cudx-postgres psql -U cudx -d cudx_agent -v ON_ERROR_STOP=1
  ```
- **如何彻底重置本地数据库？**
  在 `deploy/local/` 目录执行 `docker compose down -v && docker compose up -d cudx-postgres`（注意该操作会清空本地持久化数据）。
- **本地模型与精排容器接入**：
  - **Ollama 聊天/向量模型**：在「模型管理」中配置本地 Ollama 地址（如 `http://localhost:11434`）后点击「连通测试」或「同步模型」，即可自动拉取模型列表与能力标记；配置 `EMBEDDING` 模型并设为默认后，知识库建索与检索将自动使用该向量模型。
  - **独立 Rerank 容器（`bge-reranker-v2-m3`）**：启动 `cudx-rerank` 容器后（国内网络建议在 `.env` 配置 `HF_ENDPOINT=https://hf-mirror.com`），在「模型管理」新增供应商（协议选 `TEI`，Base URL 填 `http://127.0.0.1:8082/rerank` 或 SIT 内网 `http://cudx-rerank:80/rerank`，API Key 留空），并在其下新增用途为 `RERANK`、模型标识为 `BAAI/bge-reranker-v2-m3` 的模型即可生效。
  - **本地 Nacos 3.3 首次鉴权初始化**：`deploy/local/docker-compose.yml` 默认开启 `NACOS_AUTH_ENABLE=true`，首次启动若尚未初始化管理员密码，可执行 `curl -X POST "http://127.0.0.1:8080/v3/auth/user/admin" -d "password=nacos"` 完成初始化。

---

## 开源协议

本项目基于 [MIT License](LICENSE) 开源，你可以自由地使用、修改、分发以及用于商业用途，只需保留原始版权声明与许可声明即可。

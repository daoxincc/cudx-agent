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

[核心能力](#核心能力) · [系统架构](#系统架构) · [RAG 评测表现](#rag-评测表现) · [快速启动](#快速启动) · [文档导航](#文档导航)

</div>

---

## 项目简介

**CUDX Agent** 是一套面向企业生产场景的微服务自主 AI Agent 平台，基于 **Java 21 / Spring Boot 4.2 / Spring Cloud 2025.1 / Spring AI Alibaba 2.1 / PostgreSQL 18 (`pgvector`) / Vue 3** 构建，将多 Agent 应用编排、安全混合 RAG、模型全生命周期治理与企业级平台底座融为一体。

---

## 核心能力

| 模块领域 | 核心特性 |
| :--- | :--- |
| **多 Agent 与对话工作台** | Agent 应用草稿编排与不可变版本发布、Prompt 工坊（变量渲染/版本回滚）、长期语义记忆（可查看/遗忘）、SSE 流式输出与思考链/引用落库、外部 REST/SOAP 接口动态转 Agent 工具 |
| **企业级 Hybrid RAG** | PDF/Word/Excel/PPT/Markdown/HTML 异步解析与 5 种切块策略、全格式在线预览与短期分享、多维 HNSW + 两阶段词法混合召回、独立 `bge-reranker-v2-m3` 精排与文档级多样性重排、**Top-20 检索评测与错误归因体系**、受控联网搜索与三重 SSRF 防护 |
| **模型全生命周期治理** | 纳管 OpenAI 兼容 / Ollama / TEI 供应商（`CHAT`/`EMBEDDING`/`RERANK`）、远程清单导入、连通性探活、AES-256-GCM 密钥静态加密、真实单价计费与 RPM/TPM 限流 |
| **八大企业平台底座** | OAuth2/OIDC 认证（RS256 + JWKS + 请求字段级加密）、多组织任职 RBAC 与五级数据权限、MinIO 统一文件中心、Redis Stream + SSE 站内信、SHA-256 哈希链防篡改审计、PG 行锁分布式定时任务、DAG 审批与 AI 节点工作流引擎、外部多协议集成中心 |

---

## 系统架构

采用 **1 统一网关 + 8 平台底座 + 3 AI 核心微服务 + 3 公共框架组件 + 1 Vue 3 工作台**（全仓 33 个 Maven 模块，单向依赖隔离，PostgreSQL 18 原生 `uuidv7()` 零物理外键）：

```mermaid
flowchart LR
    Web["cudx-agent-web :5173<br/>Vue 3 + Element Plus X + Vue Flow"] --> GW["cudx-gateway :8090<br/>JWKS 验签 / 字段解密 / 内网拦截 / Knife4j"]

    subgraph AI["AI 核心层 (cudx-ai)"]
        ADMIN["platform-admin :8091<br/>模型治理 / Agent / Prompt"]
        RT["agent-runtime :8092<br/>执行引擎 / 记忆 / SSE"]
        RAG["retrieval-service :8093<br/>Hybrid RAG / 评测归因"]
    end

    subgraph Platform["平台底座 (cudx-platform)"]
        P1["auth :8098 · system :8095 · file :8097 · audit :8096"]
        P2["notify :8099 · job :8100 · workflow :8110 · integration :8111"]
    end

    GW --> AI & Platform
    Infra[("PostgreSQL 18 (pgvector) · Redis 7 · Nacos 3.3 · MinIO · TEI Reranker")] -.-> AI & Platform
```

---

## RAG 评测表现

在三大公开权威基准（1,532 篇/段多领域语料、314 道正负评测题，纯 HTTP 黑盒测试）下综合均分 **`97.58 / 100`（全部 S+）**，并已完成 **5K → 50K（56,936 切片，48× 强干扰）** 大规模扩容压测与针对性调优复测：

| 评测基准 | 得分 / 评级 | 核心指标 |
| :--- | :---: | :--- |
| **[BCEmbedding](https://github.com/netease-youdao/BCEmbedding)**（多语学术 PDF） | **97.85 / S+** | `Hit@5=100%`、`NDCG@5=98.97%`、跨语言 `zh↔en` 双 `100% Hit@1` |
| **[FlagEmbedding C-MTEB](https://github.com/FlagOpen/FlagEmbedding/tree/master/C_MTEB)**（中文 8 大垂类） | **95.78 / S+** | `NDCG@10=92.66%`、`Hit@5=97.50%`、OOD 100% 拒识 |
| **[IAAR-Shanghai CRUD-RAG](https://github.com/IAAR-Shanghai/CRUD_RAG)**（新闻多跳 + CRUD） | **99.12 / S+** | `NDCG@10=99.40%`、`Hit@1=99.17%`、多跳 `Full-Recall@10=100%` |
| **CRUD-RAG 5K 强干扰扩容实测**（5,000 篇 / 8,690 切片） | **切片级归因复测** | `Hit@1=100%`、`MRR@10=1.0000`、`Recall@10=98.00%`、`NDCG@10=97.25%`、`P50=901ms`（两阶段词法检索提速 7.5×） |
| **C-MTEB 50K 大规模压测**（50,000 篇 / 56,936 切片） | **48× 强干扰复测** | `Full+Rerank` `NDCG@10=75.96%`、`Recall@10=84.48%`、`Hit@5=83.33%`、`DuRetrieval=96.38%`；推荐 `TH=0.10` 稳态 `P50=623ms` / `OOD 拒识=93.75%`；`Vector Only P95=88ms`（0 权重门控提速 6.9×） |

> 完整 50K 大规模压测分析见 [RAG 评测报告（V4）](docs/RAG_EVALUATION_REPORT_V4.md)；万级扩容、Top-20 错误归因与延迟优化见 [RAG 评测报告（V3）](docs/RAG_EVALUATION_REPORT_V3.md)；三大公开基准消融与 GPU 并发压测见 [RAG 综合评测报告（V2）](docs/RAG_EVALUATION_REPORT_V2.md)。

---

## 快速启动

### 方式 A：5 分钟本地快速体验（免本地 JDK）

> ⚠️ 仅限本地评估（默认回环 `127.0.0.1` 绑定与演示账号），严禁直接公网/生产部署；详见 [deploy/quickstart/README.md](deploy/quickstart/README.md)。

```bash
cd deploy/quickstart && cp .env.example .env && docker compose up -d
```

### 方式 B：本地源码开发启动

**环境要求**：JDK 21 · Maven 3.9+ · Node.js 22+ · pnpm 12+ · Docker Compose

```bash
# 1. 启动基础设施（首次启动自动幂等执行 deploy/postgres/init.sql）
cd deploy/local
docker compose up -d cudx-postgres cudx-redis cudx-nacos cudx-minio cudx-searxng cudx-rerank

# 2. 编译安装后端公共模块与 API 契约（仓库根目录）
mvn -B clean install -DskipTests
# 随后在 IDE 启动平台底座 → AI 核心 → cudx-gateway (8090)

# 3. 启动前端工作台
cd cudx-agent-web && pnpm install && pnpm run dev
```

访问 `http://localhost:5173`（Knife4j 聚合接口文档：`http://localhost:8090/doc.html`），本地演示账号（`prod` 环境自动拦截）：

| 账号 | 密码 | 默认角色 / 数据范围 |
| :--- | :--- | :--- |
| `admin` | `admin123` | `ADMIN`（`ALL`，兼任研发中心，支持顶栏切换组织） |
| `dev` | `dev123` | `DEVELOPER`（`ORG_AND_CHILD`） |
| `guest` | `guest123` | `GUEST`（`SELF`） |

**生产/SIT 部署与镜像构建**：支持 Maven Jib 跨架构一键推送（`mvn -B install jib:build -DskipTests -pl <module> -am`），SIT 全栈编排与密钥基线见 [deploy/README.md](deploy/README.md)。

---

## 文档导航

| 文档 | 说明 |
| :--- | :--- |
| [DEVELOPMENT_STANDARDS.md](docs/DEVELOPMENT_STANDARDS.md) / [AGENTS.md](AGENTS.md) | 前后端研发规范、架构红线、测试门禁与 AI 协作约束 |
| [RAG_LEARNING_GUIDE.md](docs/RAG_LEARNING_GUIDE.md) | RAG 架构原理、算法设计与源码阅读指南 |
| [RAG_EVALUATION_REPORT_V4.md](docs/RAG_EVALUATION_REPORT_V4.md) | C-MTEB 50K（56,936 切片）大规模强干扰压测、OOD 阈值水位与延迟扩展性报告（V4） |
| [RAG_EVALUATION_REPORT_V3.md](docs/RAG_EVALUATION_REPORT_V3.md) | 万级扩容、Top-20 错误归因、多样性重排与两阶段词法延迟优化评测报告（V3） |
| [RAG_EVALUATION_REPORT_V2.md](docs/RAG_EVALUATION_REPORT_V2.md) | 三大权威基准复测与生产级专项压测报告（V2） |
| [ENTERPRISE_ROADMAP.md](docs/ENTERPRISE_ROADMAP.md) | 现阶段差距分析与企业级演进路线（Wave 1 ~ Wave 4） |
| [deploy/README.md](deploy/README.md) | 本地 / Quickstart / SIT 部署架构、端口清单与增量 SQL 同步说明 |
| [CONTRIBUTING.md](CONTRIBUTING.md) / [SECURITY.md](SECURITY.md) | 贡献指南与安全漏洞披露策略 |

---

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。

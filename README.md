# cudx-agent

基于 **Spring Boot 4.2 + Spring Cloud Alibaba 2025.1 + Nacos 3.3 + Spring AI Alibaba 2.1 + MyBatis-Plus 3.5 + Vue 3 (`vue-element-plus-x`)** 的微服务级通用自主 Agent 平台。

## 核心架构

采用 **「1 统一网关 + 3 核心业务微服务 + 1 公共模块 + Nacos 3.3 AI Registry」**：

| 模块 | 端口 | 职责 |
| :--- | :--- | :--- |
| `cudx-gateway` | `8090` | Spring Cloud Gateway 统一网关、路由转发、CORS、SSE 无缓冲长连接透传 |
| `cudx-platform-admin` | `8091` | OpenAI 兼容 / 本地 Ollama 多模型管理、Ollama 能力自动发现同步、运行期模型配置下发 |
| `cudx-agent-runtime` | `8092` | 自主 Agent 执行引擎、SSE 签收回执（`ack`）、深度思考分离、会话管理（置顶/重命名/删除）、会话级 Token 统计与工具调用 |
| `cudx-retrieval-service` | `8093` | 私有化知识库（PDF/MD/TXT/HTML 解析切片、`pgvector` + `tsvector`/`pg_trgm` RRF 混合检索）与自托管 SearXNG + Crawl4AI（Jsoup 降级）联网检索 |
| `cudx-common` | - | 公共 DTO（`ApiResponse`、`ModelRuntimeConfig`、`CitationItem`）与统一 Logback 日志配置 |
| `cudx-agent-web` | `5173` | Vue 3 + TypeScript + Element Plus + `vue-element-plus-x` 对话、知识库与模型管理工作台 |

## 快速启动

### 1. 启动基础设施（Docker Compose）
```bash
cd deploy
docker compose up -d cudx-postgres cudx-nacos cudx-searxng
# 可选：需要无头浏览器抓取重 JS 渲染网页时启动 Crawl4AI
# docker compose --profile crawl up -d cudx-crawl4ai
```

### 2. 编译并启动后端微服务（JDK 21）
```bash
mvn -B install -DskipTests -pl cudx-common -am
mvn -B compile
```
依次启动：
1. `CudxPlatformAdminApplication` (`8091`)
2. `CudxRetrievalApplication` (`8093`)
3. `CudxAgentRuntimeApplication` (`8092`)
4. `CudxGatewayApplication` (`8090`)

### 3. 启动前端工作台（Node 20+ / pnpm）
```bash
cd cudx-agent-web
pnpm install
pnpm run dev
```
访问 `http://localhost:5173` 即可开始使用。

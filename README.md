# cudx-agent

基于 **Spring Boot 4.2 + Spring Cloud Alibaba 2025.1 + Nacos 3.3 + Spring AI Alibaba 2.1 + MyBatis-Plus 3.5 + Vue 3 (`vue-element-plus-x`)** 的微服务级通用自主 Agent 平台。

> 📘 **研发必读**：新增功能与代码提交请严格遵循 [《CUDX Agent 产品前后端开发规范》](docs/DEVELOPMENT_STANDARDS.md)。

## 核心架构

采用 **「1 统一网关 + 5 核心业务微服务 + 2 公共模块 + Nacos 3.3 AI Registry」**：

| 模块 | 端口 | 职责 |
| :--- | :--- | :--- |
| `cudx-gateway` | `8090` | Spring Cloud Gateway 统一网关、JWT 鉴权、路由转发、真实 IP/TraceId 透传、访问日志、OpenAPI/Knife4j 聚合文档、SSE 无缓冲长连接透传 |
| `cudx-system-service` | `8095` | 系统管理与 RBAC（用户、角色、菜单、组织机构、JWT 认证、Redis 用户名缓存加速） |
| `cudx-audit-service` | `8096` | 审计中心（Append-Only 数据变更 Diff、Agent 全链路/工具/LLM/安全护栏审计、SHA-256 防篡改哈希链、实时异常告警、冷热归档与带水印导出） |
| `cudx-platform-admin` | `8091` | OpenAI 兼容 / 本地 Ollama 多模型管理、Ollama 能力自动发现同步、运行期模型配置下发 |
| `cudx-agent-runtime` | `8092` | 自主 Agent 执行引擎、多轮上下文记忆、SSE 签收回执（`ack`）、深度思考分离、会话管理、技能中心与工具调用 |
| `cudx-retrieval-service` | `8093` | 私有化知识库（PDF/MD/TXT/HTML 解析切片、`pgvector` + `tsvector`/`pg_trgm` RRF 混合检索）与自托管 SearXNG + Crawl4AI（Jsoup 降级）联网检索 |
| `cudx-common` | - | 公共契约（`R`、`PageResult`）、安全鉴权与 JWT、审计上报 SDK 与双入口风险评估器、统一 TraceId 日志转换器、Hutool Core、OpenAPI 自动装配 |
| `cudx-common-mybatis` | - | 公共数据持久层 Starter（PostgreSQL 分页插件、`UUID` 类型处理器、`Slf4jImpl` 开发环境 SQL 日志自动装配） |
| `cudx-agent-web` | `5173` | Vue 3 + TypeScript + Element Plus + `vue-element-plus-x` 对话、知识库、模型、系统管理与审计工作台 |

## 快速启动

### 1. 启动基础设施（Docker Compose）
```bash
cd deploy
docker compose up -d cudx-postgres cudx-redis cudx-nacos cudx-searxng

# 可选：需要无头浏览器抓取重 JS 渲染网页时启动 Crawl4AI
# docker compose --profile crawl up -d cudx-crawl4ai

# 可选：需要分布式链路追踪时启动 SkyWalking OAP 与 UI（http://localhost:18080）
# docker compose --profile skywalking up -d
```

### 2. 编译并启动后端微服务（JDK 21）
```bash
mvn -B clean compile
```
依次启动：
1. `CudxSystemApplication` (`8095`)
2. `CudxAuditApplication` (`8096`)
3. `CudxPlatformAdminApplication` (`8091`)
4. `CudxRetrievalApplication` (`8093`)
5. `CudxAgentRuntimeApplication` (`8092`)
6. `CudxGatewayApplication` (`8090`)

> 聚合接口文档（Knife4j）：`http://localhost:8090/doc.html`  
> 生产模式启动（启用按天切分、留存 1 年的文件日志）：`--spring.profiles.active=prod`

### 3. 启动前端工作台（Node 20+ / pnpm）
```bash
cd cudx-agent-web
pnpm install
pnpm run dev
```
访问 `http://localhost:5173` 即可开始使用。

## Docker 镜像构建与运行

### 1. 构建后端服务镜像
在**仓库根目录**执行（需要根 `pom.xml` 与 `cudx-common` 作为构建上下文）：

```bash
docker build -f cudx-gateway/Dockerfile -t cudx-gateway:latest .
docker build -f cudx-system-service/Dockerfile -t cudx-system-service:latest .
docker build -f cudx-audit-service/Dockerfile -t cudx-audit-service:latest .
docker build -f cudx-platform-admin/Dockerfile -t cudx-platform-admin:latest .
docker build -f cudx-agent-runtime/Dockerfile -t cudx-agent-runtime:latest .
docker build -f cudx-retrieval-service/Dockerfile -t cudx-retrieval-service:latest .
```

### 2. 运行容器示例
容器默认以 `SPRING_PROFILES_ACTIVE=prod` 启动，日志文件默认输出到 `/app/logs`（按天切分、留存 365 天）：

```bash
docker run -d --name cudx-system-service -p 8095:8095 \
  -v /data/cudx/logs:/app/logs \
  -e POSTGRES_HOST=host.docker.internal \
  -e REDIS_HOST=host.docker.internal \
  -e NACOS_SERVER_ADDR=host.docker.internal:8848 \
  cudx-system-service:latest
```

### 3. 可选启用 SkyWalking 链路追踪
默认不启用 SkyWalking（日志中 `[%tid]` 安全降级为 `[TID: N/A]`）。如需启用，挂载 `skywalking-agent` 目录并开启开关即可：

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

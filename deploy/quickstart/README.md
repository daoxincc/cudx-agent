# CUDX Agent 快速体验部署（Quickstart）

面向首次接触 **CUDX Agent** 的开发者：无需在本机安装 JDK 21 / Maven、无需手工逐个启动 12 个微服务，通过预构建多架构容器镜像（`linux/amd64` + `linux/arm64`）与一键 Compose 编排，在 **5–10 分钟内**启动完整可体验环境。

---

## 前置要求

- **Docker 24+** 与 **Docker Compose v2**（建议宿主机可用内存 ≥ 8 GB）
- **Node.js 20+** 与 **pnpm 9+**（用于启动前端开发工作台）

---

## 3 步快速启动

### 第 1 步：启动后端全栈与核心基础设施

```bash
cd deploy/quickstart
cp .env.example .env

# 启动 PostgreSQL 18(pgvector) + Redis 7 + Nacos 3.3 + MinIO + 全部 12 个后端微服务
docker compose up -d
```

> **提示**：
> - `cudx-postgres` 首次启动会自动执行幂等初始化脚本 `deploy/postgres/init.sql`，一次性建好全部 Schema、表结构与演示账号。
> - Quickstart 模式下 Nacos 默认关闭鉴权，开箱即用，无需手工初始化 Nacos 密码；**生产/测试部署请务必使用 `deploy/sit/` 并开启强密码**。
> - 如需启用独立 `bge-reranker-v2-m3` 精排容器或 SearXNG 联网搜索，可按需追加 Profile：
>   ```bash
>   # 国内网络建议先在 .env 中设置 HF_ENDPOINT=https://hf-mirror.com
>   docker compose --profile rerank --profile search up -d
>   ```

### 第 2 步：等待网关与服务就绪

约 30–60 秒后，验证网关 OIDC 发现端点返回 `200 OK`：

```bash
curl -sS http://localhost:8090/.well-known/openid-configuration
```

### 第 3 步：启动前端工作台

```bash
cd ../../cudx-agent-web
pnpm install
pnpm run dev
```

打开浏览器访问 `http://localhost:5173`，使用默认演示账号登录：
- 超级管理员：`admin` / `admin123`
- 研发角色：`dev` / `dev123`
- 普通访客：`guest` / `guest123`

登录后进入「AI 中心 → 模型管理」配置你的 OpenAI 兼容或本地 Ollama 模型地址与 API Key，即可开始对话、知识库检索与业务工具编排。

---

## 停止与彻底清理

```bash
cd deploy/quickstart
# 仅停止容器（保留数据卷）
docker compose down

# 彻底停止并清空所有本地体验数据
docker compose down -v
```

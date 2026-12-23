# 贡献指南 (Contributing to CUDX Agent)

欢迎参与 **CUDX Agent** 的共建！无论你是修复一个缺陷、补齐单元测试、改进文档，还是贡献新的企业级能力，都请先花 3 分钟了解以下最小开发与提交流程。

---

## 1. 环境准备

- **JDK 21**（推荐 Eclipse Temurin 21）
- **Maven 3.9+**
- **Node.js 22+** 与 **pnpm 10+**（前端统一使用 `pnpm`，禁止使用 `npm`/`yarn`）
- **Docker & Docker Compose**（仅在需要本地联调完整服务时需要；跑单元测试不依赖外部数据库或 Redis）

---

## 2. 轻量开发与本地验证（无需启动全部 12 个服务）

如果你只修改某个后端模块或前端页面，**不需要启动全部微服务**即可完成开发与验证：

### 后端单模块编译与单测
```bash
# 示例：仅编译并运行 cudx-agent-runtime 及其上游依赖的单测
mvn -B test -pl cudx-ai/cudx-agent-runtime -am

# 全量后端单元测试（与 CI 一致）
mvn -B test
```

### 前端校验与构建
```bash
cd cudx-agent-web
pnpm install --frozen-lockfile
pnpm run lint
pnpm run test:unit
pnpm run build
```

---

## 3. 核心编码规范红线

完整规范见 [docs/DEVELOPMENT_STANDARDS.md](docs/DEVELOPMENT_STANDARDS.md) 与 [AGENTS.md](AGENTS.md)，提交 PR 前请重点核对：

1. **后端（Java 21 / Spring Boot 4.2）**
   - 严禁使用通配符导入（`import *`），CI 会自动拦截；
   - 严禁空 `catch` 或无日志吞异常；方法参数 ≤ 4 个；事务统一使用 `@Transactional(rollbackFor = Exception.class)`；
   - 数据库**严禁物理外键**，主键统一 `UUIDv7`，DDL 与菜单/字典种子数据同步幂等写入 `deploy/postgres/init.sql`；
   - 严格落实 `tenant_id` 与五级数据权限隔离，任何外部 URL 接入必须经过 SSRF 校验；
   - 新增/修改核心逻辑须补充对应的 JUnit 5 单元测试。
2. **前端（Vue 3 / TypeScript / Element Plus）**
   - 跨目录导入统一使用 `@/` 别名，禁止深层 `../../`；
   - 管理页复用 `CudxPage` / `CudxTable` / `CudxDialog` / `CudxDrawer` / `CudxUpload` 与 `Biz*` 业务组件，业务枚举走数据字典；
   - 终端用户文案、报错提示严禁泄露 `Nacos`、`MinIO`、`Redis`、`pgvector`、`SkyWalking` 等底层基础设施名称。
3. **安全底线**
   - 严禁提交真实 `.env`、私钥、API Key、数据库密码或内部服务器地址。

---

## 4. 分支与提交规范

1. Fork 本仓库并从 `main` 创建特性分支（如 `feat/tool-idempotency`、`fix/sse-reconnect`）。
2. 提交信息采用**中文 Conventional Commits**：
   ```text
   <type>: <简明中文标题>

   - <核心变更点 1>
   - <核心变更点 2>
   ```
   常用 `<type>`：`feat`、`fix`、`refactor`、`docs`、`test`、`build`、`chore`。
3. 推送分支并提交 Pull Request，按模板填写变更说明与自检清单，等待 CI（后端单测 + 前端 Lint/单测/构建）全部绿灯后进入 Code Review。

# CUDX Agent 开发规范与 AI Agent 强制约束

本文件是 **CUDX Agent** 工程面向所有 AI Coding Agent 的顶层强制约束入口。
**唯一完整规范源（Single Source of Truth）**：[`docs/DEVELOPMENT_STANDARDS.md`](docs/DEVELOPMENT_STANDARDS.md)。

> **强制前置要求**：在新增功能、修改接口、重构页面或调整数据库结构前，必须先遵循本文件红线，并按需核对 `docs/DEVELOPMENT_STANDARDS.md` 对应章节；交付前必须完成自检与编译验证。

---

## 1. 技术栈基线与工程地图

| 层面 | 技术选型 |
| :--- | :--- |
| 后端 | Java 21、Spring Boot 4.2.0、Spring Cloud 2025.1.0、Spring Cloud Alibaba 2025.1.0.0、MyBatis-Plus 3.5.18.1、Jackson 3（`tools.jackson.*`） |
| AI & 存储 | Spring AI 2.1.0、Spring AI Alibaba 2.1.0.1、PostgreSQL 18（`pgvector` / `tsvector` / `pg_trgm`）、Redis |
| 前端 | Vue 3、TypeScript、Vite、Pinia、Element Plus、`@vueuse/core`、`vue-element-plus-x`、Vue Flow、**统一使用 `pnpm`** |

**Maven 两级聚合结构**（严禁将新微服务平铺在根目录）：
- `cudx-framework/`：`cudx-common`、`cudx-mybatis-spring-boot-starter`、`cudx-export-spring-boot-starter`
- `cudx-gateway/`：统一入口网关（WebFlux，**严禁引入 `cudx-mybatis-spring-boot-starter`**）
- `cudx-platform/`：
  - `cudx-platform-api/`：`cudx-system-api`、`cudx-file-api`、`cudx-audit-api`、`cudx-job-api`、`cudx-notify-api`、`cudx-workflow-api`、`cudx-integration-api`
  - 服务：`cudx-auth-service`、`cudx-system-service`、`cudx-file-service`、`cudx-audit-service`、`cudx-job-service`、`cudx-notify-service`、`cudx-workflow-service`、`cudx-integration-service`
- `cudx-ai/`：
  - `cudx-ai-api/`：`cudx-platform-admin-api`、`cudx-retrieval-api`
  - 服务：`cudx-platform-admin`、`cudx-agent-runtime`、`cudx-retrieval-service`
- `cudx-biz/`：`cudx-biz-api/` 及垂直业务微服务
- `cudx-agent-web/`：前端工程

---

## 2. 跨端零容忍红线

1. **禁止 POC 思维**：不写硬编码绕过逻辑（如管理员硬编码放行）、不留死代码和临时兜底接口。
2. **基础设施隐身原则**：严禁在前端 UI 文案、提示词、工具描述、思考过程或报错信息中向终端用户暴露 `Nacos`、`MinIO`、`Redis`、`pgvector`、`SkyWalking`、内部微服务地址等底层设施名称。
3. **双端强鉴权**：所有受控能力必须同时落实前端 `<AuthPermission code="...">` 与后端 `@RequirePermission("...")`（外部不可达的内部接口必须在网关 `blocked-internal-paths` 拦截）。
4. **单向依赖方向**：`cudx-biz` → `cudx-ai-api` / `cudx-platform-api`；`cudx-ai` → `cudx-platform-api`；**严禁 `cudx-platform` 反向依赖 `cudx-ai-api` 或 `cudx-biz-api`**。
5. **能用成熟开源工具就用开源工具，严禁重复造轮子**：前后端通用能力（如响应式/浏览器 API、日期/集合/字符串/加解密、HTTP/重试/限流、组件交互等）优先复用项目已有或社区成熟活跃的开源工具库（后端如 Spring 生态 / Hutool Core / MyBatis-Plus / Jackson 3 / Spring AI；前端如 Element Plus / `@vueuse/core` / `vue-element-plus-x` / `@xyflow/vue`）及工程 `cudx-common` / `Cudx*` / `Biz*` 通用能力；仅在存在业务差异时做薄适配封装，严禁手写底层通用轮子，同时不重复引入功能重叠的同类依赖。
6. **前后端分流细则**：
   - 修改后端 Java / POM / SQL 时，必须严格遵守 `.agents/rules/backend-java.md`；
   - 修改前端 Vue / TS 时，必须严格遵守 `.agents/rules/frontend-vue.md`。

---

## 3. 核心规范速查（高频踩坑项）

### 后端（详见 `.agents/rules/backend-java.md`）
- **包结构**：`com.cudx.cloud.<module>`（`controller` / `controller/internal` / `service/impl` / `mapper` / `entity` / `dto` / `enums` / `constant` / `client` / `config`），禁止用 `api` 替代 `controller`；仅供内网 `@HttpExchange` 调用的 `*InternalController` 统一置于 `controller/internal/`。
- **数据库**：**严禁物理外键**；主键统一用时间有序 `UUIDv7`（`UuidV7Util.nextId()` + PostgreSQL 18 `DEFAULT uuidv7()` + `IdType.INPUT`）；新建表/新增列**必须**补齐中文表注释与列注释（`COMMENT ON TABLE / COLUMN`）；表结构与种子数据同步至 `deploy/postgres/init.sql`；固定统计数值列与多对多关联**必须**走三范式关系列/中间表（`JSONB` 仅限异构配置/DSL 与整存整取快照，`@Select` 查 `Map` 含 `JSONB` 须显式 `::text` 防 `PGobject` 泄漏）；禁止 `SELECT *` 与 `.last("LIMIT ...")`；异步回调/状态流转/多方并发写同一行时**严禁** `updateById` 全实体回写，一律用 `mapper.update(LambdaUpdateWrapper.set(...))` 定向局部更新防并发覆盖。
- **P3C 强制项**：方法参数 **≤ 4 个**；`@Transactional(rollbackFor = Exception.class)`；Entity 布尔字段严禁 `is` 前缀；**严禁通配符导入 `import *`**；**严禁空 `catch` 或无日志静默吞异常**（SLF4J 日志统一使用简体中文描述）；禁止 `catch (Throwable)`；全量中文 Javadoc（含 `Entity` 类/属性及全部 `private` 方法，有参必写 `@param`、有返回值必写 `@return`）与关键逻辑行内注释。
- **契约、错误码国际化、安全与治理**：`R<T>` 是 Java Record（访问器为 `data()` / `code()` / `messageCode()` / `message()`）；业务错误必须通过实现 `ErrorCode` 的模块枚举 + `BusinessException.of(ErrorCode, args)` 抛出（DTO 校验注解用 `{key}`），`messageCode` 统一采用语义化点分格式 `<module>.<domain>.<reason>`，严禁硬编码中文报错；**使用国际化消息键（`BusinessException.of(...)` / `*Key(...)` / `{key}` 校验注解）时必须在上方加一行 `// <中文文案>` 注释便于阅读**；多语言 `.properties` 分层自治（公共/网关在 `cudx-common` 的 `i18n/cudx-common-messages_*.properties`，业务在各微服务自身 `i18n/messages_*.properties`）且须配防漏翻单测；Servlet 微服务 `@RestController` 由 `cudx-common` 自动挂载 `/api/v1` 统一前缀（业务 Controller 禁止重复写 `/api/v1`，特殊端点用 `@IgnoreApiPrefix`）；Jackson 3 请求体可选原始类型须用包装类型；Record 拷贝用 `CudxBeanUtil.copyProperties`；内部跨服务调用走 `cudx-*-api` 的 `@HttpExchange`（自动透传 `Accept-Language`）；状态/类型等固定字符串必须枚举化（跨服务放 `*-api/enums`，模块内放 `enums`），`0`/`1`/`2` 等业务数字编码必须收敛至 `constant/*Constants` 常量类，严禁散落魔法值；能力发现先按服务元数据过滤（禁止盲目探测）；强制落实 `tenant_id` 与 `DataScopeType` 隔离；跨线程/虚拟线程/反应式回调统一走 `UserContextHolder`（Micrometer Context Propagation：`wrapExecutor` / `wrap` / `wrapSupplier` / `runWith`）自动透传与清理，禁止裸线程丢失上下文或额外引入 TTL；Redis Key 统一 `cudx:<module>:<domain>:<tenantId>:<id>` 且设 TTL；禁止全局禁用 CSRF 与 ReDoS 正则；SSE 须注册三重清理回调。

### 前端（详见 `.agents/rules/frontend-vue.md`）
- **设计原则与依赖治理**：优先检查现有项目与依赖，复用成熟组件库与已有组件，避免重复造轮子，确保源码可控易维护；保持颜色、字体、间距、圆角、图标与动画风格统一，追求简洁现代、无过度装饰的高质量视觉效果；严格控制依赖按需安装、不重复引入同类库；支持响应式布局、交互反馈及加载/错误/空状态。**最终目标：用最少的必要代码和依赖，实现生产级的视觉效果、交互体验与工程质量。**
- **标准组件与字典强约束**：管理页统一使用 `CudxPage`、`CudxSplitLayout`、`CudxTable`、`CudxLinkButton`、`CudxDialog`、`CudxDrawer`、`CudxUpload`、`CudxFilePreview`、`CudxCodeBlock`、`CudxCopyText` 及 `Biz*` 业务组件（`BizUserSelector`、`BizParticipantSelector`、`BizDictSelect` / `Tag` / `Radio` / `CheckBox` 等），严禁在业务页重复造轮子；业务枚举下拉/单选/Tag **严禁**硬编码 `<el-option>` / `<el-radio>` 或本地状态映射，必须走平台数据字典并同步 `deploy/postgres/init.sql` 种子数据（纯布尔/数值开关、引擎内部 DSL 算子与动态实体列表除外）。
- **布局与交互**：严格零全局滚动条；表格操作列统一复用 `<CudxLinkButton>`（支持内置 `perm` 鉴权与 `preset` 预设，非预设须配语义化 `:icon`）；日期时间统一走 `src/utils/date.ts`；接口统一走 `src/api/http.ts`，错误提示用 `showApiError`；仅用 `pnpm` 管理依赖。
- **国际化与注释**：语言包按子域拆分维护并通过 `AppMessageSchema` + `satisfies` 编译期防漏翻、扩展语种按需懒加载；使用 `t('...')` / `$t('...')` 时须在上方加一行中文文案注释（`<script>`/`.ts` 用 `// 中文文案`，`<template>` 单行元素用 `<!-- 中文文案 -->`，多行/复合组件属性须带属性名如 `<!-- i18n(error-message): ... -->`）；外置多 Tab 切换内容区须为每个区块加业务内容说明注释。
- **路由与菜单**：新增菜单页必须同步登记 `cudx-agent-web/src/router/viewComponentMap.ts` 与 `deploy/postgres/init.sql` 的 `sys_permission`。

---

## 4. 验证命令与交付自检

### 必须通过的构建验证
- **后端单模块编译**（推荐，快）：
  ```powershell
  mvn -B test-compile -DskipTests -pl <module-path> -am
  ```
- **后端全量编译**：
  ```powershell
  mvn -B clean compile
  ```
- **前端生产构建**：
  ```powershell
  pnpm --dir cudx-agent-web run build
  ```

### 交付前必查清单
- [ ] 数据库无物理外键、使用 `UUIDv7`、新建表/新增列已补齐表注释与列注释（`COMMENT ON TABLE / COLUMN`）、DDL 与菜单/权限种子数据已同步 `deploy/postgres/init.sql`
- [ ] 后端无 `import *`、无空 `catch`、SLF4J 日志统一简体中文、方法参数 ≤ 4、`@Transactional(rollbackFor = Exception.class)`、无散落字符串/数字魔法值（状态/类型枚举化、数字编码收敛至 `*Constants`）、业务报错走 `ErrorCode` 枚举 + `BusinessException.of(...)` 并同步模块 `i18n/messages_{zh_CN,en_US}.properties` 与防漏翻单测、关键写操作已接入审计、中文 Javadoc（含 `Entity` 类/属性及全部 `private` 方法）与关键逻辑注释完整
- [ ] 前后端双端权限标识一致，前端页面复用成熟组件与 `Cudx*` / `Biz*` 标准组件、业务枚举已接入数据字典（无硬编码 `<el-option>`/`<el-radio>`，新增字典已同步 `deploy/postgres/init.sql`）、无冗余依赖、设计风格统一且覆盖加载/错误/空状态与响应式、表格 `link` 按钮均带 `:icon`、日期格式化走 `src/utils/date.ts`、无底层设施词汇泄露
- [ ] 对应后端 `mvn` 与前端 `pnpm run build` 均零错误通过

---

## 5. Git 提交规范

统一使用**中文 Conventional Commits**：

```text
<type>: <简明中文标题>

- <核心变更点 1>
- <核心变更点 2>
```

常用 `<type>`：`feat`、`fix`、`refactor`、`docs`、`build`、`chore`。

# CUDX Agent 产品前后端开发规范

本文档沉淀了 **CUDX Agent** 微服务平台的架构约定、编码标准与交付检查清单。所有新增功能、模块扩展与重构均须严格遵循本规范，确保代码达到产品级质量与长期可维护性。

---

## 一、总体原则与技术栈基线

| 维度 | 基线版本 / 选型 | 说明 |
| :--- | :--- | :--- |
| 后端基础 | Java 21、Spring Boot 4.2.0、Spring Cloud 2025.1.0、Spring Cloud Alibaba 2025.1.0.0 | 开启虚拟线程（`spring.threads.virtual.enabled=true`）与 `-parameters` |
| AI 框架 | Spring AI 2.1.0、Spring AI Alibaba 2.1.0.1 | 支持 OpenAI 兼容与本地 Ollama 动态路由 |
| 持久层 | PostgreSQL（`pgvector` + `tsvector` + `pg_trgm`）、MyBatis-Plus 3.5.18.1、Redis | 统一引入 `cudx-mybatis-spring-boot-starter` |
| 工具与文档 | Hutool Core 5.8.35、SpringDoc OpenAPI 3 + Knife4j 4.5.0、SkyWalking Toolkit 9.4.0 | 网关统一聚合 `/doc.html` |
| 前端基础 | Vue 3、TypeScript、Vite、Pinia、Element Plus、`@vueuse/core`、`vue-element-plus-x`、Vue Flow | 包管理器统一使用 `pnpm` |

**核心产品化红线：**
1. **禁止 POC 思维**：不写硬编码绕过逻辑（如管理员硬编码放行）、不留死代码与临时兜底接口。
2. **基础设施隐身原则**：严禁在前端页面、提示词、工具描述、思考过程或报错信息中向终端用户暴露 Nacos、AI Registry、内部微服务地址等底层基础设施信息。
3. **双端强鉴权**：所有受控功能必须同时实现前端 `<AuthPermission>` 控制与后端 `@RequirePermission` 强制校验。
4. **能用成熟开源工具就用开源工具，严禁重复造轮子**：前后端通用能力优先复用成熟、维护活跃的开源工具库（后端如 Spring 生态 / Hutool Core / MyBatis-Plus / Jackson 3 / Spring AI；前端如 Element Plus / `@vueuse/core` / `vue-element-plus-x` / `@xyflow/vue`）及工程公共组件/模块；必要时只做薄业务适配，严禁在业务代码中手写底层通用轮子，同时避免引入功能重叠的同类依赖。

---

## 二、后端开发规范（Java 21 + 阿里 P3C）

### 2.1 工程分层与包结构

后端采用**两级 Maven 聚合结构（根 POM → 分组聚合 POM → 具体模块）**，严禁将新增微服务直接平铺在根目录：

- **`cudx-framework/`**（公共基础组件层，不独立运行）：`cudx-common`、`cudx-mybatis-spring-boot-starter`；
- **`cudx-gateway/`**（统一入口网关，位于顶层）；
- **`cudx-platform/`**（平台基础服务层，跨业务通用底座）：
  - `cudx-platform-api/`（平台底座 API 聚合：`cudx-system-api`、`cudx-file-api`、`cudx-audit-api`、`cudx-job-api`、`cudx-notify-api`、`cudx-workflow-api`、`cudx-integration-api`）；
  - `cudx-auth-service`、`cudx-system-service`、`cudx-file-service`、`cudx-audit-service`、`cudx-job-service`、`cudx-notify-service`、`cudx-workflow-service`、`cudx-integration-service`；
- **`cudx-ai/`**（AI 核心服务层）：
  - `cudx-ai-api/`（AI 核心 API 聚合：`cudx-platform-admin-api`、`cudx-retrieval-api`）；
  - `cudx-platform-admin`、`cudx-agent-runtime`、`cudx-retrieval-service`；
- **`cudx-biz/`**（外围业务服务层）：
  - `cudx-biz-api/`（业务服务 API 聚合，承接后续 `cudx-xxx-api`）；
  - 承接垂直领域及自定义业务微服务，单模块构建统一使用 `mvn -pl :<artifactId> -am`。

根包名统一为 **`com.cudx.cloud`**，新增微服务须按以下标准分层（禁止使用 `api` 替代 `controller`）：

```text
com.cudx.cloud.<module>
├── Cudx<Module>Application.java   // 启动类，数据库服务在此标注 @MapperScan("com.cudx.cloud.<module>.**.mapper")
├── controller/                    // 对外 REST/SSE 控制器，仅做参数绑定、@RequirePermission 鉴权与响应封装
│   └── internal/                  // 内网跨服务调用控制器（*InternalController，网关 blocked-internal-paths 拦截）
├── service/                       // 业务接口与 Command/Query/VO Record 定义
│   └── impl/                      // 业务实现类
├── mapper/                        // MyBatis-Plus Mapper 接口（继承 BaseMapper<T>）
├── entity/                        // 数据库表实体类
├── dto/                           // 供 @ModelAttribute / @RequestBody 绑定的入参对象
├── enums/                         // 模块内状态/类型/动作等强类型枚举
├── constant/                      // 模块内业务常量类（final class *Constants + 私有构造）
├── client/                        // 跨微服务 HTTP / 外部模型客户端
└── config/                        // Schema 初始化、组件配置等
```

公共模块职责边界：
- **`cudx-common`**：统一响应（`R<T>`、`PageResult<T>`）、全局异常、JWT/权限拦截器、审计上报 SDK、风险双评估器、Logback `CudxTraceIdConverter`、Hutool Core。
- **`cudx-mybatis-spring-boot-starter`**：独立数据持久层 Starter，自动装配 PostgreSQL 分页拦截器、`PostgresUuidTypeHandler` 与默认 `Slf4jImpl`；**严禁在业务微服务中重复编写 `MybatisPlusConfig.java`**，且 `cudx-gateway`（WebFlux）不得引入该模块。

### 2.2 数据库与 MyBatis-Plus 规范

1. **严禁物理外键**：表结构设计中**禁止**使用 `FOREIGN KEY` / `REFERENCES`，表间级联删除与一致性约束统一在 Service 层 `@Transactional(rollbackFor = Exception.class)` 事务内维护。
2. **主键与 Schema**：
   - 各微服务独占 Schema（如 `system_admin`、`platform_admin`、`agent_runtime`、`retrieval`、`audit_center`）；
   - 主键统一使用时间有序 `UUIDv7`（PostgreSQL 18 原生 `DEFAULT uuidv7()` 兜底 + 应用层统一通过 `UuidV7Util.nextId()` 生成，禁止使用 `UUID.randomUUID()` 作为数据库主键），MyBatis-Plus 主键策略统一 `IdType.INPUT`。
3. **层级树与缓存加速**：
   - 树形数据表（如组织机构 `sys_org`）必须保存 `parent_ids` 祖先路径字段（根节点为空串 `""`，前端展示为 `-`）；
   - 高频跨实体名称翻译（如负责人 `leader_id` → 用户名称）通过 Redis 批量缓存拼接返回，避免循环单条查库（N+1）。
4. **统一使用 MyBatis-Plus 与单文件初始化 SQL**：
   - 全部扩展、Schema、表结构、索引及初始种子数据统一维护在 `deploy/postgres/init.sql`（幂等单文件一次性初始化），**严禁在微服务 Java 代码中编写启动期 DDL / `ALTER TABLE` 补丁或使用 `JdbcTemplate`**；
   - 业务 CRUD、分页、聚合查询（`SUM` / `GROUP BY`）与 `pgvector` 向量检索统一通过 MyBatis-Plus Mapper（`LambdaQueryWrapper` / `@Select`）完成；
   - 禁止使用 `.last("LIMIT " + n)` 字符串拼接 SQL，分页与限量查询一律使用 `selectPage(new Page<>(1, n, false), wrapper)`；
   - 禁止 `SELECT *`。
5. **局部字段更新与防并发覆盖（严禁并发场景全实体 `updateById`）**：
   - 凡涉及异步回调、状态机流转、定时任务调度与执行回写、工作流节点推进、人工终止/重试等**同一行记录可能被多个线程或服务并发更新不同字段组**的场景，**严禁**使用 `selectById` + `updateById(entity)` 全实体回写——MyBatis-Plus 会把实体上所有非空旧值一并拼入 `UPDATE ... SET ...`，极易引发隐蔽的并发失写（Lost Update，例如执行回调将调度器刚写入的 `trigger_status = 'SUCCESS'` 覆盖回旧值 `'PENDING'`）；
   - 必须统一采用 MyBatis-Plus 3.5+ 单参重载 `mapper.update(new LambdaUpdateWrapper<Entity>().eq(Entity::getId, id).set(...))`（**禁止冗余传 `null` 写成 `mapper.update(null, wrapper)`**）仅更新当前职责所属字段，严格做到“**谁负责哪些列，就只 `SET` 哪些列**”；涉及状态跃迁时应同时在 `WHERE` 中附加前置状态条件（如 `.eq(Entity::getStatus, expected)` 或 `.notIn(...)`）实现数据库层 CAS 保护；
   - `updateById(entity)` 仅允许用于无并发写源冲突的管理端表单全量编辑场景。
6. **JSONB 与三范式（3NF）混合建模边界规范**：
   - 工程坚持 **「核心关系三范式（3NF）+ 半结构化配置/快照 JSONB」** 的混合建模原则，**严禁将 JSONB 当作“万能垃圾桶”规避建表设计**：
     - **必须使用标准关系列 / 中间关联表（3NF）的场景**：
       1. 固定且高频参与 `WHERE`、`JOIN`、`GROUP BY`、`ORDER BY`、`SUM/COUNT` 聚合计算的字段（如 `chat_message.prompt_tokens / completion_tokens / cached_tokens`），**严禁**塞入 JSONB 后在 SQL 中通过 `(col->>'key')::bigint` 强转聚合；
       2. 需要反向引用查询、引用计数或删除前依赖校验的多对多实体关联（如 Agent 应用版本与知识库/工具/MCP/技能的绑定 `agent_app_version_asset`、角色资产授权 `role_asset_grant`），**严禁**将关联 ID 数组塞入 JSONB 列；
       3. 核心权限、组织归属、计费账本、状态机主字段。
     - **推荐使用 `JSONB` 的场景**：
       1. 结构随厂商、版本或业务动态变化的异构配置与 DSL（如 `model_definition.default_params`、`knowledge_base.ingestion_config / retrieval_config`、`wf_definition.draft_graph / draft_form`、`i18n_labels`）；
       2. 总是跟随主记录整存整取、无需跨行明细关联的只读快照与执行载荷（如 `chat_message.thought_steps / citations`、`agent_trace_span.input_payload / output_payload`、`rag_eval_run.config_snapshot`）。
   - **PostgreSQL `JSONB` 读写与序列化强约束**：
     - 实体类映射 `JSONB` 列必须使用 `PostgresJsonbTypeHandler` 并在 `@TableName(..., autoResultMap = true)` 中声明；
     - 若通过 `@Select` 返回 `Map<String, Object>` 包含 `JSONB` 列，SQL 中**必须**显式转文本（`col::text AS col`），**严禁**直接返回裸 `org.postgresql.util.PGobject` 导致 Jackson 序列化为 `{"type":"jsonb","value":"..."}` 破坏前端解析；
     - 禁止在建表语句中保留长期无人读写的僵尸 JSONB 列，废弃列须及时清理并同步 `deploy/postgres/init.sql`。
7. **通用审计列统一命名与 MyBatis-Plus 自动填充**：
   - 表结构中表示记录创建/更新审计的列**必须**统一命名为 `created_at`、`updated_at`（`TIMESTAMPTZ`）与 `created_by`、`updated_by`（`VARCHAR(64)`，统一存 `userId`），严禁为通用创建人另造 `granted_by` 等同义别名；仅当业务角色与记录创建人语义不同（如流程发起人 `starter_id`、工具审批人 `approved_by`、通知发送人 `sender_id`、文件上传人 `uploader_id`、版本发布人 `published_by`）时才设独立业务列；
   - 所有包含上述通用审计字段的 Entity 必须标注 `@TableField(fill = FieldFill.INSERT)`（`createdAt` / `createdBy`）与 `@TableField(fill = FieldFill.INSERT_UPDATE)`（`updatedAt` / `updatedBy`），由 `cudx-mybatis-spring-boot-starter` 自动装配的 `CudxAuditMetaObjectHandler` 统一填充（`INSERT` 仅在字段为 `null` 时填充，避免覆盖显式传入值；无登录上下文时操作人兜底 `"system"`）；
   - 注意无实体的 `mapper.update(LambdaUpdateWrapper)` 定向局部更新不会触发 `MetaObjectHandler.updateFill`，此类场景仍须在 Wrapper 中显式 `.set(Entity::getUpdatedAt, OffsetDateTime.now())`。
8. **强制表注释、列注释与 Entity 属性注释**：
   - 创建新表或通过 `ALTER TABLE` 新增列时，**必须**同步编写完整的中文表注释与列注释（PostgreSQL 使用 `COMMENT ON TABLE <schema>.<table> IS '...';` 与 `COMMENT ON COLUMN <schema>.<table>.<column> IS '...';`），清晰说明表的业务用途、各列含义及关键枚举/状态取值，并同步维护至 `deploy/postgres/init.sql`，**严禁**出现无注释的裸表或裸列；
   - 对应的 `Entity` 类及其**所有属性**均须同步编写简洁准确的中文 `/** ... */` 注释，与数据库表注释、列注释语义保持一致。
9. **开发环境 SQL 日志（P6Spy）**：
   - `cudx-mybatis-spring-boot-starter` 在非 `prod` 环境下自动通过 `CudxP6DataSource` 包装数据源并加载 `spy.properties` + `CudxP6SpyLogFormat`，经由 SLF4J/Logback 打印参数已替换的完整可执行 SQL 与执行耗时（保留 `[服务名]` 与 `[TID:<TraceId>]`），各服务无需改动 JDBC URL；
   - 开发环境可通过 `cudx.mybatis.p6spy.enabled=false` 按需关闭；`prod` 环境不装配 P6Spy 代理，零性能开销。

### 2.3 阿里巴巴 Java 开发手册（P3C）强制落地项

1. **方法参数上限（≤ 4 个）**：
   - 任何控制器、Service、工具或私有辅助方法，参数个数**不得超过 4 个**；
   - 超过 4 个时，GET 查询/表单上传封装为 `@Data` DTO 配合 `@ModelAttribute` 绑定，内部业务与写入操作封装为 `record`（`*Command` / `*Query` / `*Context`）。
2. **事务回滚声明**：
   - 所有 `@Transactional` 必须显式指定 **`@Transactional(rollbackFor = Exception.class)`**，禁止裸写 `@Transactional`。
3. **POJO 布尔字段命名**：
   - Entity 与 POJO 中布尔属性**严禁使用 `is` 前缀**（如 `isPinned`、`isDefault`、`isAdmin`）；
   - 若数据库列名为 `is_xxx`，实体字段命名为 `xxx` 并通过 `@TableField("is_xxx")` 显式映射。
4. **导入规范**：
   - **严禁通配符导入**（`import java.util.*;`、`import org.springframework.web.bind.annotation.*;` 等），必须显式导入具体类。
5. **并发、长连接（SSE）与定时轮询规范**：
   - 禁止使用 `Executors.newFixedThreadPool` / `newCachedThreadPool`；
   - 虚拟线程执行器必须指定有意义的线程名前缀（如 `Thread.ofVirtual().name("cudx-xxx-", 0).factory()`），并在 Bean 销毁时通过 `AutoCloseable` 或 `@PreDestroy` 调用 `shutdown()` 优雅停机；
   - `ThreadLocal` 必须在拦截器 `afterCompletion` 或 `finally` 块中调用 `remove()` 清理；
   - **跨线程与反应式链路用户上下文传播（Micrometer Context Propagation，严禁引入外部 TTL 或裸线程丢失上下文）**：
     - `cudx-common` 已通过 `io.micrometer:context-propagation` + `UserContextThreadLocalAccessor`（SPI 自动注册）及 `UserContextPropagationAutoConfiguration` 统一提供全局上下文传播能力（`@Async` 经 `ContextPropagatingTaskDecorator` 自动透传，Reactor 链路自动开启 `Hooks.enableAutomaticContextPropagation()`）；
     - 凡向自定义线程池、Java 21 虚拟线程或 `CompletableFuture` 提交依赖 `UserContext`（含内部 `@HttpExchange` 跨服务调用与多租户审计）的异步任务，**必须**使用 `UserContextHolder.wrapExecutor(executor)`、`UserContextHolder.wrap(runnable)`、`UserContextHolder.wrapSupplier(supplier)`、`UserContextHolder.wrapCallable(callable)` 或 `UserContextHolder.runWith(ctx, action)`，严禁直接手写无 `finally` 还原的 `UserContextHolder.set/clear` 或不透传上下文直接跨线程调用导致 `401`/租户串号；
   - `SseEmitter` 长连接必须同时注册 `onCompletion`、`onTimeout`、`onError` 三重清理回调，配置心跳保活与单用户连接数上限，并在失效时主动摘除引用，严禁连接与内存泄漏；
   - 后台定时轮询严禁高频无意义空查库，优先事件驱动/推送或设置合理轮询间隔与索引过滤。
6. **枚举、常量类与魔法值规范**：
   - **固定字符串状态/类型强制枚举化**：业务状态、类型、模式、动作等有限离散的固定字符串值（涵盖跨服务契约 `cudx-*-api` 的 DTO / Command / VO 与模块内业务逻辑），**严禁以裸 `String` 魔法值散落在代码各处**，必须定义为强类型枚举；按作用域分别沉淀在全局 `cudx-common` 的 `enums` 包、跨服务域内 `cudx-*-api` 的 `enums` 包或模块内 `com.cudx.cloud.<module>.enums` 包下，必要时提供容错解析方法（如 `parseOrDefault` / `fromCode`）兼容历史数据或外部入参；
   - **数字编码与魔法值集中收敛为常量类**：对于 `0` / `1` / `2` 等具有业务含义的离散数值（如启停状态、审批/处理标记、类型编码、默认阈值、公共前缀等），**严禁作为裸数字散落在条件判断、赋值或查询构造中**，必须统一沉淀到 `constant/` 包下的常量类（命名 `*Constants`，声明为 `public final class` 并提供私有构造方法防止实例化；跨服务放 `cudx-*-api` 的 `constant` 包，全局放 `cudx-common` 的 `constant` 包，模块私有放 `com.cudx.cloud.<module>.constant`）；若数字编码对应完整的状态机或类型集合，也可封装为携带 `code` 属性的强类型枚举。
7. **异常与日志规范**：
   - 禁止 `System.out`、`System.err`、`e.printStackTrace()`；
   - 禁止宽泛 `catch (Throwable)` 吞掉 JVM `Error`，反射/可选依赖降级应精确捕获 `LinkageError | RuntimeException` 或 `Exception`；
   - **严禁空 `catch` 块及无日志静默吞异常**：任何 `catch` 块若未向上重新抛出异常，必须按场景输出合适级别的 SLF4J 日志（业务/解析/远程调用回退用 `log.warn`，客户端断连/可选反射探测等预期降级用 `log.debug`），禁止仅留空块或只写注释忽略异常；
   - 日志一律使用 SLF4J `{}` 占位符，禁止字符串 `+` 拼接，异常对象作为最后一个参数传入；**所有日志消息统一使用简体中文描述**（保留参数键名如 `runId={}`、`sessionId={}` 及通用技术术语，严禁新增纯英文日志文案）。
8. **对象拷贝简化**：
   - DTO / Command / Record 向 Entity 批量赋值时，统一使用 `CudxBeanUtil.copyProperties(src, target, CopyOptions)`（兼容 Java 21 `record`，禁止直接调用 Hutool `BeanUtil.copyProperties` 拷贝 `record`）+ `StrUtil.blankToDefault` + `ObjectUtil.defaultIfNull`；
   - 类型不一致字段（如 `Map`/`List` 与 JSON `String`、枚举与 `String`）必须在 `CopyOptions.setIgnoreProperties(...)` 中显式排除并单独赋值。
9. **完整中文 Javadoc 与关键逻辑注释**：
   - 所有 `Entity` 类及其全部属性、`interface` 方法、`record` 定义及内部方法、`impl` 业务方法、Controller 接口与**全部 `private` 方法**均须具备简洁准确的中文 `/** ... */` Javadoc 注释；**有参数的方法必须逐一补充 `@param` 说明，非 `void` 返回值的方法必须补充 `@return` 说明**；
   - 状态机流转、并发锁与 CAS 保护、异常降级兜底、重试补偿、权限边界校验与复杂编排分支等关键业务逻辑，须在方法体内补充简洁清晰的行内中文注释（`// ...`），说明设计意图与边界条件。

### 2.4 接口契约、安全与可观测性

1. **统一响应、统一 API 前缀与 Jackson 3 兼容**：
   - 普通接口统一返回 `R<T>`（含 `code`、`messageCode`、`message`、`data`；成功时 `messageCode` 为 `null` 且不序列化，失败时稳定携带语义化 `messageCode` 与按 `Accept-Language` 本地化后的 `message`），分页接口统一返回 `PageResult<T>`；
   - **后端错误码与国际化消息规范（分层自治 + `messageCode`）**：
     - **语义化 `messageCode`**：统一采用全小写点分格式 `<module>.<domain>.<reason>`（如 `auth.login.invalid_credentials`、`system.user.not_found`），一码两用（既是响应体 `R.messageCode`，也是 `MessageSource` 资源键），**禁止**使用无语义编号（如 `Err.0003`），**严禁**在业务代码中直接抛出硬编码中文 `BusinessException` / `IllegalArgumentException` / `ResponseStatusException`；
     - **枚举化与校验键**：各业务微服务必须在 `enums/` 下定义实现 `ErrorCode` 接口的枚举（如 `AuthErrorCode`、`SystemErrorCode`、`FileErrorCode`、`AuditErrorCode`、`NotifyErrorCode`、`JobErrorCode`、`IntegrationErrorCode`、`WorkflowErrorCode`、`PlatformAdminErrorCode`、`RuntimeErrorCode`、`RetrievalErrorCode`），业务侧**唯一允许**通过 `BusinessException.of(ErrorCode, Object... args)`（或框架 `*Key(...)`）抛出业务异常；**严禁**调用 `new BusinessException(code, "中文...")` 或 `BusinessException.badRequest/conflict/notFound/forbidden/unauthorized("中文...")`（会导致 `messageKey=null`，绕过 `MessageSource` 使国际化彻底失效，已纳入 `scripts/check-backend-guardrails.sh` 本地 pre-commit 与 CI 静态门禁强拦截）；DTO 的 Jakarta Bean Validation 注解（`@NotBlank` 等）必须使用 `{<module>.<domain>.<reason>}` 引用消息键（由 `CudxI18nAutoConfiguration` 自动绑定 `cudxMessageSource`）；
     - **资源文件分层自治**：公共/框架/网关级词条维护在 `cudx-framework/cudx-common/src/main/resources/i18n/cudx-common-messages_{zh_CN,en_US}.properties`（`common.*`）；各微服务业务词条自治维护在各自 `<service>/src/main/resources/i18n/messages_{zh_CN,en_US}.properties`（`<module>.*`），**严禁**将具体业务词条堆入 `cudx-common`；新增语种只需按需追加对应 `_<locale>.properties` 文件；
     - **跨服务透传与防漏翻门禁**：内部 `@HttpExchange` 调用由 `ServiceClientConfig` 自动透传上游 `Accept-Language`，上游返回的 `message` 已完成目标语种翻译；下游需透传上游业务冲突/错误提示时，应配套定义 `{0}` 占位错误码（如 `RELEASE_GATE_BUNDLE_CONFLICT`）与无文案兜底错误码（如 `RELEASE_GATE_BUNDLE_CONFLICT_DEFAULT`），通过 `BusinessException.of(...)` 抛出以保持 `messageCode` 与多语言语义完整；每个定义 `*ErrorCode` 枚举的模块必须配套 `*ErrorI18nTest` 单元测试遍历全部枚举项，校验 `zh_CN` 与 `en_US` 译文均存在且非空；
     - **调用处可读性注释**：在业务代码中调用 `BusinessException.of(...)` / `*Key(...)` 或在 DTO 校验注解中使用 `{<module>.<domain>.<reason>}` 等国际化消息键时，必须在对应行上方添加一行 `// <中文文案>` 注释，方便开发人员不切文件即可直观理解消息内容；
   - **统一 API 前缀**：`cudx-common` 的 `CommonWebAutoConfiguration` 通过 Spring MVC `PathMatchConfigurer#addPathPrefix` 为 `com.cudx.cloud.` 下所有 Servlet `@RestController` 自动挂载 `/api/v1` 前缀（可通过 `cudx.web.api.*` 配置）。业务 Controller 的 `@RequestMapping` **禁止重复硬编码 `/api/v1`**（直接写领域路径如 `@RequestMapping("/system/dicts")`）；如需协议级根路径或完全自定义路径，标注 `@IgnoreApiPrefix`；如需多版本并存（如 `/api/v2/...`），显式声明以 `/api/` 开头的类级路径即可自动豁免叠加。`cudx-gateway`（WebFlux）控制器不受 Servlet 自动装配影响；
   - Spring Boot 4.x（Jackson 3）默认开启 `FAIL_ON_NULL_FOR_PRIMITIVES`，请求体 `record` 中所有可选布尔/数值字段必须使用包装类型（`Boolean`、`Integer`）。
2. **内部微服务调用规范（域内 `*-api` + `@HttpExchange` + `@ImportHttpServices`）**：
   - 微服务对外暴露的内部 HTTP 接口按所属领域抽离至对应的域内 API 聚合模块（`cudx-platform/cudx-platform-api/`、`cudx-ai/cudx-ai-api/`、`cudx-biz/cudx-biz-api/`），客户端接口统一放在 **`com.cudx.cloud.api.<service>.client`** 包下并标注 `@HttpExchange("http://<nacos-service-name>/...")`，跨服务 DTO 放在 **`com.cudx.cloud.api.<service>.dto`** 包下（服务提供方与调用方共享同一份 DTO，避免重复定义）；
   - 依赖方向严格单向：`cudx-biz` → `cudx-ai-api` / `cudx-platform-api`；`cudx-ai` → `cudx-platform-api`；`cudx-platform` 严禁反向依赖 `cudx-ai-api` 或 `cudx-biz-api`；
   - `cudx-common` 中的 `ServiceClientConfig` 自动通过 `@ImportHttpServices(group = "internal-services", basePackages = "com.cudx.cloud.**.client")` 扫描并挂载 `LoadBalancerInterceptor`，调用方仅需引入对应的 `cudx-*-api` 依赖即可直接注入使用，禁止手写 `RestClient.post().uri(...)` 或手动 `HttpServiceProxyFactory` 样板代码；
   - 调用外部动态地址第三方服务（Ollama / Rerank / SearXNG / Crawl4AI）时可使用 `RestClient`。
3. **服务能力元数据声明规范（防跨服务盲目探测）**：
   - 调度/编排类平台服务（如 `cudx-job-service` 探测 `@CudxJob`、`cudx-workflow-service` 探测 `@WorkflowListener`）**严禁向全量在线微服务盲目发起 HTTP 探测请求**；
   - 能力提供方 SDK 统一通过 `EnvironmentPostProcessor` 自动向服务发现元数据写入能力标识（如 `cudx-job-executor=true`、`cudx-workflow-listener=true`），同时配套 `enabled=false` 开关（与自动装配条件对称）；调度端发起请求前必须先基于实例元数据过滤。
4. **多租户与数据权限（DataScope）隔离规范**：
   - 业务数据表均须维护 `tenant_id` 字段，所有查询、更新、删除必须强制绑定当前租户上下文；
   - 涉及组织数据归属的查询与写前校验须统一通过 `DataScopeHelper` / `DataScopeValidator` 落实 5 级 `DataScopeType`（`ALL` / `ORG_AND_CHILD` / `CUSTOM` / `ORG` / `SELF`）隔离，且默认 **Fail-Closed**（无有效认证上下文或空组织集绝不放行全表数据，非 `ALL` 范围允许本人访问其在当前激活组织新建的记录）；
   - **动态权限秒级生效与防 431 外置引用**：权限/角色/数据范围/组织树/用户任职或状态变更提交后，系统服务通过租户级/单用户级版本号（`cudx:system:authver:<tenantId>:{tenant|<userId>}`）推进版本，网关单次 Redis `MGET` 校验版本号并按需 Single-Flight 回源实时刷新权威权限快照（账号禁用或当前组织任职撤除立即返回 401）；当允许访问组织数超过 `AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS`（32）时，JWT 与网关/内部调用统一切换为 24 位内容寻址引用 `X-Allowed-Org-Ref`（纳入 `InternalAuthSigner` HMAC 签名），下游微服务通过 `AllowedOrgRefResolver` 透明展开（优先 Redis，无 Redis 微服务自动 HTTP 回源并享不可变本地缓存），彻底杜绝集团大组织树引发的 HTTP 431 溢出；
   - **严禁信任客户端直传的 `userId` / `tenantId` / `roles` 参数**，操作人身份与权限一律以网关验签透传后解析的 `UserContext` 为准。
5. **Redis 缓存与 Key 命名规范**：
   - 缓存 Key 统一采用冒号分层格式：`cudx:<module>:<domain>:<tenantId>:<id>`；
   - 必须设置合理的过期时间（TTL）防止内存无限增长，写操作遵循 Cache-Aside 及时失效或刷新缓存；
   - 严禁在生产代码中使用 `KEYS *`，批量清理须使用 `SCAN` 或维护明确索引集合。
6. **网关过滤器链顺序**（`cudx-gateway`）：
   - `SkyWalkingTraceIdGlobalFilter`（`HIGHEST_PRECEDENCE`）：优先取 SkyWalking `TraceContext.traceId()`，未挂载 Agent 时通过 Hutool `IdUtil.getSnowflakeNextIdStr()` 生成兜底 TraceId 并写入请求头与响应头 `X-Trace-Id`；
   - `ClientIpGlobalFilter`（`HIGHEST_PRECEDENCE + 1`）：独立解析并规范化真实客户端 IP（IPv6 回环转 `127.0.0.1`），透传 `X-Real-IP`；
   - `AccessLogGlobalFilter`（`HIGHEST_PRECEDENCE + 2`）：非阻塞访问日志，自动脱敏敏感 Query 参数；
   - `JwtAuthGlobalFilter`（`-100`）：剥离客户端伪造 `X-User-*` 头、按 `blocked-internal-paths` 拦截外部直访 `/api/v1/*/internal/**`、校验 JWT 并透传可信身份头。
7. **RBAC 权限刷新**：
   - `GET /api/v1/auth/me` 根据最新数据库权限签发新 JWT 并通过响应头 `X-Refresh-Token` 返回，避免角色权限调整后旧 Token 触发 403。
8. **安全编码与静态质量门禁**：
   - **CSRF 防护边界**：有状态浏览器表单（如认证中心 `/login`）必须保留 Spring Security CSRF 保护，仅允许对无状态 Bearer Token API（如 `/api/v1/auth/**`）精确豁免，严禁全局 `csrf().disable()`；
   - **正则与注入防护**：正则表达式禁止易回溯的嵌套量词（防 ReDoS），涉及多语言/Unicode 大小写不敏感匹配时必须显式组合 `Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE`；动态表名/列名必须经白名单正则校验，参数值一律使用绑定占位符；
   - **静态扫描门禁**：核心迭代交付前应确保 SonarQube 静态扫描保持 `0 Bugs / 0 Vulnerabilities / 0 Code Smells`。
9. **日志与 SkyWalking 规范**：
   - 每个微服务维护独立的 `src/main/resources/logback-spring.xml`（不在 `cudx-common` 放公共 `logback-spring.xml`，严禁开启 `scan="true"`）；
   - `%tid` 统一使用 `com.cudx.cloud.common.logging.CudxTraceIdConverter`（有 Agent 打 SkyWalking TraceId，无 Agent 打 MDC 雪花 TraceId，兼容 `AsyncAppender`）；
   - 非 `prod` 仅输出控制台；`prod` 启用按天切分的异步文件日志（`maxHistory=365`）。
10. **审计与风险评估规范**：
    - 核心配置与数据表的增删改操作统一通过 `AuditReporter.recordDataChange(DataChangeCommand)` 异步上报，自动脱敏并计算字段级 Diff；
    - Agent 对话与工具调用通过 `AuditReporter.recordAgentEvent(...)` 上报，风险分级统一走双评估入口：`AuditRiskAssessor.assessPrompt(...)`（Prompt 意图）与 `AuditRiskAssessor.assessToolCall(...)`（Tool/MCP 能力与入参）；
    - 审计表采用 Append-Only + SHA-256 哈希链设计，严禁提供任何修改/删除审计日志的接口，JSON 快照列使用 PostgreSQL `TEXT`（不用 `JSONB`）保证哈希确定性。
11. **自动化测试基线与 `@SpringBootTest` 分层约束**：
    - **纯单元测试（不启容器）**：核心领域引擎（工作流状态机与路由、权限与数据范围计算、风险评估器、表达式解析、加签/驳回逻辑、错误码防漏翻等）编写不依赖外部数据库/注册中心的 JUnit 5 + Mockito 单元测试，保持毫秒级执行，交付前确保 `mvn test` 通过；
    - **集成测试（必须使用 `@SpringBootTest` 托管代理 Bean）**：凡涉及真实 PostgreSQL（MyBatis-Plus 拦截器、行锁/并发死锁、唯一索引、`JSONB`）、`@Transactional` 事务切面与回滚、Spring Bean 装配或 Controller 契约的集成测试，**必须**使用 `@SpringBootTest` 由 Spring 容器托管被测 Service/Controller（可配精简 `@TestConfiguration`），通过 `@Autowired` 注入并校验 `AopUtils.isAopProxy(...)` 确保走真实事务代理，跨服务外部客户端统一使用 `@MockitoBean` 隔离和切换故障桩；**严禁**在集成测试主链路中以手工 `new ServiceImpl(...)` 绕过 Spring AOP 代理与依赖装配校验；
    - **环境确定性（禁虚构外部域名）**：集成测试中凡会经过 `UrlSafetyValidator` 等 DNS/URL 校验的端点地址，一律使用本地回环地址（如 `http://127.0.0.1:<port>`）或本地 Mock HTTP 服务，禁止使用不可解析的虚构域名（如 `*.local`、`*.example.com`），避免本地代理/FakeIP 掩盖问题而在 CI 标准公网 DNS 下失败。
12. **Swagger / Knife4j 与容器化**：
    - 所有 Controller 标注 `@Tag`、`@Operation`，并在网关 `application.yml` 中配置聚合路由与 `springdoc.swagger-ui.urls`；
    - 新增微服务须同步提供多阶段 `Dockerfile`（基于 `maven:3.9.9-eclipse-temurin-21-alpine` + `eclipse-temurin:21-jre-alpine`、非 root `cudx` 用户、默认 `prod`、支持 `SKYWALKING_ENABLED` 可选挂载），并更新根 `pom.xml` 与 `README.md`。

---

## 三、前端开发规范（Vue 3 + TypeScript + Element Plus）

### 3.1 设计原则、依赖治理与工程目标

1. **优先复用成熟组件库**：优先复用 Element Plus、`vue-element-plus-x`、`@xyflow/vue` 及工程内已有 `Cudx*` / `Biz*` 组件，避免重复造轮子，确保组件源码可控、易于维护。
2. **统一设计语言**：全站保持颜色、字体、间距、圆角、图标与动画风格一致，遵循既有视觉体系与 CSS 变量约定，禁止单页随意偏离主题风格。
3. **高质量视觉与克制设计**：追求简洁现代、布局合理、交互流畅的页面质感，避免过度装饰、花哨渐变或无意义的视觉噪音。
4. **严格控制依赖**：按需安装第三方依赖，严禁重复引入功能相似的库；新增依赖前必须先核查 `package.json` 现有依赖是否已覆盖。
5. **功能完整与全状态覆盖**：支持响应式布局，保证清晰即时的交互反馈，并完整覆盖必要的**加载态（Loading）、错误态（Error）与空状态（Empty）**。

> **开发要求**：优先检查现有项目结构与依赖，复用已有组件与工具，按需选择最合适的技术方案；保持代码简洁、结构清晰、性能良好，并在开发完成后完成功能自测与生产构建验证。
> **最终目标**：用最少的必要代码和依赖，实现生产级的视觉效果、交互体验与工程质量。

### 3.2 目录与文件组织

```text
cudx-agent-web/src
├── api/                           // 按业务域拆分 API 模块（auth.ts / system.ts / audit.ts 等）
│   ├── errorHandler.ts            // 统一接口异常处理器（ApiError 分类、状态码映射、防抖去重弹窗、全局兜底）
│   └── http.ts                    // 统一 fetch 封装（Token 注入与续期、超时/网络异常、uploadFormData、downloadFile）
├── components/                    // 仅放置跨页面复用的通用组件（平台基础组件 Cudx* / 通用业务组件 Biz*）
│   ├── AuthPermission.vue         // 按钮级权限控制组件
│   ├── CudxPage.vue               // 统一页头与零全局滚动容器
│   ├── CudxDialog.vue             // 通用弹窗组件（默认禁用点击遮罩层关闭）
│   ├── CudxDrawer.vue             // 通用侧滑抽屉组件
│   ├── CudxTable.vue              // 通用数据表格（内置分页/树形/检索插槽与查询函数托管）
│   ├── CudxUpload.vue             // 通用文件上传组件
│   ├── SidebarMenuItem.vue        // 递归侧边栏菜单项（支持 INTERNAL/IFRAME/EXTERNAL 外链）
│   ├── BizUserSelector.vue        // 通用业务选人组件
│   ├── BizParticipantSelector.vue // 通用流程参与者选择器（用户/角色/组织/发起人维度）
│   └── BizDict*.vue               // 通用字典组件（Select/Tag/Radio/CheckBox）
├── utils/
│   └── date.ts                    // 全局统一日期时间格式化工具
├── layout/                        // vue-admin-template 风格主框架（侧边栏 + 顶栏 + 主内容区）
├── router/
│   ├── index.ts                   // 静态路由、动态路由注册与防闪烁导航守卫
│   └── viewComponentMap.ts        // 后端菜单 component 标识 -> 前端视图组件的唯一映射表
├── stores/                        // Pinia 状态管理（auth.ts 等）
└── views/                         // 严格按「模块 / 功能 / Index.vue (+ Form.vue)」组织
    ├── system/
    │   ├── users/Index.vue
    │   ├── roles/Index.vue
    │   ├── menus/Index.vue
    │   └── orgs/Index.vue
    ├── audit/
    │   ├── overview/Index.vue
    │   ├── data-changes/Index.vue
    │   └── agent-traces/Index.vue
    └── ...
```

**强约束：**
- 公共组件命名规范：平台无关的基础 UI 封装统一以 `Cudx` 为前缀（如 `CudxPage.vue`、`CudxTable.vue`、`CudxDialog.vue`、`CudxUpload.vue`）；绑定具体业务领域/接口的跨页面通用业务组件统一以 `Biz` 为前缀（如 `BizUserSelector.vue`）。
- 业务页面内的局部表单、弹窗、详情抽屉写在对应 `views/<模块>/<功能>/` 目录下（如 `Form.vue`），**不要**把仅单页使用的面板抽到 `src/components/` 中污染公共组件目录。
- 新增菜单页面时，必须在 `src/router/viewComponentMap.ts` 中注册对应组件标识，并与 `deploy/postgres/init.sql` 中的 `sys_permission.component` 字段保持一致。

### 3.3 布局、组件与交互规范

1. **零全局滚动条与统一页头容器（`CudxPage.vue`）**：
   - 页面整体采用 `height: 100%; display: flex; flex-direction: column; overflow: hidden;` 架构，主内容区与表格/消息列表在各自容器内部滚动，禁止出现浏览器窗口级双滚动条；
   - 管理类页面统一使用 `CudxPage` 包裹外层容器与页头（`title` / `subtitle` / `#actions`），表格页默认 `overflow: hidden`，看板或卡片流页面传 `scrollable`（透明底看板页传 `plain`），禁止各页面重复手写 `.system-main` / `.system-header` 样式。
2. **全局配置与弹窗/抽屉化编辑（`CudxDialog.vue` / `CudxDrawer.vue`）**：
   - Element Plus 全局配置统一在 `App.vue` 中通过 `<el-config-provider>` 设置（语言 `zhCn`、`message`、`button` 等），禁止在 `main.ts` 中直接修改组件 `props` 原型；
   - 新增、编辑及详情弹窗统一使用 `CudxDialog`（默认 `close-on-click-modal="false"`），侧滑详情/设计器统一使用 `CudxDrawer`，文件上传统一使用 `CudxUpload`，提交后自动刷新表格。
3. **通用表格托管（`CudxTable.vue`）**：
   - 列表页统一使用 `CudxTable` 组件，直接传入 `request` 查询方法与 `query` 条件对象，检索栏与工具栏通过插槽传入；
   - `pagination: true` 时由组件自动托管 `pageNum`/`pageSize`/`total` 分页状态，业务代码无需重复声明分页变量；
   - `pagination: false` 且为树形数据时由组件自动适配树表展示；
   - 表格操作列中的 `<el-button>` 统一使用 `link` 属性，禁止使用 `text` 或实心按钮；且**必须通过 `:icon` 属性搭配语义化的 `@element-plus/icons-vue` 图标**（如：新增/下级 `Plus`、编辑 `Edit`、删除 `Delete`、查看详情 `View`、授权 `Key`、执行/启停 `CaretRight` / `VideoPlay` / `VideoPause`、下载 `Download` 等），并按按钮数量预留足够列宽避免换行。
4. **业务通用组件与日期工具复用**：
   - 选人与多维参与者选择分别统一复用 `BizUserSelector` / `BizParticipantSelector`，提交保存 ID，列表展示由后端 Redis 缓存拼接名称返回；
   - **数据字典强制规范**：
     - **严禁前端硬编码业务枚举选项**：凡涉及业务状态、分类、类型、策略、等级等离散枚举的下拉选择、单选/多选与列表 Tag 渲染，**严禁**在页面手写静态 `<el-option>`、`<el-radio>` 或散落的 `*_LABEL` / `*TagType` 映射函数，必须统一复用 `BizDictSelect` / `BizDictRadio` / `BizDictCheckBox` / `BizDictTag` 或 `useDict(...codes)`；
     - **种子数据同步与前后端对齐**：新增业务枚举字典时，必须同步在 `deploy/postgres/init.sql` 的 `system_admin.sys_dict_type` / `sys_dict_item` 中以幂等 `ON CONFLICT (id) DO NOTHING` 预置内置种子数据（`system_built_in = TRUE`），且 `item_value` 须与后端强类型枚举值严格一致；若目标库已初始化，须同步补录并刷新字典缓存；
     - **合理边界（避免过度字典化）**：纯布尔/数值开关参数（如是否拦截、Top K、邻接窗口）、与流程/表单引擎强耦合的内部 DSL 算子及 UI 布局切换（如条件比较符 `EQ`/`GT`、画布模式切换）、以及动态业务实体列表（角色、模型、知识库、组织树等）**不应**强行塞入数据字典；
   - **全局日期时间格式化**：所有日期时间展示统一调用 `src/utils/date.ts`，严禁在各页面散落手写 `replace('T', ' ')` 等临时格式化逻辑；
   - **外链菜单规范**：菜单支持 `INTERNAL`（内部路由）、`IFRAME`（站内嵌入）与 `EXTERNAL`（新窗口打开）三种 `link_type`，外部 URL 须校验 `http://` / `https://` 协议。
5. **按需请求与防闪烁**：
   - 每个页面仅在挂载时请求自身所需接口，禁止在全局布局或根组件预加载无关模块的业务数据；
   - 已登录用户按 `F5` 刷新时，路由守卫在挂载前完成动态路由恢复，禁止出现登录页闪现。
6. **按钮级权限控制**：
   - 所有新增、编辑、删除、授权、导出、校验、归档等操作按钮必须使用 `<AuthPermission code="...">` 包裹，禁止仅依赖角色名写死显隐逻辑。
7. **统一接口异常处理**：
   - 所有接口（普通 JSON、文件上传、文件导出、SSE 流式对话）必须经由 `api/http.ts`（`request` / `uploadFormData` / `downloadFile` / `executeFetch` + `throwHttpError`）发起，统一自动处理超时、网络异常、HTTP 状态码映射、401 防抖退出登录、`X-Refresh-Token` 续期及错误防抖提示；
   - `main.ts` 已通过 `installGlobalErrorHandler(app)` 注册全局异常兜底；
   - 需要页面自行展示内联错误（如登录页 `<el-alert>`）时，在请求配置中传入 `silent: true`；
   - 业务 `catch` 块中如需兜底提示，统一调用 `showApiError(err, '操作失败')`（会自动跳过已由统一拦截器提示的 `ApiError` 和用户主动 `AbortError`，杜绝重复弹窗）。
8. **交互细节规范**：
   - 对话输入框使用 `/` 触发技能选择时，回车仅确认选中技能而不误触发发送；删除文本框中的 `/skill` 文本时自动同步清理顶部技能 Tag；技能下拉列表保持精简，不堆砌冗长描述。
9. **前端国际化配置与可读性注释规范**：
   - 语言包按模块/子域拆分为细粒度文件维护在 `src/locales/<locale>/` 下，默认语种 `zh-CN` 同步内置，非默认语种（如 `en-US`）通过 `as const satisfies AppMessageSchema` 实现编译期防漏翻，并在 `src/locales/registry.ts` 中以动态 `import()` 按需懒加载；
   - 在代码中使用 `t('...')` / `$t('...')` 等国际化消息键时，必须在对应行上方添加一行注释标注中文文案：`<script>` / `.ts` 代码使用 `// <中文文案>`，`<template>` 模板在对应元素上方使用 `<!-- <中文文案> -->`（同一元素多个属性含 `t()` 时合并为一行，如 `<!-- 名称 / 请输入名称 -->`），方便开发人员直接阅读。

---

## 四、新增功能交付自检清单（Checklist）

在提交任意新功能前，须逐项核对以下内容：

- [ ] **数据库与缓存**：无物理外键、使用时间有序 `UUIDv7`（PostgreSQL 18 原生 `DEFAULT uuidv7()`）、新建表/新增列均已补齐完整的中文表注释与列注释（`COMMENT ON TABLE / COLUMN`）、表结构与种子数据已同步至 `deploy/postgres/init.sql`（无启动期 Java DDL 补丁）、树形表维护 `parent_ids`、业务表落实 `tenant_id` 隔离；Redis Key 遵循 `cudx:<module>:<domain>:<tenantId>:<id>` 且配置 TTL。
- [ ] **后端代码与安全**：包路径为 `com.cudx.cloud.<module>`（内网接口置于 `controller/internal/`）；引入 `cudx-mybatis-spring-boot-starter`；无通配符 `import *`；`@Transactional(rollbackFor = Exception.class)`；无 `isXxx` 布尔 Entity 字段；方法参数 ≤ 4 个；无散落的裸 `String` 状态/类型及 `0`/`1`/`2` 等数字魔法值（状态/类型已枚举化、数字编码已收敛至 `*Constants` 常量类）；业务异常已通过实现 `ErrorCode` 的模块枚举 + `BusinessException.of(...)` 抛出并同步补齐模块 `i18n/messages_{zh_CN,en_US}.properties` 与防漏翻单测（DTO 校验注解使用 `{key}`）；无空 `catch` 与无日志静默吞异常；SSE 具备三重清理回调；不盲目探测未声明元数据的服务；无全局禁用 CSRF / ReDoS 风险；关键写操作已接入 `AuditReporter`；全量补齐中文 Javadoc（含 `Entity` 类及全部属性）。
- [ ] **权限与菜单**：后端接口标注 `@RequirePermission`；菜单与按钮权限已初始化至 `deploy/postgres/init.sql`；前端路由已登记至 `viewComponentMap.ts`；操作按钮已包裹 `<AuthPermission>`。
- [ ] **前端页面**：符合 `views/<模块>/<功能>/Index.vue` 结构；优先复用成熟组件与 `Cudx*` / `Biz*` 标准组件、无冗余新依赖；业务枚举下拉/单选/Tag 均已接入平台数据字典（无硬编码 `<el-option>` / `<el-radio>` 及本地状态映射，且新增字典种子数据已同步 `deploy/postgres/init.sql`）；设计语言统一、无全局滚动条且支持响应式；完整覆盖加载/错误/空状态与交互反馈；表格 `link` 按钮均配语义化 `:icon`；日期格式化统一走 `src/utils/date.ts`；仅请求当前页面所需接口。
- [ ] **测试、可观测性与构建**：核心逻辑具备单元测试（`mvn test` 通过）；静态扫描零 Bugs / Vulnerabilities / Code Smells；`logback-spring.xml` 配置 `CudxTraceIdConverter` 与 `prod` 365 天按天归档；网关已配置路由、内部路径拦截与 Knife4j 聚合；`Dockerfile` 与 `README.md` 同步更新；`mvn -B clean compile` 与 `pnpm --dir cudx-agent-web run build` 均零错误通过。

---

## 五、Git 提交规范

提交信息统一使用**中文 Conventional Commits** 格式：

```text
<type>: <简明中文标题>

- <核心变更点 1>
- <核心变更点 2>
```

常用 `<type>`：`feat`（新功能）、`fix`（缺陷修复）、`refactor`（重构）、`docs`（文档）、`build`（构建/Docker/依赖）、`chore`（杂项配置）。

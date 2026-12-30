---
trigger: glob
globs: "**/*.java, **/pom.xml, deploy/postgres/**"
description: CUDX Agent 后端开发规范（Java 21 / Spring Boot 4 / MyBatis-Plus / P3C / PostgreSQL 18）
---

# 后端开发强制规范（Java 21 + 阿里 P3C）

完整规范见 `docs/DEVELOPMENT_STANDARDS.md` 第二章。编辑任何 `.java`、`pom.xml` 或数据库脚本时必须严格执行以下规则：

## 1. 分层、工具复用与模块边界
- **能用开源工具就用开源工具，严禁重复造轮子**：通用基础能力（字符串/集合/日期/编解码/加解密/文件/IO/JSON/重试/校验等）优先复用 Spring 生态、MyBatis-Plus、Jackson 3、Hutool Core、Spring AI 等成熟开源库及 `cudx-common` 公共能力，严禁在业务代码中手写底层通用轮子；确需引入新三方库时，优先选用社区活跃、轻量且与现有依赖不重叠的方案。
- 根包统一为 `com.cudx.cloud.<module>`，标准目录：`controller/`、`controller/internal/`、`service/`、`service/impl/`、`mapper/`、`entity/`、`dto/`、`enums/`、`constant/`、`client/`、`config/`，**禁止使用 `api` 替代 `controller`**；仅供微服务内网调用的 `*InternalController` 统一放在 `controller/internal/` 子包下。
- 持久层微服务统一引入 `cudx-mybatis-spring-boot-starter`，**严禁重复编写 `MybatisPlusConfig.java`**；`cudx-gateway`（WebFlux）严禁引入 `cudx-mybatis-spring-boot-starter`。
- 单向依赖：`cudx-biz` → `cudx-ai-api` / `cudx-platform-api`；`cudx-ai` → `cudx-platform-api`；`cudx-platform` 严禁反向依赖上层 API。

## 2. 数据库与 MyBatis-Plus
- **严禁物理外键**（禁止 `FOREIGN KEY` / `REFERENCES`），级联与一致性在 Service 层事务内维护。
- **主键与 Schema**：微服务独占 Schema；主键统一使用时间有序 `UUIDv7`（`UuidV7Util.nextId()` + PostgreSQL 18 `DEFAULT uuidv7()`，禁止 `UUID.randomUUID()`），MyBatis-Plus 统一 `@TableId(type = IdType.INPUT)`。
- **单文件初始化**：全部 Schema、表、索引、菜单及种子数据同步维护到 `deploy/postgres/init.sql`（幂等），禁止用 `JdbcTemplate` 替代业务 CRUD。
- **表注释、列注释与 Entity 属性注释**：创建新表或新增列时，**必须**同步编写完整的中文表注释与列注释（PostgreSQL `COMMENT ON TABLE` / `COMMENT ON COLUMN`），清晰说明业务语义及枚举/状态取值，严禁出现无注释的裸表或裸列；对应 `Entity` 类及其全部属性须同步编写中文 `/** ... */` 注释并与库表注释语义一致。
- **查询约束**：禁止 `SELECT *`；禁止 `.last("LIMIT " + n)` 字符串拼接，限量/分页一律使用 `selectPage(new Page<>(1, n, false), wrapper)`；树形表必须维护 `parent_ids`；高频名称翻译走 Redis 批量缓存，避免 N+1。
- **JSONB 与三范式（3NF）建模边界**：固定高频聚合/过滤数值列（如 Token 统计）与需要反向引用查询的多对多实体关联（如 `agent_app_version_asset`）**必须**使用标准关系列或中间关联表，严禁塞入 `JSONB`；`JSONB` 仅限动态异构配置/DSL 与整存整取的只读快照/执行载荷；`@Select` 返回 `Map` 含 `JSONB` 列时必须显式 `col::text`，严禁透出 `PGobject`。
- **局部更新防并发覆盖**：状态流转、异步回调、调度/执行回写、人工终止等可能多方并发更新同一行不同字段组的场景，**严禁** `selectById` + `updateById(entity)` 全实体回写（防并发失写 Lost Update）；必须使用单参重载 `mapper.update(new LambdaUpdateWrapper<T>().eq(...).set(...))`（禁止冗余写成 `mapper.update(null, wrapper)`）仅更新当前职责所属列，必要时在 `WHERE` 中加前置状态做 CAS 保护。`updateById` 仅限单写源表单全量编辑。
- **通用审计列统一命名与自动填充**：记录创建/更新审计列统一命名 `created_at`、`updated_at`、`created_by`、`updated_by`（存 `userId`），严禁为通用创建人另起 `granted_by` 等别名（仅当业务角色与记录创建人语义不同，如 `starter_id`/`approved_by`/`sender_id`/`uploader_id`/`published_by` 时设独立业务列）；Entity 对应属性统一标注 `@TableField(fill = FieldFill.INSERT)` 或 `FieldFill.INSERT_UPDATE`，由 `cudx-mybatis-spring-boot-starter` 的 `CudxAuditMetaObjectHandler` 自动填充（无实体的 `LambdaUpdateWrapper` 更新不触发 `MetaObjectHandler`，须显式 `.set(Entity::getUpdatedAt, OffsetDateTime.now())`）。

## 3. 阿里 P3C 与 Java 21 强制项
- **方法参数 ≤ 4 个**：Controller / Service / Helper 参数超过 4 个时，GET/表单封装为 `@Data` DTO + `@ModelAttribute`，内部写入/查询封装为 Java `record`（`*Command` / `*Query` / `*Context`）。
- **事务声明**：所有 `@Transactional` 必须显式写 `@Transactional(rollbackFor = Exception.class)`，禁止裸写 `@Transactional`。
- **POJO 布尔字段**：Entity / POJO 布尔属性**严禁 `is` 前缀**；数据库列为 `is_xxx` 时字段命名 `xxx` 并加 `@TableField("is_xxx")`。
- **导入规范**：**严禁通配符导入**（`import xxx.*;`），必须逐类显式导入。
- **异常与日志**：
  - 禁止 `System.out` / `System.err` / `e.printStackTrace()`；
  - 禁止 `catch (Throwable)`；
  - **严禁空 `catch` 块及无日志静默吞异常**：未重抛的 `catch` 必须按场景记录 SLF4J 日志（业务/解析/远程调用回退用 `log.warn`，预期降级如断连/反射探测用 `log.debug`），日志使用 `{}` 占位符、**统一使用简体中文描述**（保留参数键名与通用技术术语），异常对象放末位参数。
- **并发、上下文传播、长连接与轮询**：禁止 `Executors.newFixedThreadPool` / `newCachedThreadPool`；虚拟线程执行器须命名并通过 `AutoCloseable` / `@PreDestroy` 优雅关闭；`ThreadLocal` 必须在 `afterCompletion` / `finally` 中 `remove()`；跨线程 / 虚拟线程 / `CompletableFuture` / 反应式工具回调统一基于 `cudx-common` 的 Micrometer Context Propagation 机制，使用 `UserContextHolder.wrapExecutor` / `wrap` / `wrapSupplier` / `wrapCallable` / `runWith` 透传用户上下文（`@Async` 与 Reactor 由 `UserContextPropagationAutoConfiguration` 自动传播，禁止引入额外 TTL 依赖或裸线程丢失上下文）；`SseEmitter` 须注册 `onCompletion` / `onTimeout` / `onError` 三重清理回调并设连接上限；后台轮询禁止高频无意义空查库。
- **枚举、常量类与魔法值**：
  - 状态、类型、模式、动作等固定字符串值（含跨服务契约 DTO/Command/VO 与模块内业务字段）必须定义为强类型枚举，**严禁散落裸 `String` 魔法值**（跨服务放 `cudx-*-api` 的 `enums` 包，全局放 `cudx-common` 的 `enums` 包，模块私有放 `enums` 包）；
  - `0` / `1` / `2` 等具业务含义的数字编码、开关标记、默认阈值等必须集中收敛至 `constant/` 包下的常量类（`public final class *Constants` + 私有构造；若为完整状态/类型集合亦可封装为带 `code` 的枚举），**严禁以裸数字散落在代码各处**。
- **对象拷贝**：拷贝 Java `record` 时统一用 `CudxBeanUtil.copyProperties`（禁止直接调用 Hutool `BeanUtil.copyProperties` 拷贝 `record`）；类型不一致字段在 `CopyOptions` 中忽略并单独赋值。
- **中文 Javadoc 与关键逻辑注释**：所有 `Entity` 类及其全部属性、接口、`record`、实现类方法、Controller 接口及**全部 `private` 方法**均须具备简洁准确的中文 `/** ... */` 注释（**有参数的方法须逐一写明 `@param`，非 `void` 返回值的方法须写明 `@return`**）；状态流转、并发锁、异常降级、权限校验等关键逻辑须补充行内中文注释。

## 4. 契约、跨服务调用、安全与审计
- **统一响应、统一 API 前缀 & Jackson 3**：普通接口返回 `R<T>`（Java Record，取值用 `data()` / `code()` / `messageCode()` / `message()`；成功时 `messageCode` 为 `null` 不序列化，失败时稳定输出语义化 `messageCode` 与本地化 `message`），分页返回 `PageResult<T>`；Servlet 微服务 `@RestController` 由 `cudx-common` 自动挂载 `/api/v1` 前缀（`cudx.web.api.*`），**严禁在业务 Controller 中重复硬编码 `/api/v1`**（协议根路径或自定义前缀用 `@IgnoreApiPrefix`，`v2` 显式写 `/api/v2/...` 自动豁免）；使用 Jackson 3（`tools.jackson.*`），请求体 `record` 中可选布尔/数值字段必须用包装类型（`Boolean`、`Integer`）。
- **错误码与国际化消息（分层自治 + `messageCode` + 静态门禁）**：
  - 业务错误统一通过实现 `ErrorCode` 的模块枚举（`enums/*ErrorCode`）定义并调用 `BusinessException.of(ErrorCode, Object... args)` 抛出，DTO 校验注解使用 `{<module>.<domain>.<reason>}` 键；**严禁**在业务微服务主源码中调用 `new BusinessException(...)` 或 `BusinessException.badRequest/conflict/notFound/forbidden/unauthorized(...)` 传硬编码文案（否则 `messageKey=null` 会直接绕过 `MessageSource` 导致国际化失效，已由 `scripts/check-backend-guardrails.sh` 在 pre-commit 与 CI 强制拦截）；
  - `messageCode` 采用全小写点分格式 `<module>.<domain>.<reason>`（既是响应体 `R.messageCode`，也是 i18n 资源键）；禁止使用无语义编号（如 `Err.0003`）；
  - 资源文件分层自治：公共/框架/网关词条放 `cudx-common/src/main/resources/i18n/cudx-common-messages_{zh_CN,en_US}.properties`（`common.*`），各微服务业务词条放各自 `src/main/resources/i18n/messages_{zh_CN,en_US}.properties`（`<module>.*`），**严禁**把业务词条堆入 `cudx-common`；跨服务 `@HttpExchange` 自动透传 `Accept-Language`，下游透传远端已翻译提示时须配 `{0}` 占位码 + 兜底码通过 `BusinessException.of(...)` 抛出；每个 `*ErrorCode` 枚举须配套 `*ErrorI18nTest` 单测校验中英文译文完整非空；
  - **可读性注释**：调用 `BusinessException.of(...)` / `*Key(...)` 或在校验注解中使用 `{<module>.<domain>.<reason>}` 等国际化消息键时，必须在调用行上方添加一行 `// <中文文案>` 注释，方便开发人员直接阅读含义。
- **内部跨服务调用与能力发现**：抽离至域内 `cudx-*-api`（`com.cudx.cloud.api.<service>.client` + `@HttpExchange`），由 `cudx-common` 自动扫描注入，禁止手写内部服务的 `RestClient` 样板代码（调用外部动态地址服务除外）；调度/编排服务严禁向全量微服务盲目发探测请求，必须通过 `EnvironmentPostProcessor` 注入服务元数据并在调用前过滤。
- **多租户、数据权限与缓存**：业务读写必须强制绑定 `UserContextHolder.get().tenantId()` 与 `DataScopeType` 过滤，严禁信任前端传入的身份参数；配置写入口（新建/修改角色或权限范围）必须做严格输入校验（如 `DataScopeType.parseStrict`）与操作者授权上限校验（覆盖 `ALL`/`ORG_AND_CHILD`/`CUSTOM` 及共享角色多组织持有人），严禁把读路径宽松降级复用到写路径，也严禁在自定义组织全部失效时反向降级扩大权限（如把空 `CUSTOM` 降级为 `SELF`）；Redis Key 统一 `cudx:<module>:<domain>:<tenantId>:<id>` 且设置合理 TTL，禁止生产使用 `KEYS *`。
- **鉴权、安全与审计**：受控接口标注 `@RequirePermission`；内部回调路径须配置到网关 `blocked-internal-paths`；有状态表单登录必须保留 CSRF 防护（禁止全局 `csrf().disable()`）；正则防 ReDoS 且 Unicode 场景加 `Pattern.UNICODE_CASE`；动态表名/列名须白名单校验；关键数据变更接入 `AuditReporter.recordDataChange`（或 `@DataChangeAudit`）；Controller 标注 `@Tag`、`@Operation`。
- **日志配置**：每个微服务独立维护 `logback-spring.xml`（禁止 `scan="true"`），`%tid` 使用 `CudxTraceIdConverter`。

## 5. 测试质量、配置绑定与安全对抗验证
- **禁止“自证式”宽松 Mock**：涉及权限过滤、数据范围校验、状态机流转、并发控制的单元测试，严禁仅靠 `any(LambdaQueryWrapper.class)` + 顺序 `thenReturn(...)` 凑绿灯；Mock 必须按实际入参断言或分派，并在异常分支显式验证 `messageCode` 及关键写操作 `never()` 未被触发。
- **高风险逻辑必须补充对抗性反例**：围绕核心安全不变量构造负面/边界用例，重点覆盖：同用户多组织多角色（校验筛选条件与返回明细使用同一组织边界）、跨租户/越权提权（新建与更新等价入口、共享角色多组织持有人）、非法/空白配置输入、`CUSTOM` 组织全部停用等空集合边界、并发回退与重跑状态隔离。
- **真实配置绑定测试**：凡涉及 `application.yml` 默认值、环境变量占位符（注意 `${ENV:}` 与 `${ENV:true}` 对包装类型 `Boolean == null` 回退逻辑的差异）与 `@ConfigurationProperties` 回退链的开关，必须加载真实 `classpath:application.yml` 做 Spring 属性绑定测试，禁止仅靠 `new Properties()` 替代。
- **真实 PostgreSQL 集成测试与 `@SpringBootTest` 代理约束**：
  - **测试分层**：纯业务逻辑/状态机/参数校验单元测试禁用 `@SpringBootTest`（JUnit 5 + Mockito 毫秒级执行）；凡涉及 MyBatis-Plus 租户/数据权限拦截器、多表组合查询、行锁/并发竞争、`JSONB` 读写、`@Transactional` 事务回滚或 Spring Bean 装配的集成测试，**必须**使用 `@SpringBootTest` + 真实 PostgreSQL（支持 `-Dcudx.pg.test.url` 或 Testcontainers，独立 Schema/测试租户自清理，零污染开发库）；
  - **禁止手工 `new` 绕过 Spring 事务代理**：`@SpringBootTest` 集成测试中被测核心 Service/Controller 须由 Spring 容器托管（配合 `@TestConfiguration` + `@Autowired` 注入，并在 `@BeforeEach` 断言 `AopUtils.isAopProxy(...)`），跨服务客户端统一通过 `@MockitoBean` 注入与切换故障桩，严禁在主链路中大量手工 `new ServiceImpl(...)` 导致 `@Transactional` 切面与装配缺陷失真；
  - **零外部 DNS 依赖**：集成测试中经过 `UrlSafetyValidator` 等校验的测试地址一律使用回环地址（如 `http://127.0.0.1:<port>`），严禁使用不可解析的虚构域名（如 `*.local`、`*.example.com`）导致 CI 公网 DNS 解析失败。

## 6. 高危链路架构不变量（防返工红线）
- **单源真相（禁双轨实现）**：评测、预览、调试、重试、任务复制（如转办/加签）必须复用生产主路径的请求构建、权限校验与输出契约逻辑，严禁另写平行简化实现；PG 集成测试的表结构优先复用 `deploy/postgres/init.sql`，严禁手写易漂移的精简建表 DDL。
- **信任边界与 Fail-Closed**：安全鉴权、发布门禁、执行前复核与受控写校验在组件缺失或远程依赖异常时一律**默认拒绝（Fail-Closed）**，严禁降级放行；受控动作来源（如实际解析 Agent 身份）、生效版本快照、外部查询端点与托管评测套件只信服务端权威数据，严禁从请求体、模型输出或外部参数读取/覆盖；局部编辑请求缺省受控保护开关时不得将其覆写为 `false`。
- **全局锁顺序与全入口枚举**：修复并发或状态机缺陷时，严禁只修单个报错路径，必须一次性枚举涉及同一聚合根/锁集合的**全部写入口**（正常推进、失败分支、超时、取消/终止、异步补偿、人工裁决）并统一按固定表序与主键升序加锁；跨系统写调用前必须先提交本地执行意图事务，严禁事务未提交即发外部写请求。
- **垂直端到端切片交付**：跨阶段、异步或受控链路禁止仅靠孤立组件单测收工，交付前必须至少有 1 条从真实业务入口流转到最终态（含失败/竞态反例）的端到端验收测试。

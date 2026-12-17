---
trigger: glob
globs: "**/*.java, **/pom.xml, deploy/postgres/**"
description: CUDX Agent 后端开发规范（Java 21 / Spring Boot 4 / MyBatis-Plus / P3C / PostgreSQL 18）
---

# 后端开发强制规范（Java 21 + 阿里 P3C）

完整规范见 `docs/DEVELOPMENT_STANDARDS.md` 第二章。编辑任何 `.java`、`pom.xml` 或数据库脚本时必须严格执行以下规则：

## 1. 分层与模块边界
- 根包统一为 `com.cudx.cloud.<module>`，标准目录：`controller/`、`controller/internal/`、`service/`、`service/impl/`、`mapper/`、`entity/`、`dto/`、`client/`、`config/`，**禁止使用 `api` 替代 `controller`**；仅供微服务内网调用的 `*InternalController` 统一放在 `controller/internal/` 子包下。
- 持久层微服务统一引入 `cudx-common-mybatis`，**严禁重复编写 `MybatisPlusConfig.java`**；`cudx-gateway`（WebFlux）严禁引入 `cudx-common-mybatis`。
- 单向依赖：`cudx-biz` → `cudx-ai-api` / `cudx-platform-api`；`cudx-ai` → `cudx-platform-api`；`cudx-platform` 严禁反向依赖上层 API。

## 2. 数据库与 MyBatis-Plus
- **严禁物理外键**（禁止 `FOREIGN KEY` / `REFERENCES`），级联与一致性在 Service 层事务内维护。
- **主键与 Schema**：微服务独占 Schema；主键统一使用时间有序 `UUIDv7`（`UuidV7Util.nextId()` + PostgreSQL 18 `DEFAULT uuidv7()`，禁止 `UUID.randomUUID()`），MyBatis-Plus 统一 `@TableId(type = IdType.INPUT)`。
- **单文件初始化**：全部 Schema、表、索引、菜单及种子数据同步维护到 `deploy/postgres/init.sql`（幂等），禁止用 `JdbcTemplate` 替代业务 CRUD。
- **查询约束**：禁止 `SELECT *`；禁止 `.last("LIMIT " + n)` 字符串拼接，限量/分页一律使用 `selectPage(new Page<>(1, n, false), wrapper)`；树形表必须维护 `parent_ids`；高频名称翻译走 Redis 批量缓存，避免 N+1。

## 3. 阿里 P3C 与 Java 21 强制项
- **方法参数 ≤ 4 个**：Controller / Service / Helper 参数超过 4 个时，GET/表单封装为 `@Data` DTO + `@ModelAttribute`，内部写入/查询封装为 Java `record`（`*Command` / `*Query` / `*Context`）。
- **事务声明**：所有 `@Transactional` 必须显式写 `@Transactional(rollbackFor = Exception.class)`，禁止裸写 `@Transactional`。
- **POJO 布尔字段**：Entity / POJO 布尔属性**严禁 `is` 前缀**；数据库列为 `is_xxx` 时字段命名 `xxx` 并加 `@TableField("is_xxx")`。
- **导入规范**：**严禁通配符导入**（`import xxx.*;`），必须逐类显式导入。
- **异常与日志**：
  - 禁止 `System.out` / `System.err` / `e.printStackTrace()`；
  - 禁止 `catch (Throwable)`；
  - **严禁空 `catch` 块及无日志静默吞异常**：未重抛的 `catch` 必须按场景记录 SLF4J 日志（业务/解析/远程调用回退用 `log.warn`，预期降级如断连/反射探测用 `log.debug`），日志使用 `{}` 占位符，异常对象放末位参数。
- **并发与资源**：禁止 `Executors.newFixedThreadPool` / `newCachedThreadPool`；虚拟线程执行器须命名并通过 `AutoCloseable` / `@PreDestroy` 优雅关闭；`ThreadLocal` 必须在 `afterCompletion` / `finally` 中 `remove()`。
- **对象拷贝**：拷贝 Java `record` 时统一用 `CudxBeanUtil.copyProperties`（禁止直接调用 Hutool `BeanUtil.copyProperties` 拷贝 `record`）；类型不一致字段在 `CopyOptions` 中忽略并单独赋值。
- **中文 Javadoc**：所有接口、`record`、实现类方法、Controller 接口及核心私有方法均须具备简洁准确的中文 `/** ... */` 注释。

## 4. 契约、跨服务调用、安全与审计
- **统一响应 & Jackson 3**：普通接口返回 `R<T>`（Java Record，取值用 `data()` / `code()` / `message()`），分页返回 `PageResult<T>`；使用 Jackson 3（`tools.jackson.*`），请求体 `record` 中可选布尔/数值字段必须用包装类型（`Boolean`、`Integer`）。
- **内部跨服务调用**：抽离至域内 `cudx-*-api`（`com.cudx.cloud.api.<service>.client` + `@HttpExchange`），由 `cudx-common` 自动扫描注入，禁止手写内部服务的 `RestClient` 样板代码（调用外部动态地址服务除外）。
- **鉴权与审计**：受控接口标注 `@RequirePermission`；内部回调路径须配置到网关 `blocked-internal-paths`；关键数据变更接入 `AuditReporter.recordDataChange`（或 `@DataChangeAudit`）；Controller 标注 `@Tag`、`@Operation`。
- **日志配置**：每个微服务独立维护 `logback-spring.xml`（禁止 `scan="true"`），`%tid` 使用 `CudxTraceIdConverter`。

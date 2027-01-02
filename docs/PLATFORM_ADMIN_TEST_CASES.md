# AI 平台管理服务回归清单

范围为 `cudx-ai/cudx-platform-admin`。按 JUnit 执行用例计数，参数化测试每组参数计一次，同次调用中的多个断言只计一次。

| 编号 | 测试类（省略 Test 后缀） | 用例数 | 核心判定 |
| --- | --- | ---: | --- |
| PA-01 | AgentAppServiceImpl | 5 | 应用生命周期、授权查询、运行配置合并与权限 |
| PA-02 | AgentAppTenantIsolation | 8 | 跨租户写入无副作用，禁用应用、私有范围、角色白名单、组织范围、草稿调试与缺少身份时拒绝访问 |
| PA-03 | ModelAdminServiceImpl | 19 | 供应商与模型维护、探活、批量导入、三类协议的远端发现、同步去重与能力标记、无效导入项过滤、异常返回和运行配置 |
| PA-04 | PromptServiceImpl | 10 | 模板与版本维护、发布、按编码和版本渲染、空值占位符、特殊字符、参数错误和失效元数据 |
| PA-05 | TokenQuotaServiceImpl、TokenQuotaServiceExtended | 9 | 策略优先级和角色合并、额度查询、工作流费用归属、默认记账值与分页过滤 |
| PA-06 | PlatformAdminErrorI18n | 1 | 错误码均有中英文翻译 |
| PA-07 | PlatformAdminPostgresIntegration | 13 | 禁用应用与租户隔离、草稿及错关联版本拒绝、绑定资产归属和排序、禁用供应商过滤与模型回退、用量累加与隔离、编辑元数据保留发布指针、运行参数边界与回退 |
| PA-08 | PromptPostgresIntegration | 5 | 两次保存分别生成 v2 和 v3，编辑不覆盖发布，删除后拒绝写入，拒绝同租户错模板及跨租户错关联 |
| PA-09 | ReleaseBundleGateG3PostgresIntegration | 2 | 模型漂移使评估失效、快照回滚与追踪、工作流输出必填字段和发布门禁 |
| PA-10 | DatabaseMigrationPostgresIntegration | 1 | 全量初始化、旧库幂等升级和失败回滚，单独依赖 Docker |
| PA-11 | TokenQuotaController | 5 | 缺少会话或租户时拒绝请求，核对组织、角色、分页默认值及过滤条件 |
| PA-12 | RuntimeSnapshotEvalCaseExecutor | 17 | 本地 HTTP 核对两种协议的参数与内容，验证快照缺失、空响应、运行时失败、无断言时不发起请求、节点变量与冻结版本透传、JSON 必填字段 |
| PA-13 | ReleaseBundleInternalController | 5 | 动作和工具编码精确匹配、配置异常拒绝、冻结版本与追踪信息透传 |
| PA-14 | ReleaseBundleEvaluationCases | 18 | 冻结版本缺失、应用绑定不匹配、工作流契约加载失败、节点归属、专属用例分配与托管断言、空契约目标校验、节点与用例编号有效性 |

门禁规则升级到 v8 后，使用旧规则通过评测的候选包需要重新评测，才能用于激活或回退。PA-09 校验两条路径均返回规则版本过期错误。

## 复跑

在仓库根目录执行。PA-07 至 PA-09 可使用专用空白 PostgreSQL 18 测试库，设置环境变量后运行以下 PowerShell 命令。测试会从 `deploy/postgres/init.sql` 提取所需表和唯一索引，禁止指向业务库。PA-08 通过两个独立连接等待真实锁阻塞。

```powershell
$module = 'cudx-ai/cudx-platform-admin'
$tests = (Get-ChildItem "$module/src/test" -Recurse -Filter '*Test.java').BaseName -join ','
mvn -B test -pl $module -am "-Dtest=$tests" "-Dsurefire.failIfNoSpecifiedTests=false" `
  "-Dcudx.pg.test.url=$env:TEST_PG_URL" "-Dcudx.pg.test.username=$env:TEST_PG_USER" `
  "-Dcudx.pg.test.password=$env:TEST_PG_PASSWORD"
```

`TEST_PG_URL` 使用 JDBC 地址。省略外部数据库配置时需具备 Docker 环境才能运行实库用例。PA-10 使用独立容器执行完整迁移，不能用局部建表结果替代。核对 Surefire 的跳过数，只有 118 项全部执行并通过才算清单全通过。

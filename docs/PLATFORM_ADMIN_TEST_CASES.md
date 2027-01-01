# AI 平台管理服务回归清单

范围为 `cudx-ai/cudx-platform-admin`。按 JUnit 测试方法计数，单个方法中的多个断言只计一次。

| 编号 | 测试类（省略 Test 后缀） | 用例数 | 核心判定 |
| --- | --- | ---: | --- |
| PA-01 | AgentAppServiceImpl | 3 | 应用生命周期、授权查询、运行配置合并与权限 |
| PA-02 | AgentAppTenantIsolation | 8 | 跨租户写入无副作用，禁用应用、私有范围、角色白名单、组织范围、草稿调试与缺少身份时拒绝访问 |
| PA-03 | ModelAdminServiceImpl | 3 | 供应商与模型维护、探活、批量导入、远端发现和运行配置 |
| PA-04 | PromptServiceImpl | 4 | 模板与版本维护、发布、按编码和版本渲染、空值占位符及特殊字符 |
| PA-05 | TokenQuotaServiceImpl、TokenQuotaServiceExtended | 5 | 策略优先级和角色合并、额度查询、工作流费用归属与账本 |
| PA-06 | PlatformAdminErrorI18n | 1 | 错误码均有中英文翻译 |
| PA-07 | PlatformAdminPostgresIntegration | 3 | 禁用应用与租户隔离、禁用供应商过滤与模型回退、用量累加与隔离 |
| PA-08 | PromptPostgresIntegration | 5 | 两次保存分别生成 v2 和 v3，编辑不覆盖发布，删除后拒绝写入，拒绝同租户错模板及跨租户错关联 |
| PA-09 | ReleaseBundleGateG3PostgresIntegration | 2 | 模型漂移使评估失效、快照回滚与追踪、工作流输出必填字段和发布门禁 |
| PA-10 | DatabaseMigrationPostgresIntegration | 1 | 全量初始化、旧库幂等升级和失败回滚，单独依赖 Docker |

## 复跑

在仓库根目录执行。PA-07 至 PA-09 可使用专用空白 PostgreSQL 18 测试库，设置环境变量后运行以下 PowerShell 命令。测试会从 `deploy/postgres/init.sql` 提取所需表和唯一索引，禁止指向业务库。PA-08 通过两个独立连接等待真实锁阻塞。

```powershell
$module = 'cudx-ai/cudx-platform-admin'
$tests = (Get-ChildItem "$module/src/test" -Recurse -Filter '*Test.java').BaseName -join ','
mvn -B test -pl $module -am "-Dtest=$tests" "-Dsurefire.failIfNoSpecifiedTests=false" `
  "-Dcudx.pg.test.url=$env:TEST_PG_URL" "-Dcudx.pg.test.username=$env:TEST_PG_USER" `
  "-Dcudx.pg.test.password=$env:TEST_PG_PASSWORD"
```

`TEST_PG_URL` 使用 JDBC 地址。省略外部数据库配置时需具备 Docker 环境才能运行实库用例。PA-10 使用独立容器执行完整迁移，不能用局部建表结果替代。核对 Surefire 的跳过数，只有 35 项全部执行并通过才算清单全通过。

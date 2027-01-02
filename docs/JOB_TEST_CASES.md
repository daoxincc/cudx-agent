# 定时任务服务回归清单

模块为 `cudx-platform/cudx-job-service`。按 JUnit 实际执行次数统计，11 个测试类共 104 项，包含 23 项 PostgreSQL 集成测试。

| 编号 | 测试类 | 数量 | 核对重点 |
| --- | --- | ---: | --- |
| JOB-01 | JobInternalTokenTest | 6 | 内部凭证、执行器关闭时的远程回调 |
| JOB-02 | JobErrorI18nTest | 2 | 错误码和国际化资源 |
| JOB-03 | JobLogCleanHandlerTest | 3 | 日志保留参数解析、错误类型和默认值 |
| JOB-04 | JobSchedulerPostgresIntegrationTest | 23 | 行锁竞争、抢占、事务回滚、跨进程接管、租户隔离、极长保留期、回调和重试 |
| JOB-05 | JobAlarmServiceTest | 7 | 通知去重、执行快照、发送失败、拒绝租户或任务不匹配的日志 |
| JOB-06 | JobDispatcherTest | 17 | 分片、故障转移、HTTP 超时与响应处理、终止竞争 |
| JOB-07 | JobSchedulerAndDispatcherTest | 3 | 版本变更、分片日志复用、连接与读取异常 |
| JOB-08 | JobSchedulerEngineTest | 8 | 预读、错过触发、超时、线程池与重复启动 |
| JOB-09 | ScheduleTimeCalculatorTest | 8 | Cron、固定间隔、一次性任务、偏移和时间上限 |
| JOB-10 | JobInfoServiceImplTest | 16 | 参数校验、任务增删改、启停和权限 |
| JOB-11 | JobLogServiceImplTest | 11 | 日志可见性、重试、告警、回调竞争和终止 |

## 执行与验收

准备独立空白 PostgreSQL 18 数据库，将连接信息填入下列环境变量。多进程测试会启动三个子进程，共享该数据库，并强制结束其中一个测试进程。请勿连接业务库。使用本机回环地址，允许临时 HTTP 端口。

```powershell
$module = 'cudx-platform/cudx-job-service'
$tests = (Get-ChildItem "$module/src/test" -Recurse -Filter '*Test.java').BaseName -join ','
mvn -B test -pl $module -am "-Dtest=$tests" "-Dsurefire.failIfNoSpecifiedTests=false" `
    "-Dcudx.pg.test.url=$env:JOB_TEST_JDBC_URL" "-Dcudx.pg.test.username=$env:JOB_TEST_USER" `
    "-Dcudx.pg.test.password=$env:JOB_TEST_PASSWORD" "-Dcudx.pg.cluster=true" "-Djacoco.append=false"
```

按本次生成的 Surefire XML 核对各类数量，失败、错误和跳过均应为零。未指定 `cudx.pg.cluster=true` 会跳过多进程用例。

- 首个进程写入 20 条计划后，在派发前退出。剩余两个进程竞争接管，并处理另外 80 条任务。两个进程均须实际参与，最终成功日志和不同 HTTP 路径各 100 条，每个路径恰好命中一次，计划表无残留。
- 误关联的失败回调仍应保存终态，但不能读取其他租户的配置发起重试或告警。集成测试核对事务提交后的服务调用，通知发送使用模拟依赖。
- 同机进程竞争未覆盖跨主机网络分区、业务接收方已执行但回执丢失等情形。上述结果仅适用于测试中的崩溃时点。

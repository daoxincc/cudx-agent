# 调度节点并发与故障接管测试

在仓库根目录使用 JDK 21 和 Maven 执行以下命令。默认通过 Docker 启动独立 PostgreSQL 18 测试容器。

```powershell
mvn -B test -pl cudx-platform/cudx-job-service -am `
  "-Dcudx.pg.cluster=true" `
  "-Dtest=JobSchedulerPostgresIntegrationTest#clusterRecoversPlansAndDispatchesOnce" `
  "-Dsurefire.failIfNoSpecifiedTests=false"
```

无 Docker 时，可追加 `-Dcudx.pg.test.url`、`-Dcudx.pg.test.username` 和 `-Dcudx.pg.test.password` 指向一次性空测试库。**禁止连接共享或生产数据库**。集成测试会初始化表、清理测试数据，调度节点会扫描所有租户。检查测试结果中至少有一项实际执行。缺少 Docker 和外部测试库时，用例会跳过。

三个子进程各自启动应用上下文、连接池和调度引擎，使用同一数据库。A 提交 20 条未到期计划后被强制终止。测试再创建 80 个同一时刻到期的任务，同时唤醒 B、C。两个节点必须都完成派发，100 个独立 HTTP 路径各收到一次请求，数据库有 100 条成功日志且无剩余计划。

日志中搜索“多进程调度验证”可查看两个节点各自的派发量。失败时保留 JUnit 临时目录中的节点日志。排查后可清理该目录。

本用例覆盖计划提交后、认领前的进程崩溃。远端已执行但派发端尚未写入回执时的崩溃、跨主机网络分区和数据库主从切换不在本用例范围内。

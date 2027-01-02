# 知识检索服务回归清单

范围为 `cudx-ai/cudx-retrieval-service`，共 16 个测试类、89 项用例。按 JUnit 实际执行次数计数。

| 编号 | 范围 | 用例数 | 主要验证点 |
| --- | --- | ---: | --- |
| RET-01 | 控制器和国际化 | 4 | 请求转发、错误消息翻译 |
| RET-02 | 知识库与文档服务 | 16 | 可见性、数据范围、同步与异步摄取、整库删除提交后解绑、单份删除回滚保留关联、维度回填失败不改变已就绪文档 |
| RET-03 | PostgreSQL 集成 | 4 | 配置字段往返、误关联文档的列表与统计、父块隔离、按文档和知识库删除时保留其他租户切片、拒绝旧模型或旧维度快照回填 |
| RET-04 | 解析与切分 | 20 | PDF 表格、视觉解析、结构化文档和分块 |
| RET-05 | 向量化与重排客户端 | 7 | 模型请求及响应处理、异常数值、越界序号和跨批次维度漂移 |
| RET-06 | 检索流水线与回归 | 12 | 多模型合并、关键词降级、上下文透传、低分噪声过滤 |
| RET-07 | 融合及后处理 | 9 | 融合排序、文档多样性 |
| RET-08 | 查询路由与分词 | 7 | 查询分类和多语言文本 |
| RET-09 | 评测服务与分析 | 10 | 数据集、运行取消、结果对比与导出 |

## 复跑

在仓库根目录执行。默认需提供 Docker 以运行数据库测试。也可用 Maven 参数 `cudx.pg.test.url`、`cudx.pg.test.username`、`cudx.pg.test.password` 指向专用空白 PostgreSQL 18 测试库。测试会建表并清理测试租户数据。

```powershell
$module = 'cudx-ai/cudx-retrieval-service'
$tests = (Get-ChildItem "$module/src/test" -Recurse -Filter '*Test.java').BaseName -join ','
mvn -B test -pl $module -am "-Dtest=$tests" "-Dsurefire.failIfNoSpecifiedTests=false" "-Djacoco.append=false"
```

核对 89 项通过且无跳过，特别检查 RET-03 的 4 项均执行。

## 验证边界

- RET-02 使用模拟文件客户端和事务同步回调，未运行真实文件服务。提交后解绑失败会记录日志，尚无自动补偿。
- RET-03 使用精简测试表。切片详情仅验证向量列是否为空，在事务中为缺少该列的测试表临时添加数组列。真实向量距离、索引和检索性能仍需独立验证。
- RET-03 在同一数据库顺序提交两次基于相同旧快照的更新，复现迟到写入。RET-05 使用本地 HTTP 服务模拟模型返回。

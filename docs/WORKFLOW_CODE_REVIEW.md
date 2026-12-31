# Workflow 逻辑与代码审查

审查基线为 `37ac219e`，初始工作区干净。范围覆盖平台工作流的发起、表单、人工审批、实例详情、超时调度及对应 Vue 页面。本文记录静态代码追踪结果。下列场景是建议补充的回归用例，未逐项在运行环境复现。未修改业务代码。

## 分诊结果

| 优先级 | 编号 | 影响 |
| --- | --- | --- |
| P1 | WF-01 | 详情与办理响应保留本应隐藏的表单值 |
| P1 | WF-02 | 切换待办后，界面显示的实例与实际审批对象可能不同 |
| P1 | WF-03 | 必填字段为空时，超时自动通过失败，人工也无法办理 |
| P2 | WF-04 | 详情加载失败后仍可提交审批 |
| P2 | WF-05 | 超时扫描在整页边界反复处理同一批待办 |
| P2 | WF-06 | 发起重试只修改标题时沿用旧请求号，引发幂等冲突 |
| P2 | WF-07 | 数字字段可能保存非有限值，范围校验失效 |

P1 建议优先修复，涉及字段可见性、审批正确性或流程阻塞。P2 建议在下一轮迭代修复。另有两项需要确认的风险，未计入缺陷数量。

## 主要缺陷

### WF-01　隐藏字段仍在响应中

[发起逻辑](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L204) 将同一份表单写入 `formData` 和 `variables.start`。[详情组装](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L311) 过滤了 `formData` 和执行记录里的表单变更，随后把仍带有 `variables` 的[实例实体](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/entity/WfInstanceEntity.java#L72)传给 [详情 VO](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/dto/WorkflowInstanceDetailVO.java#L13)。这与 VO 标明的隐藏字段已脱敏不一致。

[办理与退回](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L135) 也直接返回实例。[审批完成](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L329)和[退回完成](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L533)均重新加载完整实体，未走详情脱敏。页面隐藏控件无法消除响应中的副本。

**修复与回归**　对外使用按用途裁剪的 DTO，办理结果只返回实例标识和必要状态。详情按权限生成表单，排除内部变量。以发起可填、审批隐藏的测试字段为例，对详情、同意和退回的最终序列化响应做断言，确认唯一测试值在任何位置都不可见，同时验证内部路由仍能使用该值。

### WF-02　抽屉异步响应乱序，可能误批另一条任务

[抽屉打开逻辑](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L202) 先设置共享的 `activeTask`，再等待详情。响应回来后直接写入详情、权限和表单，未校验当前任务。[同意操作](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L246) 读取此时的 `activeTask.id`。

**触发场景**　同一审批人打开 A，关闭后打开 B。若 B 先返回、A 后返回，最终展示 A，提交目标仍为 B。两条任务表单相同时，还可能将 A 的可编辑值写入 B。监听日志的回调也存在相同的乱序问题。

**修复与回归**　每次打开和关闭使旧请求失效，详情、日志、错误与 loading 都按请求序号更新。提交前核对实例与任务归属，异步校验后再次确认。用两个可控 Promise 模拟逆序返回，断言标题、表单、日志和提交 ID 均属于 B。

### WF-03　超时自动通过与审批必填规则互相阻塞

[设计器](../cudx-agent-web/src/views/workflow/definitions/NodeApprovalConfig.vue#L100) 支持超时自动通过。普通单人审批节点设为 `AUTO_APPROVE`，有一个发起时未填写、到审批时才要求必填的字段。到期后会出现以下路径。

1. [超时任务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/job/WorkflowTaskTimeoutJob.java#L186) 调用[自动审批](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L186)，传入空表单，仍在第 245–254 行启用校验。
2. [表单合并](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L230) 使用原有空值，[必填校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L279) 抛错。调度器第 215–231 行记录失败后仍返回成功，任务保持待办。
3. [人工办理入口](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L649) 对[硬截止策略](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskRejectAndAuditHelper.java#L575) 拒绝逾期操作。原值不变时下次扫描仍失败。

**修复与回归**　发布前校验自动通过与人工必填的组合。对存量实例明确校验失败时的人工接管或退回策略，并让调度结果反映异常。分别覆盖空值、已有合法值、受控动作三种情况，保证不会静默跳过必填规则，也不会无限重试。

### WF-04　详情不可用时审批按钮仍可操作

[待办判断](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L146) 只看列表行状态。[加载失败](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L238) 后详情为空，正文不显示，但[页脚](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L411) 仍按待办状态渲染。[提交函数](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L246) 只要求存在任务，可编辑字段为空时不校验表单。无必填项的待办可能在未看到内容时被批准。

**修复与回归**　统一办理条件，要求加载成功、详情匹配当前任务、任务仍待办且未提交。按钮和处理函数共用条件。模拟请求未完成、请求失败和重试成功，前两种情况下应无办理请求。

### WF-05　整页数据导致同一轮扫描多次回卷

[分页循环](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/job/WorkflowTaskTimeoutJob.java#L154) 每页 100 条，最多 50 页。若恰有 100 条已逾期的 `REMIND` 待办，且下次提醒尚未到达，记录会一直符合查询条件。第 167–171 行遇到空页便清空游标继续，第 220–225 行对满页又继续翻页。

**影响**　从空游标开始，满页与空页交替 25 次，100 条记录被计为 2500 条。每次都要解析超时策略。提醒间隔仍有效，不能由此推断会发送 2500 条通知。

**修复与回归**　记录本轮起始游标。从头扫描遇到空页即结束，从上轮断点续扫时最多回卷一次，并以起始游标为上界。覆盖 99、100、101、200 条及超过 5000 条的跨轮场景，断言单轮同一 ID 至多处理一次。

### WF-06　发起重试时标题与请求号不同步

[发起弹窗](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L46) 仅监听业务单号和表单变化。[提交请求](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L106) 包含标题，成功后才清空请求号。后端[计算请求摘要](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L689) 包含标题，[重试比对](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L617) 也会检查标题。

**触发场景**　服务端已创建实例，但客户端未收到成功响应。用户仅修改标题再次提交，同一请求号对应不同摘要，触发冲突。

**修复与回归**　将请求号与规范化后的提交快照绑定。结果未知时先核对原申请，避免换号后重复发起。测试原样重试、仅增减首尾空格、实际改名三种情况。

### WF-07　数字字段范围校验遗漏非有限值

[数字解析](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L341) 对字符串使用 `Double.parseDouble`，其可接受字符串 `"NaN"`。[范围判断](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L294) 只比较上下界，NaN 与两者比较均为假。[发起过滤](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L171) 又将原始值写回表单，导致数字字段中可能保存无效字符串。

**修复与回归**　解析后统一检查 `Double.isFinite`，并约定数字字段的存储类型。对发起和审批合并分别测试非有限值、溢出、合法上下界与越界值。

## 待确认的风险

- **历史视角的字段可见范围。** [详情接口](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L92) 允许省略任务 ID。[权限计算](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDetailViewSupport.java#L92) 在没有匹配任务时进入[已完成节点权限并集](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDetailViewSupport.java#L364)，包含开始节点。代码注释明确了监控和历史视角的设计，但普通待办参与者也可能进入该分支。需确认普通参与者能否查看本人节点隐藏、其他已完成节点可见的字段。若不能，应按查看者身份限定并集范围，并测试同一用户不同查看入口的一致性。
- **全实体回写。** [审批表单变更](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L255) 与[激活下一任务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskSequenceAndLinkHelper.java#L157) 使用 `updateById`，与[开发规范第 79–80 行](DEVELOPMENT_STANDARDS.md#L79)的局部更新要求不符。主办理路径已获取实例锁，尚未证明发生并发覆盖。建议改为按主键和预期状态定向更新，并验证调度与人工操作交错时无关字段保持不变。

## 验证记录

- 后端执行 `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=Workflow*Test,ApprovalNodeExecutorTest,ParallelNodeExecutorTest" "-Dsurefire.failIfNoSpecifiedTests=false"`。编译成功，136 项中通过 127 项，失败 0 项。因未检测到可用 Docker 环境，两个 PostgreSQL 集成测试类共跳过 9 项。
- 前端使用临时 pnpm 12.31.0 和现有锁文件。执行 `pnpm --dir cudx-agent-web run test:unit workflow`，2 个测试文件共 4 项通过。
- 前端执行 `pnpm --dir cudx-agent-web run build` 成功，有分包大小警告。以上均为已有测试与构建，未运行浏览器端到端测试或新增缺陷复现测试。

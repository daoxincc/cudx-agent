# 企业路线图设计评审

评审基线 `db7bbba4` · [原路线图](ENTERPRISE_ROADMAP.md) · 以下为排期和验收建议，待业务、研发和运维共同确认。

**结论**　保留首条真实业务流程优先的方向。八个模块已经覆盖主要技术能力，现有设计可以支持分阶段研发。进入生产写入试点前还缺四项验收依据，分别涉及单据一致性、异常接管、评测可信度、停写与回退。建议先完成这四项，再按真实需求扩大工具和协作范围。

## 一、先校准研发基线

| 路线图条目 | 仓库现状 | 建议调整 |
| --- | --- | --- |
| [工作流契约迁移](ENTERPRISE_ROADMAP.md#L8) | [工作流 POM](../cudx-platform/cudx-workflow-service/pom.xml#L32) 已直接依赖平台工作流 API，[AI 节点](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/AiAgentNodeExecutor.java#L64) 已使用共享契约 | 将“迁移”改为依赖树和契约兼容性持续验证 |
| [受控写入与回退](ENTERPRISE_ROADMAP.md#L70) | 已有 [G2 受控动作集成测试](../cudx-platform/cudx-workflow-service/src/test/java/com/cudx/cloud/workflow/pg/WorkflowControlledActionG2PostgresIntegrationTest.java#L583) 和 [G3 发布门禁集成测试](../cudx-ai/cudx-platform-admin/src/test/java/com/cudx/cloud/admin/pg/ReleaseBundleGateG3PostgresIntegrationTest.java#L190) | 区分代码已实现、集成测试已通过、目标系统已联调、业务已验收四种状态。测试文件存在只证明有覆盖设计 |
| [评测数据模型](ENTERPRISE_ROADMAP.md#L157) | [初始化脚本](../deploy/postgres/init.sql#L226) 已有发布评测运行表 `platform_admin.eval_run` | 先明确通用实验与发布证据如何关联，保留历史门禁记录的可验证性，避免重复建表 |

## 二、生产写入前必须回答的四个问题

**建议先用一张订单说明产品边界。** 例如仅允许试点组织在发货前申请修改预计交付日期，审批页展示原日期、新日期、理由和受影响订单。金额、收款方、已发货订单和批量操作暂不开放。若等待审批期间已发货，即使已获批也应停止执行并告知申请人。该示例用于验证范围，实际动作需由业务方选定。

### 1. 两次合法申请先后生效，旧回执晚到时谁代表当前状态？

[受控写入方案](ENTERPRISE_ROADMAP.md#L84) 已区分请求与业务对象，也要求处理乱序回调。需要进一步区分同一动作重投和同一单据的不同动作。[执行前校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controlledaction/SystemAuthPreExecutionVerifier.java#L362) 默认将版本比较交给外部系统。[本地回写](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controlledaction/WorkflowBusinessWritebackHandler.java#L85) 使用动作携带的版本，[单据更新 SQL](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/mapper/WfBizDocumentStatusMapper.java#L31) 按租户、对象类型和对象 ID 覆盖当前行。

**已复现**　在隔离的 PostgreSQL 18 中使用[原表及唯一索引](../deploy/postgres/init.sql#L4630)与上述 Mapper SQL，仅将参数替换为测试值。相同租户、订单 42、不同动作 ID，先写 B 再补写 A。

| 写入顺序 | 查询到的版本字段 | 最近回执 | 正确结果 |
| --- | --- | --- | --- |
| 新动作 B | 11 | B | 保留 B |
| 旧动作 A 延迟到达 | 10 | A | 当前状态仍为 B，A 留在自身历史中 |

这验证了存储层允许回退。尚未验证完整调度链路能否触发该顺序，也未验证外部系统重复执行。测试值代表传入字段，实际接入时须区分审批依据版本和生效后的结果版本。

**建议由业务系统负责人和工作流负责人共同验收。** 外部接口需明确幂等键的作用域和保留期、原子比较预期版本、按动作查结果、返回生效顺序。当前状态只接受更新的权威结果。不可排序的版本标记禁止按字符串比较，应串行处理并回查权威状态，仍无法确认则转人工。缺少必要保证的接口先开放申请和审批，由人工执行。

- 同一基准版本的互斥变更同时获批，最多一个生效，冲突申请重新核对并审批。
- A 使版本从 10 变到 11，B 再变到 12。双节点逆序回写、重启及补偿后，两个动作均可查，单据仍为 12 和 B。
- 外部已生效但响应丢失，超过幂等键保留期仍无法确认时，禁止自动重发。

### 2. 结果未知时，谁会看到、谁能处理、超时交给谁？

已有[按动作查询、对账和重试回写接口](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowControlledActionController.java#L49)及[发布管理接口](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ReleaseBundleGateController.java#L29)。本次在前端源码中未找到这两组路径的直接接入，在初始化脚本中也未找到 `workflow:action:reconcile`、`admin:release:query`、`admin:release:manage` 三项权限种子。[监听器日志对账](../cudx-agent-web/src/api/workflow.ts#L370)处理的是另一类对象。既有部署是否另行配置需单独核实。

- 发起人看到“等待外部确认”和“已生效、待本地回写”的区别、下一步和责任人，避免再次提交。审批人看到变更前后差异、依据版本及影响范围。
- 对账人按组织、等待时长和责任人筛选待办，认领后查看回执证据，记录处理依据。仅本地回写失败时只允许补写本地。超时自动通知备岗，人工处理和迟到回调并发时保留双方记录，冲突转复核。
- 全新安装后用非管理员走完流程。验证跨组织不可见、同时认领只成功一次、撤权后无法继续操作、对账人不能发布。明确高风险变更是否要求审批人与发布人分离。

### 3. 失败样本如何变成可信的发布依据？

[Trace 导出](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentTraceQueryServiceImpl.java#L242) 会将实际输出、调用工具和检索来源放入参考与期望字段，错误样本也采用这一映射。直接跳过[回流审核](ENTERPRISE_ROADMAP.md#L160)可能将错误行为固化为标准答案。[当前门禁](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ReleaseBundleGateService.java#L475) 已按总体、托管集及节点分别计算通过率。

- 将回流定义为生成待审草稿。原始观察与期望分开，先脱敏，业务负责人独立确认正确动作、禁止动作和参数，审核后冻结数据集与断言版本。明确原始数据保留期、导出权限及删除后的样本处置。
- 越权、未审批写入、错单、关键参数错误、重复生效任一出现即阻断发布。一般质量项使用通过率。必测项缺失、超时或执行中断均不能算通过。用大量普通成功样本加一条关键失败验证门禁。
- 回放使用隔离目标，验证生产单据、通知和真实业务账单均无变化。将用例内容、断言规则、候选依赖和目标环境绑定到评测证据。大批量评测移出[持锁执行流程](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ReleaseBundleGateService.java#L408)，提交结果时重新比对版本，过期结果不能放行。
- [诊断事件队列](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/trace/AgentTraceRecorder.java#L346)存在丢弃分支。压测时验证审批、外部回执和人工处理记录可由持久审计独立还原，界面标记诊断数据不完整。

### 4. 上一个稳定版本已不可用时，如何安全停写？

[回退入口](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ReleaseBundleGateService.java#L708)复用激活逻辑，仍校验评测指纹和当前门禁规则，采用历史快照的漂移校验策略。需要在产品层区分“已通过评测”和“在此环境稳定运行过”。

- 按租户、试点、环境和发布通道记录生效历史、观察期和稳定结论。发布前预检回退目标的模型可用性、凭据、当前授权、规则版本及数据兼容性。门禁升级时先重验保底版本。
- 演练旧模型下线、凭据撤销、规则更新和无可用历史版本。没有安全目标时，值班人员能暂停新增外部写入及未发送的写请求，继续查结果、收回执和补写。恢复需核对积压、重新鉴权并留下审批记录。
- 回退只改变新任务。在途实例固定版本并服从当前安全策略。已生效的错误业务写入须有独立补偿审批与责任人，验证补偿不会被重复执行。

## 三、后续六个模块如何拆分与验收

| 模块 | 建议的首个可交付范围 | 必测边界 |
| --- | --- | --- |
| [3 · MCP](ENTERPRISE_ROADMAP.md#L185) | 从一个只读 HTTP 工具开始。发现、准入、授权分离，凭据按租户与主体隔离。工具参数、权限或副作用变化需重新审核 | 工具列表刷新不能自动扩大授权。撤权后旧连接失效。资源与提示内容按外部输入处理。写工具复用首期动作契约 |
| [4 · AI Gateway](ENTERPRISE_ROADMAP.md#L210) | 保留首 Token 和动作状态切换条件。分别定义对话、向量化、重排的降级规则，明确检索服务调用方向 | [向量检索](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/mapper/DocumentChunkMapper.java#L242)需区分同维度不同向量空间及同 ID 模型换版。按模型修订和预处理版本隔离缓存与索引，重建完成前回到关键词检索或明确拒绝。重排失败保留原候选顺序 |
| [5 · 安全与沙箱](ENTERPRISE_ROADMAP.md#L237) | 试点先落实可验证身份、最小授权、撤权与数据范围。开放高风险工具前完成强隔离 | 流式敏感信息跨片段仍须在发送前拦截。容器复用无上次租户数据，隔离不可用时拒绝高风险执行 |
| [6 · 成本](ENTERPRISE_ROADMAP.md#L266) | 在[现有配额检查](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/security/TokenQuotaGuard.java#L44)上明确软预警和硬上限。硬上限需预占、结算及差额释放，固定价格、币种和账期时区 | 并发争抢最后一份额度只能一次获准。重试与切换按实际尝试记费，迟到或重复用量只结一次，未知费用待核对 |
| [7 · 多 Agent](ENTERPRISE_ROADMAP.md#L288) | 先对比单 Agent 与现有工作流。确认收益后再引入委派。子任务仅获得必要权限与数据，共享父任务预算、时限和最大深度 | [检查点](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/mapper/GraphCheckpointMapper.java#L21)明确租户、执行代次和并发控制。恢复时只允许一个执行者接管，父任务取消后旧消息不能继续写入 |
| [8 · 开放与晋级](ENTERPRISE_ROADMAP.md#L312) | 提前实现环境隔离、不可变制品与目标环境凭据绑定。开放阶段先定义兼容接口子集、应用与最终用户的授权交集、异步操作 ID | 审批等待时断开连接，重连能查原任务，重复提交不重复执行。回调可验签、去重、重投和人工补发。跨环境晋级不复制密钥 |

## 四、建议调整依赖与放量标准

1. **Wave 1**　保留一个对象、一个写动作和一个目标系统。提前引入模块 5 的必要身份控制与模块 8 的环境隔离。先完成上述四项验收，保留人工路径。
2. **Wave 2**　只读工具和对话路由可以并行。工具执行依赖对应安全策略，高风险执行依赖沙箱。按业务需求增加写工具和其他模型类型。
3. **Wave 3**　多 Agent 依赖基础路由、共享额度和取消恢复。仅当子任务实际使用 MCP 时才依赖模块 3。用相同任务集对比正确率、耗时和单次成功成本，收益不足时保留单 Agent。
4. **Wave 4**　对外开放显式依赖安全、限额和异步恢复。先验证一个外部调用方，再决定 SDK、组件和更多协议的优先级。

**试点放量记录**　业务负责人确认适用单据、试点组织、人工基线与观察窗口。运维负责人确认告警接收人、最大待确认时长、恢复时限和可接受数据损失。产品负责人按同类单据比较端到端完成率、P95 办理时间、人工介入率和每笔成功成本。完成率以观察期内全部有效申请为分母，包含失败与待确认申请，重试按业务申请去重。办理时间从提交计至业务终态，另报未结申请最大等待时长。每笔成功成本按全部尝试总成本除以成功申请数计算，零成功时暂停放量。具体阈值须在试点前确认。

**立即停写条件**　出现未授权写入、错单、重复生效或已确认状态倒退时暂停受影响范围，核对外部账实并复验后恢复。诊断数据缺失、对账积压或成本异常达到预设阈值时暂停扩大范围。

本次证据包括仓库静态核对及单据状态 SQL 隔离实验。未运行全套测试、双节点业务流程或真实外部联调。以上验收项均为建议，不能据此认定已经通过。

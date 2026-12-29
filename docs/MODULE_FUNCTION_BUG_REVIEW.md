# CUDX Agent 模块功能与缺陷审查

首次审查基线为 `f070980960b6adb2b414cbb21eac9f14c4d33aca`，原始清单记录 **26 项问题**，其中 P1 8 项、P2 18 项。最新处理状态见 [Gemini 修复复核](#gemini-修复复核)，新增缺陷见 [补审记录](#补审记录)。P1 涉及错误发布、重复推进、数据丢失、任务误执行或存量环境功能中断。P2 涉及局部功能异常、显示错误或构建检查失败。

首次审查通过命令复现了 WEB-01，其余原始条目基于当时的源码定位。

## 源码与路线图闭环复核

本轮以 `79ec574` 工作树和当前 [企业路线图](ENTERPRISE_ROADMAP.md) 为基线，重点核对 Wave 1 从发起、生成建议、审批、执行到外部确认、回写和发布回退的链路。业务对象和外部系统仍待试点选定，以下以通用写流程评估。优先级为 Wave 1 上线优先级。工具审批能力若在首期关闭，其运行时缺陷在重新开放写工具前验收。结论来自静态源码和事务语义，本轮未执行构建、双实例或外部联调。

**结论**　现有模块能支撑受控写流程的开发。生产写入的上线条件仍需补齐，包括审批失效处理、唯一执行、外部结果确认、可靠回写和续跑版本一致性。首期可以先让 Agent 产出建议，再由工作流派发经审批的业务动作。

### 当前源码的链路断点

| 优先级 | 问题与影响 | 源码依据 |
| --- | --- | --- |
| P0 | **审批可能失效或停住。** 审批节点解析不到参与人时会退回给发起人。配置为超时自动驳回时，定时任务调用 `handleTask(REJECT)`，而实际实现明确拒绝该动作。人工办理也仅判断待办状态和办理人，未比较 `dueAt`。因此对要求独立审批或到期失效的写动作，当前默认行为可能违反规则。会签并发停住的问题仍见 WF-01。 | [审批人兜底](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ApprovalNodeExecutor.java#L74) · [超时任务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/job/WorkflowTaskTimeoutJob.java#L90) · [办理入口](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L152) · [待办校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L459) |
| P0 | **通用节点可以让业务拒绝看起来像流程成功。** HTTP 节点将响应码和响应体放进输出，然后继续执行。若流程没专门配置分支，收到 4xx、5xx 或 HTTP 200 携带业务失败时可走到完成。AI 节点默认开启工具，JSON 模式只尝试解析结果，节点继续推进，模型输出里也没有必须通过的业务动作契约。 | [HTTP 节点](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/HttpNodeExecutor.java#L94) · [工作流推进](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowEngine.java#L333) · [AI 节点](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/AiAgentNodeExecutor.java#L60) · [结构化结果解析](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/UnifiedAiExecutionServiceImpl.java#L259) |
| P0 | **重复发起、重试和重放可以再次写入外部系统。** 启动每次生成实例 ID，`bizKey` 只随实例保存。失败重试先读状态再跳节点，缺少原子认领，HTTP 超时也统一走失败。工具使用 Run ID 计算幂等键，而工作流再次调用会创建新的 Run。集成日志重放传入空附加请求头，原调用的幂等头不会在这里自动延续，也未限制只能重放未执行成功的动作。若外部已经落账而本地没收到响应，这些入口可能产生重复效果。 | [发起实例](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L165) · [重试](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L349) · [工具幂等键](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/ToolExecutionGuard.java#L340) · [创建 Run](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/UnifiedAiExecutionServiceImpl.java#L165) · [集成重放](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L500) |
| P0 | **工具审批与执行缺少可靠的状态认领。** 同一幂等键并发插入时，败方会找到已有记录并无条件更新为初始状态，两个调用都可能继续。审批是先读 `PENDING_APPROVAL` 再按 ID 更新，批准、拒绝和超时之间缺少条件迁移。虽然审批记录和快照可落库，唤醒依赖进程内 Future 或 Redis 广播，执行进程重启后无法靠审批记录接续原调用。快照写入和 Run 超时标错都不能代替续跑。 | [并发执行占位](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/ToolExecutionGuard.java#L436) · [提交审批决策](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/ToolExecutionGuard.java#L262) · [审批等待](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/ToolExecutionGuard.java#L350) · [运行恢复](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L596) |
| P0 | **业务回写的两种监听模式都存在丢失一致性的窗口。** 同步监听在工作流事务内调用外部系统，外部已生效后，本地可能因后续阻断而回滚。异步模式提交后才启动线程，监听日志在调用外部后才写入。提交后、线程开始前宕机会丢失回调意图，外部已执行、日志写入前宕机会丢失结果记录。关键回写依赖此链路时，两边业务状态可能长期不一致。此项补充 WF-02 修复后的边界。 | [同步与异步分发](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L129) · [提交后启动](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L158) · [先调用后记日志](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L337) |
| P0 | **冻结了流程图，等待期间依赖仍可变化。** 实例保存工作流版本，`AI_AGENT` 每次执行按应用 ID 或编码加载当前发布版本，模型配置也在调用时另取。审批期间发布或回退 Agent 后，同一流程后续 AI 节点可读到另一版本。工作流同步调用初始化 Trace 时也没有填入 Agent 版本，无法仅凭该条 Trace 确认执行版本。 | [工作流版本](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L170) · [应用与模型解析](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/UnifiedAiExecutionServiceImpl.java#L178) · [发布版本查找](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L427) |

### 路线图需要补足的交付边界

| 波次 | 建议补项 | 验收条件 |
| --- | --- | --- |
| Wave 1 · 发起与授权 | 为首条写流程选定真实对象、业务负责人、外部接口和对账人，定义同一对象上的合法重复申请与同一请求的重投。明确发起人、审批人、执行主体及权限撤销处理，审批绑定规范化参数和对象版本。冻结参与人缺失、超时、撤销、并发会签和执行前复核的规则。 | 同一请求跨实例只创建一个业务申请。审批人缺失、审批过期、发起人权限撤销或对象已变化时，外部写入为零，并能说明处理结果。 |
| Wave 1 · 执行与回写 | 让首条写动作经统一的受控入口，由工作流持久化执行意图和业务状态。AI 节点仅输出经校验的候选动作。通用 HTTP、同步或异步监听、集成重放能触及同一试点动作时，必须受同一授权、幂等和结果核对约束，或在首期关闭对应写能力。将传输失败、业务拒绝、已受理和确认生效分别处理。 | 注入外部落账后断连、工作流提交后宕机、回调重复或乱序、本地回写失败。实例可恢复，外部最多一次生效，已确认的结果最终回写。外部既不能去重也不能核对结果时，首期对该动作关闭自动重试，由对账人处理。 |
| Wave 1 · 发布与回退 | 将门禁绑定到不可变的候选版本组合和评测集版本，明确受控流程的工作流、Agent、Prompt、模型策略和动作契约版本。将门禁接到所有能切换该试点生效配置的入口。当前 Agent 发布冻结草稿后直接切发布指针，Prompt 另有立即发布和版本指针切换。约定过期评测和二次编辑如何使通过结论失效。 [Agent 发布](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L305) · [Prompt 立即发布与切换](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L248) | 评测后修改任一执行依赖会要求重新评测。发布或回退期间，在途实例沿用启动时依赖，仍按执行时的有效授权和安全规则校验。历史 Trace 能定位实际版本和外部回执。 |
| Wave 2–4 · 能力复用 | 把 Wave 1 最小执行身份、数据授权和动作状态明确列为后续能力的前置依赖。MCP 写工具、模型故障切换、多 Agent 移交以及开放接口复用同一动作边界。模型首 Token 之前也可能已经触发工具，是否可切换要同时检查副作用状态。 | 模型切换、子 Agent 重试和 API 重投都不能重发已经生效或结果待确认的动作。对外调用能查询业务状态。 |

**试点验收**　优先在真实 PostgreSQL、两个工作流实例和可注入超时的外部测试目标上跑同一条流程。依次验证重复发起、审批拒绝或超时、等待期间重启、外部失败和结果未知、本地回写失败后恢复、发布切换和回退。每个场景同时检查工作流实例、外部业务状态与审计记录。

## Gemini 修复复核

复核了原 26 项问题对应的修复提交 `68aff99`，并在当前 `79ec574` 工作树上核对相关实现及执行构建和测试。前端测试包含工作区已有的图表改动。原始缺陷描述、原始行号和接口盘点保留在 [首次审查记录](#模块索引) 中，本节引用当前源码。

**复核结果**　1 项通过原验证命令，14 项源码对应原修复目标，11 项仍有缺口。这里的「源码对应」表示原问题有直接对应的实现改动，相关并发、跨实例及存量升级场景仍需环境验证。补审另记录 4 项新问题。

| 原编号 | 复核状态 | 当前结论 |
| --- | --- | --- |
| WEB-01 | 通过 | 已引入 Vite 静态资源声明，当前工作树的前端类型检查通过。[vite-env.d.ts:1](../cudx-agent-web/src/vite-env.d.ts#L1) |
| WEB-02 | 源码对应 | 用请求序号和当前会话 ID 拦截过期历史响应，新建会话也会使旧请求失效。[Index.vue:210](../cudx-agent-web/src/views/agent/chat/Index.vue#L210) |
| WEB-03 | 源码对应 | 用请求所属会话回写列表数据，仅在该会话仍选中时改写可见 Token 数。[Index.vue:545](../cudx-agent-web/src/views/agent/chat/Index.vue#L545) |
| SYS-01 | 仍有缺口 | 提交后删缓存关闭了原来的提前失效窗口，但已有未命中读请求仍可在提交前取得旧值、在缓存失效后写回。需要用版本校验或读写协调阻止旧值回填。[SystemDictServiceImpl.java:371](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L371) [SystemDictServiceImpl.java:565](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L565) |
| WF-01 | 仍有缺口 | 同一任务的重复操作通过前置状态约束处理，节点推进也加了原子条件。多人会签仍可能停住，见下方复核说明。[WorkflowTaskActionSupport.java:204](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L204) [WorkflowTaskActionSupport.java:225](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L225) [WorkflowTaskActionSupport.java:268](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L268) |
| WF-02 | 源码对应 | 事务内的异步监听器在提交后启动，回滚分支不会触发该回调。[WorkflowListenerDispatcher.java:158](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L158) |
| WF-03 | 源码对应 | OpenAPI 明确办理接口仅接受 APPROVE，退回使用独立接口。[WorkflowRuntimeController.java:127](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L127) |
| JOB-01 | 仍有缺口 | 加入本机撤回和分发前读库。跨实例上的周期任务计划只检查当前是否运行，暂停后又恢复时旧计划仍可通过。另有本机撤回在事务提交前执行的回滚风险。[JobInfoServiceImpl.java:229](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L229) [JobSchedulerEngine.java:405](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobSchedulerEngine.java#L405) [JobSchedulerEngine.java:447](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobSchedulerEngine.java#L447) |
| MSG-01 | 源码对应 | 实时推送排入提交后回调，回滚分支不会广播该条通知。[NotifyServiceImpl.java:164](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L164) [NotifyServiceImpl.java:178](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L178) |
| MSG-02 | 仍有缺口 | 在同一 PostgreSQL 事务捕获唯一键异常后查询，事务已进入失败状态，并发败方仍无法正常返回已有 ID。[NotifyServiceImpl.java:92](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L92) [NotifyServiceImpl.java:132](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L132) [init.sql:1364](../deploy/postgres/init.sql#L1364) |
| MSG-03 | 仍有缺口 | 已有认领和死信处理，每轮仍只扫描最前 20 条。可重试记录若位于这一批之后，前方记录持续未达空闲阈值或无法成功入死信时会被反复挡住。[NotifyStreamConsumer.java:155](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/mq/NotifyStreamConsumer.java#L155) [NotifyStreamConsumer.java:173](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/mq/NotifyStreamConsumer.java#L173) |
| FILE-01 | 仍有缺口 | 提交后才物理删除，关闭了原来的回滚丢文件窗口。秒传引用的登记与清理时的计数、删除未串行，仍可能删除新引用使用的对象；远程删除失败只有日志。[FileStorageServiceImpl.java:267](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L267) [FileStorageServiceImpl.java:282](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L282) [FileStorageServiceImpl.java:614](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L614) |
| AUD-01 | 源码对应 | 两条哈希链分别在事务级锁内读尾部、追加记录。锁调用和多实例顺序需要真实 PostgreSQL 验证。[AuditServiceImpl.java:143](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L143) [AuditServiceImpl.java:183](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L183) |
| INT-01 | 仍有缺口 | 增加脱敏掩码检测；重放仍把额外请求头置空，也会误拦原文中本来就有三个星号的普通文本。保留脱敏标记元数据，缺少必要头时明确要求补齐。[IntegrationServiceImpl.java:511](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L511) [IntegrationServiceImpl.java:518](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L518) [IntegrationServiceImpl.java:532](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L532) |
| APP-01 | 源码对应 | 草稿或授权任一步失败都返回 false，发布入口据此退出。[AppConfigDrawer.vue:105](../cudx-agent-web/src/views/agent/apps/AppConfigDrawer.vue#L105) [AppConfigDrawer.vue:151](../cudx-agent-web/src/views/agent/apps/AppConfigDrawer.vue#L151) |
| APP-02 | 源码对应 | 草稿保存显式更新两个可清空的列，能够落库 NULL。[AgentAppServiceImpl.java:285](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L285) |
| APP-03 | 源码对应 | 正式发布先获取应用级事务锁，并增加正式版本号唯一约束。存量重复版本的上线问题见 DEP-01。[AgentAppServiceImpl.java:309](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L309) [init.sql:181](../deploy/postgres/init.sql#L181) |
| MOD-01 | 源码对应 | 显式清空最大输出 Token 列。[ModelAdminServiceImpl.java:259](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L259) |
| RAG-01 | 源码对应 | 以数据库前置状态约束启动、完成及失败写入，运行中也检查数据库取消状态。[RagEvalServiceImpl.java:605](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L605) [RagEvalServiceImpl.java:660](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L660) [RagEvalServiceImpl.java:695](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L695) |
| RAG-02 | 仍有缺口 | 结果落库前查运行状态，写后再查父记录，仍与删除事务分离，有孤立结果窗口。见下方复核说明。[RagEvalServiceImpl.java:413](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L413) [RagEvalServiceImpl.java:767](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L767) |
| AUTH-01 | 仍有缺口 | 刷新先保存新授权；组织切换先保存新授权再撤销旧会话，但撤销之后仍要远程查询用户画像。画像请求抛错时客户端拿不到新令牌。[AuthFacadeServiceImpl.java:245](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L245) [AuthFacadeServiceImpl.java:251](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L251) [AuthFacadeServiceImpl.java:266](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L266) |
| GW-01 | 源码对应 | 无响应状态的取消记为 499，已记录状态的断流额外标记 CANCEL。[AccessLogGlobalFilter.java:109](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/filter/AccessLogGlobalFilter.java#L109) [AccessLogGlobalFilter.java:137](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/filter/AccessLogGlobalFilter.java#L137) |
| RUN-01 | 仍有缺口 | 跨实例增加共享缓冲追读。同实例仍先读历史再挂接 emitter，事件或终态若发生于两步之间，可能丢一段输出。[AgentRunCoordinator.java:474](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L474) [AgentRunCoordinator.java:492](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L492) |
| RUN-02 | 源码对应 | 当前 Agent 和通用记忆在数据库候选限量前过滤。[MemoryServiceImpl.java:128](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L128) |
| EXP-01 | 源码对应 | 规范化后的工作表名称按不区分大小写去重，并为后缀预留长度。[PoiExcelExporter.java:311](../cudx-framework/cudx-export-spring-boot-starter/src/main/java/com/cudx/cloud/export/core/PoiExcelExporter.java#L311) |
| DB-01 | 仍有缺口 | 初始化 SQL 增加了两处幂等列迁移。现有 Compose 挂载的是首次建库入口，已初始化的卷仅重启容器不会执行迁移。[init.sql:252](../deploy/postgres/init.sql#L252) [init.sql:467](../deploy/postgres/init.sql#L467) [docker-compose.yml:18](../deploy/sit/docker-compose.yml#L18) [README.md:37](../deploy/quickstart/README.md#L37) |

### 并发和事务缺口

- **MSG-02 · P2 · 并发幂等仍失败。** 两个投递请求都通过首次查询后，败方的 `INSERT` 会触发唯一约束。PostgreSQL 将当前事务标为失败，`catch` 内的同事务查询无法继续。验收时以真实数据库并发提交相同事件，确认两次均返回同一 ID，仅保存一份通知和接收记录。实现可考虑用 `ON CONFLICT DO NOTHING` 处理竞争，再读取胜方记录。[NotifyServiceImpl.java:92](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L92) [NotifyServiceImpl.java:132](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L132) [init.sql:1364](../deploy/postgres/init.sql#L1364)
- **WF-01 · P1 · 不同待办同时同意仍可卡住会签。** 在无表单变更、无写实例变量的监听器且会签要求全员同意时，两位审批人分别更新各自任务。若两次读取同级待办均在任一审批提交前发生，每个请求只能看见自己的同意，均认为票数不足。不进入节点完结分支时，节点级条件更新不会执行。验收使用两个真实事务分别审批不同待办，最终只推进一次。[WorkflowTaskActionSupport.java:204](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L204) [WorkflowTaskActionSupport.java:225](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L225) [WorkflowTaskActionSupport.java:250](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L250) [WorkflowTaskActionSupport.java:268](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L268)
- **RAG-02 · P2 · 删除实验后仍可留下孤立结果。** 删除事务先清理结果，再删除实验。若清理结果之后另一实例插入结果，且其写后查询发生在删除事务提交前，查询仍能看到旧实验，随后删除提交会留下晚到的结果。验收覆盖删除实验和删除评测集两条路径，在结果写入与删除之间设置同步点。[RagEvalServiceImpl.java:180](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L180) [RagEvalServiceImpl.java:413](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L413) [RagEvalServiceImpl.java:767](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L767)
- **FILE-01 · P1 · 秒传引用与物理删除仍会竞争。** 秒传可以在读取既有对象之后、登记别名之前暂停。另一事务删除旧元数据并提交后，清理路径可能看到零引用并删除对象。随后秒传写入的新记录仍使用相同对象键。验收应让引用登记与清理按同一对象键协调，并验证删除失败有可追踪的重试。[FileStorageServiceImpl.java:267](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L267) [FileStorageServiceImpl.java:282](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L282) [FileStorageServiceImpl.java:614](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L614)

### 本轮验证

| 检查 | 结果 |
| --- | --- |
| `mvn -B test` | 全量 reactor 构建成功，521 个测试通过，38 个 PostgreSQL 集成测试因本机无可用 Docker 环境跳过 |
| `pnpm --dir cudx-agent-web run typecheck` | 通过，原两处品牌 PNG 类型错误已消失 |
| `pnpm --dir cudx-agent-web run test:unit` | 12 个测试文件、50 个测试通过 |
| `pnpm --dir cudx-agent-web run build` | 生产构建通过，有 Vite 包体积警告 |
| 双实例、浏览器交互和存量迁移 | 本轮未在部署环境执行。表中相关结论基于源码与事务语义 |

## 补审记录

当前仓库仍有 53 个控制器和 32 个页面入口。漏项集中在入口背后的执行链、全局组件及已有数据库的发布流程。本轮补查范围如下。

| 补查范围 | 核对内容 | 结果 |
| --- | --- | --- |
| 任务执行 SDK `cudx-job-api` | 任务接收、阻塞策略、执行登记、结束回调 | SDK-01 |
| 检索服务 · 文档摄取 | 上传和文件对象入口、后台解析建索、文档与知识库删除 | KB-01 |
| 前端公共站内信 | 铃铛入口、分页与筛选、未读标记、事件刷新 | UI-01 |
| 部署与存量升级 | 首次初始化挂载、授权列迁移、正式版本唯一索引 | DEP-01，亦关联 DB-01 |
| AI 配额内部调用 | 用量入口、明细写入、日和月台账同事务累加 | 本轮未单列缺陷。[TokenQuotaServiceImpl.java:421](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L421) [TokenQuotaServiceImpl.java:476](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L476) |
| 工作流监听器 SDK `cudx-workflow-api` | 处理器注册、列表、调用与失败返回 | 本轮未单列缺陷。[WorkflowListenerEndpointController.java:36](../cudx-platform/cudx-platform-api/cudx-workflow-api/src/main/java/com/cudx/cloud/api/workflow/listener/WorkflowListenerEndpointController.java#L36) [WorkflowListenerEndpointController.java:69](../cudx-platform/cudx-platform-api/cudx-workflow-api/src/main/java/com/cudx/cloud/api/workflow/listener/WorkflowListenerEndpointController.java#L69) |
| `cudx-biz` | Maven 聚合与 API 占位 | 当前无可审查的业务运行实现。[业务聚合 POM](../cudx-biz/pom.xml) · [API POM](../cudx-biz/cudx-biz-api/pom.xml) |

### SDK-01 · P1 · 执行器的丢弃后续任务策略在并发到达时失效

- **逻辑问题**　`DISCARD_LATER` 约定前序任务运行期间丢弃后续任务。同一实例几乎同时收到同一任务的两次调度时，两次处理器调用都可能被执行，产生重复业务写入。
- **代码原因**　`submit` 先查询 `activeByJobId` 决定是否丢弃，随后独立写入并向线程池提交任务。两个请求可在任何一方登记前通过检查。线程安全 Map 只保证单次操作原子。[JobExecutionEngine.java:87](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/JobExecutionEngine.java#L87) [JobExecutionEngine.java:116](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/JobExecutionEngine.java#L116)
- **修复验收**　在同一执行器用并发屏障提交同一 job ID 的两条日志，只有一条进入处理器，另一条产生明确的丢弃回调。

### KB-01 · P2 · 删除中的文档仍可能被后台写入切片

- **逻辑问题**　文档或知识库已经删除，正在解析或排队的任务仍可能继续占用建索资源并写入无文档归属的切片。
- **代码原因**　后台任务直接调用解析建索。文档解析状态更新未检查受影响行数，摄取管线独立写切片。删除入口先清理切片再删除文档，文档删除与后台写入之间缺少共同的状态约束。[KnowledgeBaseServiceImpl.java:228](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L228) [KnowledgeBaseServiceImpl.java:320](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L320) [KnowledgeBaseServiceImpl.java:542](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L542) [KnowledgeBaseServiceImpl.java:567](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L567) [IngestionPipeline.java:214](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/pipeline/IngestionPipeline.java#L214) [init.sql:738](../deploy/postgres/init.sql#L738)
- **修复验收**　在任务排队和切片写入中分别删除文档或知识库，后台完成后无对应切片残留。

### UI-01 · P2 · 站内信快速切换筛选会显示旧列表

- **逻辑问题**　用户从「全部」切到「未读」时，如果「全部」的请求更晚返回，未读页签可以显示已读记录和错误总数。
- **代码原因**　切换页签或页码会直接发起新请求，各请求结束后无条件更新 `items`、`total` 和加载状态，未校验该请求是否仍代表当前筛选。[BizNotifyBell.vue:45](../cudx-agent-web/src/components/BizNotifyBell.vue#L45) [BizNotifyBell.vue:68](../cudx-agent-web/src/components/BizNotifyBell.vue#L68)
- **修复验收**　模拟「全部」慢于「未读」，并连续切换页码，确认仅最新请求可更新列表、总数和加载状态。

### DEP-01 · P1 · 历史重复应用版本会阻断唯一索引迁移

- **逻辑问题**　APP-03 的旧版本可产生重复正式版本号。包含这种历史数据的库执行新初始化 SQL 时，创建正式版本唯一索引会失败。
- **代码原因**　脚本在原有版本表上直接建立部分唯一索引。之前允许重复，当前索引创建前没有检查冲突或对历史版本、发布指针及版本资产关系进行迁移。索引位于两处授权列迁移之前，遇错即停的部署会同时跳过后续迁移。[init.sql:153](../deploy/postgres/init.sql#L153) [init.sql:181](../deploy/postgres/init.sql#L181) [init.sql:252](../deploy/postgres/init.sql#L252) [AgentAppServiceImpl.java:309](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L309)
- **修复验收**　在保留重复正式版本和已发布指针的旧 Schema 上执行升级。按明确的保留或重新编号规则处理历史记录，确保指针和资产仍对应原版本，重新执行脚本时成功。


## 模块索引

| 模块 | 本轮检查的功能 | 问题 |
| --- | --- | --- |
| 前端工作台 `cudx-agent-web` | 登录页和侧栏资源、聊天会话切换、流式用量更新 | WEB-01～03 |
| 系统管理 `cudx-system-service` | 字典编辑与缓存、角色技能授权表 | SYS-01、DB-01 |
| 工作流 `cudx-workflow-service` | 待办审批、转办、节点推进 | WF-01～03 |
| 认证 `cudx-auth-service` | 登录、刷新、组织切换、注销、会话管理 | AUTH-01 |
| 网关 `cudx-gateway` | 路由鉴权、请求解密、访问日志 | GW-01 |
| Agent 运行时 `cudx-agent-runtime` | 流式对话、取消、续传、记忆、轨迹 | RUN-01、RUN-02 |
| 公共框架 `cudx-framework` | 用户上下文、数据范围、审计自动填充、导出 | EXP-01 |
| 调度 `cudx-job-service` | 任务预读、暂停、定时分发 | JOB-01 |
| 通知 `cudx-notify-service` | 站内信入库、在线推送 | MSG-01～03 |
| 文件 `cudx-file-service` | 文件删除、共享对象引用、元数据事务 | FILE-01 |
| 审计 `cudx-audit-service` | 数据变更、Agent 轨迹、哈希链校验 | AUD-01 |
| 集成 `cudx-integration-service` | 调用日志、脱敏、重放 | INT-01 |
| AI 管理 `cudx-platform-admin` | Agent 草稿、角色授权、正式版本发布 | APP-01～03、MOD-01、DB-01 |
| 检索 `cudx-retrieval-service` | RAG 评测启动、取消、删除及结果回写 | RAG-01～02 |
| 数据库部署 | 角色技能授权和资产授权表升级 | DB-01 |

逐功能索引覆盖 32 个页面入口、53 个控制器的 276 个 HTTP 映射，以及本轮检查的独立后台任务和公共能力。接口映射与直接调用均有源码索引，缺陷条目记录已深入核对的实现分支。当前 `cudx-biz` 聚合下只有 API 模块。

## 前端工作台

### WEB-01 · P2 · 登录页与侧栏的品牌图片无法通过类型检查

- **现象**　生产构建可以打包图片，`vue-tsc` 在两个导入处均报 TS2307，依赖类型检查的流水线会失败。
- **代码原因**　登录页和侧栏都静态导入 PNG。文件存在，但当前 TypeScript 配置没有加载 Vite 的静态资源类型声明。[LayoutSidebar.vue:8](../cudx-agent-web/src/layout/components/LayoutSidebar.vue#L8) [Index.vue:12](../cudx-agent-web/src/views/auth/login/Index.vue#L12) [tsconfig.json:2](../cudx-agent-web/tsconfig.json#L2)
- **修复验收**　接入项目统一的静态资源声明，确保类型检查和生产构建均通过。

### WEB-02 · P2 · 快速切换会话会显示另一条会话的消息

- **现象**　依次切换到 A 和 B，当 A 的历史请求最后返回时，侧栏仍选中 B，消息区却显示 A 的历史。在请求返回前新建会话，也可能被旧历史填满。
- **代码原因**　`selectSession` 先写当前会话 ID，随后等待历史接口并直接赋值。新建会话只清空当前状态，没有使挂起的历史请求失效。[Index.vue:210](../cudx-agent-web/src/views/agent/chat/Index.vue#L210) [Index.vue:257](../cudx-agent-web/src/views/agent/chat/Index.vue#L257) [Index.vue:297](../cudx-agent-web/src/views/agent/chat/Index.vue#L297)
- **修复验收**　历史响应只更新仍然有效的会话。模拟 A 慢、B 快及请求期间新建会话两种顺序。

### WEB-03 · P2 · 对话生成结束会把用量写到当前选中的其他会话

- **现象**　在 A 生成回复期间切换到 B，A 的完成事件会把 A 的 Token 用量显示在 B，并写入页面中的 B 会话条目。
- **代码原因**　会话侧栏始终接收选择事件。流式请求发送时使用当时的会话 ID，`done` 回调更新用量时却重新读取当前会话 ID。[Index.vue:423](../cudx-agent-web/src/views/agent/chat/Index.vue#L423) [Index.vue:526](../cudx-agent-web/src/views/agent/chat/Index.vue#L526) [Index.vue:676](../cudx-agent-web/src/views/agent/chat/Index.vue#L676)
- **修复验收**　按流式运行所属会话更新用量，只有当前仍显示该会话时才更新可见计数。

## 系统管理

### SYS-01 · P2 · 字典保存成功后仍可能长期返回旧选项

- **现象**　编辑字典项时若有客户端同时拉取选项，客户端可能重新缓存旧文本或旧状态，后续请求持续使用旧值直至再次失效。缓存默认有效期为 24 小时。
- **代码原因**　`updateItem` 在事务提交前清理缓存。此时另一请求缓存未命中，仍能读到数据库中上一次提交的数据，并将其写回缓存。相同的事务内清理方式也用于字典类型更新。[SystemDictServiceImpl.java:59](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L59) [SystemDictServiceImpl.java:162](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L162) [SystemDictServiceImpl.java:299](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L299) [SystemDictServiceImpl.java:342](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L342) [SystemDictServiceImpl.java:362](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L362) [SystemDictServiceImpl.java:550](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L550)
- **修复验收**　提交成功后使旧缓存失效，并验证并发读取无法用提交前的结果覆盖新版缓存。

## 工作流

### WF-01 · P1 · 并发审批或转办可能重复推进节点

- **现象**　同一待办的两个请求若都在第一个请求提交前通过待办检查，两个请求都有机会执行审批动作。可能重复触发监听器、推进下游，或在审批与转办并发时留下冲突状态。
- **代码原因**　`requirePendingTask` 查询后只在内存检查 `PENDING`。审批、转办使用 `updateById`，写入条件未要求记录仍处于待办状态。审批在写入后直接触发监听器并在节点完成时恢复流程。[WorkflowTaskActionSupport.java:204](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L204) [WorkflowTaskActionSupport.java:256](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L256) [WorkflowTaskActionSupport.java:296](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L296) [WorkflowTaskActionSupport.java:414](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L414)
- **修复验收**　同一待办的状态迁移只允许一个请求成功，失败方不产生新任务或监听器副作用。使用真实数据库验证双审批和审批与转办并发。

### WF-02 · P1 · 异步监听器可能在流程事务回滚后仍完成外部操作

- **现象**　发起流程或办理审批时，异步监听器可能先调用外部业务服务。随后流程事务失败时，业务服务已收到一个数据库中不存在或未完成的流程事件。
- **代码原因**　发起与办理均运行在事务内。引擎触发监听器时，`dispatch` 立即启动虚拟线程；后续同步监听器还可因 `BLOCK` 结果抛出异常，回滚该流程事务。[WorkflowRuntimeServiceImpl.java:133](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L133) [WorkflowRuntimeServiceImpl.java:322](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L322) [WorkflowEngine.java:283](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowEngine.java#L283) [WorkflowListenerDispatcher.java:127](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L127)
- **修复验收**　异步监听器仅在业务事务提交后执行。验证同一事件配置异步监听器和阻断型同步监听器时，阻断回滚不会触发异步外部调用。

### WF-03 · P2 · 审批办理接口文档与允许的动作不一致

- **现象**　集成方按接口说明提交“驳回”，实际得到业务错误。流程退回需要使用独立的退回接口并指定历史节点。
- **代码原因**　控制器的 OpenAPI 摘要写“同意 / 驳回”，处理逻辑明确拒绝 `REJECT`，仅接收 `APPROVE`。[WorkflowRuntimeController.java:127](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L127) [WorkflowRuntimeController.java:152](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L152) [WorkflowTaskActionSupport.java:152](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowTaskActionSupport.java#L152)
- **修复验收**　接口文档与请求动作契约一致，并说明退回接口的目标节点要求。

## 调度

### JOB-01 · P1 · 暂停成功后，已预读的定时任务仍可执行

- **现象**　任务已被预读、实际触发时刻尚未到达时点击暂停，任务列表会显示已暂停，该次已入队执行仍可能发出。
- **代码原因**　调度事务先推进触发游标，随后将任务快照交给延时执行器。暂停只更新数据库状态和下次触发时间。执行回调使用旧快照，分发器也不重新读取有效状态。单次任务在预读时就被标为停止，因此修复时需要识别具体的触发计划。[JobSchedulerEngine.java:234](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobSchedulerEngine.java#L234) [JobSchedulerEngine.java:286](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobSchedulerEngine.java#L286) [JobInfoServiceImpl.java:229](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L229) [JobDispatcher.java:122](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobDispatcher.java#L122)
- **修复验收**　暂停后已经预读且尚未分发的任务失效，未暂停的单次任务仍在预定时刻执行一次。

## 通知

### MSG-01 · P2 · 站内信还未提交便推送到客户端

- **现象**　客户端收到推送后立即刷新收件箱，可能查不到刚收到的消息。如果事务提交失败，在线客户端仍可能显示该消息及其未读数。
- **代码原因**　`persistAndDispatch` 在事务内写通知、接收人和未读数，再直接广播。广播失败时的本地 SSE 降级也发生在同一事务中。[NotifyServiceImpl.java:89](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L89) [NotifyServiceImpl.java:136](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L136) [NotifyServiceImpl.java:329](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L329)
- **修复验收**　通知和接收记录提交后才发送推送，回滚时不产生推送。验证推送到达时收件箱能读到新记录。

### MSG-02 · P2 · 同一业务事件并发投递时，第二个请求可能报错

- **现象**　同一个业务事件的首次投递和重试如果同时进入，最终只保存一份通知，但其中一次调用会收到数据库写入异常，无法取得已存在的消息 ID。
- **代码原因**　`persistAndDispatch` 先按租户与业务事件 ID 查重，再单独插入。两个事务都查不到记录时，数据库唯一索引拦下第二次插入，服务未将该冲突映射为幂等成功。[NotifyServiceImpl.java:101](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L101) [NotifyServiceImpl.java:134](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L134) [init.sql:1301](../deploy/postgres/init.sql#L1301)
- **修复验收**　同一事件的并发请求返回相同消息 ID，接收人记录及有效推送只生成一份。

### MSG-03 · P1 · 异步通知消费失败后会停留在未确认队列

- **现象**　消费线程取到消息后，如果写入通知时发生短暂故障，该消息不会出现在收件箱。故障恢复后，新消息可以继续处理，先前失败的消息仍可能没有投递。
- **代码原因**　`handleRecord` 捕获异常后只记日志且不确认消息。主循环只读取消费组尚未投递的新记录，消费者名每次启动都会变化，代码中没有重新认领和处理未确认消息的分支。[NotifyStreamConsumer.java:73](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/mq/NotifyStreamConsumer.java#L73) [NotifyStreamConsumer.java:103](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/mq/NotifyStreamConsumer.java#L103) [NotifyStreamConsumer.java:140](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/mq/NotifyStreamConsumer.java#L140)
- **修复验收**　短暂写入失败恢复后，未确认消息能被同一实例或其他实例继续消费。持续失败的消息进入可追踪的失败处理流程。

## 文件

### FILE-01 · P1 · 删除文件事务失败后，文件记录可能恢复但内容已丢失

- **现象**　删除最后一条对象引用时，存储对象删除成功后如果数据库事务未能提交，文件记录及业务关联会回滚到可见状态，用户下载时已无对应内容。
- **代码原因**　`deleteFile` 在同一数据库事务中软删除文件、清理关联、统计剩余引用并实际删除存储对象。数据库回滚无法恢复已删除的对象。[FileStorageServiceImpl.java:575](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L575) [FileStorageServiceImpl.java:591](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L591)
- **修复验收**　回滚后文件仍可下载。提交后清理对象前重新确认引用，清理失败具备可重试路径。

## 审计

### AUD-01 · P1 · 正常并发写入可导致审计哈希链校验失败

- **现象**　数据变更或 Agent 轨迹并发入库时，两条记录可能引用同一个前序哈希，随后完整性验证会报告链断裂。
- **代码原因**　追加记录以 JVM 对象锁保护读取前序哈希及插入。锁在 Spring 事务提交之前释放，不同服务实例也各自持有锁。后续写事务可能看不到前一条尚未提交的记录。校验按序号逐条核对前序哈希。[AuditServiceImpl.java:132](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L132) [AuditServiceImpl.java:144](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L144) [AuditServiceImpl.java:176](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L176) [AuditServiceImpl.java:210](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L210) [AuditHashChainSupport.java:135](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditHashChainSupport.java#L135)
- **修复验收**　同一条链的尾部读取与追加在数据库提交前保持串行。在单实例和多实例下并发追加后，完整性校验均通过。

## 外部集成

### INT-01 · P2 · 调用重放会把脱敏后的参数发送给外部系统

- **现象**　原调用的业务参数若被审计脱敏，重放可能发送掩码或部分值，外部系统收到的输入与原调用不同，可能拒绝请求或产生错误业务结果。
- **代码原因**　日志把 `AuditSanitizer` 处理后的参数写入 `requestParams`。重放直接读取该字段构造请求，同时以空 Map 初始化额外请求头。[IntegrationServiceImpl.java:500](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L500) [IntegrationServiceImpl.java:572](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L572) [IntegrationServiceImpl.java:594](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L594)
- **修复验收**　重放前识别缺失或被遮盖的必要输入，由调用人补齐或阻止重放，同时维持日志脱敏。

## AI 管理

### APP-01 · P1 · 草稿保存或授权更新失败后，仍会发布正式版本

- **现象**　点击发布时，界面可能先提示保存失败，随后又提示已发布。若草稿保存失败，正式版本可能采用旧配置。若仅角色授权更新失败，则正式版本可能继续使用旧授权。
- **代码原因**　`handleSaveDraft` 依次保存草稿、更新授权，在 `catch` 中提示错误后正常结束。调用者 `handlePublish` 等待其结束即继续调用发布接口。[AppConfigDrawer.vue:105](../cudx-agent-web/src/views/agent/apps/AppConfigDrawer.vue#L105) [AppConfigDrawer.vue:133](../cudx-agent-web/src/views/agent/apps/AppConfigDrawer.vue#L133) [AppConfigDrawer.vue:145](../cudx-agent-web/src/views/agent/apps/AppConfigDrawer.vue#L145)
- **修复验收**　任一前置保存失败时停止发布。分别模拟草稿请求和授权请求失败，确认既有正式版本和发布指针保持原状。

### APP-02 · P2 · 清空草稿模型或提示词绑定后，重新打开仍显示旧值

- **现象**　已有绑定的应用在抽屉中清空模型或 Prompt 版本并保存，重新打开时可能恢复旧值，发布版本也会继续继承旧绑定。
- **代码原因**　前端清空后提交 `null`。后端只给实体字段设 `null` 后调用 `updateById`，这两个字段未设置更新策略，仓库配置也未覆盖 MyBatis-Plus 默认的非空更新策略。[AppConfigDrawer.vue:117](../cudx-agent-web/src/views/agent/apps/AppConfigDrawer.vue#L117) [AgentAppServiceImpl.java:251](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L251) [AgentAppServiceImpl.java:281](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L281) [AgentAppVersionEntity.java:36](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/entity/AgentAppVersionEntity.java#L36)
- **修复验收**　保存时把显式清空同步到对应列。验证重新读取草稿及随后发布的版本均无该绑定。

### APP-03 · P2 · 同一应用的并发发布可产生重复版本号

- **现象**　两个管理员同时发布同一个 Agent 应用，若两次发布都读到同一个最新版本，版本列表可能出现两个相同的版本号，当前发布指针取决于最后更新的事务。
- **代码原因**　发布过程以已存在的最大版本号加一计算新版本号，没有串行化同一应用的发布。版本表只有用于检索的普通索引，没有应用与版本号唯一约束。[AgentAppServiceImpl.java:298](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L298) [AgentAppServiceImpl.java:332](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L332) [init.sql:153](../deploy/postgres/init.sql#L153) [init.sql:177](../deploy/postgres/init.sql#L177)
- **修复验收**　并发发布后，同一应用每个正式版本号只对应一份快照，发布指针和操作响应能够对应到具体版本。

### MOD-01 · P2 · 模型编辑清空最大输出 Token 后仍沿用旧限制

- **现象**　管理员清空一个已有的最大输出 Token 限制后，重新打开仍能看到旧配置，运行时继续读取旧值。
- **代码原因**　表单清空后发送 `null`，后端也将空值规范为 `null`，但实体在默认非空字段更新策略下执行 `updateById`，对应列不会被清空。[ModelForm.vue:93](../cudx-agent-web/src/views/model/provider/ModelForm.vue#L93) [ModelDefinitionEntity.java:44](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/entity/ModelDefinitionEntity.java#L44) [ModelAdminServiceImpl.java:250](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L250) [ModelAdminServiceImpl.java:838](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L838)
- **修复验收**　保存后查询结果为空，运行时回到调用场景默认限制。

## 检索与 RAG 评测

### RAG-01 · P2 · 已取消的评测状态可能被后台覆盖

- **现象**　评测启动后立即取消时，后台可能暂时将状态改回运行中。多实例下，取消接口与执行任务落在不同实例时，后台还可能将已取消的实验改成完成或失败。
- **代码原因**　取消接口更新数据库并尝试设置进程内 `cancelFlags`。执行线程启动时没有校验当前状态，终态主要根据本地标记计算，完成和失败更新也没有当前状态条件。[RagEvalServiceImpl.java:374](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L374) [RagEvalServiceImpl.java:384](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L384) [RagEvalServiceImpl.java:602](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L602) [RagEvalServiceImpl.java:655](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L655)
- **修复验收**　数据库状态约束运行及终态迁移。分别验证尚未执行、正在执行及由另一实例取消时，取消状态均能保持。

### RAG-02 · P2 · 删除评测实验后，后台仍可能写入孤立结果

- **现象**　删除正在评测的实验或评测集时，已在执行的单条查询仍可能在删除完成后写入结果，留下找不到对应实验的数据。
- **代码原因**　删除路径设置进程内取消标记并删除结果、实验。标记只在单条查询执行前检查，检索完成后的结果插入没有与删除共享同步条件。[RagEvalServiceImpl.java:166](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L166) [RagEvalServiceImpl.java:406](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L406) [RagEvalServiceImpl.java:625](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L625) [RagEvalServiceImpl.java:737](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L737)
- **修复验收**　在查询已开始、结果尚未写入时删除实验或评测集，后台结束后数据库没有对应结果。

## 认证服务

### AUTH-01 · P2 · 组织切换或刷新签发失败时会话提前失效

- **现象**　切换组织或刷新时，若目标身份已通过校验但随后签发失败，客户端收到失败响应，同时原有会话也已被撤销，只能重新登录。
- **代码原因**　切换组织先调用 `revokeSessionTokens`，再加载客户端、签发并保存新授权。刷新路径也在签发前删除旧授权。这些步骤没有失败时保留或恢复旧会话的处理。[AuthFacadeServiceImpl.java:238](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L238) [AuthFacadeServiceImpl.java:244](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L244) [AuthFacadeServiceImpl.java:277](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L277) [AuthFacadeServiceImpl.java:288](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L288)
- **修复验收**　在签发与保存环节分别注入故障，业务失败时保留可继续使用的旧会话或给出明确的重新登录结果。成功换签时验证旧授权按契约完成替换。

## 网关

### GW-01 · P2 · 未发送响应便取消的请求被访问日志记成 200

- **现象**　请求在返回响应头之前被客户端取消时，访问日志可能仍显示成功的 200，影响成功率统计和故障排查。
- **代码原因**　过滤器将 Reactor `CANCEL` 信号交给日志函数。响应没有状态码且没有异常时回填 200，常规成功日志格式也没有信号字段。[AccessLogGlobalFilter.java:84](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/filter/AccessLogGlobalFilter.java#L84) [AccessLogGlobalFilter.java:107](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/filter/AccessLogGlobalFilter.java#L107) [AccessLogGlobalFilter.java:133](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/filter/AccessLogGlobalFilter.java#L133)
- **修复验收**　返回响应头前的取消有独立结果标识，已发送响应头后发生的断流也能从日志区分。

## Agent 运行时

### RUN-01 · P2 · 对话跨实例续传只能取回缓冲事件

- **现象**　流式对话断线后，重连命中另一实例时即使运行仍在继续，续传请求也会提前关闭。前端有限次数的重试用尽后可能报错，后台仍继续生成。
- **代码原因**　重连接口可从共享状态确认远端运行仍为 `RUNNING`，也能补发共享缓冲，但 `local == null` 时随即关闭流。前端只在收到终态后认为重连续传结束。[AgentRunCoordinator.java:453](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L453) [AgentRunCoordinator.java:473](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L473) [AgentRunCoordinator.java:486](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L486) [chat.ts:138](../cudx-agent-web/src/api/chat.ts#L138)
- **修复验收**　在两个实例间模拟断线续传，重连实例应持续接收新增事件直到终态，前端收到完整且无重复的结果。

### RUN-02 · P2 · 其他 Agent 的记忆占满召回池后，当前 Agent 拿不到自己的记忆

- **现象**　同一用户存在多组 Agent 记忆时，其他 Agent 的高权重记录可能占满候选池。当前 Agent 的专属记忆即使匹配用户问题，也无法参与排序。
- **代码原因**　先按用户、状态和重要度从数据库取前 40 条，再在内存筛选通用记忆与当前 Agent 记忆。适用范围过滤发生在候选限量之后。[MemoryServiceImpl.java:123](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L123) [MemoryServiceImpl.java:133](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L133)
- **修复验收**　数据库先限制当前 Agent 与通用记忆，再排序及限量。用超过 40 条其他 Agent 记忆验证当前 Agent 仍能召回相关条目。

## 公共框架

### EXP-01 · P2 · 多工作表名称规范化后重复会导致整个导出失败

- **现象**　调用公开的多工作表导出能力时，两个原始名称经过非法字符替换或长度截断后若相同，工作簿无法生成。
- **代码原因**　每张表独立执行 `sanitizeSheetName`，然后直接调用 POI 的 `createSheet`。没有在同一工作簿范围内处理规范化后的重名。[PoiExcelExporter.java:105](../cudx-framework/cudx-export-spring-boot-starter/src/main/java/com/cudx/cloud/export/core/PoiExcelExporter.java#L105) [PoiExcelExporter.java:150](../cudx-framework/cudx-export-spring-boot-starter/src/main/java/com/cudx/cloud/export/core/PoiExcelExporter.java#L150) [PoiExcelExporter.java:309](../cudx-framework/cudx-export-spring-boot-starter/src/main/java/com/cudx/cloud/export/core/PoiExcelExporter.java#L309)
- **修复验收**　同名、截断后同名及替换后同名的工作表都能得到唯一且合法的名称。

## 数据库部署

### DB-01 · P1 · 存量库升级后，两类角色授权可能因缺少新列而失败

- **现象**　已有库若在旧版本中初始化，且尚未单独迁移列名，新版本读写角色技能授权或 Agent 资产授权时会遇到 `created_by` 列缺失。新建空库使用新定义。
- **代码原因**　代码映射从 `granted_by` 改成 `created_by`，当前建表脚本在两张表的 `CREATE TABLE IF NOT EXISTS` 中更新列定义，未提供对应的存量表迁移。部署文档将该脚本配置为数据库首次启动时执行，手动重跑该建表语句也不会重命名已有列。[SysRoleSkillGrantEntity.java:26](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/entity/SysRoleSkillGrantEntity.java#L26) [RoleAssetGrantEntity.java:33](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/entity/RoleAssetGrantEntity.java#L33) [init.sql:236](../deploy/postgres/init.sql#L236) [init.sql:423](../deploy/postgres/init.sql#L423) [README.md:37](../deploy/quickstart/README.md#L37)
- **修复验收**　用有历史授权数据的旧 Schema 验证升级，保留授权及其操作人，升级后两类授权均可读写，并能重复执行迁移。

## 逐功能审查索引

「关联问题」中的编号指向前文详查结果。表中「—」表示本轮已核对该入口及其直接调用，暂无单列问题。页面表列出可见操作。接口表列出控制器声明的局部映射，路径按源码拼接，通常由框架再挂载 `/api/v1`。实现链接指向控制器直接调用的方法，部分调用链后续还有内部逻辑。

### 前端页面（32 个）

| 页面 | 功能 | 关联问题 |
| --- | --- | --- |
| [auth/login](../cudx-agent-web/src/views/auth/login/Index.vue) | 密码登录、令牌写入、登录后导航 | WEB-01 |
| [auth/callback](../cudx-agent-web/src/views/auth/callback/Index.vue) | 授权码交换、回调状态、登录后导航 | — |
| [auth/no-org](../cudx-agent-web/src/views/auth/no-org/Index.vue) | 刷新用户组织资料、退出 | — |
| [agent/chat](../cudx-agent-web/src/views/agent/chat/Index.vue) | 工作台资源初始化、历史会话、对话发送、取消、续传、记忆管理 | WEB-02、WEB-03、RUN-01、RUN-02 |
| [agent/apps](../cudx-agent-web/src/views/agent/apps/Index.vue) | 列表、基础信息、草稿、授权、发布、删除 | APP-01～03、DB-01 |
| [agent/prompts](../cudx-agent-web/src/views/agent/prompts/Index.vue) | 模板查询与编辑、版本创建、发布回滚、渲染预览 | — |
| [agent/skills](../cudx-agent-web/src/views/agent/skills/Index.vue) | 技能目录、详情、发起对话 | — |
| [agent/quotas](../cudx-agent-web/src/views/agent/quotas/Index.vue) | 配额规则、启停、用量台账、消耗明细 | — |
| [agent/traces](../cudx-agent-web/src/views/agent/traces/Index.vue) | 运行列表、看板、Span 详情、评测用例导出 | — |
| [model/provider](../cudx-agent-web/src/views/model/provider/Index.vue) | 供应商配置及探活、模型同步导入、启停、默认模型 | MOD-01 |
| [knowledge/base](../cudx-agent-web/src/views/knowledge/base/Index.vue) | 知识库增删和配置、文档上传、切片、检索调试 | — |
| [knowledge/eval](../cudx-agent-web/src/views/knowledge/eval/Index.vue) | 数据集、查询导入、实验、取消、删除、归因与对比 | RAG-01、RAG-02 |
| [system/user](../cudx-agent-web/src/views/system/user/Index.vue) | 用户列表、增删改、组织任职、角色绑定 | — |
| [system/role](../cudx-agent-web/src/views/system/role/Index.vue) | 角色列表、权限、数据范围、技能授权、删除 | DB-01 |
| [system/org](../cudx-agent-web/src/views/system/org/Index.vue) | 组织树、增删改、组织迁移 | — |
| [system/menu](../cudx-agent-web/src/views/system/menu/Index.vue) | 菜单树、菜单与按钮增删改、当前菜单更新 | — |
| [system/dict](../cudx-agent-web/src/views/system/dict/Index.vue) | 字典类型与选项、启停、删除、缓存刷新 | SYS-01 |
| [system/file](../cudx-agent-web/src/views/system/file/Index.vue) | 文件列表、上传、预览、下载、删除 | FILE-01 |
| [system/integration](../cudx-agent-web/src/views/system/integration/Index.vue) | 连接器与接口管理、探活、调试 | — |
| [system/integration-logs](../cudx-agent-web/src/views/system/integration-logs/Index.vue) | 调用日志、请求响应详情、重放 | INT-01 |
| [workflow/definitions](../cudx-agent-web/src/views/workflow/definitions/Index.vue) | 流程定义与画布、发布、启停、删除 | — |
| [workflow/start](../cudx-agent-web/src/views/workflow/start/Index.vue) | 已发布列表、表单元数据、提交发起 | WF-02 |
| [workflow/tasks](../cudx-agent-web/src/views/workflow/tasks/Index.vue) | 待办、已办、我发起、抄送、审批操作 | WF-01～03 |
| [workflow/instances](../cudx-agent-web/src/views/workflow/instances/Index.vue) | 实例列表与详情、终止、重试 | WF-02 |
| [jobs/list](../cudx-agent-web/src/views/jobs/list/Index.vue) | 任务列表、新增编辑、启停、执行器 | JOB-01 |
| [jobs/logs](../cudx-agent-web/src/views/jobs/logs/Index.vue) | 执行日志、终止实例 | — |
| [audit/overview](../cudx-agent-web/src/views/audit/overview/Index.vue) | 统计、异常告警、哈希校验、归档 | AUD-01 |
| [audit/data-changes](../cudx-agent-web/src/views/audit/data-changes/Index.vue) | 数据变更筛选、详情、导出 | AUD-01 |
| [audit/login-logs](../cudx-agent-web/src/views/audit/login-logs/Index.vue) | 登录日志、详情、导出、会话策略 | — |
| [audit/agent-traces](../cudx-agent-web/src/views/audit/agent-traces/Index.vue) | Agent 审计筛选、会话时间轴、导出 | AUD-01 |
| [common/iframe](../cudx-agent-web/src/views/common/iframe/Index.vue) | 嵌入链接、刷新 | — |
| [common/dynamic](../cudx-agent-web/src/views/common/dynamic/Index.vue) | 动态菜单占位与路由元数据 | — |

## 后端 HTTP 功能（276 项）

### Agent 运行时（cudx-agent-runtime）

**AgentChatController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [中止流式对话任务](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/AgentChatController.java#L48) | `POST /chat/{runId}/cancel` | [`AgentChatService.cancelRun`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentChatServiceImpl.java#L195) | — |
| [发起 SSE 流式对话](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/AgentChatController.java#L63) | `POST /chat/stream` | [`AgentChatService.streamChat`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentChatServiceImpl.java#L218) | WEB-03、RUN-02 |
| [断线重连续传 SSE 对话流](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/AgentChatController.java#L77) | `GET /chat/{runId}/stream` | [`AgentChatService.reconnectRun`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentChatServiceImpl.java#L207) | RUN-01 |

**AgentTraceController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询 Agent 运行轨迹列表](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/AgentTraceController.java#L46) | `GET /traces/runs` | [`AgentTraceQueryService.pageRuns`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentTraceQueryServiceImpl.java#L65) | — |
| [查询单次 Run 详情与 Span 瀑布树](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/AgentTraceController.java#L59) | `GET /traces/runs/{runId}` | [`AgentTraceQueryService.getRunDetail`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentTraceQueryServiceImpl.java#L86) | — |
| [查询运行监控大盘聚合指标与趋势](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/AgentTraceController.java#L73) | `GET /traces/metrics` | [`AgentTraceQueryService.getMetricsOverview`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentTraceQueryServiceImpl.java#L106) | — |
| [将运行轨迹一键转化为 Eval 评测用例](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/AgentTraceController.java#L89) | `POST /traces/runs/{runId}/export-eval-case` | [`AgentTraceQueryService.exportEvalCase`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/AgentTraceQueryServiceImpl.java#L186) | — |

**AiExecutionInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [执行内部统一 AI 调用](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/internal/AiExecutionInternalController.java#L38) | `POST /ai/internal/invoke` | [`UnifiedAiExecutionService.invoke`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/UnifiedAiExecutionServiceImpl.java#L146) | — |

**MemoryController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询我的长期记忆列表](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/MemoryController.java#L48) | `GET /memories` | [`MemoryService.listMyMemories`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L49) | — |
| [新增长期记忆](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/MemoryController.java#L57) | `POST /memories` | [`MemoryService.createMyMemory`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L67) | — |
| [编辑长期记忆](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/MemoryController.java#L66) | `PUT /memories/{id}` | [`MemoryService.updateMyMemory`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L93) | — |
| [删除长期记忆](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/MemoryController.java#L75) | `DELETE /memories/{id}` | [`MemoryService.deleteMyMemory`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L110) | — |

**NacosAiAssetController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询当前用户可用技能列表](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/NacosAiAssetController.java#L49) | `GET /ai-registry/skills` | [`RoleSkillAuthClient.resolveScope`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/security/RoleSkillAuthClient.java#L71)、[`NacosAiRegistryClient.listOnlineSkills`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/nacos/NacosAiRegistryClient.java#L83) | — |
| [查询管理端全量技能目录](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/NacosAiAssetController.java#L65) | `GET /ai-registry/admin/skills` | [`NacosAiRegistryClient.listOnlineSkills`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/nacos/NacosAiRegistryClient.java#L83) | — |
| [查询技能详情](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/NacosAiAssetController.java#L74) | `GET /ai-registry/skills/{name}` | [`RoleSkillAuthClient.resolveScope`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/security/RoleSkillAuthClient.java#L71)、[`NacosAiRegistryClient.getSkillDetail`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/nacos/NacosAiRegistryClient.java#L148) | — |
| [查询提示词模板列表](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/NacosAiAssetController.java#L88) | `GET /ai-registry/prompts` | [`NacosAiRegistryClient.listPrompts`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/nacos/NacosAiRegistryClient.java#L201) | — |
| [查询扩展工具服务列表](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/NacosAiAssetController.java#L97) | `GET /ai-registry/mcp` | [`NacosAiRegistryClient.listMcpServers`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/nacos/NacosAiRegistryClient.java#L248) | — |

**SessionController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询会话列表](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L57) | `GET /sessions` | [`SessionService.listSessions`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L56) | — |
| [创建新会话](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L64) | `POST /sessions` | [`SessionService.createSession`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L107) | — |
| [更新会话属性](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L74) | `PATCH /sessions/{id}` | [`SessionService.renameSession`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L224)、[`SessionService.updateSessionPin`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L246) | — |
| [切换会话绑定模型](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L89) | `PATCH /sessions/{id}/model` | [`SessionService.updateSessionModel`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L173) | — |
| [切换会话绑定 Agent 应用](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L97) | `PATCH /sessions/{id}/agent` | [`SessionService.updateSessionAgentApp`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L191) | — |
| [删除会话](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L106) | `DELETE /sessions/{id}` | [`SessionService.deleteSession`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L262) | — |
| [查询会话历史消息](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L114) | `GET /sessions/{id}/messages` | [`SessionService.listMessages`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L277) | WEB-02 |
| [查询会话 Token 消耗统计](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/SessionController.java#L121) | `GET /sessions/{id}/usage` | [`SessionService.getSessionTokenUsage`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/SessionServiceImpl.java#L68) | WEB-03 |

**ToolApprovalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询待人工确认的高危工具调用](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/ToolApprovalController.java#L54) | `GET /chat/tool-approvals/pending` | [`ToolExecutionGuard.listPendingApprovals`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/ToolExecutionGuard.java#L233) | — |
| [提交高危工具人工确认决策](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/controller/ToolApprovalController.java#L67) | `POST /chat/tool-approvals/{approvalId}/decision` | [`ToolExecutionGuard.submitDecision`](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/tool/ToolExecutionGuard.java#L262) | — |

### AI 管理（cudx-platform-admin）

**AgentAppController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询 Agent 应用列表](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L73) | `GET /agents` | [`AgentAppService.listApps`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L88) | — |
| [查询工作台可用 Agent 应用](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L80) | `GET /agents/workspace` | [`AgentAppService.listWorkspaceApps`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L110) | — |
| [查询 Agent 应用详情](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L87) | `GET /agents/{id}` | [`AgentAppService.getAppDetail`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L156) | — |
| [新建 Agent 应用](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L95) | `POST /agents` | [`AgentAppService.createApp`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L187) | — |
| [编辑 Agent 应用基础信息](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L105) | `PUT /agents/{id}` | [`AgentAppService.updateAppMeta`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L222) | — |
| [保存 Agent 应用草稿配置](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L115) | `PUT /agents/{id}/draft` | [`AgentAppService.saveDraft`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L251) | APP-01、APP-02 |
| [发布 Agent 应用新版本](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L140) | `POST /agents/{id}/publish` | [`AgentAppService.publishApp`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L300) | APP-01～03 |
| [删除 Agent 应用](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AgentAppController.java#L148) | `DELETE /agents/{id}` | [`AgentAppService.deleteApp`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L346) | — |

**AssetGrantController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询资产已授权角色](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AssetGrantController.java#L41) | `GET /grants/{assetType}/{assetId}` | [`AgentAppService.listAssetGrantRoles`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L366) | DB-01 |
| [更新资产角色授权](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/AssetGrantController.java#L50) | `PUT /grants/{assetType}/{assetId}` | [`AgentAppService.updateAssetGrants`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L383) | APP-01、DB-01 |

**AgentAppInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [按 ID 读取运行配置](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/AgentAppInternalController.java#L44) | `GET /agents/internal/{appId}/runtime` | [`AgentAppService.resolveRuntimeConfig`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L416) | — |
| [按编码读取运行配置](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/AgentAppInternalController.java#L58) | `GET /agents/internal/by-code/{appCode}/runtime` | [`AgentAppService.resolveRuntimeConfigByCode`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L443) | — |
| [列出已发布应用](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/AgentAppInternalController.java#L70) | `GET /agents/internal/published` | [`AgentAppService.listPublishedRuntimeConfigs`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L496) | — |
| [读取资产授权映射](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/AgentAppInternalController.java#L82) | `GET /agents/internal/grants/{assetType}` | [`AgentAppService.listAssetGrantMap`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/AgentAppServiceImpl.java#L527) | — |

**ModelInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [读取默认模型运行参数](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/ModelInternalController.java#L41) | `GET /models/internal/runtime/default` | [`ModelAdminService.resolveRuntimeConfig`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L490) | — |
| [按类型读取默认模型](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/ModelInternalController.java#L53) | `GET /models/internal/runtime/default-by-type` | [`ModelAdminService.resolveDefaultRuntimeConfigByType`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L508) | — |
| [按 ID 读取模型运行参数](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/ModelInternalController.java#L66) | `GET /models/internal/runtime/{id}` | [`ModelAdminService.resolveRuntimeConfig`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L490) | — |

**PromptInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [按编码读取已发布 Prompt](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/PromptInternalController.java#L45) | `GET /prompts/internal/by-code/{code}` | [`PromptService.getPublishedByCode`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L306) | — |
| [按版本读取 Prompt](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/PromptInternalController.java#L58) | `GET /prompts/internal/versions/{versionId}` | [`PromptService.getByVersionId`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L329) | — |
| [按上下文渲染 Prompt](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/PromptInternalController.java#L70) | `POST /prompts/internal/render` | [`PromptService.render`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L349) | — |

**TokenQuotaInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [解析对话配额](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/TokenQuotaInternalController.java#L37) | `GET /quotas/internal/effective/chat` | [`TokenQuotaService.resolveEffectiveChatQuota`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L323) | — |
| [解析工作流配额](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/TokenQuotaInternalController.java#L53) | `GET /quotas/internal/effective/workflow` | [`TokenQuotaService.resolveEffectiveWorkflowQuota`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L396) | — |
| [登记 Token 用量](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/internal/TokenQuotaInternalController.java#L64) | `POST /quotas/internal/usage` | [`TokenQuotaService.recordUsage`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L422) | — |

**ModelAdminController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询模型供应商列表](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L93) | `GET /models/providers` | [`ModelAdminService.listProviders`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L82) | — |
| [新增模型供应商](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L101) | `POST /models/providers` | [`ModelAdminService.createProvider`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L91) | — |
| [编辑模型供应商](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L110) | `PUT /models/providers/{id}` | [`ModelAdminService.updateProvider`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L119) | — |
| [切换模型供应商启用状态](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L119) | `PATCH /models/providers/{id}/enabled` | [`ModelAdminService.toggleProviderEnabled`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L141) | — |
| [模型供应商连通性探活](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L128) | `POST /models/providers/{id}/test` | [`ModelAdminService.testProviderConnection`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L155) | — |
| [删除模型供应商](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L136) | `DELETE /models/providers/{id}` | [`ModelAdminService.deleteProvider`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L197) | — |
| [同步本地模型列表](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L145) | `POST /models/providers/{id}/sync-ollama` | [`ModelAdminService.syncOllamaModels`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L318) | — |
| [拉取供应商远程模型列表](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L153) | `GET /models/providers/{id}/remote-models` | [`ModelAdminService.fetchRemoteModels`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L385) | — |
| [批量导入勾选的模型定义](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L161) | `POST /models/providers/{id}/import-models` | [`ModelAdminService.importModels`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L439) | — |
| [查询模型定义列表](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L182) | `GET /models/definitions` | [`ModelAdminService.listModels`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L212) | — |
| [新增模型定义](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L190) | `POST /models/definitions` | [`ModelAdminService.createModel`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L222) | — |
| [编辑模型定义](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L199) | `PUT /models/definitions/{id}` | [`ModelAdminService.updateModel`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L234) | MOD-01 |
| [切换模型启用状态](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L208) | `PATCH /models/definitions/{id}/enabled` | [`ModelAdminService.toggleModelEnabled`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L268) | — |
| [设为默认模型](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L217) | `POST /models/definitions/{id}/set-default` | [`ModelAdminService.setDefaultModel`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L284) | — |
| [删除模型定义](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/ModelAdminController.java#L226) | `DELETE /models/definitions/{id}` | [`ModelAdminService.deleteModel`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/ModelAdminServiceImpl.java#L301) | — |

**PromptAdminController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询 Prompt 模板列表](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L62) | `GET /prompts` | [`PromptService.listTemplates`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L70) | — |
| [新建 Prompt 模板](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L70) | `POST /prompts` | [`PromptService.createTemplate`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L113) | — |
| [编辑 Prompt 模板](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L80) | `PUT /prompts/{id}` | [`PromptService.updateTemplate`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L165) | — |
| [删除 Prompt 模板](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L90) | `DELETE /prompts/{id}` | [`PromptService.deleteTemplate`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L180) | — |
| [查询 Prompt 版本历史](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L98) | `GET /prompts/{id}/versions` | [`PromptService.listVersions`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L193) | — |
| [新建 Prompt 版本](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L106) | `POST /prompts/{id}/versions` | [`PromptService.createVersion`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L224) | — |
| [发布或回滚 Prompt 版本](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L121) | `POST /prompts/{id}/versions/{versionId}/publish` | [`PromptService.publishVersion`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L268) | — |
| [在线变量渲染预览](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/PromptAdminController.java#L129) | `POST /prompts/preview` | [`PromptService.renderPreview`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/PromptServiceImpl.java#L291) | — |

**TokenQuotaController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询我的配额](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L50) | `GET /quotas/my` | [`TokenQuotaService.getMyQuota`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L306) | — |
| [分页查询配额规则](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L105) | `GET /quotas/policies` | [`TokenQuotaService.pagePolicies`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L78) | — |
| [创建配额规则](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L120) | `POST /quotas/policies` | [`TokenQuotaService.createPolicy`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L106) | — |
| [更新配额规则](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L131) | `PUT /quotas/policies/{id}` | [`TokenQuotaService.updatePolicy`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L147) | — |
| [切换配额状态](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L143) | `PUT /quotas/policies/{id}/status` | [`TokenQuotaService.togglePolicyStatus`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L199) | — |
| [删除配额规则](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L153) | `DELETE /quotas/policies/{id}` | [`TokenQuotaService.deletePolicy`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L219) | — |
| [查询用量台账](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L163) | `GET /quotas/ledger` | [`TokenQuotaService.pageLedger`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L233) | — |
| [查询用量明细](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/controller/TokenQuotaController.java#L180) | `GET /quotas/logs` | [`TokenQuotaService.pageUsageLogs`](../cudx-ai/cudx-platform-admin/src/main/java/com/cudx/cloud/admin/service/impl/TokenQuotaServiceImpl.java#L263) | — |

### 检索（cudx-retrieval-service）

**DocumentController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [上传文档并解析建索](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/DocumentController.java#L46) | `POST /docs/upload` | [`KnowledgeBaseService.uploadAndIndexDocument`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L402) | — |
| [基于已上传文件对象触发解析建索](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/DocumentController.java#L55) | `POST /docs/ingest` | [`KnowledgeBaseService.ingestFromFileObject`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L417) | — |
| [查看文档切片列表](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/DocumentController.java#L62) | `GET /docs/{docId}/chunks` | [`KnowledgeBaseService.listChunks`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L311) | — |
| [删除文档及切片](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/DocumentController.java#L70) | `DELETE /docs/{docId}` | [`KnowledgeBaseService.deleteDocument`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L320) | — |

**KnowledgeBaseController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询知识库列表](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/KnowledgeBaseController.java#L73) | `GET /kb` | [`KnowledgeBaseService.listKnowledgeBases`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L140) | — |
| [新建知识库](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/KnowledgeBaseController.java#L81) | `POST /kb` | [`KnowledgeBaseService.createKnowledgeBase`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L159) | — |
| [更新知识库配置](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/KnowledgeBaseController.java#L93) | `PATCH /kb/{id}/config` | [`KnowledgeBaseService.updateKnowledgeBaseConfig`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L191) | — |
| [删除知识库](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/KnowledgeBaseController.java#L105) | `DELETE /kb/{id}` | [`KnowledgeBaseService.deleteKnowledgeBase`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L228) | — |
| [查询知识库文档清单](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/KnowledgeBaseController.java#L113) | `GET /kb/{id}/docs` | [`KnowledgeBaseService.listDocuments`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L241) | — |
| [分页查询知识库文档清单](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/KnowledgeBaseController.java#L120) | `GET /kb/{id}/docs/page` | [`KnowledgeBaseService.pageDocuments`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L248) | — |

**RagCapabilityController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询知识库解析与检索能力清单](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagCapabilityController.java#L36) | `GET /rag/capabilities` | [`RagCapabilityRegistry.listCapabilities`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/pipeline/RagCapabilityRegistry.java#L59) | — |

**RagEvalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询评测集](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L58) | `GET /rag/eval/datasets` | [`RagEvalService.pageDatasets`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L119) | — |
| [新建评测集](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L66) | `POST /rag/eval/datasets` | [`RagEvalService.createDataset`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L139) | — |
| [删除评测集](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L74) | `DELETE /rag/eval/datasets/{datasetId}` | [`RagEvalService.deleteDataset`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L166) | RAG-02 |
| [分页查询评测集 Query 条目](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L83) | `GET /rag/eval/datasets/{datasetId}/queries` | [`RagEvalService.pageQueries`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L193) | — |
| [批量导入评测 Query 条目](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L92) | `POST /rag/eval/datasets/{datasetId}/queries/import` | [`RagEvalService.importQueries`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L212) | — |
| [删除单条评测 Query 条目](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L101) | `DELETE /rag/eval/datasets/{datasetId}/queries/{queryId}` | [`RagEvalService.deleteQuery`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L258) | — |
| [分页查询评测实验批次](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L110) | `GET /rag/eval/runs` | [`RagEvalService.pageRuns`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L269) | — |
| [查询评测实验详情](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L118) | `GET /rag/eval/runs/{runId}` | [`RagEvalService.getRunDetail`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L289) | — |
| [发起异步评测实验](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L126) | `POST /rag/eval/runs` | [`RagEvalService.startRun`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L299) | RAG-01 |
| [取消评测实验](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L134) | `POST /rag/eval/runs/{runId}/cancel` | [`RagEvalService.cancelRun`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L384) | RAG-01 |
| [删除评测实验](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L142) | `DELETE /rag/eval/runs/{runId}` | [`RagEvalService.deleteRun`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L406) | RAG-02 |
| [分页查询实验 Query 评测明细](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L151) | `GET /rag/eval/runs/{runId}/results` | [`RagEvalService.pageResults`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L420) | — |
| [查询单条 Query 归因透视详情](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L160) | `GET /rag/eval/results/{resultId}` | [`RagEvalService.getResultDetail`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L466) | — |
| [人工复核归因与改标重算](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L168) | `PUT /rag/eval/results/{resultId}/review` | [`RagEvalService.reviewResult`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L475) | — |
| [两次评测实验 A/B 差异对比](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L177) | `GET /rag/eval/runs/diff` | [`RagEvalService.diffRuns`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L561) | — |
| [导出评测错误分析 JSONL](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RagEvalController.java#L185) | `GET /rag/eval/runs/{runId}/export` | [`RagEvalService.exportRunJsonl`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L575) | — |

**RetrievalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [本地文档混合检索](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RetrievalController.java#L68) | `POST /search/docs` | [`KnowledgeBaseService.hybridSearch`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L627) | — |
| [本地文档混合检索调试](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RetrievalController.java#L75) | `POST /search/docs/debug` | [`KnowledgeBaseService.hybridSearchDetailed`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/KnowledgeBaseServiceImpl.java#L643) | — |
| [联网搜索](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RetrievalController.java#L93) | `POST /search/web` | [`WebSearchService.searchWeb`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/WebSearchServiceImpl.java#L65) | — |
| [抓取网页正文](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/controller/RetrievalController.java#L101) | `POST /search/fetch` | [`WebSearchService.fetchWebPage`](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/WebSearchServiceImpl.java#L115) | — |

### 网关（cudx-gateway）

**CryptoPublicKeyController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [获取网关传输加密公钥](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/crypto/CryptoPublicKeyController.java#L36) | `GET /api/v1/crypto/public-key` | [`GatewayRsaKeyManager.getPublicKey`](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/crypto/GatewayRsaKeyManager.java#L77) | — |

### 审计（cudx-audit-service）

**AuditController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [审计统计看板概览](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L73) | `GET /audit/dashboard` | [`AuditService.getDashboardStats`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L283) | — |
| [分页查询数据变更审计日志](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L86) | `GET /audit/data-changes` | [`AuditService.queryDataChanges`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L228) | — |
| [分页查询 Agent 专属审计轨迹](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L99) | `GET /audit/agent-traces` | [`AuditService.queryAgentTraces`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L245) | — |
| [按会话查询 Agent 全链路时间轴](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L112) | `GET /audit/agent-traces/session/{sessionId}` | [`AuditService.getSessionTimeline`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L262) | — |
| [防篡改哈希链完整性校验](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L124) | `GET /audit/integrity/verify` | [`AuditService.verifyIntegrity`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L349) | AUD-01 |
| [分页查询实时异常告警](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L140) | `GET /audit/alerts` | [`AuditService.queryAlerts`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L363) | — |
| [处置异常告警（确认/解决/忽略）](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L159) | `POST /audit/alerts/{id}/handle` | [`AuditService.handleAlert`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L378) | — |
| [查询冷热分离归档历史记录](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L176) | `GET /audit/archives` | [`AuditService.listArchiveLogs`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L388) | — |
| [手动触发冷热分离归档](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L189) | `POST /audit/archives/run` | [`AuditService.runArchive`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L401) | — |
| [带水印合规导出数据变更日志（XLSX/JSON）](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L205) | `GET /audit/data-changes/export` | [`AuditService.exportDataChanges`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L413) | — |
| [带水印合规导出 Agent 审计轨迹（XLSX/JSON）](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L221) | `GET /audit/agent-traces/export` | [`AuditService.exportAgentTraces`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L432) | — |
| [分页查询登录审计日志](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L237) | `GET /audit/login-logs` | [`AuditService.queryLoginLogs`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L487) | — |
| [带水印合规导出登录审计日志（XLSX/JSON）](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditController.java#L250) | `GET /audit/login-logs/export` | [`AuditService.exportLoginLogs`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L505) | — |

**AuditPolicyController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询审计告警与保留策略](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditPolicyController.java#L44) | `GET /audit/policy` | [`AuditPolicyService.getEffectivePolicy`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/AuditPolicyService.java#L123) | — |
| [更新审计告警与保留策略](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/AuditPolicyController.java#L57) | `PUT /audit/policy` | [`AuditPolicyService.savePolicy`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/AuditPolicyService.java#L144) | — |

**AuditInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [追加写入数据变更审计](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/internal/AuditInternalController.java#L43) | `POST /audit/internal/data-changes` | [`AuditService.recordDataChange`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L133) | AUD-01 |
| [追加写入 Agent 审计事件](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/internal/AuditInternalController.java#L55) | `POST /audit/internal/agent-events` | [`AuditService.recordAgentEvent`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L177) | AUD-01 |
| [追加写入登录审计事件](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/controller/internal/AuditInternalController.java#L67) | `POST /audit/internal/login-events` | [`AuditService.recordLoginEvent`](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditServiceImpl.java#L451) | — |

### 认证（cudx-auth-service）

**AuthFacadeController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [账号密码登录（签发 OAuth2 RS256 双令牌）](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/controller/AuthFacadeController.java#L82) | `POST /auth/login` | [`AuthFacadeService.login`](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L155) | — |
| [刷新 OAuth2 访问令牌](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/controller/AuthFacadeController.java#L94) | `POST /auth/refresh` | [`AuthFacadeService.refresh`](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L272) | AUTH-01 |
| [切换当前激活组织身份（换签 OAuth2 令牌）](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/controller/AuthFacadeController.java#L108) | `POST /auth/switch-org` | [`AuthFacadeService.switchOrg`](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L223) | AUTH-01 |
| [退出登录并撤销 Redis 会话](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/controller/AuthFacadeController.java#L130) | `POST /auth/logout` | [`AuthFacadeService.logout`](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L308) | — |
| [强制下线指定用户的全部活跃会话](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/controller/AuthFacadeController.java#L147) | `DELETE /auth/sessions/{userId}` | [`AuthFacadeService.kickOutUser`](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/impl/AuthFacadeServiceImpl.java#L452) | — |

**AuthSessionPolicyController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询登录会话令牌有效期策略](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/controller/AuthSessionPolicyController.java#L40) | `GET /auth/sessions/policy` | [`AuthSessionPolicyService.getPolicy`](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/AuthSessionPolicyService.java#L74) | — |
| [更新登录会话令牌有效期策略](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/controller/AuthSessionPolicyController.java#L53) | `PUT /auth/sessions/policy` | [`AuthSessionPolicyService.updatePolicy`](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/AuthSessionPolicyService.java#L90) | — |

### 文件（cudx-file-service）

**FileController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [中转上传文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L102) | `POST /files/upload` | [`FileStorageService.upload`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L150) | — |
| [申请预签名直传地址](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L118) | `POST /files/presign/upload` | [`FileStorageService.createPresignedUpload`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L226) | — |
| [确认预签名直传完成](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L131) | `POST /files/{id}/confirm` | [`FileStorageService.confirmPresignedUpload`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L350) | — |
| [获取预签名下载链接](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L145) | `GET /files/{id}/presign-download` | [`FileStorageService.getPresignedDownloadUrl`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L383) | — |
| [流式下载文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L161) | `GET /files/{id}/download` | [`FileStorageService.downloadStream`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L495) | — |
| [流式预览文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L184) | `GET /files/{id}/preview` | [`FileStorageService.downloadStream`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L495) | — |
| [生成同源临时分享链接](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L210) | `POST /files/{id}/share-link` | [`FileStorageService.createShareLink`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L408) | — |
| [临时分享链接免登录访问](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L225) | `GET /files/share/{ticket}` | [`FileStorageService.downloadSharedStream`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L442) | — |
| [公开文件免登录访问](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L249) | `GET /files/public/{id}` | [`FileStorageService.downloadPublicStream`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L505) | — |
| [分页查询文件列表](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L274) | `GET /files` | [`FileStorageService.pageFiles`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L528) | — |
| [查询文件详情](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L286) | `GET /files/{id}` | [`FileStorageService.getFile`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L567) | — |
| [删除文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/FileController.java#L299) | `DELETE /files/{id}` | [`FileStorageService.deleteFile`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L577) | FILE-01 |

**FileInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [绑定文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/internal/FileInternalController.java#L47) | `POST /files/internal/relations/bind` | [`FileBizRelationService.bindFiles`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileBizRelationServiceImpl.java#L66) | — |
| [替换已绑定文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/internal/FileInternalController.java#L58) | `PUT /files/internal/relations/replace` | [`FileBizRelationService.replaceFiles`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileBizRelationServiceImpl.java#L121) | — |
| [解除文件绑定](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/internal/FileInternalController.java#L69) | `POST /files/internal/relations/unbind` | [`FileBizRelationService.unbindFiles`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileBizRelationServiceImpl.java#L163) | — |
| [按业务对象查询文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/internal/FileInternalController.java#L84) | `GET /files/internal/relations` | [`FileBizRelationService.listByBiz`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileBizRelationServiceImpl.java#L187) | — |
| [批量查询业务文件](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/internal/FileInternalController.java#L100) | `POST /files/internal/relations/batch-query` | [`FileBizRelationService.batchListByBizIds`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileBizRelationServiceImpl.java#L210) | — |

**FileObjectInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询内部文件元数据](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/internal/FileObjectInternalController.java#L46) | `GET /files/internal/objects/{id}` | [`FileStorageService.getFile`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L567) | — |
| [下载文件内容](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/controller/internal/FileObjectInternalController.java#L57) | `GET /files/internal/objects/{id}/bytes` | [`FileStorageService.downloadStream`](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L495) | — |

### 外部集成（cudx-integration-service）

**IntegrationEndpointController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询外部接口定义](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationEndpointController.java#L46) | `GET /integration/endpoints` | [`IntegrationService.pageEndpoints`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L291) | — |
| [查询启用中的外部接口摘要（供流程设计器等选择）](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationEndpointController.java#L60) | `GET /integration/endpoints/enabled` | [`IntegrationService.listEnabledEndpoints`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L317) | — |
| [创建外部接口定义](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationEndpointController.java#L75) | `POST /integration/endpoints` | [`IntegrationService.createEndpoint`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L357) | — |
| [更新外部接口定义](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationEndpointController.java#L82) | `PUT /integration/endpoints/{id}` | [`IntegrationService.updateEndpoint`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L391) | — |
| [删除外部接口定义](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationEndpointController.java#L89) | `DELETE /integration/endpoints/{id}` | [`IntegrationService.deleteEndpoint`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L420) | — |
| [在线调试外部接口](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationEndpointController.java#L97) | `POST /integration/endpoints/{id}/debug` | [`IntegrationService.debugEndpoint`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L427) | — |

**IntegrationLogController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询外部接口调用日志](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationLogController.java#L39) | `GET /integration/logs` | [`IntegrationService.pageLogs`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L469) | — |
| [按原参数重放调用记录](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationLogController.java#L54) | `POST /integration/logs/{id}/retry` | [`IntegrationService.retryLog`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L500) | INT-01 |

**IntegrationSystemController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询外部系统连接器列表](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationSystemController.java#L42) | `GET /integration/systems` | [`IntegrationService.listSystems`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L105) | — |
| [创建外部系统连接器](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationSystemController.java#L49) | `POST /integration/systems` | [`IntegrationService.createSystem`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L138) | — |
| [更新外部系统连接器](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationSystemController.java#L56) | `PUT /integration/systems/{id}` | [`IntegrationService.updateSystem`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L177) | — |
| [删除外部系统连接器](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationSystemController.java#L63) | `DELETE /integration/systems/{id}` | [`IntegrationService.deleteSystem`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L222) | — |
| [测试外部系统连接与鉴权](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/IntegrationSystemController.java#L71) | `POST /integration/systems/{id}/test` | [`IntegrationService.testSystemConnection`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L239) | — |

**IntegrationInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [内部微服务代理调用外部接口](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/internal/IntegrationInternalController.java#L39) | `POST /integration/internal/invoke` | [`IntegrationService.invoke`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L445) | — |
| [查询指定租户启用中的外部接口摘要列表](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/controller/internal/IntegrationInternalController.java#L54) | `GET /integration/internal/endpoints` | [`IntegrationService.listEnabledEndpoints`](../cudx-platform/cudx-integration-service/src/main/java/com/cudx/cloud/integration/service/impl/IntegrationServiceImpl.java#L317) | — |

### 任务调度（cudx-job-service）

**JobInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [处理任务执行结果回调](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/internal/JobInternalController.java#L50) | `POST /jobs/internal/callback` | [`CudxJobExecutorProperties.getAccessToken`](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/config/CudxJobExecutorProperties.java#L29)、[`JobLogService.handleCallback`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobLogServiceImpl.java#L135) | — |

**JobInfoController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询定时任务列表](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L57) | `GET /jobs` | [`JobInfoService.page`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L73) | — |
| [查询定时任务详情](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L70) | `GET /jobs/{id}` | [`JobInfoService.getById`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L99) | — |
| [新增定时任务](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L83) | `POST /jobs` | [`JobInfoService.create`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L114) | — |
| [编辑定时任务](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L97) | `PUT /jobs/{id}` | [`JobInfoService.update`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L156) | — |
| [删除定时任务](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L113) | `DELETE /jobs/{id}` | [`JobInfoService.delete`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L196) | — |
| [启动定时任务](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L127) | `POST /jobs/{id}/start` | [`JobInfoService.start`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L204) | — |
| [暂停定时任务](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L140) | `POST /jobs/{id}/stop` | [`JobInfoService.stop`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L229) | JOB-01 |
| [手动触发一次定时任务](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L154) | `POST /jobs/{id}/trigger` | [`JobInfoService.triggerOnce`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L247) | — |
| [预览未来触发时间](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L173) | `GET /jobs/next-trigger-times` | [`JobInfoService.previewNextTimes`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L255) | — |
| [查询在线执行器与处理器清单](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobInfoController.java#L189) | `GET /jobs/executors` | [`JobInfoService.listExecutors`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobInfoServiceImpl.java#L260) | — |

**JobLogController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询任务执行日志](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobLogController.java#L49) | `GET /jobs/logs` | [`JobLogService.page`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobLogServiceImpl.java#L68) | — |
| [查询任务执行日志详情](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobLogController.java#L62) | `GET /jobs/logs/{id}` | [`JobLogService.getById`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobLogServiceImpl.java#L110) | — |
| [终止运行中的任务实例](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobLogController.java#L75) | `POST /jobs/logs/{id}/kill` | [`JobLogService.kill`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobLogServiceImpl.java#L202) | — |
| [清理历史执行日志](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/controller/JobLogController.java#L88) | `DELETE /jobs/logs/clean` | [`JobLogService.cleanBeforeDays`](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/service/impl/JobLogServiceImpl.java#L223) | — |

### 通知（cudx-notify-service）

**NotifyInternalController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [同步发送站内信](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/internal/NotifyInternalController.java#L42) | `POST /notify/internal/send` | [`NotifyService.persistAndDispatch`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L90) | MSG-01、MSG-02 |
| [内部查询未读数量](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/internal/NotifyInternalController.java#L54) | `GET /notify/internal/unread-count/{userId}` | [`NotifyService.countUnread`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L246) | — |

**NotifyController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询我的站内信](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/NotifyController.java#L78) | `GET /notify/inbox` | [`NotifyService.pageInbox`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L170) | — |
| [查询我的未读站内信数量](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/NotifyController.java#L90) | `GET /notify/unread-count` | [`NotifyService.countUnread`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L246) | — |
| [标记单条站内信为已读](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/NotifyController.java#L104) | `POST /notify/{recipientRecordId}/read` | [`NotifyService.markRead`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L267) | — |
| [全部标记为已读](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/NotifyController.java#L117) | `POST /notify/read-all` | [`NotifyService.markAllRead`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L290) | — |
| [删除单条站内信](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/NotifyController.java#L131) | `DELETE /notify/{recipientRecordId}` | [`NotifyService.deleteRecipient`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L312) | — |
| [发送站内信（异步队列投递）](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/NotifyController.java#L146) | `POST /notify/send` | `NoticeSender.send` | MSG-01～03 |
| [订阅站内信实时推送（SSE）](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/controller/NotifyController.java#L188) | `GET /notify/stream` | [`NotifyService.countUnread`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L246)、[`NotifySseHub.subscribe`](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/push/NotifySseHub.java#L55) | — |

### 系统管理（cudx-system-service）

**AuthController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [用户名密码登录](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/AuthController.java#L59) | `POST /auth/login` | [`SystemAuthService.login`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemAuthServiceImpl.java#L136) | — |
| [获取当前登录用户信息](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/AuthController.java#L72) | `GET /auth/me` | [`SystemAuthService.getUserProfile`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemAuthServiceImpl.java#L279) | — |
| [修改当前用户密码](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/AuthController.java#L96) | `POST /auth/password` | [`SystemAuthService.changePassword`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemAuthServiceImpl.java#L356) | — |

**SystemInternalAuthController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [按用户名读取登录身份](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalAuthController.java#L65) | `GET /system/internal/auth/user/{username}` | [`SystemAuthService.loadUserAuthByUsername`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemAuthServiceImpl.java#L189) | — |
| [按用户和组织读取身份](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalAuthController.java#L78) | `GET /system/internal/auth/user-id/{userId}` | [`SystemAuthService.loadUserAuthByUserIdAndOrg`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemAuthServiceImpl.java#L251) | — |
| [获取用户画像](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalAuthController.java#L93) | `GET /system/internal/auth/profile/{userId}` | [`SystemAuthService.getUserProfile`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemAuthServiceImpl.java#L279) | — |
| [查询活跃用户 ID](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalAuthController.java#L106) | `GET /system/internal/auth/active-user-ids` | [`SystemUserService.listActiveUserIds`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L267) | — |
| [解析授权范围快照](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalAuthController.java#L120) | `GET /system/internal/auth/scope-snapshot` | [`SystemAuthService.resolveAuthScopeSnapshot`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemAuthServiceImpl.java#L407) | — |
| [读取组织集合](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalAuthController.java#L135) | `GET /system/internal/auth/org-set/{tenantId}/{refId}` | [`AuthScopeCacheService.getOrgSet`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/AuthScopeCacheServiceImpl.java#L148) | — |
| [解析允许使用的技能](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalAuthController.java#L151) | `GET /system/internal/auth/roles/allowed-skills` | [`SystemRoleService.resolveAllowedSkills`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemRoleServiceImpl.java#L478) | — |

**SystemInternalDictController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询启用字典项](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalDictController.java#L44) | `GET /system/internal/dicts/{dictCode}` | [`SystemDictService.listActiveItems`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L362) | SYS-01 |
| [批量查询启用字典项](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalDictController.java#L59) | `GET /system/internal/dicts/batch` | [`SystemDictService.batchListActiveItems`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L379) | SYS-01 |

**SystemInternalParticipantController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [解析业务参与者](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/internal/SystemInternalParticipantController.java#L110) | `POST /system/internal/participants/resolve` | `SysUserAssignmentMapper.selectList`、`SysOrgMapper.selectList`、`SysUserMapper.selectList` | — |

**SystemDictController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询字典类型](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L60) | `GET /system/dicts/types` | [`SystemDictService.pageTypes`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L88) | — |
| [新增字典类型](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L73) | `POST /system/dicts/types` | [`SystemDictService.createType`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L127) | — |
| [编辑字典类型](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L87) | `PUT /system/dicts/types/{id}` | [`SystemDictService.updateType`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L164) | SYS-01 |
| [级联删除字典类型](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L103) | `DELETE /system/dicts/types/{id}` | [`SystemDictService.deleteTypeCascade`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L211) | — |
| [查询字典项列表](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L118) | `GET /system/dicts/types/{dictCode}/items` | [`SystemDictService.listItems`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L231) | — |
| [新增字典项](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L136) | `POST /system/dicts/types/{dictCode}/items` | [`SystemDictService.createItem`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L251) | — |
| [编辑字典项](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L153) | `PUT /system/dicts/items/{id}` | [`SystemDictService.updateItem`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L301) | SYS-01 |
| [删除字典项](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L169) | `DELETE /system/dicts/items/{id}` | [`SystemDictService.deleteItem`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L350) | — |
| [刷新字典缓存](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L182) | `POST /system/dicts/cache/refresh` | [`SystemDictService.refreshCache`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L395) | — |
| [查询单个字典启用数据（业务消费端）](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L194) | `GET /system/dicts/data/{dictCode}` | [`SystemDictService.listActiveItems`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L362) | SYS-01 |
| [批量查询字典启用数据（业务消费端）](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemDictController.java#L206) | `GET /system/dicts/data/batch` | [`SystemDictService.batchListActiveItems`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemDictServiceImpl.java#L379) | SYS-01 |

**SystemMenuController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询完整菜单与按钮权限树](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemMenuController.java#L79) | `GET /system/menus` | [`SystemMenuService.listFullMenuTree`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemMenuServiceImpl.java#L118) | — |
| [新增菜单或按钮权限节点](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemMenuController.java#L92) | `POST /system/menus` | [`SystemMenuService.createMenu`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemMenuServiceImpl.java#L190) | — |
| [更新菜单或按钮权限节点](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemMenuController.java#L106) | `PUT /system/menus/{id}` | [`SystemMenuService.updateMenu`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemMenuServiceImpl.java#L286) | — |
| [删除菜单或按钮权限节点](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemMenuController.java#L137) | `DELETE /system/menus/{id}` | [`SystemMenuService.deleteMenu`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemMenuServiceImpl.java#L355) | — |

**SystemOrgController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询组织机构树](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemOrgController.java#L49) | `GET /system/orgs` | [`SystemOrgService.listOrgTree`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemOrgServiceImpl.java#L112) | — |
| [新增组织机构](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemOrgController.java#L65) | `POST /system/orgs` | [`SystemOrgService.createOrg`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemOrgServiceImpl.java#L176) | — |
| [更新组织机构](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemOrgController.java#L79) | `PUT /system/orgs/{id}` | [`SystemOrgService.updateOrg`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemOrgServiceImpl.java#L240) | — |
| [删除组织机构](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemOrgController.java#L95) | `DELETE /system/orgs/{id}` | [`SystemOrgService.deleteOrg`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemOrgServiceImpl.java#L331) | — |

**SystemRoleController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询角色列表](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemRoleController.java#L87) | `GET /roles` | [`SystemRoleService.listRoles`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemRoleServiceImpl.java#L136) | DB-01 |
| [新增系统角色](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemRoleController.java#L100) | `POST /roles` | [`SystemRoleService.createRole`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemRoleServiceImpl.java#L201) | — |
| [更新角色数据权限范围](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemRoleController.java#L116) | `PUT /roles/{roleCode}/data-scope` | [`SystemRoleService.updateRoleDataScope`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemRoleServiceImpl.java#L284) | — |
| [更新角色功能与菜单权限](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemRoleController.java#L133) | `PUT /roles/{roleCode}/permissions` | [`SystemRoleService.updateRolePermissions`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemRoleServiceImpl.java#L338) | — |
| [更新角色技能白名单](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemRoleController.java#L151) | `PUT /roles/{roleCode}/skills` | [`SystemRoleService.updateRoleSkills`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemRoleServiceImpl.java#L388) | DB-01 |
| [删除系统角色](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemRoleController.java#L168) | `DELETE /roles/{roleCode}` | [`SystemRoleService.deleteRole`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemRoleServiceImpl.java#L429) | — |

**SystemUserController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询用户列表](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L106) | `GET /system/users` | [`SystemUserService.pageUsers`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L147) | — |
| [查询选人下拉选项列表](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L121) | `GET /system/users/options` | [`SystemUserService.listUserOptions`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L292) | — |
| [新增系统用户](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L139) | `POST /system/users` | [`SystemUserService.createUser`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L328) | — |
| [更新用户信息](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L155) | `PUT /system/users/{id}` | [`SystemUserService.updateUser`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L405) | — |
| [更新用户多组织任职关系](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L175) | `PUT /system/users/{id}/assignments` | [`SystemUserService.updateUserAssignments`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L494) | — |
| [更新用户角色绑定](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L192) | `PUT /system/users/{id}/roles` | [`SystemUserService.updateUserRoles`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L462) | — |
| [删除系统用户](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L209) | `DELETE /system/users/{id}` | [`SystemUserService.deleteUser`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemUserServiceImpl.java#L672) | — |
| [查询系统全量权限字典](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/controller/SystemUserController.java#L225) | `GET /system/permissions` | [`SystemMenuService.listPermissions`](../cudx-platform/cudx-system-service/src/main/java/com/cudx/cloud/system/service/impl/SystemMenuServiceImpl.java#L99) | — |

### 工作流（cudx-workflow-service）

**WorkflowDefinitionController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [分页查询流程定义列表](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L46) | `GET /workflow/definitions` | [`WorkflowDefinitionService.pageDefinitions`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L72) | — |
| [查询已发布可用流程列表](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L59) | `GET /workflow/definitions/published` | [`WorkflowDefinitionService.listPublished`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L97) | — |
| [查询流程定义详情](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L66) | `GET /workflow/definitions/{id}` | [`WorkflowDefinitionService.getById`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L108) | — |
| [新增流程定义](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L74) | `POST /workflow/definitions` | [`WorkflowDefinitionService.create`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L129) | — |
| [更新流程定义基本信息](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L81) | `PUT /workflow/definitions/{id}` | [`WorkflowDefinitionService.update`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L179) | — |
| [保存流程画布与动态表单草稿](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L88) | `PUT /workflow/definitions/{id}/graph` | [`WorkflowDefinitionService.saveGraph`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L200) | — |
| [发布流程新版本](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L95) | `POST /workflow/definitions/{id}/publish` | [`WorkflowDefinitionService.publish`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L219) | — |
| [切换流程启停状态](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L102) | `PUT /workflow/definitions/{id}/status` | [`WorkflowDefinitionService.toggleStatus`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L248) | — |
| [删除流程定义](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L109) | `DELETE /workflow/definitions/{id}` | [`WorkflowDefinitionService.delete`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L267) | — |

**WorkflowListenerController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [查询注册中心可用业务微服务列表](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowListenerController.java#L39) | `GET /workflow/listeners/services` | [`WorkflowListenerDispatcher.listRegisteredServices`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L156) | — |
| [查询指定业务微服务注册的 @WorkflowListener 列表](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowListenerController.java#L46) | `GET /workflow/listeners/services/{serviceName}/handlers` | [`WorkflowListenerDispatcher.listServiceHandlers`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L175) | — |
| [查询外部接口集成中心已启用的外部接口列表](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowListenerController.java#L53) | `GET /workflow/listeners/integration-endpoints` | [`WorkflowListenerDispatcher.listIntegrationEndpoints`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L240) | — |
| [查询指定流程实例的业务监听执行日志（仅流程监控查看）](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowListenerController.java#L61) | `GET /workflow/listeners/logs` | [`WorkflowListenerDispatcher.listLogsByInstance`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L258) | — |
| [重试失败的业务监听执行记录](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowListenerController.java#L69) | `POST /workflow/listeners/logs/{logId}/retry` | [`WorkflowListenerDispatcher.retryLog`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L275) | — |

**WorkflowRuntimeController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [获取流程已发布版本的发起表单元数据与字段权限](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L49) | `GET /workflow/definitions/{id}/start-meta` | [`WorkflowRuntimeService.getStartMeta`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L106) | — |
| [发起流程实例](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L57) | `POST /workflow/instances` | [`WorkflowRuntimeService.startInstance`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L135) | WF-02 |
| [分页查询全量流程实例（监控）](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L64) | `GET /workflow/instances` | [`WorkflowRuntimeService.pageInstances`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L191) | — |
| [分页查询我发起的流程实例](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L77) | `GET /workflow/instances/my` | [`WorkflowRuntimeService.pageMyStarted`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L206) | — |
| [查询流程实例完整详情（含画布、表单权限、轨迹与任务）](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L89) | `GET /workflow/instances/{id}` | [`WorkflowRuntimeService.getInstanceDetail`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L218) | — |
| [终止或撤回流程实例](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L98) | `POST /workflow/instances/{id}/terminate` | [`WorkflowRuntimeService.terminateInstance`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L272) | — |
| [对执行失败的流程实例从失败节点手动重试](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L110) | `POST /workflow/instances/{id}/retry` | [`WorkflowRuntimeService.retryFailedInstance`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L352) | — |
| [分页查询我的待办或已办任务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L116) | `GET /workflow/tasks/my` | [`WorkflowRuntimeService.pageMyTasks`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L317) | — |
| [办理人工审批任务（同意 / 驳回）](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L129) | `POST /workflow/tasks/{id}/handle` | [`WorkflowRuntimeService.handleTask`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L324) | WF-01～03 |
| [转办人工审批任务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L136) | `POST /workflow/tasks/{id}/transfer` | [`WorkflowRuntimeService.transferTask`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L331) | WF-01 |
| [对审批任务执行前加签 / 后加签](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L144) | `POST /workflow/tasks/{id}/add-sign` | [`WorkflowRuntimeService.addSignTask`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L338) | — |
| [将审批任务退回至指定历史节点](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L152) | `POST /workflow/tasks/{id}/return` | [`WorkflowRuntimeService.returnTask`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L345) | WF-03 |
| [分页查询抄送给我的流程记录](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L158) | `GET /workflow/cc/my` | [`WorkflowRuntimeService.pageMyCc`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L387) | — |
| [标记单条抄送记录为已读](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L169) | `POST /workflow/cc/{id}/read` | [`WorkflowRuntimeService.markCcRead`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L393) | — |
| [将我的全部抄送标记为已读](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L176) | `POST /workflow/cc/read-all` | [`WorkflowRuntimeService.markAllCcRead`](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L399) | — |

### 任务执行 SDK（cudx-job-api）

**CudxJobExecutorController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [运行任务处理器](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/CudxJobExecutorController.java#L60) | `POST /job-executor/run` | [`JobExecutionEngine.submit`](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/JobExecutionEngine.java#L78) | — |
| [中止运行任务](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/CudxJobExecutorController.java#L76) | `POST /job-executor/kill` | [`JobExecutionEngine.kill`](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/JobExecutionEngine.java#L131) | — |
| [列出任务处理器](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/CudxJobExecutorController.java#L91) | `GET /job-executor/handlers` | [`JobHandlerRegistry.listMeta`](../cudx-platform/cudx-platform-api/cudx-job-api/src/main/java/com/cudx/cloud/api/job/executor/JobHandlerRegistry.java#L118) | — |

### 工作流监听器 SDK（cudx-workflow-api）

**WorkflowListenerEndpointController**

| 功能 | 本地映射 | 直接调用或主要处理入口 | 关联问题 |
| --- | --- | --- | --- |
| [列出监听器处理器](../cudx-platform/cudx-platform-api/cudx-workflow-api/src/main/java/com/cudx/cloud/api/workflow/listener/WorkflowListenerEndpointController.java#L56) | `GET /workflow-listener/handlers` | 控制器内处理 | — |
| [调用监听器处理器](../cudx-platform/cudx-platform-api/cudx-workflow-api/src/main/java/com/cudx/cloud/api/workflow/listener/WorkflowListenerEndpointController.java#L68) | `POST /workflow-listener/invoke` | 控制器内处理 | — |

## 后台任务、公共能力与部署

| 模块 | 功能及检查点 | 关联问题 |
| --- | --- | --- |
| 前端 | 动态菜单映射及兜底页面，表格查询竞态隔离，访问令牌并发刷新。[viewComponentMap.ts:13](../cudx-agent-web/src/router/viewComponentMap.ts#L13) [CudxTable.vue:209](../cudx-agent-web/src/components/CudxTable.vue#L209) [http.ts:134](../cudx-agent-web/src/utils/http.ts#L134) | WEB-02 用于对照聊天历史的独立加载逻辑 |
| 网关 | JWT 验证、权威数据范围刷新与内部路由，入站字段解密，客户端地址提取，访问日志终止信号。[JwtAuthGlobalFilter.java:123](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/security/JwtAuthGlobalFilter.java#L123) [OAuth2JwtVerifier.java:1](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/security/OAuth2JwtVerifier.java#L1) [GatewayAuthScopeResolver.java:1](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/security/GatewayAuthScopeResolver.java#L1) [RequestFieldDecryptGlobalFilter.java:94](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/crypto/RequestFieldDecryptGlobalFilter.java#L94) [ClientIpGlobalFilter.java:54](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/filter/ClientIpGlobalFilter.java#L54) [AccessLogGlobalFilter.java:74](../cudx-gateway/src/main/java/com/cudx/cloud/gateway/filter/AccessLogGlobalFilter.java#L74) | GW-01 |
| 认证 | OAuth2 授权存取、访问会话登记与撤销、客户端令牌有效期配置。[RedisOAuth2AuthorizationService.java:85](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/security/RedisOAuth2AuthorizationService.java#L85) [OAuth2SessionService.java:50](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/security/OAuth2SessionService.java#L50) [OAuth2SessionService.java:103](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/security/OAuth2SessionService.java#L103) [AuthSessionPolicyService.java:90](../cudx-platform/cudx-auth-service/src/main/java/com/cudx/cloud/auth/service/AuthSessionPolicyService.java#L90) | AUTH-01 |
| Agent 运行时 | 运行缓冲与事件广播、跨实例取消及续传、启动巡检和定时恢复、记忆候选检索。[AgentRunCoordinator.java:333](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L333) [AgentRunCoordinator.java:453](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunCoordinator.java#L453) [AgentRunRecoveryScheduler.java:34](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/execution/AgentRunRecoveryScheduler.java#L34) [MemoryServiceImpl.java:123](../cudx-ai/cudx-agent-runtime/src/main/java/com/cudx/cloud/runtime/service/impl/MemoryServiceImpl.java#L123) | RUN-01、RUN-02 |
| 工作流 | 节点回调、同步变量回写、异步通知和事务边界。[WorkflowEngine.java:283](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowEngine.java#L283) [WorkflowListenerDispatcher.java:112](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowListenerDispatcher.java#L112) | WF-02 |
| 调度 | 预读与触发游标、延迟触发、超时回收、重试、执行端分发。[JobSchedulerEngine.java:234](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobSchedulerEngine.java#L234) [JobSchedulerEngine.java:277](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobSchedulerEngine.java#L277) [JobSchedulerEngine.java:330](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobSchedulerEngine.java#L330) [JobDispatcher.java:122](../cudx-platform/cudx-job-service/src/main/java/com/cudx/cloud/job/scheduler/JobDispatcher.java#L122) | JOB-01 |
| 通知 | 队列消费和 ACK、事务落库与幂等、在线通知分发。[NotifyStreamConsumer.java:90](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/mq/NotifyStreamConsumer.java#L90) [NotifyStreamConsumer.java:140](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/mq/NotifyStreamConsumer.java#L140) [NotifyServiceImpl.java:89](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L89) [NotifyServiceImpl.java:329](../cudx-platform/cudx-notify-service/src/main/java/com/cudx/cloud/notify/service/impl/NotifyServiceImpl.java#L329) | MSG-01～03 |
| 文件 | 存储对象与元数据关系、预签名确认及删除时引用计数。[FileStorageServiceImpl.java:226](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L226) [FileStorageServiceImpl.java:350](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L350) [FileStorageServiceImpl.java:575](../cudx-platform/cudx-file-service/src/main/java/com/cudx/cloud/file/service/impl/FileStorageServiceImpl.java#L575) | FILE-01 |
| 审计 | 数据变更采集后上报、审计链验证、归档与导出处理。[DataChangeAuditAspect.java:97](../cudx-platform/cudx-platform-api/cudx-audit-api/src/main/java/com/cudx/cloud/api/audit/aspect/DataChangeAuditAspect.java#L97) [AuditHashChainSupport.java:135](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditHashChainSupport.java#L135) [AuditArchiveExportSupport.java:1](../cudx-platform/cudx-audit-service/src/main/java/com/cudx/cloud/audit/service/impl/AuditArchiveExportSupport.java#L1) | AUD-01 |
| 检索 | 评测线程启动、Query 并发约束、完成与取消回写。[RagEvalServiceImpl.java:374](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L374) [RagEvalServiceImpl.java:602](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L602) [RagEvalServiceImpl.java:737](../cudx-ai/cudx-retrieval-service/src/main/java/com/cudx/cloud/retrieval/service/impl/RagEvalServiceImpl.java#L737) | RAG-01、RAG-02 |
| 公共框架 | 异步用户上下文、数据范围校验、审计字段填充、Excel 列解析及输出。[UserContextPropagationAutoConfiguration.java:42](../cudx-framework/cudx-common/src/main/java/com/cudx/cloud/common/config/UserContextPropagationAutoConfiguration.java#L42) [DataScopeValidator.java:35](../cudx-framework/cudx-common/src/main/java/com/cudx/cloud/common/security/DataScopeValidator.java#L35) [CudxAuditMetaObjectHandler.java:34](../cudx-framework/cudx-mybatis-spring-boot-starter/src/main/java/com/cudx/cloud/common/mybatis/handler/CudxAuditMetaObjectHandler.java#L34) [ExportColumnResolver.java:40](../cudx-framework/cudx-export-spring-boot-starter/src/main/java/com/cudx/cloud/export/core/ExportColumnResolver.java#L40) [PoiExcelExporter.java:105](../cudx-framework/cudx-export-spring-boot-starter/src/main/java/com/cudx/cloud/export/core/PoiExcelExporter.java#L105) | EXP-01 |
| 部署与业务聚合 | 空库初始化和存量授权表升级、业务聚合的 API 入口。[init.sql:236](../deploy/postgres/init.sql#L236) [init.sql:423](../deploy/postgres/init.sql#L423) [cudx-biz/pom.xml](../cudx-biz/pom.xml#L18) | DB-01 |

## 首次审查验证记录

| 检查 | 结果 |
| --- | --- |
| `mvn -B test-compile -DskipTests` | 后端全量 reactor 通过，编译主代码与测试代码 |
| `pnpm --dir cudx-agent-web run build` | 生产构建通过，Vite 报出大包体积警告 |
| `pnpm --dir cudx-agent-web run typecheck` | 失败，登录页与侧栏的品牌 PNG 导入共 2 处 TS2307，对应 WEB-01 |
| 前端单元测试 | 12 个测试文件、50 个测试通过 |
| `mvn -B test` | 520 个测试通过，38 个依赖 Docker 的 PostgreSQL 集成测试因本机无可用 Docker 环境跳过 |
| 运行中环境、并发行为及数据库升级验证 | 本轮未执行。对应场景已写入各条目的修复验收条件 |

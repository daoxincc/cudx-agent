# Workflow 逻辑与代码审查

## 第二十轮复查（基于 11792134）

### WF-63 · P1　并行审批退回上一级会误选同级分支（已修复）

在独立 PostgreSQL 中从发起入口创建“部门审批 → 并行 A、B → 全量汇聚 → 结束”。原实现按执行记录的先后顺序找上一级，B 选择退回时可能选中 A。原测试在退回后找不到部门审批待办。现在从已完成的上游人工节点和起点中选择，并按开始时间、执行记录 ID 统一排序。回归测试验证退回部门审批后，重新派发 A、B，两支通过后实例正常完结。

### WF-64 · P1　退回单个分支后无法重新集齐全量汇聚的入边（已修复）

退回会撤销其他待办。若从全量汇聚之后直接跳回分支 A，仅重走 A 无法补齐分支 B。设计器、任务页、发布与办理入口现在都排除无法重新触发全部必需入边的目标，同时排除网关、同级分支和非人工执行节点。任一汇聚仍保留可用的分支内目标。旧版配置若固定指向无效节点，需改为共同上游审批或开始节点后重新发布。

后端 201 项全部通过，其中 12 项为真实数据库测试。前端 53 项通过，含“上一级”和“自选退回”两组任务详情组件用例。类型检查、生产构建及 Git 差异检查通过。未连接开发库或生产库。

## 第十九轮复查（基于 8160ecf4）

### WF-62 · P2　部分状态更新可能覆盖无关字段（预防性修复）

继续排查工作流服务中的整行写入。退回清理汇聚变量、监听器回填变量、审批表单审计、终止实例及监听日志更新均已改成按列更新。原先的整行写入存在并发覆盖风险，本轮未复现生产数据丢失。终止回归测试直接检查更新字段，确认包含当前节点和结束时间，且不写表单和变量。

后端 199 项全部通过，失败、错误、跳过均为零。其中 11 项连接独立的本机 PostgreSQL 18.7，覆盖双事务重读、幂等发起、超时自动审批、受控动作回写恢复、终止和认领竞争等。前端工作流测试 51 项通过，类型检查和生产构建通过。未访问开发库或生产库，未向真实外部系统发送业务请求。

## 第十八轮复查（基于 e414e048）

### WF-61 · P2　回写恢复后仍显示上次失败信息（已修复）

通过真实数据库复现。将受控动作置于外部已确认但本地回写失败的状态，提交恢复操作，再模拟即时回写失败。恢复事务已将实例改为等待动作，数据库却仍保留先前的错误原因和结束时间。旧实现对实体赋空值后更新，实际 SQL 跳过了这些空字段。

恢复流程现在按失败状态定向更新，显式清除旧错误和结束时间，若状态已变化则回滚本次恢复。兄弟分支重新派发、重试、等待与完结统一按引擎负责的状态列更新。新增集成测试从恢复入口检查数据库中的状态和两个空字段。工作流后端 199 项通过，含 11 项真实数据库测试。

## 第十七轮复查（基于 2407256f）

### WF-60 · P1　获取实例锁后重读仍返回加锁前的任务快照（已修复）

在真实 PostgreSQL 18.7 上开启外层事务读取待办，再用独立事务清除截止时间并提交。原事务获得实例排他锁后，按同一主键查询仍返回旧截止时间。数据库日志确认更新和加锁均成功，第二次查询命中了事务内的旧缓存。该问题影响依赖锁后重读的审批、转办、加签、退回和超时处理。WF-59 新增的写入条件仍保留，避免重读之后又发生变更。

已将实例锁和监听事件锁、受控动作及回写事件的行锁查询设置为执行前清理缓存、禁止复用查询结果。普通查询的缓存配置不变。补充的双事务回归验证加锁后能看到空截止时间，流程保持待办，随后满足超时条件时可推进至完结。实例锁路径已实测，其他同类锁同步防护。

## 第十六轮复查（基于 ebe477c6）

### WF-58 · P2　指定测试库后受控动作套件仍启动容器（已修复）

环境检查识别了独立测试库，但受控动作测试在创建数据源时忽略该配置。提交 `b60fe9e8` 统一了两个套件的环境判断与数据源注册。通过仅监听本机的独立 PostgreSQL 18.7，上一轮跳过的 9 项真实数据库测试已全部通过。

### WF-59 · P1　转人工后的旧调度可能继续自动审批（已修复）

原自动审批入口允许办理逾期待办，却未核实任务是否仍有截止时间、是否确实逾期，以及当前节点是否配置自动通过。普通催办任务误走该入口也会被通过。修复前两个反例均失败。

系统自动审批现在在实例锁前后复核截止时间，读取流程版本核对节点策略，并在写入时同时检查原截止时间、待办状态和未绑定受控动作。已转人工或已办结的旧调度不发通知、不累计成功或失败。调度必须使用专用审批服务，移除了回退到人工办理接口的路径。

新增真实数据库流程测试验证未到期和清除截止时间后均保留待办，重新设置为已到期后可正常通过并完结。后端 198 项全部通过，含 10 项数据库集成测试。未更改已有待办数据。

## 第十五轮复查（基于 29c5e5fe）

本轮顺着设计器、定义发布、新实例发起、条件选路、审批派单、会签计数和并行汇聚检查。以下五组问题均已修复。发布与新实例发起复用 `WorkflowGraphValidator.validateForPublish`，未修改数据库或重写历史流程定义。

| 编号 | 修复前的触发方式与影响 | 修复后验证 |
| --- | --- | --- |
| WF-53 · P1 | 条件出口 A 直连全量汇聚，B 经审批再进入同一汇聚。运行时按来源和命中出口统计，两条路径无法同时到达。另有部分出口缺少必需来源、并行兄弟分支抵达而另一支提前结束两种变体。 | 逐个检查可能到达汇聚的出口和独立并行路径，三种反例均被拒绝。改用任一汇聚（ANY）的对照流程可以发布。 |
| WF-54 · P1 | 审批时长 24.0 和 1.5 在执行时都解析为空，派单不设置截止时间。会签比例 60.0 也可能回退到全票通过。 | 统一使用精确整数解析。实际派单用例验证 24.0 生成截止时间，会签用例验证 60.0 按 60% 执行。非整数、溢出及越界值拒绝发布。 |
| WF-55 · P1 | 运行时会将未知审批模式回退到或签，未知并行网关模式回退到分叉。显式拼错策略可能改变执行结果。 | 校验审批方式、超时动作、驳回策略、网关模式和汇聚策略。未配置仍保留原默认值。 |
| WF-56 · P2 | 额外的开始节点会被忽略，未知节点会在执行时解析失败，带空格的条件节点类型可跳过分支检查。 | 拦截重复起点、未知或带外部空白的类型、空节点与缺失标识。 |
| WF-57 · P2 | 条件节点保留了已删除分支的连线，静态拓扑将其计为可达，但执行器不能命中该连线。 | 检查所有条件出边的句柄是否属于当前配置，保留同一有效分支的多个目标。 |

### 验证与兼容性

使用本地实际发布校验器复现问题，并以 `WorkflowGraphValidatorTest` 固化反例。使用实际 Element Plus 数字控件临时挂载审批配置，确认 1.5 小时和 65.6% 输入不会被悄悄取整。设计器在发布时提示修正，后端独立复核。该临时挂载测试未纳入仓库。

旧版本中存在上述非法配置时，新发起流程可能被拒绝，需要修正定义并重新发布。运行中的任务未批量重算。后续执行到审批派单或会签计数时，会按修正后的整数解析规则读取原配置。

本轮后端 194 项中 185 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。前端 51 项通过，类型检查与生产构建通过。未验证真实数据库并发和外部通知送达。

## 第十四轮复核（基于 1cd0bb1d）

### WF-52 · P2　重复扫描同一待办会重复催办（已修复）

调度入口回归测试连续返回同一任务快照，模拟第一次更新一行、第二次更新零行。旧实现先通知再写入提醒时间，第二轮仍报告催办一次。普通与超时催办现在共用条件更新，同时核对待办状态、截止时间和原提醒时间。只有更新成功的调度发送通知并计数。

通知接口抛出异常时，按本次写入的提醒时间有条件地恢复原值，避免覆盖后续变更。测试覆盖无截止时间、首次超时提醒、冷却期、重复扫描及通知抛错。此机制不保证消息必达。若通知传输层仅记录失败而不向调用方抛错，或进程在更新后发送前退出，仍可能错过本次提醒。

## 第十三轮补查（基于 0f3512cb，已修复）

本轮已修复以下三项。设计器与后端统一检查路径各段和模板括号。用原例调用发布校验及执行器，残缺模板和空模板均被拒绝，合法路径仍进入默认分支。催办文案按扫描时间与截止时间区分。人工接管同时匹配待办状态和原截止时间，更新零行时跳过通知和计数。

调度入口测试覆盖普通催办、超时催办、冷却期及接管更新零行和一行。后端 176 项通过，9 项因 Docker 不可用跳过，前端 51 项通过，类型检查与生产构建通过。以下记录为修复前表现。

### WF-49 · P1　条件模板残缺时可能走错分支

在本地用 JShell 调用流程图基础校验、发布校验、表单字段引用校验和实际条件执行器。配置数字字段 `x`，传入 `start.x = 100`，第一条分支判断 EMPTY，第二条为默认分支。

| 条件路径 | 发布校验 | 执行结果 |
| --- | --- | --- |
| `{{ start.x }}` | 通过 | 默认分支，符合预期 |
| `{{start.x` | 通过 | 错误命中 EMPTY |
| `{{ }}` | 通过 | 错误命中 EMPTY |

`WorkflowGraphValidator.java:241` 和 `workflowForm.ts:1004` 只对识别出的 start/form 路径检查分段。模板未闭合或去掉括号后为空时，运行时会把解析失败当成空值。建议在识别命名空间前校验模板配对、内容和路径分段，同时覆盖动态节点输出。

### WF-50 · P2　截止前的催办通知称任务已超期

静态核对发现，`ApprovalNodeExecutor.java:104` 分别计算提醒和截止时间。配置 2 小时提醒、24 小时截止时，`WorkflowTaskTimeoutJob.java:110` 在第 2 小时选中尚未到期的任务，却调用第 382 行的超时通知。无截止时间的任务也会收到同样文案。建议区分普通催办和超时催办，分别断言通知标题和正文。未实际投递通知。

### WF-51 · P2　转人工时存在并发误报风险

`WorkflowTaskTimeoutJob.java:347` 仅更新待办任务，但忽略更新行数。若人工办理在扫描后、更新前完成，更新零行仍会发送接管通知并增加接管计数。建议仅在更新成功后通知和计数，并覆盖零行更新的回归用例。此项来自代码检查，未在数据库中模拟并发。

## 第十二轮复核（基于 73c31f1b）

### WF-48 · P1　数字范围与精度冲突导致必填字段无合法输入（已修复）

上轮已拦截下限大于上限的配置。本轮复现了上下限顺序正确、但精度使区间内没有合法值的情况。将必填数字限制为两位小数，范围设为 1.001 至 1.009。修复前可以发布，但 1.00 低于下限，1.005 超出精度，1.01 高于上限。

设计器与后端现在都在发布前检查区间内是否至少存在一个可输入值。后端对原例返回 `workflow.definition.form_range_precision_conflict`。真实 Element Plus 属性面板测试确认原例被拦截，将上限改为 1.01 后放行。回归用例还覆盖负数、零位精度、跨零、端点相等、未配置精度和高精度边界。未变更已发布实例的数据或运行时规则。

重新执行工作流测试，后端 183 项中 174 通过、9 项 PostgreSQL 集成测试因 Docker 不可用跳过，前端 51 项全部通过。类型检查、生产构建和 Git 差异检查通过。另用临时组件测试复核单选项、栅格缩列与数字边界，测试文件已移除。

## 第十一轮复核与修复（两轮本地提交）

起点为 `1e9b1e64`。第十轮列出的五个问题在当前工作区均能复现。第一轮修复已提交至 `9549dc50`，第二轮修复和验证记录随本节一起提交。共复测五项原问题，新增并修复三项，未发现需要继续迭代的已复现问题。

### 第一轮复核

| 问题 | 修复后验证 |
| --- | --- |
| WF-42 字段改名 | 将 amount 改为 total 后，引用旧字段的条件被拒绝发布。改为 `start.total` 后，15000 命中大于等于 10000 的条件。保留系统变量、动态输出和旧版无表单输入。 |
| WF-41 延伸 | 空分支列表和空白分支 ID 分别触发发布错误，执行器和引擎也拒绝用空句柄分发条件出边。 |
| WF-43 栅格缩列 | 真实属性面板双列转单列再转双列，第二列的数字控件仍存在。缩列时按顺序迁移子控件，不恢复原列位置。 |
| WF-44 运算符 | 未知 GTEQ 在发布时被拒绝，不再按相等比较。正常 GTE 仍命中。 |
| WF-39 延伸 | 使用统一转小写规则后，I 与 ı、σ 与 ς 可分别存储且不再错误命中对方的 EQ 条件。普通 A 与 a 仍按重复值处理。 |

### 第二轮新增问题与修复

| 编号 | 复现与影响 | 修改和验证 |
| --- | --- | --- |
| WF-45 · P2 | 无效正则 `[` 发布后被忽略。表达式 `[0-9]+` 在前端允许 abc123，后端拒绝。 | [后端发布检查](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L509)和[前端规则](../cudx-agent-web/src/utils/workflowForm.ts#L1168)拒绝语法错误，前端按整串匹配，测试覆盖候选分支、纯数字及前后多余字符。 |
| WF-46 · P1 | 必填数字下限 5、上限 3 或文本长度下限 6、上限 2 均可发布，发起时没有合法输入。 | [前端](../cudx-agent-web/src/utils/workflowForm.ts#L1138)与后端发布前比较上下限，拒绝倒置区间，允许相等、单侧和零值。测试覆盖 100 与 99.999999999999999，后端保留精确十进制。 |
| WF-47 · P1 | 第一轮的字段存在性校验会去掉 `start. total` 中点后的空格，执行器却按带空格的键取值。输入 15000 会误走默认分支。 | [设计器路径校验](../cudx-agent-web/src/utils/workflowForm.ts#L1004)和[图校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L251)拒绝 start、form 路径的空段与段首尾空白，保留 `{{ start.total }}`。 |

发布时也会拒绝解析失败或顶层结构不受支持的表单配置，旧版空数组仍可用。表单规则检查仅用于发布，未迁移历史版本。图结构校验同时用于发布与发起，含不合法条件配置的旧版本需更正后重新发布。

### 验证范围

- 第一轮独立验证通过，后端 180 项中 171 通过、9 跳过，前端 39 项通过。第二轮重新运行工作流测试，后端 182 项中 173 通过、9 跳过，前端 9 个文件共 42 项通过。两轮类型检查和生产构建均通过。
- 临时组件测试挂载真实 Element Plus 控件，复核单选项删除再新增、栅格缩列及数字上下限编辑。另用 JShell 调用编译后的表单服务、图校验和条件执行器。临时用例已移除，保留[后端回归测试](../cudx-platform/cudx-workflow-service/src/test/java/com/cudx/cloud/workflow/form/WorkflowFormServiceTest.java#L29)和[前端回归测试](../cudx-agent-web/src/utils/__tests__/workflowForm.spec.ts#L19)。
- Docker 不可用，两个 PostgreSQL 集成测试类共 9 项未执行，未验证真实并发事务或完整浏览器端到端流程。Java 与 JavaScript 正则引擎的特有语法仍有差异，跨端规则应采用双方均支持的语法。

---

## 第十轮复核（1e9b1e64）

对比 `f40b4caa..1e9b1e64`。**WF-37 至 WF-41 的原复现用例均通过。** 扩展测试发现 WF-39、WF-41 各有一处边界遗漏，另有 3 项新问题。建议优先处理 WF-42、WF-43，这两项都可由设计器日常编辑触发。下方行号对应本轮提交。

### 第九轮问题复测

| 编号 | 已验证的结果 |
| --- | --- |
| WF-37 | [列表测试](../cudx-agent-web/src/views/workflow/definitions/__tests__/DefinitionsIndex.spec.ts#L93)确认发送行记录的更新时间，收到 409 后刷新列表。[控制器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L102)拒绝无修订时间的发布。服务层过期修订测试通过，未执行真实并发事务。 |
| WF-38 | 通过[属性面板](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L140)删除第一项再新增，两项值不同。真实 Element Plus 单选组回填 opt2 时只有一个选中项。后端拒绝重复 opt2。 |
| WF-39 | [发布校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L499)拒绝 A 与 a 同时出现，也拒绝带首尾空格的选项值。非 ASCII 情况见下文。 |
| WF-40 | [图校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L56)拒绝同名 CC、APPROVAL 节点及同一条件下的重复分支 ID。 |
| WF-41 | [默认分支计数](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L164)对有有效分支的列表生效。仅有 EQ 分支时拒绝发布，多个默认分支的服务测试也通过。空列表仍遗漏。 |

### WF-42 · P1　表单字段改名后，条件仍引用旧名称，导致走错分支

[字段标识输入框](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L247)直接修改字段名。[条件节点](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L294)默认使用 `start.amount GTE 10000`。[发布服务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L479)分别校验图和表单，没有核对该字段是否存在。

**复现**　将 NUMBER 字段 amount 改为 total，保留原条件。图、自动审批必填规则和表单均通过发布校验。调用发起表单过滤与条件执行器，输入 15000 得到 `{total=15000}`，命中默认分支。仅把表达式改为 `start.total` 后，相同输入命中金额分支。[发起时的变量来源](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L205)与此一致。

**建议**　字段改名或删除前列出受影响的条件。发布时结合表单核对可明确解析的字段引用，保留系统变量、动态节点输出和旧版兼容路径。回归覆盖改名、删除及修正表达式后重新发布。

### WF-43 · P2　栅格切换为单列会直接丢弃其他列的字段

**真实控件复现**　在双列栅格第二列放一个数字控件，点击[单列预设](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L184)，再切回双列。两列子控件总数从 1 变成 0，前端表单校验仍通过。[布局切换](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L120)只复制新列数范围内的同位置子控件，未迁移其余内容，也没有确认提示。[保存设计器草稿](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L588)会序列化这份缺少字段的表单。测试未写入持久化数据。

**建议**　缩减列数时将被移除列的控件依次迁入最后一列，保留控件 ID、字段标识和规则。若产品设计要求删除，先列出受影响字段并允许取消。补测三列转两列、嵌套分组及保存后重新打开。

### WF-41 延伸 · P1　空分支列表或空分支 ID 会选中所有出边

用构造图复现。条件节点有 yes、no 两条出边，分别连接不同结束节点。

| 配置 | 发布校验 | 实际返回句柄 | 匹配出边数 |
| --- | --- | --- | --- |
| `branches: []` | 通过 | null | 2 |
| 普通分支 ID 为空、条件命中，另有合法默认分支 no | 通过 | 空字符串 | 2 |
| 正常条件命中，分支 ID 为 yes | 通过 | yes | 1 |

[图校验器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L142)对空列表只要求存在出边，遍历时跳过空 ID。[执行器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L42)在无条件时返回普通继续结果，命中空 ID 时返回空句柄。[出边查询](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/model/WorkflowGraph.java#L55)把二者都解释为全部出边，[引擎](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowEngine.java#L386)据此将目标加入队列。未在正常设计器操作中生成这两类异常图。

**建议**　发布和发起时拒绝空分支集合、缺失或空白 ID。运行时对条件节点单独检查句柄，异常时停止推进。保留其他节点正常的多路分发行为。

### WF-44 · P2　未知条件运算符被当成相等判断

构造图将 GTE 误写为 GTEQ。[参数校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L242)在比较值非空时放行，[执行器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L117)对未知值调用相等比较。实际值为 15000 时，GTEQ 10000 走默认分支，GTEQ 15000 命中，正确的 GTE 10000 也命中。该场景针对异常或旧版配置，当前设计器下拉项不提供 GTEQ。

**建议**　让发布校验和执行器共用支持的运算符及历史别名清单，明确区分未填写与未知值。未知值应提示修正配置。

### WF-39 延伸 · P3　少数 Unicode 选项仍会命中同一条件

[前端校验](../cudx-agent-web/src/utils/workflowForm.ts#L884)和[后端校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L523)使用转小写去重，[执行器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L167)使用 `equalsIgnoreCase`。两种比较规则存在差异。后端实测 RADIO 选项 I 与 ı（U+0131）可同时发布，提交后者仍命中 EQ I。希腊字母 σ 和 ς 也复现。

**建议**　统一选项唯一性与运行时相等判断的规则，加入上述字符对及普通 ASCII 的回归用例。

### 本轮验证范围

- Maven 工作流测试 176 项，167 通过，0 失败，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。
- 前端工作流单测 9 个文件、35 项全部通过，类型检查与生产构建通过。
- 额外运行 2 项临时 Vitest 组件测试，分别确认单选项修复和栅格字段丢失。通过 JShell 调用编译后的校验器、表单服务、条件执行器和出边查询。未执行完整实例或真实数据库写入。临时用例已移除，本轮只更新报告。

---

## 第九轮复核（f40b4caa）

对比 `fb59537e..f40b4caa`。**WF-33 至 WF-36 通过复测，WF-37 在设计器中通过，定义列表仍有遗漏。** 新增 4 项可复现问题。建议优先补齐列表发布的修订校验，再处理选项值冲突。以下行号对应本轮提交。

### 上轮问题复测

| 编号 | 结果与依据 |
| --- | --- |
| WF-33 | [设计器组件测试](../cudx-agent-web/src/views/workflow/definitions/__tests__/DesignerDrawer.spec.ts#L148)覆盖 B 加载中、加载失败、A 响应晚到和保存途中切换。旧会话不能写入 B 或继续发布。 |
| WF-34 | [前端](../cudx-agent-web/src/views/workflow/definitions/__tests__/DesignerDrawer.spec.ts#L269)和[后端](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L201)拦截空表达式或缺少必要比较值的分支。GTE、CONTAINS 空值被拒绝，NOT_EMPTY 可不填值。 |
| WF-35 | [连续复制及分组复制测试](../cudx-agent-web/src/views/workflow/definitions/__tests__/WorkflowFormDesigner.spec.ts#L51)通过。[发布校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L482)也会拒绝重复字段标识。 |
| WF-36 | [字段校验测试](../cudx-agent-web/src/views/workflow/definitions/__tests__/WorkflowFormDesigner.spec.ts#L83)及[后端原始字段检查](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L466)覆盖空标识和首尾空格。 |
| WF-37 | [设计器](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L715)传入保存返回的时间戳。服务单测模拟甲保存、乙保存、甲发布，得到 409 且未插入快照。模拟条件更新影响 0 行也返回 409。列表入口见下文。 |

### WF-37 · P1　定义列表仍可发布页面加载后被他人替换的草稿

**静态链路核对，未并发写库。** 甲加载定义列表时记录为 R1，乙随后保存 R2，甲在旧列表点击发布。[列表按钮](../cudx-agent-web/src/views/workflow/definitions/Index.vue#L158)调用[仅传 ID 的方法](../cudx-agent-web/src/views/workflow/definitions/Index.vue#L38)。[接口](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowDefinitionController.java#L98)允许空请求体，[发布服务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L318)因此跳过调用方修订校验，读取 R2 并以甲的身份生成快照。后续更新条件比较的是服务本次读到的 R2，无法识别甲看到的 R1。

建议列表发送 `row.updatedAt`，发生冲突时刷新并提示重新核对。对必须绑定草稿的发布入口要求提供修订时间。回归时验证旧行发布返回 409、版本不增加，刷新确认后才能发布。

### WF-38 · P2　删除再添加单选项后，两个选项同时显示选中

新建 RADIO，保留默认的 opt1、opt2。删除第一项再新增一项，将新项文案改为不同内容。[属性面板](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L132)按剩余数量加一生成 opt2，与保留项相同。[渲染器](../cudx-agent-web/src/components/workflow/WorkflowFormRenderNode.vue#L184)用该值作为组件键和提交值。

真实 Element Plus 组件测试确认，前端校验通过，回填 opt2 后有 **2 个** `.el-radio.is-checked`。后端[先用集合去重](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L942)，[发布只检查非空](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L486)，两种选择最终都只能保存为 opt2。

建议新增时跳过已使用的值，发布时逐项拒绝空值和重复值。覆盖 RADIO、SELECT、CHECKBOX 的删除再新增、手工改重和回填。

### WF-39 · P2　表单能区分的选项值在条件路由中被合并

用 RADIO 配置两个值 A 和 a，发布校验通过。[表单服务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L672)接受并保留小写 a。实际执行 `start.x EQ A` 却命中第一条分支，后面的 a 分支没有机会执行。A 和带首尾空格的 `" A "` 也复现了相同结果。[条件比较](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L167)会去除首尾空格并忽略大小写。

建议明确选项编码的比较规则。若保留现有文本比较语义，发布时拒绝按该规则等价的选项值。若业务要求区分大小写，按选项原值匹配并回归已有文本条件。

### WF-40 · P2　重复节点或分支 ID 让执行路径与图中配置不一致

通过构造图调用发布校验及引擎查询方法复现，尚未观察到常规拖拽生成同名节点。

- 图为 `s → x → z`，节点数组依次包含 ID 同为 x 的 CC 和 APPROVAL。[校验器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L56)将 ID 放入集合后通过校验。[执行引擎](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowEngine.java#L259)通过[首项查找](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/model/WorkflowGraph.java#L27)只取到 CC，另一个审批节点不会被选中。
- 条件分支和默认分支共用 yes，各连一个不同的结束节点。[分支校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L146)通过。输入 B 未命中 EQ A 时，默认分支返回 yes，[查询出边](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/model/WorkflowGraph.java#L55)得到两条，[引擎](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowEngine.java#L416)会将两个目标都加入队列。

建议在构建可达节点集合前拒绝重复节点 ID，并在每个条件节点内检查分支 ID 唯一性。保留单个合法分支连接多个目标的能力。

### WF-41 · P2　缺少默认分支的条件图能发布，未命中时执行抛错

构造仅有 `start.x EQ A` 的条件节点，分支已连接结束节点。[发布校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L139)通过，输入 B 时[执行器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L82)抛出 `IllegalStateException`。设计器[禁止删除默认分支](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L496)，风险主要涉及存量或其他方式写入的图。

建议发布前要求条件节点恰有一个有效且已接线的默认分支。测试缺失、多个默认分支及正常兜底路径。对存量图先做兼容性检查。

### 验证范围

- Maven 工作流测试共 174 项，165 通过，0 失败，9 跳过。当前环境无可用 Docker，两个 PostgreSQL 集成测试类未执行，未验证真实并发事务和回滚。
- 前端 `test:unit workflow` 共 8 个文件、33 项全部通过，`typecheck` 与生产构建通过。
- 另用临时 Vitest 用例挂载属性面板和真实单选控件，用 JShell 调用编译后的表单服务、图校验器和条件执行器。已移除临时用例。未执行完整线上流程，本轮仅更新文档。

---

## 第八轮复核（fb59537e）

对比 `89a17fdf..fb59537e`。**WF-28 至 WF-32 的原场景均通过复测。** 本轮复现 4 项新问题，另发现 1 项需并发联调的风险。优先处理 WF-33 和 WF-34，避免错误草稿写入及流程条件误选。以下行号对应本轮提交。

### 第七轮问题复核

| 编号 | 复测结果 |
| --- | --- |
| WF-28 | [引擎变量读取](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphRoundTopologySupport.java#L419)保留十进制精度。实际执行条件节点时，`99.999999999999999 < 100` 和 `100.000000000000001 > 100` 均命中条件分支。 |
| WF-29 | [条件执行器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L97)对空数组的非空判断、空字符串小于 100、集合 `["AA"]` 包含成员 A 均返回不匹配。右侧比较值为空另见 WF-34。 |
| WF-30 | [数值等价比较](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L155)将数字 10.0 与 10 判为相等，EQ 命中，NE 不命中。 |
| WF-31 | [发布校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L378)拒绝保留名 title 和带点字段 cost.total。已有测试覆盖旧定义的 `form.title` 与 `start.cost.total`。其他标识问题见 WF-35、WF-36。 |
| WF-32 | 配置两位小数时，后端对 12.3456 返回 `workflow.form.field_precision_exceeded`。[前端测试](../cudx-agent-web/src/utils/__tests__/workflowForm.spec.ts#L199)覆盖 0、2、6 位、未配置和未编辑存量值。 |

### WF-33 · P1　设计器切换流程后能把 A 的草稿保存到 B

**组件测试已捕获错误请求。** 打开 A 并完成加载，关闭后打开 B，暂缓 B 的详情响应。此时点击“保存草稿”，模拟接口收到目标 ID 为 B 的请求，画布里的开始节点仍为 `start-A`，表单字段仍为 `codeA`。没有实际保存或发布任何流程。

[列表复用同一设计器](../cudx-agent-web/src/views/workflow/definitions/Index.vue#L192)。[打开时](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L116)先切换定义并显示抽屉，未清空旧数据或锁定操作，加载失败也只提示错误。[保存](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L529)将当前 ID 和残留的画布、表单一起发送。[保存并发布](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L583)同样先调用此方法。后端[按请求目标更新草稿](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L273)，无法据此区分内容来自哪个编辑会话。

**修复与验收**　切换定义时重置画布和表单，加载完成且定义匹配后才允许保存或发布。用请求序号隔离加载、保存、发布回调，并在保存返回后重新核对发布目标。覆盖 B 加载中、加载失败、A 响应晚到及保存期间切换定义，断言不会发出跨定义写请求。

### WF-34 · P1　比较值为空的条件能发布，可能匹配所有非空文本

[新增分支](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L435)默认是 GTE，比较值为空字符串。[发布校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphValidator.java#L132)检查分支连线，未检查运算符需要的参数。以开始节点、一个条件节点和两个结束节点构造已连通流程，实际运行基础校验、发布校验和条件执行器，以下配置均通过校验。

| 条件 | 变量值 | 实际结果 |
| --- | --- | --- |
| 大于等于空字符串 | 100 | 进入默认分支 |
| 包含空字符串 | 文本 other | 命中条件分支 |
| 包含空字符串 | 集合 `["other"]` | 进入默认分支 |

[文本包含判断](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L173)将空串视为匹配，[大小比较](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L205)则直接返回不匹配。若“包含”位于前面，后续有效分支可能没有机会执行。

**修复与验收**　前后端按运算符检查变量路径和比较值，拒绝缺少阈值的大小比较及空的包含条件。保留非空等单参数运算符。对已发布的旧定义明确无效条件的处理方式，验证不会无提示选中错误路径。

### WF-35 · P2　连续复制同一控件会生成重复字段标识

**设计器与后端分别复现。** 在同一个原始控件上连续触发两次复制，得到 `codeA`、`codeA_copy`、`codeA_copy`。将两个同名字段交给后端发布校验，校验通过。发起过滤结果只有一个同名键，两个控件不能各自保存独立值。

[复制逻辑](../cudx-agent-web/src/views/workflow/definitions/WorkflowFormDesigner.vue#L164)为控件重新生成 ID，却固定给字段名追加一次 `_copy`。[后端校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L378)逐个校验格式，未检查整张表单的唯一性。

**修复与验收**　复制时在全表单范围分配未使用的字段名。发布前对所有层级统一查重，覆盖重复复制、手工改名、跨分组及栅格复制。

### WF-36 · P2　字段名带首尾空格会丢值，空字段名也能通过发布校验

**真实控件与后端分别复现。** 使用字段标识 `" code "`，在真实表单输入 A。前端生成的待提交对象为 `{" code ":"A"}`。后端发布校验接受该定义，发起过滤却返回 `{}`。标识为 `""` 时也能通过校验，解析出的字段数量为 0。

[前端字段校验](../cudx-agent-web/src/utils/workflowForm.ts#L811)只对去掉空格后的临时值做判断，[设计器输入](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L232)仍保存原字符串。后端[读取键名](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L874)时去掉首尾空格，随后按新键读取旧请求，且[跳过空标识](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L759)，导致发布检查无法发现空字段。

**修复与验收**　发布校验应在丢弃字段之前检查原始标识。对空标识和首尾空白直接报错，或在保存前统一规范化并同步字段权限和表达式引用。测试发起、审批、条件取值使用的字段名完全一致。

### WF-37 · 待并发联调　保存与发布之间可能切换到另一位编辑者的草稿

**静态代码证据，未执行并发写库。** [设计器](../cudx-agent-web/src/views/workflow/definitions/DesignerDrawer.vue#L583)先保存再单独发起发布。[保存请求](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/dto/SaveGraphRequest.java#L9)只带图和表单，[发布接口](../cudx-agent-web/src/api/workflow.ts#L224)只带定义 ID。后端[发布时读取当前草稿并生成快照](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L303)。若甲保存后、发布前乙保存同一定义，甲的发布请求可能将乙的内容发布并记在甲名下。

**建议验证**　在隔离的测试库中按“甲保存、乙保存、甲发布”顺序核对发布快照、草稿和操作记录。可让发布请求绑定保存时返回的草稿修订号，并在事务内校验，或将保存并发布合并为原子操作。

### 本轮验证记录

- 后端执行 `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=com.cudx.cloud.workflow.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false"`，构建成功。170 项中 161 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。
- 前端执行 `pnpm --dir cudx-agent-web run test:unit workflow`，6 个文件共 27 项通过。生产构建、独立类型检查均通过。
- 另外运行 3 项临时组件测试，WF-33、WF-35、WF-36 的保护断言均失败。使用 JShell 调用本次编译的图校验器、条件执行器、变量读取及表单服务复核。临时测试已清理，未运行完整浏览器到数据库的端到端流程。本轮只更新审查报告。

---

## 第七轮复核（89a17fdf）

对比 `3147eac6..89a17fdf`。**WF-22、WF-25、WF-26、WF-27 的原场景均通过。** 本轮新增 5 项问题，优先处理 WF-28 和 WF-29。两者都会影响条件分支选择，即使表单中的原始数据正确，流程仍可能走错路径。以下行号对应本轮提交。

### 第六轮问题复核

| 编号 | 复测结果 |
| --- | --- |
| WF-22 | 删除最后一个选项后，[前端迁移](../cudx-agent-web/src/utils/workflowForm.ts#L526)不再保留 OLD。[发布校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L373)拒绝空列表，存量空列表提交 OLD 也返回选项无效。 |
| WF-25 | 在真实表单上将必填开关打开再关闭，[审批差异](../cudx-agent-web/src/utils/workflowForm.ts#L753)包含 false，缺失的服务端原值按 null 提交。 |
| WF-26 | 保留旧配置 `props.min = 0` 及 `rules.min = -10`，实际挂载[数字输入框](../cudx-agent-web/src/components/workflow/WorkflowFormRenderNode.vue#L138)后 -5 未被改为 0，直接同意不产生金额变更。 |
| WF-27 | 从空值和 80 两种初值分别输入 `9007199254740993`，失焦后显示值与待提交值均保留全部数字。 |

### WF-28 · P1　流程引擎读回变量时丢失精度，金额走错分支

使用当前编译产物，将含有 `start.x` 的 JSON 交给引擎实际使用的 [readVariables](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowGraphRoundTopologySupport.java#L413)，再调用 [ConditionNodeExecutor](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L59)。配置一条条件和一条默认分支。对照组只替换为项目已有的 [readExactMap](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/ExactNumberMapDeserializer.java#L57)。

| 原始金额 | 条件 | 引擎读到的值 | 实际分支 | 精确读取后的分支 |
| --- | --- | --- | --- | --- |
| 99.999999999999999 | 小于 100 | 100.0 | 默认 | 条件命中 |
| 100.000000000000001 | 大于 100 | 100.0 | 默认 | 条件命中 |

[发起和审批后推进](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/WorkflowEngine.java#L248)会重新读取变量。普通对象映射已将小数转成双精度数，下游即使使用十进制比较也无法恢复末位。此前对表单请求和详情的修复没有覆盖这条读取路径。

**修复与验收**　统一使用精确数值读取方式。对发起后立即判断、人工审批后继续判断、失败重试分别验证阈值上下和恰好等于阈值的情况，断言实际目标节点及持久化变量值。

### WF-29 · P1　空集合被判为非空，空文本能命中金额条件

直接执行[条件运算符](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L94)得到以下结果。

| 输入 | 条件 | 实际行为 |
| --- | --- | --- |
| 空数组 `[]` | 非空 | 命中。空集合被转为两个字符组成的文本 |
| 空字符串 | 小于 100 | 命中。数值解析失败后退回字符串排序 |
| 多选值 `["AA"]` | 包含 A | 命中。按整段文本查子串，未按选项值判断 |

第一项与[表单校验的空值定义](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L613)不一致。第二项意味着未填写的值也可能进入低金额分支。第三项需明确多选“包含”是否指成员匹配，当前行为可能误选相近的选项代码。

**修复与验收**　先区分空值、集合、数字和文本。对空值不执行大小比较，集合按元素判断，文本保留子串匹配。增加空数组、空白文本、数值零、相近选项代码及正常文本用例。

### WF-30 · P2　数值相等判断受小数尾零影响

同一条件执行器中，JSON 数值 `10.0` 与设计器输入的 `10` 比较，EQ 未命中、NE 命中。换成精确数值读取后结果不变。[相等判断](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/ConditionNodeExecutor.java#L104)比较字符串，大小判断却按数值比较，导致同一数字可同时满足“大于等于 10”“小于等于 10”和“不等于 10”。

**修复与验收**　实际值为数值且目标可解析为数字时，使用统一的十进制比较。文本编号继续按字符串处理，避免将 `001` 和 `1` 合并。回归覆盖整数、小数尾零、指数形式和文本编号。

### WF-31 · P2　表单字段名与流程变量冲突，表达式取到错误内容

[设计器](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L224)允许编辑用于表达式的字段标识。调用发起过滤、开始节点及表达式解析器，表单中的 `title` 为 `budget`，`cost.total` 为 90，实例标题为 `application`。实际结果如下。

- [开始节点](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/executor/StartNodeExecutor.java#L34)写入实例元数据后，`start.title` 取到 `application`。审批修改表单时[同样会覆盖](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L259)。`starterId` 和 `starterName` 也占用该命名空间。
- [表达式解析器](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/engine/TemplateExpressionResolver.java#L59)按点拆分路径，`start.cost.total` 返回 null，虽然扁平表单中确实保存了 90。

**修复与验收**　设计器与发布接口统一校验保留名及路径分隔符，既有定义保留兼容读取方式。覆盖普通字段、保留名、带点字段，核对发起和再次审批后的条件取值。

### WF-32 · P2　数字输入改为文本后，设计器的小数精度设置不再生效

[设计器](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L288)仍提供“小数精度”。配置 `props.precision = 2` 后，真实控件输入 `12.3456` 并失焦，前端校验成功且模型保留四位小数。后端发起过滤也接受该值。[当前渲染器](../cudx-agent-web/src/components/workflow/WorkflowFormRenderNode.vue#L138)保留原始文本，但未使用精度配置。

**修复与验收**　明确该配置的含义。如果限制输入位数，前后端按十进制文本校验并给出提示。如果只控制显示，界面注明用途并按配置展示。两种方案都应保留未编辑的存量原值，避免再次发生自动舍入。测试精度 0、2、6 和不设置精度的情况。

### 本轮验证记录

- 后端执行 `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=com.cudx.cloud.workflow.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false"`，构建成功。165 项中 156 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。
- 前端执行 `pnpm --dir cudx-agent-web run test:unit workflow`，6 个文件共 26 项通过。独立类型检查和生产构建均通过。
- 额外运行 10 项临时 Vitest 检查，9 项通过，WF-32 的精度限制断言失败。使用 JShell 调用当前编译的表单服务、变量读取方法、开始节点、条件执行器及表达式解析器。分支结果来自实际执行器，未跑完整数据库流程或浏览器端到端测试。临时文件已清理，本轮仅更新报告。

---

## 第六轮复核（3147eac6）

对比 `a737037a..3147eac6`。**WF-17、WF-21、WF-23、WF-24 原场景通过。WF-22 在删除最后一个静态选项时仍可复现。** 本轮新增 3 项问题，建议优先修复 WF-25 和 WF-26，避免正常审批被阻断或金额被无意改写。

### 第五轮问题复核

| 编号 | 结果 | 复核依据 |
| --- | --- | --- |
| WF-17 | 原场景通过 | [真实表单测试](../cudx-agent-web/src/views/workflow/tasks/__tests__/InstanceDetailDrawer.spec.ts#L416)和独立组件复测确认，已有的 `99.999999999999999` 以文本保留，直接同意不回传金额。初值为普通负数或用户新输入超大整数的情况见 WF-26、WF-27。 |
| WF-21 | 原场景通过 | [抽屉](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L293)保留未补默认值的服务端快照。首次把缺失开关打开时，提交值为 true，原值为 null。选择关闭时仍有独立问题，见 WF-25。 |
| WF-22 | 部分通过 | 新版还剩 `NEW` 时，前端移除 `OLD`，后端返回 `workflow.form.field_option_invalid`。新版选项为空数组时，两端均保留旧值。 |
| WF-23 | 原场景通过 | [指数规范化](../cudx-agent-web/src/utils/workflowForm.ts#L354)和独立测试确认，`1.234567890123456789E-10` 精确转换为 `0.0000000001234567890123456789`。 |
| WF-24 | 通过 | `pnpm --dir cudx-agent-web run typecheck` 退出码为 0，上一轮任务页测试的两处 TS2339 均已消失。 |

### WF-22 · P2　删除最后一个静态选项后，旧值仍被接受

[设计器](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L127)允许移除最后一项。保留同名 SELECT 字段，将选项从包含 `OLD` 改为 `options: []`。实际调用前端迁移函数和后端发起过滤方法，两者都返回 `{choice: "OLD"}`。作为对照，新版只保留 `NEW` 时两端均拒绝旧值。

[前端选项提取](../cudx-agent-web/src/utils/workflowForm.ts#L526)将空数组视为没有选项限制，[后端](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L449)只在选项非空时校验成员关系。这也会让必填但无任何可选值的字段难以正常填写。

**修复与验收**　区分静态选项为空和动态数据源。静态控件没有有效选项时可阻止发布，对存量空列表清除迁移旧值、提示重新配置并拒绝非空提交。覆盖单选、下拉和多选从一项变为零项的情况。

### WF-25 · P1　首次审批必填开关无法提交“关闭”

**复现**　发起节点隐藏 `flag`，审批节点设为强制必填。发起过滤结果为 `{}`。用真实表单控件先打开再关闭，前端校验通过，但提交差异为空。调用后端合并方法得到 `workflow.form.field_required`。改为显式提交 false、原值 null 时，后端接受并记录修改。

[初始化](../cudx-agent-web/src/utils/workflowForm.ts#L590)将缺失值补为 false。[差异计算](../cudx-agent-web/src/utils/workflowForm.ts#L746)只比较控件初值与最终值，两者均为 false 时不会生成提交字段。[后端必填校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L414)因此仍看到缺失值。用户无法通过这个开关表达否定结果。

**修复与验收**　区分未选择和明确选择关闭。对原始值缺失的必填布尔字段记录用户选择，提交 false 时携带 null 原值。覆盖首次选择关闭、首次选择打开、已存 false 且未编辑、其他人已修改四种情况，避免恢复全表单回写。

### WF-26 · P1　允许负数的表单在打开时自动将金额改成 0

**复现**　数字字段保留设计器默认的 `props.min = 0` 和两位小数，再将校验规则设为 `rules.min = -10`。服务端发起过滤接受 -5。真实控件挂载后，未做输入就显示 `0.00`，差异为 `formData.amount = 0`、`baseFormData.amount = -5`。将该差异传给后端合并方法，返回 0 并产生从 -5 到 0 的变更记录。

[设计器默认属性](../cudx-agent-web/src/utils/workflowForm.ts#L230)设置了控件最小值，而[修改校验规则](../cudx-agent-web/src/views/workflow/definitions/FormDesignerInspector.vue#L90)只更新 rules。[数字输入控件](../cudx-agent-web/src/components/workflow/WorkflowFormRenderNode.vue#L147)使用 props 的边界。两套边界不一致时，控件初始化会覆盖服务端认可的原值。

**修复与验收**　统一设计器、渲染器和服务端有效上下限。历史配置冲突时保留原值并提示核对。用 -5、0 和超过上限的存量值验证首次打开、直接同意和只改备注，未主动编辑的数值均不得出现在提交差异中。

### WF-27 · P2　从空值或普通金额开始录入大整数时，提交值发生变化

**复现**　未配置业务最大值，分别从空值和 80 开始，在真实数字控件输入 `9007199254740993` 并失焦。两次均显示 `9007199254740991.00`，提交差异也为 `9007199254740991`。直接调用后端过滤方法可保留原整数。

[控件选择逻辑](../cudx-agent-web/src/components/workflow/WorkflowFormRenderNode.vue#L50)依据已有值决定是否切换为文本输入。空值和普通数字仍使用数字控件，用户新输入的数值可能在业务校验前就发生变化。此问题影响允许大整数的字段。

**修复与验收**　需要精确大整数的字段从首次输入起使用十进制文本。如果业务只允许安全整数，输入超限时明确拒绝并提示，避免静默改成另一金额。覆盖安全整数上限、上限加一及加二，核对原始输入、显示值与实际提交值。

### 本轮验证记录

- 后端执行 `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=com.cudx.cloud.workflow.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false"`。构建成功，165 项中 156 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。
- 前端执行 `pnpm --dir cudx-agent-web run test:unit workflow`，6 个文件共 24 项通过。生产构建与独立类型检查均通过。
- 额外运行 9 项临时 Vitest 检查，4 项通过，5 项保护断言失败。失败分别对应 WF-22、WF-25、WF-26 各一次及 WF-27 两种初始值。另用 JShell 调用当前编译的表单服务交叉验证。临时文件已清理，未运行完整浏览器到数据库的端到端测试。本轮仅更新报告。

---

## 第五轮复核（a737037a）

对比 `76cc40b7..a737037a`。**WF-16、WF-18、WF-19、WF-20 的原场景通过，WF-17 仍可复现。** 新增 3 项业务问题及 1 项测试代码问题。建议先处理 WF-17 和 WF-21，分别涉及无意修改审批金额和正常审批受阻。以下源码行号对应本轮提交，旧报告按当时版本保留。

### 第四轮问题复核

| 编号 | 结论 | 复核依据 |
| --- | --- | --- |
| WF-16 | 原场景通过 | [审批提交](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L366)按字段计算变更并附原值。已有测试覆盖直接同意、只改备注和冲突提示。另调后端合并方法，原值 80、最新值 90、提交 95 时返回 409。缺失字段判定另见 WF-21。 |
| WF-17 | **未通过** | 使用真实表单和数字控件打开审批抽屉后直接同意，提交金额仍变为 100。详见下方。 |
| WF-18 | 原场景通过 | [规则读取](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L67)改为精确小数解析。重测 JSON 上限 `99.999999999999999`，提交 100 返回 `workflow.form.field_max_value`。 |
| WF-19 | 原场景通过 | [刷新与重试](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L239)共享迁移草稿。刷新失败再重新加载、业务字段保留的组件测试通过。 |
| WF-20 | 原场景通过 | [切版迁移](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L311)按新字段集合构造提交值，已删除字段和原测试中的类型不兼容字段不再沿用。直接调用[后端过滤](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L164)，明确的 V2 空表单返回空对象。静态选项变化另见 WF-22。 |

### WF-17 · P1　真实数字控件挂载时改写未编辑金额

**复现步骤**　将可编辑金额的详情设为 `{"amount":99.999999999999999}`。挂载审批抽屉、真实的 `WorkflowFormRenderer` 和项目安装的 Element Plus，不触碰金额，直接点击同意。输入框显示 100，模拟办理接口捕获到以下请求体。

```json
{
  "action": "APPROVE",
  "comment": "",
  "formData": { "amount": 100 },
  "baseFormData": { "amount": "99.999999999999999" }
}
```

[解析函数](../cudx-agent-web/src/utils/workflowForm.ts#L389)先保留了十进制字符串。[数字控件](../cudx-agent-web/src/components/workflow/WorkflowFormRenderNode.vue#L108)以双向绑定接收该字符串，挂载时触发类型警告并回写数字 100。[差异计算](../cudx-agent-web/src/utils/workflowForm.ts#L600)将其视为用户修改。另将上述输入交给当前编译的表单合并方法，结果为 100，并生成从原金额到 100 的变更记录。

**现有测试为何通过**　[抽屉测试](../cudx-agent-web/src/views/workflow/tasks/__tests__/InstanceDetailDrawer.spec.ts#L121)用展示 JSON 的替身代替了表单渲染器，未执行数字控件的挂载和回写逻辑。

**修复与验收**　高精度字段应使用能保留十进制文本的编辑方式。避免把控件初始化产生的回写当成用户编辑。保留真实数字控件做回归，断言显示原值、直接同意和只改备注时均不提交金额，主动修改末位时能准确提交。

### WF-21 · P1　首次填写开关时误报并发冲突

**组件与服务分别复现。** 发起节点隐藏 `flag`，审批节点允许编辑。发起过滤结果为 `{}`。唯一审批人打开开关并同意，抽屉发出 `formData.flag=true` 和 `baseFormData.flag=false`。用同样的数据调用后端，返回 409 和 `workflow.form.field_concurrent_conflict`。全程没有第二个写入者，刷新后仍会生成相同的错误原值。

[表单初始化](../cudx-agent-web/src/utils/workflowForm.ts#L494)对缺失开关补入 false，[抽屉](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L289)又把补值后的对象作为初始快照。[后端比较](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L272)读到的实际原值为空，与 false 和 true 均不相等。

**修复与验收**　分开保留服务端原始值和控件初始化值。用后者判断用户是否改动，用前者生成 `baseFormData`，缺失字段显式传 null。覆盖从未填写、已存 false、另一人已修改三种状态，保留真实冲突检查。

### WF-22 · P2　切版后仍能提交已删除的静态选项

**前后端函数复现。** v1 下拉框 `choice` 已选 `OLD`，v2 保留同名字段但选项只有 `NEW`。调用迁移函数仍得到 `{choice: "OLD"}`，后端发起过滤也返回原值。若下游按新版选项路由，可能收到配置外的值。

[兼容性判断](../cudx-agent-web/src/utils/workflowForm.ts#L458)检查基本类型，未校验值是否仍在新版静态选项中。[服务端字段校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L411)也未检查选项成员关系。

**修复与验收**　对表单内声明静态选项的单选、下拉和多选按新选项值校验。失效值提示重新选择，后端拒绝无效提交。覆盖选项删除、仅改标签和多选部分失效。动态字典及人员选择按各自的数据源单独处理。

### WF-23 · P2　科学计数法的高精度数字在解析时被舍入

**前端函数复现。** 输入 `{"amount":1.234567890123456789E-10}`，解析返回 `1.2345678901234568e-10`。这里尚未挂载控件，与 WF-17 的触发位置不同。

[数字扫描](../cudx-agent-web/src/utils/workflowForm.ts#L422)支持指数，但[精度判断](../cudx-agent-web/src/utils/workflowForm.ts#L350)只规范化普通十进制文本。有限指数值无法规范化时直接返回无需保护，随后原生解析丢失有效位。

**修复与验收**　让普通小数和指数表示使用同一套无损数值读取逻辑。测试同一数值的普通、正指数、负指数表示，确认显示、比较及提交一致。本轮只验证了解析函数，未确认各类线上数据的指数输出频率。

### WF-24 · P3　工作流任务页测试未通过类型检查

执行 `pnpm --dir cudx-agent-web run typecheck`，仅报告两处 TS2339，位于 [WorkflowTasksIndex.spec.ts 第 85、86 行](../cudx-agent-web/src/views/workflow/tasks/__tests__/WorkflowTasksIndex.spec.ts#L85)。该文件在本轮修复提交前已存在。[mountTasks](../cudx-agent-web/src/views/workflow/tasks/__tests__/WorkflowTasksIndex.spec.ts#L41)按参数返回组件包装器或包含包装器和开关的对象。无参调用时 TypeScript 仍推断为联合类型，因此无法直接调用 `find`、`unmount`。建议统一返回结构或拆分挂载函数，再运行类型检查和两项页签测试。

### 本轮验证记录

| 检查 | 结果 |
| --- | --- |
| `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=com.cudx.cloud.workflow.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false"` | 构建通过。164 项中 155 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过 |
| `pnpm --dir cudx-agent-web run test:unit workflow` | 5 个文件，19 项已有测试通过 |
| `pnpm --dir cudx-agent-web run build` | 生产构建通过，有分包大小警告 |
| `pnpm --dir cudx-agent-web run typecheck` | 未通过，2 处错误，见 WF-24 |

额外使用临时 Vitest 用例验证真实表单控件、抽屉请求体、选项迁移及指数解析，使用 JShell 调用当前编译产物验证服务端过滤与合并。临时文件已清理，未运行浏览器到数据库的端到端测试，未写入实际业务数据。本轮仅更新报告。

---

## 第四轮复核（76cc40b7）

对比 `d4a71196..76cc40b7`。第三轮列出的 WF-10 至 WF-15 原场景均通过针对性验证。**新增 5 项问题，其中最应优先处理的是会签时无意覆盖他人的修改，以及审批时未编辑的高精度数字被改写。** 两者都与审批页面提交整份表单有关，可一起修复。下文保留历次报告及对应提交的行号。

### 第三轮问题复核

| 编号 | 本次验证结果 |
| --- | --- |
| WF-10 | [请求解析和精确读回](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/ExactNumberMapDeserializer.java#L57)已修复。对真实请求 DTO 重测，数字 `100.000000000000001` 在上限 100 时被拒绝，`99.999999999999999` 经新读取方法保留原值。浏览器与表单规则解析还有独立问题，见 WF-17、WF-18。 |
| WF-11 | [发起追踪](../cudx-agent-web/src/utils/workflowStartTracker.ts#L141)在发送前登记请求，按请求号维护记录。先重开后超时、两个请求逆序超时的组件回归通过。 |
| WF-12 | [成功事件](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L374)已绑定当前会话及定义。切换至 B 后 A 成功不再发出导航事件，组件回归通过。 |
| WF-13 | [缓存作用域](../cudx-agent-web/src/utils/workflowStartTracker.ts#L49)包含租户、用户及组织。[退出清理](../cudx-agent-web/src/stores/auth.ts#L61)及旧回调失效有测试覆盖。未在真实浏览器切换账号。 |
| WF-14 | [核对入口](../cudx-agent-web/src/views/workflow/start/Index.vue#L36)指定 `STARTED`，[任务页](../cudx-agent-web/src/views/workflow/tasks/Index.vue#L88)处理路由及缓存激活。首次进入、缓存恢复两项组件测试通过。 |
| WF-15 | [发起页](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L354)传递预期版本，[后端](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L195)对不匹配的新申请返回 409，已存在的请求号仍先按原实例处理。版本检查通过，切版后的字段迁移见 WF-19、WF-20。 |

### WF-16 · P1　会签时，直接同意可能撤销另一人的修改

**组件和服务分别复现。** 会签通过比例设为 100%，A、B 同时打开金额为 80 的待办，金额对两人都可编辑。A 将金额改为 90 并同意，B 在原页面没有改金额，直接同意。

- [审批抽屉](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L336)在存在可编辑字段时复制整份表单。临时组件测试捕获到 B 未编辑时仍提交 `amount: 80`。
- [办理服务](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L227)获取实例锁后会读取最新表单，但[表单合并](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L238)将提交中存在的字段视作本次输入。连续调用合并方法，第一次返回 90，第二次返回 80，并生成一条从 90 改回 80 的变更记录。顺序执行也能发生，实例锁无法辨别旧页面上的值是否为用户主动修改。

**修复与验收**　前端只提交实际改动且可写的字段，保留主动清空的语义。后端对同一字段的并发修改校验原值或表单版本。回归应覆盖 B 未修改、只改其他字段、也改金额三种情况，前两种必须保留 90，第三种应提示冲突并允许核对。

### WF-17 · P1　审批人未改金额，页面却将高精度值提交为另一个数

**组件和服务分别复现。** 将详情的 `formData` 设为 `{"amount":99.999999999999999}`，金额可编辑。打开后直接同意，组件实际提交 100。对后端传入精确原值和该提交值，合并结果为 100，并生成金额变更记录。

[详情初始化](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L274)使用原生 `JSON.parse`，转换成 JavaScript 数值时已经舍入。[提交](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L336)又把该值送回服务端。上轮修复验证了服务端接收和读回精度，现有测试未穿过浏览器这一步。

**修复与验收**　未编辑字段不回传。需要高精度的字段在接口和编辑控件间使用十进制字符串或无损解析方式。分别验证原值展示、直接同意、只改其他字段、主动改末位，前三项不得产生金额变更。

### WF-18 · P2　表单规则中的小数边界先被舍入

**服务调用复现。** 使用默认 `ObjectMapper` 和当前编译出的表单服务，将规则写为 JSON 数字 `"max":99.999999999999999`。[规则解析](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L66)得到的上限为 `100.0`，提交字符串 `"100"` 被接受。这里失真的是规则值，与 WF-10 的请求值不同。

[规则转换](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L693)调用 `decimalValue()` 时树节点已经丢失末位。建议读取规则树时就启用精确小数解析，并确认设计器保存时未提前舍入。测试数字和字符串两种规则表示，覆盖等于边界及越界一个最小单位的情况。

### WF-19 · P2　版本刷新失败后再次加载会丢失草稿

**组件测试复现。** 在 v1 的事由字段填入“原始事由”，提交收到版本冲突。点击刷新，第一次元数据请求失败，再点击重新加载。v2 仍有相同字段，但再次提交的事由为空字符串。

[刷新函数](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L234)只用局部变量暂存草稿，[加载开始](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L182)就清空表单，[失败重试](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L229)没有再传入草稿。建议在本次弹窗会话中保留快照直到迁移成功，关闭或切换流程时清理。回归应检查业务字段内容，单看标题和业务单号无法发现问题。

### WF-20 · P2　切换到空表单版本后仍提交旧字段

**组件和服务分别复现。** v1 填写事由，冲突后刷新至没有业务字段的 v2。页面已无事由控件，但第二次请求仍包含旧事由。另以空表单调用后端发起过滤方法，结果仍保留该字段。

[初始值构造](../cudx-agent-web/src/utils/workflowForm.ts#L354)先复制全部旧值，再填充新字段默认值。[发起过滤](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L158)在字段列表为空时原样返回输入。旧字段因此可能进入新实例的表单和流程变量，用户在新版页面无法核对。

**修复与验收**　版本迁移时只保留新版存在、可写且类型兼容的字段。区分明确的空表单与允许自定义参数的调用场景，避免影响已有调用方。测试删除部分字段、删除全部字段及字段类型变化，检查最终请求与服务端过滤结果。

### 本轮验证记录

- 后端 `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=com.cudx.cloud.workflow.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false"` 构建成功。163 项中 154 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。
- 前端 `pnpm --dir cudx-agent-web run test:unit workflow` 共 5 个文件、16 项通过，`pnpm --dir cudx-agent-web run build` 成功。
- 另用现有组件夹具测试未编辑金额回传、高精度金额、刷新失败后重试、切换空表单四个场景，四项预期保护断言均失败。临时文件已清理。通过 JShell 调用编译产物核对精度、合并和空表单过滤结果。未执行完整浏览器到数据库的端到端验证，未实际写入业务数据。本轮只更新报告。

---

## 第三轮复核（d4a71196）

对比 `92a5a2f0..d4a71196`。**WF-08、WF-09 已通过原场景回归，WF-10、WF-11 仍有边界问题。** 历史详情已按查看者身份区分字段范围。建议先修 WF-11 的无提示换号和 WF-13 的恢复记录隔离，再处理精度与导航问题。以下行号对应本轮提交，后文保留前两轮审查记录。

### 原问题复核

| 编号 | 结论 | 证据 |
| --- | --- | --- |
| WF-08 | 原问题已修复 | [发起弹窗](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L204)对元数据成功、失败和加载结束均检查当前请求，提交前后核对定义。已有切换测试通过。 |
| WF-09 | 原问题已修复 | [任务抽屉](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L355)按请求序号管理提交状态，只关闭匹配的任务。A 审批完成时 B 保持打开的测试通过。 |
| WF-10 | 部分修复 | [服务端比较](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L377)已使用十进制数，原字符串反例被拒绝。JSON 数字进入服务前和表单读回时仍可能舍入。 |
| WF-11 | 部分修复 | [恢复操作](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L253)可复用原请求号。先超时再关闭、重开、恢复并重试的测试通过。先重开、后超时时仍可无提示生成新请求号。 |
| 历史字段范围 | 已按本次提交的规则调整 | [权限计算](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDetailViewSupport.java#L130)保留管理员、全局范围及抄送人的已完成节点并集。普通参与者按本人节点计算，纯部门查看者按开始节点只读。对应角色测试通过。 |

### WF-10 · P2　十进制精度在 JSON 解析时丢失

使用当前编译出的 `StartInstanceRequest`、`WorkflowFormService` 及项目测试同款默认 `ObjectMapper`，将数字字段上限设为 100。以下均为实际调用结果。

| 场景 | 结果 |
| --- | --- |
| 字符串 `"100.000000000000001"` | 服务拒绝，符合预期 |
| JSON 数字 `100.000000000000001` | [请求 DTO](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/dto/StartInstanceRequest.java#L20)中的值已是 `100.0`，服务接受 |
| 合法字符串 `"99.999999999999999"` | 服务返回精确值，序列化后仍精确，按[详情读取方式](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L503)读回得到 `100.0` |

[审批读取](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskRejectAndAuditHelper.java#L504)也使用无类型的对象映射。建议统一工作流数字字段的传输及读取方式，在第一次解析时保留十进制精度。测试需经过请求反序列化、保存、详情读回和再次审批。以上未启动完整 HTTP 服务，部署环境若有额外的映射器配置，需以接口测试复核。

### WF-11 · P1　先关闭重开、后收到超时，重试保护失效

两项临时组件测试均复现。使用相同流程、相同表单，模拟接口延迟返回。

1. 第一次提交尚未完成就关闭并重开。此时第一次请求才超时。再次提交没有出现核对提示，两个请求号不同。若首次实际成功，存在重复发起风险，未验证重复落库。
2. 第一次请求仍在等待，重开后第二次提交先超时，恢复记录指向第二次。随后第一次也超时，记录被改回第一次，第二次请求号丢失。

[打开弹窗](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L237)只读取一次恢复记录。[异常处理](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L373)在校验当前会话前就覆盖存储，旧请求结果也不会同步到已打开的新弹窗。

**建议**　在发送前登记在途请求，按申请人、定义和请求号分别跟踪结果。重开时明确提示仍在提交或结果未知，迟到回调只更新对应请求。回归覆盖两次提交按相反顺序返回，确认不会静默换号或丢失较新的记录。

### WF-12 · P2　旧申请成功后仍触发新页面导航

**组件测试复现事件，父页面行为经代码核对。** 提交 A 后取消，打开 B，再让 A 成功返回。B 弹窗本身仍可见，但组件发出了 `started` 事件。[成功回调](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L363)只对关闭弹窗做了会话校验，[父页面](../cudx-agent-web/src/views/workflow/start/Index.vue#L32)收到事件就跳到任务中心，打断 B 的填写。

**建议**　把导航事件与弹窗关闭放入同一会话判断。旧申请仍可显示成功通知和清理自身记录。父子组件联测应断言路由和 B 的输入均保持不变。

### WF-13 · P1　待核对申请未按登录用户隔离

**静态审查，未做真实账号切换。** [存储键](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L82)仅含流程定义 ID，内容包括标题、业务单号、表单值和请求号。[退出登录](../cudx-agent-web/src/stores/auth.ts#L54)清理令牌与页签，未见工作流记录清理。同一标签页更换账号且可发起同一定义时，存在恢复上一位用户申请内容的风险。记录中的 `savedAt` 也未用于过期判断。

**建议**　参考[页签作用域](../cudx-agent-web/src/stores/tabs.ts#L55)，按租户、用户和组织隔离，退出时清理并阻止退出前的迟到回调重新写入。只保存恢复所需字段并设置有效期。用两个测试账号验证切换后不显示前一账号的恢复提示或内容。

### WF-14 · P2　前往“我发起的”未选中对应页签

[核对按钮](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L277)发出 `check-started`，[父页](../cudx-agent-web/src/views/workflow/start/Index.vue#L74)与普通成功事件共用跳转，只打开 `/workflow/tasks`。[任务页](../cudx-agent-web/src/views/workflow/tasks/Index.vue#L24)首次进入默认选中 `TODO`，未读取目标页签。用户可能因待办中没有刚提交的申请而误判结果。

**建议**　核对入口显式指定 `STARTED`，任务页首次进入和缓存恢复时均切换并刷新“我发起的”。分别验证首次打开和已缓存其他页签两种情况。

### WF-15 · 待确认　填写期间发布新版本，提交可能改用另一版表单

[发起元数据](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L133)返回生效版本，但[提交参数](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L356)未携带用户看到的版本。[服务端发起](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L191)重新选择生效版本，再按该版本过滤表单。若填写期间切版，旧版有值的字段可能被新版忽略，或新版必填项在旧页面无法填写。

**建议**　明确是否允许版本变化后直接发起。若要求用户确认新版本，首次创建时校验预期版本，保留已填写内容并提示刷新。已有请求号的幂等重试仍按原实例版本处理。该项仅做代码核对，未模拟在线发布。

### 本轮验证记录

- 后端运行 `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=com.cudx.cloud.workflow.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false"`。163 项中 154 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。
- 前端运行 `pnpm --dir cudx-agent-web run test:unit workflow`，4 个文件共 10 项通过。`pnpm --dir cudx-agent-web run build` 成功。
- 另外基于现有组件夹具运行 3 个临时测试，WF-11 两项与 WF-12 一项保护断言失败，已清理临时文件。WF-10 用 JShell 调用本次编译产物复核。未执行浏览器端到端测试。本轮仅修改此报告。

---

## 第二轮复核（92a5a2f0）

对比 `37ac219e..92a5a2f0`。原报告 7 个具体场景均有针对性修复，已有相关测试通过。本轮另复现 3 个缺陷，发现 1 项重试风险。下方初审记录保留历史行号，当前状态以本节为准。

### 原问题复核

| 编号 | 结论与依据 |
| --- | --- |
| WF-01 | 原报告中的响应副本问题已修复。[详情](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowRuntimeServiceImpl.java#L317)使用过滤后的表单构建摘要，[同意和退回](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/controller/WorkflowRuntimeController.java#L136)返回办理结果 DTO。控制器序列化测试通过。历史视角的字段范围仍需确认。 |
| WF-02 | 详情与监听日志乱序已修复。[加载逻辑](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L239)校验请求序号和可见状态，提交前复核任务归属。A、B 逆序返回测试通过。提交完成后的另一个时序问题见 WF-09。 |
| WF-03 | 原阻塞路径已修复。[发布校验](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDefinitionServiceImpl.java#L422)检查必填冲突，存量实例校验失败后[清除硬截止并通知人工接管](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/job/WorkflowTaskTimeoutJob.java#L345)。发布规则及调度接管单测通过，未做真实数据库联调。 |
| WF-04 | 已修复。[办理条件](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L158)同时要求加载成功、详情匹配且任务待办。加载中、失败及重试成功的组件测试通过。 |
| WF-05 | 原整页反复回卷已修复。[超时扫描](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/job/WorkflowTaskTimeoutJob.java#L169)记录起始游标，限制回卷次数及上界。100 条整页与超过 5000 条的跨轮续扫测试通过。 |
| WF-06 | 同一弹窗内已修复。[快照比对](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L140)包含标题，原样重试及仅变动首尾空格复用请求号，改名且上次结果未知时先确认。关闭后重开的边界见 WF-11。 |
| WF-07 | 原非有限值问题已修复。[数字规范化](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L439)拒绝非有限值和溢出，发起与审批测试通过。有限小数的精度问题见 WF-10。 |

初审另外两项风险中，[审批表单回写](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskActionSupport.java#L267)和[下一顺位激活](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/task/WorkflowTaskSequenceAndLinkHelper.java#L157)均已改为条件局部更新。[历史视角](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowDetailViewSupport.java#L364)仍采用已完成节点可见字段的并集，需业务方确认适用人群。本轮未将该设计认定为缺陷。

### WF-08 · P1　发起弹窗切换流程后，旧请求提前解锁提交

**组件测试已复现。** 打开流程 A，元数据尚未返回时取消，打开 B。保持 B 请求未完成，让 A 成功返回，此时 B 的提交按钮已经可用。测试验证了按钮状态，未实际创建实例。

[发起页](../cudx-agent-web/src/views/workflow/start/Index.vue#L74)复用同一弹窗。[加载函数](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L94)直接覆盖表单、权限和加载状态，[提交函数](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L132)读取当前定义 ID。旧响应可使 A 的表单与 B 的定义同时生效，旧请求失败也会影响新弹窗。

**建议**　打开、关闭和重试时使上一轮请求失效。仅当前请求可更新数据、错误与加载状态。提交前和异步校验后都检查已加载定义与当前定义一致。补测 A 先返回、A 后返回和 A 失败三种顺序。

### WF-09 · P2　上一笔审批完成后关闭新任务抽屉

**组件测试已复现。** 点击 A 的同意按钮并暂缓返回，打开 B 并确认标题已切换，再让 A 成功返回。B 抽屉随即关闭，可能打断填写。测试中发给后端的仍是 A，未观察到误批 B。

[提交逻辑](../cudx-agent-web/src/views/workflow/tasks/InstanceDetailDrawer.vue#L309)在请求前核对序号，成功后却直接关闭当前抽屉。建议保留 A 的列表刷新事件，仅在提交时的序号和任务 ID 仍匹配时关闭抽屉。提交中状态也应归属具体请求，避免旧请求清理新任务状态。

### WF-10 · P2　数字上限判断与实际保存精度不一致

**直接调用编译后的服务已复现。** 对 `NUMBER` 字段设置 `max = 100`，调用 `filterAndValidateForStart`。字符串 `"101"` 被拒绝，字符串 `"100.000000000000001"` 却返回 `{amount=100.000000000000001}`。验证范围止于服务返回值。

[上下界比较](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L375)使用双精度浮点数，第二个值被舍入到 100，而[规范化](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L455)保留原始十进制精度。[变更判断](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/form/WorkflowFormService.java#L509)同样可能将两个不同的高精度值视为相同。

**建议**　统一规则上下界、输入值及变更判断的十进制精度，使用 `BigDecimal.compareTo`。回归覆盖等于上限、略超上限、略低于下限及仅末位变化的审批修改。

### WF-11 · 待确认　超时后关闭重开会丢失重试保护

**组件测试确认请求号改变，未验证重复落库。** 发起超时后点击取消，再打开相同流程并提交相同内容，两次请求号不同。[打开弹窗](../cudx-agent-web/src/views/workflow/start/StartDialog.vue#L117)清空上一次请求和结果未知标志，[服务端](../cudx-platform/cudx-workflow-service/src/main/java/com/cudx/cloud/workflow/service/impl/WorkflowInstanceStartSupport.java#L168)按请求号查重。若第一次实际已成功，用户将重开视作重试时可能重复申请。

需区分“重试上次申请”和“另发一笔相同申请”。建议结果未知时保留本次会话内的待核对记录，重开时提供核对、重试或明确新建的选择，避免对合法的同内容新申请强制去重。

### 本轮验证范围

- 后端执行 `mvn -B test -pl cudx-platform/cudx-workflow-service -am "-Dtest=Workflow*Test,ApprovalNodeExecutorTest,ParallelNodeExecutorTest,ControlledAction*Test" "-Dsurefire.failIfNoSpecifiedTests=false"`。构建成功，157 项中 148 项通过，9 项 PostgreSQL 集成测试因 Docker 不可用跳过。
- 前端使用 pnpm 12.31.0 执行 `pnpm --dir cudx-agent-web run test:unit workflow`，已有 4 个文件共 7 项通过。`pnpm --dir cudx-agent-web run build` 成功。
- 另用现有组件测试夹具和模拟接口运行 3 个临时反例，WF-08、WF-09、WF-11 的预期保护断言均失败，已复测并清理临时文件。WF-10 用 JShell 直接调用当前编译产物验证。未进行浏览器端到端或真实数据库复现。本次只更新审查文档。

---

## 初审归档（37ac219e）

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

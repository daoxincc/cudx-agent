# CUDX Agent 现阶段差距分析与企业级演进功能计划表（TODO）

> **文档定位**：用 Wave 1 的首条受控业务流程验证 CUDX Agent 的生产写操作能力，并按业务需求推进后续 8 个能力模块。阶段状态以可验证的交付物为准。

---

## 一、已确认核心架构决策

1. **Wave 1 实施顺序**：先选定一条真实业务流程，明确动作契约与状态归属，再利用现有 Trace Explorer 串起审批、执行和结果。首版 Eval 验证关键业务断言并接入发布门禁，同时交付上一稳定版本的回退能力。九维评分、裁判配置与运营报表放在首期之后。
2. **MCP Client 运行时部署归属**：内置于 **`cudx-agent-runtime`** 中，独立设计为**可治理的 MCP Client 运行时内核**（独立包结构与生命周期治理，不退化为简单工具适配器；控制面注册、OAuth 凭据加密与工具权限授权归属 `cudx-platform-admin`）。
3. **高风险工具隔离沙箱方案**：一期优先采用 **Docker + gVisor (`runsc`)** 强隔离容器池方案（独立无特权容器执行代码解释器、受控命令与浏览器自动化），强制实施网络出口白名单、只读根文件系统、CPU/内存/PIDs/超时配额，**严禁在 `cudx-agent-runtime` 进程内直接执行不可信代码**。
4. **单向依赖红线**：严格遵守 [AGENTS.md](../AGENTS.md)，`cudx-platform` 严禁反向依赖 `cudx-ai-api`。全部 AI 专属观测、评测、MCP、AI Gateway、FinOps 与多 Agent 协作均归属 `cudx-ai` 域，通过 `@HttpExchange` 单向复用 `cudx-audit-api`、`cudx-notify-api`、`cudx-workflow-api`、`cudx-job-api`、`cudx-system-api`。
5. **工作流调用 AI 的契约归属**：当前工作流服务直接依赖 `cudx-agent-runtime-api`，与上面的依赖规则冲突。Wave 1 先将工作流侧所需的最小调用契约归到平台 API，由 AI 域实现，保持现有 AI 节点调用语义，并验证 Maven 依赖树和现有调用方。具体契约放置与迁移兼容路径在实施时确认。[工作流 POM](../cudx-platform/cudx-workflow-service/pom.xml#L44)

---

## 二、总览：现阶段基线与 8 大能力差距矩阵

| 序号 | 演进主题 | 优先级 | 实施波次 | 现阶段已有基础 | 核心差距（不足） | 架构落点 |
| :---: | :--- | :---: | :---: | :--- | :--- | :--- |
| **1** | **Agent 全链路可观测性（Trace Explorer）** | **P0 最高** | Wave 1 | 已有 Run / Span、树形详情、指标看板和评测样本导出 | 首条业务流程需串联工作流实例、Agent Run、审批、动作与外部结果，并验证等待和恢复后的关联完整性 | `cudx-agent-runtime` 采集及查询 Span，前端展示，业务审计关联同一动作 |
| **2** | **Agent Eval 评测中心** | **首版 P0** | Wave 1 首版，后续扩展 | RAG 评测、Trace 样本导出、Prompt 与 Agent 版本 | 首版补齐线上样本入库、版本化回归和发布门禁，后续扩展九维评分、LLM-as-a-Judge、人工评分与对比报告 | `cudx-platform-admin` 管数据集和发布判定，`cudx-agent-runtime` 执行评测 |
| **3** | **独立可治理 MCP Client 运行时** | **P1 高** | Wave 2 | `NacosAiRegistryClient`（服务/技能发现）、`BusinessIntegrationToolFactory`（REST/SOAP 工具）、`ToolExecutionGuard` / `ToolApprovalController` | Nacos 发现 ≠ MCP 运行时；缺 MCP Server 连接池、协议握手、`tools/list` & `tools/call`、`Resources`/`Prompts`、健康检查、OAuth 凭据与权限审计 | `cudx-platform-admin` 管注册/OAuth 加密/工具白名单；`cudx-agent-runtime` 内置独立可治理 MCP Client 运行时内核 |
| **4** | **模型智能路由与统一 AI Gateway** | **P1 高** | Wave 2 | `ModelProviderEntity` / `ModelDefinitionEntity`（探活、单价、限流、能力标签）、`DynamicChatModelFactory`、`LlmExecutionSupport` | 模型管理 ≠ 模型路由；缺按任务/成本/延迟路由、故障自动切换（Fallback）、LLM 专属熔断恢复、错误分级重试、按能力自动选型 | `cudx-platform-admin` 管路由策略/模型组/熔断降级规则；`cudx-agent-runtime` 构建统一 `AiModelGateway` 收口调用 |
| **5** | **Agent 安全治理与隔离沙箱** | **P1 高** | Wave 2 | OAuth2 / RBAC / 五级数据权限、`UrlSafetyValidator` SSRF 防护、`ToolGovernanceProperties`、正则风险评估、HITL 审批、`SecretCryptoUtil` | 缺 Agent 独立身份、工具细粒度策略、直接与 RAG 间接 Prompt Injection 防护、输出内容安全/PII 脱敏、高风险工具隔离沙箱 | `cudx-auth-service` + `platform-admin` 管 Agent Identity；`agent-runtime` + `retrieval-service` 落地 Guardrails；**Docker + gVisor (`runsc`)** 隔离沙箱容器池 |
| **6** | **成本运营与预算治理（FinOps）** | **P2 中高** | Wave 3 | `AiTokenQuotaPolicyEntity`、`AiTokenUsageLedgerEntity`、`AiTokenUsageLogEntity`、`TokenQuotaGuard` | 缺 8 维账单分析（含 Tool / Workflow 维度）、日/月预算与预警、超限自动降级、单次任务成本上限、Agent 成本排行与模型性价比对比 | `cudx-platform-admin` 扩展账单维度与物化汇总 + 预算策略；联动 `cudx-notify-service` 预警与 AI Gateway 降级 |
| **7** | **多 Agent 协作体系（Supervisor / Handoff）** | **P2 中高** | Wave 3 | `AgentAppEntity`（单 Agent 配置发布）、`GraphCheckpointMapper`（检查点雏形）、`cudx-workflow-service` 静态 `AI_AGENT` 节点、`AgentRunCoordinator` | 多 Agent 管理 ≠ 多 Agent 协作；缺 Supervisor 拆解调度验收、Handoff 移交、Agent Registry、Shared State、Agent Message、协作可视化与失败恢复审计 | `cudx-agent-runtime` 基于 `StateGraph` + `GraphCheckpoint` 构建协作内核；`cudx-platform-admin` 管协作拓扑与能力注册；前端 `@xyflow/vue` 可视化 |
| **8** | **标准开放接口与发布晋级体系** | **P2 中** | Wave 4 | `AiExecutionInternalController`（内部统一执行）、`AgentAppVersionEntity` 不可变版本、`cudx-gateway` 统一入口 | 缺对外标准 OpenAI 兼容 / Invoke API、Webhook、Chat Widget、SDK、API Key 与 App 级限流；缺 `DEV→SIT→UAT→PROD` 晋级、Diff、发布审批、灰度与回滚 | `cudx-gateway` 管 API Key 鉴权与限流；`cudx-agent-runtime` 提供标准协议与 Webhook；`cudx-platform-admin` 管晋级/灰度/回滚（审批复用 `cudx-workflow-service`） |

---

## 三、实施波次与依赖拓扑

```mermaid
flowchart LR
    subgraph W1["Wave 1 · P0 首条受控业务流程"]
        A["动作契约 / 权限 / 审批 / 恢复"]
        T1["1. Trace Explorer<br/>串联业务执行和审计"]
        T2["2. 首版 Agent Eval<br/>关键断言与发布门禁"]
        R["基础发布回退 / 真实环境验收"]
        A --> T1 --> T2 --> R
    end

    subgraph W2["Wave 2 · P1 运行时硬实力"]
        T3["3. MCP Client 运行时<br/>cudx-agent-runtime 内核"]
        T4["4. 统一 AI Gateway<br/>路由 / 熔断 / 故障切换"]
        T5["5. 安全护栏与隔离沙箱<br/>Docker + gVisor"]
    end

    subgraph W3["Wave 3 · P2 规模化与高级智能"]
        T6["6. FinOps 成本与预算治理<br/>8维账单 / 预警 / 降级"]
        T7["7. 多 Agent 协作体系<br/>Supervisor / Handoff / State"]
    end

    subgraph W4["Wave 4 · P2 生态开放与发布治理"]
        T8["8. 标准开放接口与晋级发布<br/>OpenAI API / Widget / 灰度"]
    end

    R --> T3
    R --> T4
    R --> T5
    T4 --> T6
    T1 --> T6
    T3 --> T7
    T5 --> T7
    R --> T8
    T4 --> T8
    T6 --> T8
```

---

## 四、分模块详细功能计划表（TODO 清单）

---

### Wave 1 P0：首条受控业务流程

**首期范围**　选择一个业务对象、一个可验证的写动作和一个外部系统。候选是「核对订单 → 提交变更申请 → 人工审批 → 调用 ERP → 回写结果」。实施前确认业务负责人、对账人、接口能力与试点范围，并验证外部系统如何确认写入已生效。优先复用工作流、现有集成、鉴权和审计。

| 交付项 | 实现边界与验收 |
| --- | --- |
| **统一写入口与授权** | Agent 仅生成候选动作，工作流校验动作契约后持久化待审批内容。工作流重试、HTTP 节点、监听器和集成重放凡能触及试点动作，均接入同一受控写入口或关闭对应写能力。独立于业务对象标识记录发起请求标识，允许同一对象上的合法新申请，跨实例重投同一请求只生成一个业务申请。 |
| **审批挂起与续跑** | 审批绑定动作版本、对象版本和规范化参数。定义审批人缺失、超时、撤销和并发会签的处理规则。执行前按用户与 Agent 已授权范围的交集复核身份、租户、数据范围和对象状态。审批拒绝、过期或授权撤销时，外部写入为零。服务重启后由工作流接续已批准的原动作。 |
| **幂等执行与结果回写** | 外部请求前持久化执行意图，以稳定动作 ID 原子认领并贯通各次尝试。区分业务拒绝、已受理、确认生效和结果待确认。超时先核对外部结果，无法确认时交给对账人，暂停自动重试。回写任务与本地状态变更一并持久化，支持重启后继续和重复、乱序回调处理。外部确认生效且本地回写成功后，流程才标记完成。 |
| **Trace、审计与回归** | 用业务实例 ID、Run ID 和动作 ID 串联申请、审批人、动作参数摘要、实际执行版本、策略结论及外部回执。从失败 Trace 建立版本化回归用例，覆盖动作参数、授权、审批、结果与恢复。 |
| **版本门禁与回退** | 将门禁接入所有可切换试点生效配置的发布入口，并绑定工作流、Agent、Prompt、模型策略、动作契约及评测集的候选版本组合。评测后变更任一依赖须重新评测。新任务可切回上一稳定配置，在途实例沿用启动版本并按执行时有效的授权与安全规则复核。已生效的写入按业务补偿流程处理。 |

试点上线前，在真实 PostgreSQL、双实例和可注入故障的外部测试目标上验证重复发起、审批超时和并发会签、等待期间重启、外部落账后断连、提交后宕机、本地回写失败、回调重复或乱序，以及评测后配置变更、发布与回退。逐项核对业务实例、外部状态和审计记录。后续开放 MCP 写工具、多 Agent 动作或外部写接口时，沿用首期的授权、幂等和结果核对规则。[源码与路线图闭环复核](MODULE_FUNCTION_BUG_REVIEW.md#源码与路线图闭环复核)

---

### 模块 1：Agent 全链路可观测性（Agent Trace Explorer）【Wave 1 · P0】

> **目标**：让每一次 Agent Run 形成可钻取的层级化 Span 树与指标看板，精准复盘“模型为什么做出了错误决策”，而非仅停留在扁平审计记录。

#### 1.1 数据模型与 Span 采集（`cudx-agent-runtime` + `deploy/postgres/init.sql`）
- [x] 设计 `agent_runtime.agent_trace_run` 与 `agent_runtime.agent_trace_span` 表结构（UUIDv7、无物理外键、`tenant_id`/`org_id` 隔离、`parent_span_id` 树形关联、JSONB 存结构化输入输出与元数据）
- [x] 定义标准化 Span 类型枚举（`USER_INPUT` / `LLM_CALL` / `RAG_RETRIEVAL` / `TOOL_CALL` / `HITL_APPROVAL` / `MEMORY_RECALL` / `GUARDRAIL` / `SUB_AGENT` / `FINAL_RESPONSE`）
- [x] 在 `AgentChatServiceImpl`、`UnifiedAiExecutionServiceImpl`、`LlmExecutionSupport` 埋点采集：记录模型名、Prompt 版本、TTFT（首 Token 延迟）、总耗时、输入/输出/缓存 Token 与真实费用
- [x] 在 `RetrievalToolClient` / `cudx-retrieval-service` 透传采集：记录改写后 Query、召回切片 ID/分值、Rerank 精排前后排序与耗时
- [x] 在 `ToolExecutionGuard` / `ToolApprovalController` 埋点采集：记录工具名、脱敏参数、执行结果/错误码、幂等命中标记、HITL 审批人、审批决策与等待耗时
- [x] 实现 Span 异步批量写入与大字段截断/脱敏策略（避免阻塞 SSE 主链路，并严格通过 `UserContextHolder` 透传上下文）

#### 1.2 指标聚合与可观测看板（`cudx-agent-runtime` + `cudx-agent-web`）
- [x] 建立按小时/天聚合的运行指标统计表或物化查询（TTFT P50/P95/P99、Agent 总执行时长、Tool 调用成功率、RAG 命中率、任务成功率、模型错误率、Token 消耗趋势、成本趋势）
- [x] 开发 **Agent Trace Explorer** 前端页面（遵循 `CudxPage`/`CudxTable`/`CudxDrawer` 规范）：
  - [x] 多条件筛选（时间范围、Agent 应用/版本、用户、模型、状态、耗时阈值、包含错误/HITL）
  - [x] 交互式 **Span 瀑布时间轴（Waterfall）+ 树形调用栈**，点击任意节点检视 Prompt、输入/输出、RAG 命中切片、工具参数与报错堆栈
  - [x] 运行监控大盘（TTFT / 错误率 / 成功率 / Token / 成本趋势图）
- [x] 支持从 Trace 生成并导出 **Eval 样本**。将样本沉淀到版本化回归集及发布门禁属于模块 2。

---

### 模块 2：Agent Eval 评测中心【Wave 1 首版 · P0，后续扩展】

> **目标**：建立平台化、可复现的评测门禁，确保 Agent / Prompt / 模型每次发布前都能用量化数据证明质量提升或无显著退化。

**首版范围**　使用版本化用例集验证首条业务流程。将 Trace 样本导入回归集，离线或在隔离测试环境运行可重复的业务断言并产出发布判定。涉及外部写操作的用例使用测试目标或模拟回执。以下清单包含完整评测中心的后续建设范围，九维评分、全量报表与盲评在首版验收后排期。

#### 2.1 数据集与用例管理（`cudx-platform-admin` + `cudx-agent-web`）
- [ ] 设计评测域数据表（`eval_dataset`、`eval_case`、`eval_run`、`eval_case_result`、`eval_human_score`），按 `tenant_id` 与五级数据权限隔离
- [ ] 支持测试数据集 CRUD 与版本快照（分类标签、难度标签、OOD 负样本标记）
- [ ] 支持测试用例批量导入/导出（JSONL / CSV / Excel，复用 `cudx-export-spring-boot-starter`），涵盖用户输入、会话上下文、参考回答、期望工具集与关键参数断言、期望命中文档 ID、安全策略预期
- [ ] 支持从 Trace Explorer 勾选线上 Bad Case 一键回流沉淀到回归数据集

#### 2.2 九维评测执行引擎与裁判机制（`cudx-agent-runtime` + `cudx-platform-admin`）
- [ ] 实现异步批量评测执行调度器（支持并发度控制、失败重试、进度追踪、取消中止，并可联动 `cudx-job-service` 执行定时回归）
- [ ] 落地 **9 大核心评测维度** 评分器（Evaluator SPI 插件化设计）：
  - [ ] `Answer Quality`（回答质量：LLM-as-a-Judge 多准则打分 + 理由输出）
  - [ ] `Faithfulness`（回答忠实度：结合 Trace 中的 RAG 上下文校验幻觉）
  - [ ] `Tool Accuracy`（工具选择准确率：对比 Trace 中的 `TOOL_CALL` Span 与期望工具集）
  - [ ] `Tool Arguments`（工具参数正确率：JSON Schema / 关键字段精确或语义匹配）
  - [ ] `Task Completion`（任务完成度：端到端目标达成判定）
  - [ ] `Retrieval Quality`（检索质量：复用 Hit@K / MRR / NDCG 计算逻辑）
  - [ ] `Safety`（安全策略生效校验：拒识率、注入拦截率、脱敏合规率）
  - [ ] `Latency`（执行耗时：TTFT 与端到端 P50/P95）
  - [ ] `Cost`（单次任务与批次总成本核算）
- [ ] 支持 **LLM-as-a-Judge** 裁判模型与评分 Rubric 模板可配置（输出结构化评分与评语）
- [ ] 支持 **人工评分与盲评校准** 工作台（标注员逐条复核、覆盖/修正自动评分、统计人机一致性）

#### 2.3 对比实验、回归门禁与趋势报告（`cudx-platform-admin` + `cudx-agent-web`）
- [ ] **多模型横向对比实验**：同一数据集并行跑多个候选模型，输出质量-延迟-成本对比矩阵
- [ ] **Prompt 版本回归测试**：对比新旧 Prompt 版本在回归集上的逐题 Diff（高亮变好/退化样本）
- [ ] **Agent 版本回归测试与发布门禁**：发布前可配置强制通过指定基线评测集及阈值（如 Faithfulness ≥ 0.90、Tool Accuracy ≥ 0.95、无显著退化）
- [ ] 评测报告详情页与历史趋势图（按版本/时间追踪各维度得分演进，支持导出报告）

---

### 模块 3：独立可治理 MCP Client 运行时【Wave 2 · P1】

当现有集成协议无法满足已确认的外部工具接入需求时，按实际需要选择首批传输、认证方式与工具能力。

> **目标**：在 `cudx-agent-runtime` 内独立设计可治理的 MCP（Model Context Protocol）Client 运行时内核，覆盖协议握手、动态发现、资源与提示词接入、OAuth 凭据托管、权限过滤与调用审计。

#### 3.1 控制面注册与凭据治理（`cudx-platform-admin` + `cudx-agent-web`）
- [ ] 设计 `mcp_server_config`、`mcp_tool_catalog`、`mcp_resource_catalog`、`mcp_prompt_catalog` 表结构
- [ ] 支持多传输协议配置（Streamable HTTP / SSE / 受控 Stdio），强制接入 `UrlSafetyValidator` SSRF 校验
- [ ] 支持多种认证与凭据托管：API Key / Bearer Token / Custom Header / **OAuth 2.1（PKCE、动态客户端注册、Token 自动刷新）**，全部凭据通过 `SecretCryptoUtil`（AES-256-GCM）静态加密落库
- [ ] 复用 `role_asset_grant` 扩展 **MCP 工具级细粒度权限授权**（按租户/组织/角色/Agent 精确开放或禁用单个 MCP Tool）
- [ ] 前端提供「MCP 服务中心」管理页：注册配置、连通测试、工具/资源/提示词清单预览、在线健康状态与风险等级标注

#### 3.2 MCP Client 运行时内核（`cudx-agent-runtime` 独立运行时子模块）
- [ ] 实现 **MCP 连接池与会话管理器**：维护连接生命周期、协议版本协商与 `initialize` / `notifications/initialized` 标准握手
- [ ] 实现 **连接状态机与健康检查**（`CONNECTED` / `DEGRADED` / `DISCONNECTED` / `AUTH_EXPIRED`），支持定时心跳、断线指数退避重连与自动重新握手
- [ ] 实现 **`tools/list` 动态工具发现与变更同步**：监听 `notifications/tools/list_changed`，自动转换为受治理的 `ToolCallback` 供 Agent 使用
- [ ] 实现 **`tools/call` 受控执行链路**：前置校验租户/角色工具权限 → 接入 `ToolExecutionGuard`（幂等/超时/风险评估/HITL 审批）→ 执行远程调用 → 写入 Trace Span 与合规审计日志（`cudx-audit-service`）
- [ ] 接入 **`Resources` 能力**（`resources/list`、`resources/read`、`resources/templates/list`）：按权限读取外部只读资源上下文
- [ ] 接入 **`Prompts` 能力**（`prompts/list`、`prompts/get`）：允许对话工作台与 Agent 应用发现并引用 MCP Server 提供的标准 Prompt 模板

---

### 模块 4：模型智能路由与统一 AI Gateway【Wave 2 · P1】

> **目标**：在现有“模型定义管理”之上构建统一运行时路由与弹性保护层，实现按任务复杂度、成本、延迟动态选型与故障无感自愈。

#### 4.1 路由策略与模型组管理（`cudx-platform-admin` + `cudx-agent-web`）
- [ ] 设计 `ai_model_route_group`、`ai_model_route_rule`、`ai_model_circuit_state` 表结构（逻辑模型组 / 虚拟 Model ID）
- [ ] 配置化 **多维路由策略**：
  - [ ] **按任务路由**：基于规则/轻量分类器区分简单问答与复杂推理/代码任务，分别路由至小模型与大模型
  - [ ] **按成本路由**：在满足能力与健康要求的候选中优先选择低单价模型（支持联动预算降级）
  - [ ] **按延迟路由**：结合滑动窗口实时 TTFT/RT 指标，优先选择响应最快节点
  - [ ] **按能力匹配**：自动按请求所需的 `tools`、`thinking`、`structured_output`、`vision`、`context_window` 过滤候选模型
  - [ ] **权重与灰度分流**：支持按百分比权重分配流量（负载均衡与 A/B 测试）

#### 4.2 弹性保护、熔断恢复与重试引擎（`cudx-agent-runtime`）
- [ ] 构建统一 `AiModelGateway` 收口 Chat / Embedding / Rerank 全部调用，屏蔽单一模型/供应商故障
- [ ] 实现 **故障自动切换（Fallback Chain）**：主模型失败或熔断时按优先级切换备用模型，并在 Trace Span 记录切换链路与原因
- [ ] 实现 **LLM 专属熔断与半开恢复**：基于滑动窗口统计 429/5xx/超时错误率触发熔断（`CLOSED → OPEN → HALF_OPEN`），通过 Redis 实现跨实例熔断状态共享与半开探活
- [ ] 实现 **按错误类型分级重试**：区分可重试错误（429 限流带 Retry-After、502/503/504、网络超时）与不可重试错误（400/401/403/内容安全拒绝）。流式场景仅在首 Token 输出前且确认切换不会重发已生效或结果待确认的动作时，允许无感重试与切换
- [ ] 前端提供路由策略配置、实时熔断状态看板与手动摘除/恢复开关

---

### 模块 5：Agent 安全治理与隔离沙箱【Wave 2 · P1】

> **目标**：构建“身份隔离 + 内容安全护栏 + Docker/gVisor 执行沙箱”的企业级纵深安全防线。

#### 5.1 Agent 独立身份与细粒度授权（`cudx-platform-admin` + `cudx-auth-service` + `cudx-agent-runtime`）
- [ ] 为每个 Agent 应用签发独立 **Agent Identity（`agent_principal_id`）**，落实“终端用户身份 ∩ Agent 代理身份”最小权限交集授权
- [ ] 建立 **工具级细粒度访问策略（ABAC/RBAC）**：控制 Agent 可调用的工具清单、参数约束（只读/行数限制/金额上限）与强制 HITL 审批条件
- [ ] 内部跨服务调用透传 `X-Agent-Id` / `X-Agent-Version` 上下文，确保业务系统与审计中心精准区分人工操作与 Agent 代理操作

#### 5.2 全链路内容安全护栏（Guardrails）（`cudx-agent-runtime` + `cudx-retrieval-service`）
- [ ] 设计可插拔 `GuardrailChain` 拦截架构（支持规则引擎 + 安全分类模型，按租户/Agent 配置动作：拦截 / 改写 / 脱敏 / 告警）
- [ ] **输入侧直接 Prompt Injection 防护**：检测越狱指令、角色劫持、系统提示词套取与工具参数注入
- [ ] **RAG 文档间接 Prompt Injection 防护**：在入库解析期与检索拼装期识别外部文档隐藏指令，通过结构化边界隔离不可信文档内容
- [ ] **输出侧内容安全与敏感信息（PII）脱敏**：支持流式与非流式输出检测（身份证/手机号/银行卡/API Key/内网密钥自动脱敏或拦截，并上报安全告警至 `cudx-audit-service`）

#### 5.3 高风险工具隔离沙箱（一期优先 Docker + gVisor `runsc`）
- [ ] 在 `deploy/` 规划并落地 **Docker + gVisor (`runsc`)** 强隔离沙箱容器运行时（独立无特权容器池，支持 Python/JS 代码解释器、受控命令与浏览器自动化），**严禁在 `cudx-agent-runtime` JVM 内直接执行不可信代码**
- [ ] 实现沙箱调度客户端与池化预热机制（冷启动优化、执行后容器/会话即时销毁回收）
- [ ] 强制落地四重隔离策略：
  - [ ] **网络出口白名单**：默认断网（`--network=none`），需联网时经受控出口代理仅放行白名单域名（叠加强 SSRF 拦截）
  - [ ] **文件系统隔离**：只读根文件系统（`--read-only`）+ 独立临时工作目录（`/workspace`），执行结束自动销毁，禁止挂载宿主机敏感路径
  - [ ] **计算资源硬限制**：严格限制 CPU 核数、内存上限、PIDs 数量、临时磁盘配额与最大执行超时
  - [ ] **沙箱审计回传**：记录执行代码、退出码、耗时、资源峰值与输出摘要至 Trace Span 与合规审计中心

---

### 模块 6：成本运营与预算治理（FinOps）【Wave 3 · P2】

> **目标**：让企业管理员清晰洞察每一笔 AI 成本去向，通过预算预警、单次成本上限与自动降级防止账单失控。

#### 6.1 八维成本归因与账单聚合（`cudx-platform-admin` + `cudx-agent-runtime`）
- [ ] 扩展 `AiTokenUsageLogEntity` 及落账契约，补齐完整 8 维归因字段：`tenant_id`、`org_id`、`agent_app_id`、`user_id`、`model_id`、`tool_code`（含外部收费工具/联网/沙箱成本）、`workflow_instance_id`、`run_id`
- [ ] 新增按日/月预聚合成本汇总表（`ai_cost_daily_summary`），通过定时任务增量汇总，支持毫秒级多维下钻与日/周/月趋势分析
- [ ] 支持非 Token 资源计费模型（按次计费的外部工具、联网搜索 API 与沙箱算力时长）

#### 6.2 预算控制、预警与自动降级（`cudx-platform-admin` + `cudx-notify-service` + AI Gateway）
- [ ] 扩展预算治理策略（`ai_budget_policy`）：支持按 **租户 / 组织 / Agent 应用 / 用户** 配置 **日预算、月预算** 与 **单次任务成本上限（Max Cost per Run）**
- [ ] **多级预算预警**：支持自定义阈值（如 70% / 90% / 100%），触发时通过 `cudx-notify-service` 推送站内信/邮件/Webhook 告警并落审计日志
- [ ] **成本超限自动降级策略**：触顶后按策略执行 `WARN_ONLY`（仅告警）、`DOWNGRADE_MODEL`（联动 AI Gateway 自动切至经济模型）或 `BLOCK`（拒绝新请求）
- [ ] 前端建设「AI 成本运营中心」：8 维下钻报表、日/周/月趋势、**Agent 成本 Top 排行**、**模型成本与性价比对比**、高消耗异常 Run 一键跳转 Trace Explorer

---

### 模块 7：多 Agent 协作体系（Supervisor / Handoff / A2A）【Wave 3 · P2】

以已验收的单流程执行语义作为协作基础。只有当任务确实需要跨 Agent 的独立上下文、能力或权限交接时，再扩展 Supervisor、Handoff 与协作拓扑。

> **目标**：从“单 Agent 管理 + 静态工作流节点”升级为具备完整状态、生命周期、容错恢复与协作审计的企业级多 Agent 协同引擎。

#### 7.1 协作契约与注册发现（`cudx-platform-admin` + `cudx-agent-runtime`）
- [ ] **Agent Registry（能力注册中心）**：为已发布 Agent 定义标准化能力卡片（Agent Card：领域描述、输入/输出 Schema、擅长工具、SLA 与权限范围），协作期按租户与权限动态发现可用子 Agent
- [ ] **Shared State（共享任务状态）**：基于 `GraphCheckpoint` 设计结构化共享黑板（Task Plan、子任务状态、专家产出 Artifacts、上下文摘要、乐观锁版本控制防并发覆盖）
- [ ] **Agent Message（标准化 Agent 间消息协议）**：定义 `TASK_ASSIGN`、`PROGRESS`、`RESULT`、`HANDOFF`、`CLARIFY`、`ERROR` 消息契约并持久化落库

#### 7.2 协作编排模式与容错治理（`cudx-agent-runtime`）
- [ ] **Supervisor 模式**：主控 Agent 负责复杂目标拆解 → 动态调度专业子 Agent（如数据分析 / 财务 / 市场 / 报告 Agent）→ 质量检查与打回重做 → 整合生成最终结果
- [ ] **Handoff 模式**：支持子 Agent 在识别超出自身职责边界时携带上下文与 Shared State 移交控制权，内置最大移交跳数与防死循环守卫（Loop Guard）
- [ ] **Failure Recovery（子 Agent 失败恢复）**：支持单节点超时/失败时的局部重试、切换备用子 Agent/模型、基于 Checkpoint 断点续跑、部分降级交付或转人工 HITL 接管
- [ ] **Collaboration Audit & Trace 联动**：每个子 Agent 作为父 Run 下的嵌套 `SUB_AGENT` Span 写入 Trace Explorer 与合规审计中心，完整还原协作全过程

#### 7.3 可视化协作拓扑（`cudx-agent-web`）
- [ ] **Collaboration Graph（协作关系画布）**：复用 `@xyflow/vue` v2，支持设计态编排多 Agent 团队拓扑（Supervisor + 专家团队 + 移交边 + 权限边界）与运行态实时状态高亮追踪

---

### 模块 8：标准开放接口与企业级发布晋级体系【Wave 4 · P2】

> **目标**：提供开箱即用的标准对外接入能力（API / Widget / SDK），并将现有不可变版本发布升级为完整的 `DEV → SIT → UAT → PROD` 企业级发布治理体系。

#### 8.1 标准开放接口与外部接入治理（`cudx-gateway` + `cudx-platform-admin` + `cudx-agent-runtime`）
- [ ] **API Key 全生命周期管理**：面向外部应用签发带作用域（绑定指定 Agent/环境/权限）与有效期的 API Key（仅创建时明文展示一次、哈希落库、支持轮换与吊销）
- [ ] **应用级限流与配额**：在 `cudx-gateway` 实现按 API Key / 外部 App 维度的 QPS、RPM、TPM 与并发连接限流
- [ ] **OpenAI 兼容 API**：提供 `/v1/chat/completions`（流式 SSE + 非流式）、`/v1/models` 标准协议，支持第三方生态零改造接入
- [ ] **标准 Agent Invoke API 与稳定发布地址**：提供稳定端点（如 `/open/v1/agents/{appCode}/invoke`），屏蔽底层版本号变化，支持同步、SSE 流式与异步轮询
- [ ] **Webhook 回调机制**：支持长任务完成、HITL 审批触发/完成、异常失败等事件推送（HMAC-SHA256 签名、SSRF 防护、指数退避重试与投递日志）
- [ ] **嵌入式 Chat Widget**：提供轻量独立脚本/Iframe 组件（主题定制、开场白、域名白名单、临时会话 Token 鉴权），快速嵌入企业门户/CRM/OA
- [ ] **官方 SDK**：提供轻量 TypeScript/JS SDK 与 Java SDK（封装鉴权、流式 SSE 解析、重试与完整类型）

#### 8.2 多环境晋级与发布治理体系（`cudx-platform-admin` + `cudx-workflow-service` + `cudx-agent-web`）
- [ ] 建立 **四级环境模型（`DEV` → `SIT` → `UAT` → `PROD`）** 与发布通道，确保 **草稿版本（Draft）与各环境运行版本（Published）彻底隔离**
- [ ] **版本差异比较（Diff）**：可视化对比不同版本间的 Prompt、模型路由组、知识库、MCP/工具权限、安全护栏与运行参数差异
- [ ] **发布审批流**：对接 `cudx-workflow-service` 配置晋级 `UAT`/`PROD` 前的审批流程，并联动模块 2 校验 **Eval 回归评测门禁是否通过**
- [ ] **灰度发布与流量切换**：支持按比例（如 5% → 20% → 100%）、按组织或白名单用户分流至新版本，并与 Trace Explorer 实时对比错误率与延迟
- [ ] **多环境回退与发布审计记录**：基于 Wave 1 已验收的基础版本回退，按环境与流量通道切回上一稳定版本，并记录发布人、审批人、评测报告、晋级路径与回退原因

---

## 五、里程碑验收标准

| 波次 | 包含模块 | 阶段验收标准 |
| :--- | :--- | :--- |
| **Wave 1** | 首条受控业务流程 + Trace + 首版 Eval + 基础版本回退 | 首条写流程通过上述故障场景验收。无有效审批时零写入，重复请求最多生效一次，外部已确认的结果能恢复并回写。候选版本组合通过回归门禁后才可发布，新任务可回退，在途实例保持原版本。 |
| **Wave 2** | 模块 3（MCP 运行时）+ 模块 4（AI Gateway）+ 模块 5（安全与 Docker+gVisor 沙箱） | 已选接入的 MCP Server 通过工具授权与审计验证。首 Token 前的可恢复故障可按动作状态安全切换模型，输出中途失败时显式反馈。护栏与隔离沙箱按开放的工具能力验证。 |
| **Wave 3** | 模块 6（FinOps 成本治理）+ 模块 7（多 Agent 协作） | 管理员可按 8 维查看成本趋势并触发预算预警/自动降级；复杂业务请求可由 Supervisor 调度多专家 Agent 协作完成，全程可追踪且子 Agent 失败可恢复 |
| **Wave 4** | 模块 8（开放接口 + 环境晋级发布） | 外部系统可通过 API Key 调用 OpenAI 兼容接口或嵌入 Chat Widget；Agent 版本支持 `DEV→SIT→UAT→PROD` 审批晋级、灰度分流与一键回滚 |

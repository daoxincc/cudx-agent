# ComponentVault 试点目标系统契约确认（1.2）

> 对应 [开发与验收计划](ENTERPRISE_DEVELOPMENT_PLAN.md) Wave 1 `1.2`。**自动写入未放行**。以下样例均为虚构数据。

## 一、对象、动作与 SIT 现状

- **目标系统与鉴权**：ComponentVault（REST），请求头 `X-API-Token`（集成中心 `API_KEY` / `HEADER`）。
- **试点对象**：仅限 SIT 联调专用零库存测试元器件（固定名 `CUDX-SIT-TEST-{{actionId}}`，`quantity=0`、`min_quantity=0`、`locations=[]`，不关联 BOM、不用于采购/生产）。
- **SIT `default` 配置事实**：
  - `component_vault_list`（`GET /api/components`）：**启用**；曾做 CUDX 与直调 `page=2`、`size=3` 对照一致。
  - `component_vault_test_create`（`POST /api/components`）：已标受控写，**写系统与接口均停用**。
  - **凭据风险**：当前读写共用可写凭据，需在后续隔离阶段拆分最小权限凭据。
  - **人工直调事实**：已有单次人工直调成功创建专用测试件 ID `361`；**尚未验证 CUDX 写入链路**。
- **离线契约测试**：[ComponentVaultContractTest.java](../cudx-platform/cudx-integration-service/src/test/java/com/cudx/cloud/integration/engine/ComponentVaultContractTest.java) 基于 `RestProtocolAdapter` 与本地模拟服务离线验证请求构建与响应解析（纯虚构样本）。

## 二、接口契约与虚构样例

### 2.1 分页查询 `component_vault_list`（`GET /api/components`）

- Query 模板：`{"page":"{{page}}","page_size":"{{size}}"}`（CUDX `page,size` → 外部 `page,page_size`）。
- 成功规则：`{"path":"ok","equals":true}`（HTTP 200 且 `ok=false` 必判失败）。
- 提取规则：`records <- data.records`（数组，外部 Long `id` 为字符串、`quantity` 为数字），`current/size/total/pages <- data.current/size/total/pages`（均为字符串）。

```http
GET <COMPONENT_VAULT_BASE_URL>/api/components?page=2&page_size=3 HTTP/1.1
X-API-Token: <REDACTED_API_TOKEN>
```

```json
{"ok":true,"data":{"records":[{"id":"9001","name":"CUDX-FAKE-RES-10K","quantity":120,"min_quantity":10,"locations":[]},{"id":"9002","name":"CUDX-FAKE-CAP-100NF","quantity":50,"min_quantity":5,"locations":[]}],"current":"2","size":"3","total":"5","pages":"2"}}
```

### 2.2 受控测试创建 `component_vault_test_create`（`POST /api/components`，当前停用）

- 成功规则：`{"path":"ok","equals":true}`（HTTP 200 且 `ok=false` 必判失败）；提取规则：`id <- data.id`（字符串）、`name <- data.name`、`quantity <- data.quantity`（数字）。
- 固定请求体模板（不携带关联 BOM 字段）：

```json
{"name":"CUDX-SIT-TEST-{{actionId}}","description":"CUDX SIT 联调专用测试元器件，请勿用于采购、生产或 BOM。","quantity":0,"min_quantity":0,"locations":[]}
```

```json
{"ok":true,"data":{"id":"9901","name":"CUDX-SIT-TEST-FAKE-ACT-001","description":"CUDX SIT 联调专用测试元器件，请勿用于采购、生产或 BOM。","quantity":0,"min_quantity":0,"locations":[]}}
```

### 2.3 辅助回读与检索（非权威按动作查单）

- `GET /api/components/{id}` 可按已知 ID 回读对象当前详情；列表 `GET /api/components?keyword=...` 可按名称查候选记录；两者均非权威按动作查单接口。

## 三、一致性契约核对与运行约束

- **待目标系统方确认**。目前无法保证新增接口支持 CAS 原子版本校验、权威结果版本/生效顺序、动作幂等键与保留期、权威按动作查单能力。
- **动作关联与未知处理**：`actionId` 仅用于名称关联与人工识别线索；超时、断连或响应丢失致结果未知时**严禁自动重发**，一律转人工对账。
- **现有响应判定语义**：`ControlledActionExternalResponseSupport` 对仅返回 `ok=true` 及 `id` 而无明确业务终态标识的外部响应判为 `ACCEPTED`（已受理待确认），不会直接标记最终生效。

## 四、责任角色、人工备选与待办

- **责任角色（实名待确认）**：产品负责人、业务负责人、ComponentVault 目标系统负责人、工作流与集成研发负责人、运维值班负责人、审批人/对账人/备岗。
- **人工备选路径**：自动写入关闭期间仅在 CUDX 完成申请与审批后由人工办理并回填凭证；发生未知结果或异常时保持停写，由对账人凭 `CUDX-SIT-TEST-<actionId>` 通过 `keyword` 查候选并用 `GET /api/components/{id}` 核对。查无记录或存在多个候选时保持结果未知，交由目标系统负责人核实。只有取得明确凭证后，才补记本地结果。
- **1.2 验收判据与待办**：
  - [x] 已完成对象/动作界定、SIT 事实归档、脱敏契约样例、离线契约测试与风险约束记录；
  - [ ] 待确认：各责任角色实名及签收、目标系统方对未证实能力的书面确认、读写凭据隔离计划、试点观察基线。

## 五、与 1.4 的边界

- **输入前提**：`G2-8` 现有版本是本地**审批基准版本**而非外部权威结果版本；新建元器件没有既有对象版本，名称中的动作编号也不能用于排序。
- **1.4 范围**：聚焦 `WorkflowBusinessWritebackHandler` 与 `WfBizDocumentStatusMapper`，分开保存动作历史与最新单据状态、区分审批基准版本与权威生效版本并防回写倒退，同时兼容无已证实外部结果版本的对象状态语义。
- **1.4 不做**：不启用 SIT 写系统/写接口，不声称已放行自动写入，不提前实施 1.5～1.11 联调与对账界面。

import { request, type PageResult } from '@/utils/http'

export type WorkflowNodeType =
  | 'START'
  | 'END'
  | 'APPROVAL'
  | 'CONDITION'
  | 'AI_LLM'
  | 'AI_RAG'
  | 'AI_SKILL'
  | 'AI_AGENT'
  | 'CC'
  | 'PARALLEL'
  | 'HTTP'
export type ApprovalMode = 'ANY' | 'ALL' | 'SEQUENTIAL'
export type WorkflowCategory = 'APPROVAL' | 'AI_PIPELINE' | 'HYBRID'
export type WorkflowDefinitionStatus = 'DRAFT' | 'PUBLISHED' | 'DISABLED'
export type WorkflowInstanceStatus =
  | 'RUNNING'
  | 'WAITING_HUMAN'
  | 'COMPLETED'
  | 'REJECTED'
  | 'CANCELLED'
  | 'FAILED'
export type WorkflowTaskStatus = 'PENDING' | 'WAITING_TURN' | 'APPROVED' | 'REJECTED' | 'TRANSFERRED' | 'CANCELLED'
export type FieldPermission = 'EDIT' | 'REQUIRED' | 'READONLY' | 'HIDDEN'

export interface WorkflowFormField {
  field: string
  label: string
  type: 'text' | 'number' | 'textarea' | 'select'
  required?: boolean
  placeholder?: string
  options?: string[]
}

export interface WorkflowConditionBranch {
  id: string
  label: string
  expression?: string
  operator?: string
  value?: string
  isDefault?: boolean
}

export interface WorkflowGraphNode {
  id: string
  type: WorkflowNodeType
  label: string
  position: { x: number; y: number }
  config: Record<string, any>
}

export interface WorkflowGraphEdge {
  id: string
  source: string
  target: string
  sourceHandle?: string
  label?: string
}

export interface WorkflowGraphData {
  nodes: WorkflowGraphNode[]
  edges: WorkflowGraphEdge[]
}

export interface WorkflowDefinition {
  id: string
  tenantId: string
  costOrgId?: string | null
  flowCode: string
  flowName: string
  category: WorkflowCategory
  icon: string
  description: string
  currentVersion: number
  draftGraph: string
  draftForm: string
  status: WorkflowDefinitionStatus
  createdBy: string
  createdAt: string
  updatedBy: string
  updatedAt: string
}

export interface WorkflowInstance {
  id: string
  definitionId: string
  version: number
  flowCode: string
  flowName: string
  title: string
  bizKey: string
  starterId: string
  starterName: string
  status: WorkflowInstanceStatus
  currentNodeIds: string
  formData: string
  variables?: string
  errorMessage?: string
  startedAt: string
  finishedAt?: string
  updatedAt: string
}

export interface WorkflowNodeExecution {
  id: string
  instanceId: string
  nodeId: string
  nodeName: string
  nodeType: string
  status: string
  inputData: string
  outputData: string
  tokenUsage: string
  durationMs: number
  errorMessage?: string
  startedAt: string
  finishedAt?: string
}

export interface WorkflowTask {
  id: string
  instanceId: string
  nodeExecutionId: string
  flowName: string
  instanceTitle: string
  starterName: string
  nodeId: string
  nodeName: string
  assigneeId: string
  assigneeName: string
  approvalMode: ApprovalMode
  sequenceOrder: number
  status: WorkflowTaskStatus
  comment: string
  dueAt?: string
  createdAt: string
  handledAt?: string
}

export interface WorkflowCcRecord {
  id: string
  instanceId: string
  flowName: string
  instanceTitle: string
  nodeId: string
  userId: string
  userName: string
  isRead: boolean
  readAt?: string
  createdAt: string
}

export interface WorkflowStartMeta {
  definitionId: string
  flowCode: string
  flowName: string
  version: number
  formSchema: string
  fieldPermissions: Record<string, FieldPermission>
}

export interface WorkflowTaskActionResult {
  id: string
  status: WorkflowInstanceStatus
  currentNodeIds: string
  finishedAt?: string
  updatedAt: string
}

export interface WorkflowInstanceDetail {
  instance: WorkflowInstance
  graphJson: string
  formSchema: string
  fieldPermissions: Record<string, FieldPermission>
  executions: WorkflowNodeExecution[]
  tasks: WorkflowTask[]
}

export const workflowApi = {
  /** 分页查询流程定义列表 */
  pageDefinitions: (params?: { keyword?: string; status?: string; pageNum?: number; pageSize?: number }) => {
    const query = new URLSearchParams()
    if (params?.keyword?.trim()) query.set('keyword', params.keyword.trim())
    if (params?.status) query.set('status', params.status)
    query.set('pageNum', String(params?.pageNum ?? 1))
    query.set('pageSize', String(params?.pageSize ?? 10))
    return request<PageResult<WorkflowDefinition>>(`/api/v1/workflow/definitions?${query.toString()}`)
  },
  /** 查询已发布可用流程列表 */
  listPublishedDefinitions: () => request<WorkflowDefinition[]>('/api/v1/workflow/definitions/published'),
  /** 获取流程已发布版本的发起表单元数据与字段权限 */
  getStartMeta: (id: string) => request<WorkflowStartMeta>(`/api/v1/workflow/definitions/${id}/start-meta`),
  /** 查询流程定义详情 */
  getDefinition: (id: string) => request<WorkflowDefinition>(`/api/v1/workflow/definitions/${id}`),
  /** 新增流程定义 */
  createDefinition: (body: {
    flowCode: string
    flowName: string
    category: WorkflowCategory
    icon?: string
    description?: string
    costOrgId?: string | null
  }) =>
    request<WorkflowDefinition>('/api/v1/workflow/definitions', {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 更新流程定义基本信息 */
  updateDefinition: (
    id: string,
    body: {
      flowName: string
      category: WorkflowCategory
      icon?: string
      description?: string
      costOrgId?: string | null
    }
  ) =>
    request<WorkflowDefinition>(`/api/v1/workflow/definitions/${id}`, {
      method: 'PUT',
      body: JSON.stringify(body)
    }),
  /** 保存流程画布与动态表单草稿 */
  saveGraph: (
    id: string,
    body: { draftGraph: string; draftForm: string; expectedUpdatedAt?: string | null }
  ) =>
    request<WorkflowDefinition>(`/api/v1/workflow/definitions/${id}/graph`, {
      method: 'PUT',
      body: JSON.stringify(body)
    }),
  /** 发布流程新版本 */
  publishDefinition: (id: string, body: { expectedUpdatedAt: string | null }) =>
    request<WorkflowDefinition>(`/api/v1/workflow/definitions/${id}/publish`, {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 切换流程启停状态 */
  toggleDefinitionStatus: (id: string, status: 'PUBLISHED' | 'DISABLED') =>
    request<WorkflowDefinition>(`/api/v1/workflow/definitions/${id}/status`, {
      method: 'PUT',
      body: JSON.stringify({ status })
    }),
  /** 删除流程定义 */
  deleteDefinition: (id: string) =>
    request<void>(`/api/v1/workflow/definitions/${id}`, { method: 'DELETE' }),

  /** 发起流程实例 */
  startInstance: (body: {
    definitionId: string
    title?: string
    bizKey?: string
    requestId?: string
    expectedVersion?: number
    formData: Record<string, any>
  }) =>
    request<WorkflowInstance>('/api/v1/workflow/instances', {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 分页查询全量流程实例（监控） */
  pageInstances: (params?: { keyword?: string; status?: string; pageNum?: number; pageSize?: number }) => {
    const query = new URLSearchParams()
    if (params?.keyword?.trim()) query.set('keyword', params.keyword.trim())
    if (params?.status) query.set('status', params.status)
    query.set('pageNum', String(params?.pageNum ?? 1))
    query.set('pageSize', String(params?.pageSize ?? 10))
    return request<PageResult<WorkflowInstance>>(`/api/v1/workflow/instances?${query.toString()}`)
  },
  /** 分页查询我发起的流程实例 */
  pageMyStarted: (params?: { keyword?: string; status?: string; pageNum?: number; pageSize?: number }) => {
    const query = new URLSearchParams()
    if (params?.keyword?.trim()) query.set('keyword', params.keyword.trim())
    if (params?.status) query.set('status', params.status)
    query.set('pageNum', String(params?.pageNum ?? 1))
    query.set('pageSize', String(params?.pageSize ?? 10))
    return request<PageResult<WorkflowInstance>>(`/api/v1/workflow/instances/my?${query.toString()}`)
  },
  /** 查询流程实例完整详情（含画布、表单权限、轨迹与任务） */
  getInstanceDetail: (id: string, taskId?: string) => {
    const query = taskId ? `?taskId=${encodeURIComponent(taskId)}` : ''
    return request<WorkflowInstanceDetail>(`/api/v1/workflow/instances/${id}${query}`)
  },
  /** 终止或撤回流程实例 */
  terminateInstance: (id: string, reason?: string) =>
    request<void>(`/api/v1/workflow/instances/${id}/terminate`, {
      method: 'POST',
      body: JSON.stringify({ reason: reason || '' })
    }),
  /** 对执行失败的流程实例从失败节点手动重试 */
  retryFailedInstance: (id: string) =>
    request<WorkflowInstance>(`/api/v1/workflow/instances/${id}/retry`, { method: 'POST' }),
  /** 分页查询我的待办或已办任务 */
  pageMyTasks: (params?: { mode?: 'TODO' | 'DONE'; keyword?: string; pageNum?: number; pageSize?: number }) => {
    const query = new URLSearchParams()
    query.set('mode', params?.mode || 'TODO')
    if (params?.keyword?.trim()) query.set('keyword', params.keyword.trim())
    query.set('pageNum', String(params?.pageNum ?? 1))
    query.set('pageSize', String(params?.pageSize ?? 10))
    return request<PageResult<WorkflowTask>>(`/api/v1/workflow/tasks/my?${query.toString()}`)
  },
  /** 同意人工审批任务（退回/驳回请使用 returnTask） */
  handleTask: (
    id: string,
    body: {
      action: 'APPROVE' | 'REJECT'
      comment?: string
      formData?: Record<string, any>
      baseFormData?: Record<string, any>
    }
  ) =>
    request<WorkflowTaskActionResult>(`/api/v1/workflow/tasks/${id}/handle`, {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 转办人工审批任务 */
  transferTask: (id: string, body: { targetUserId: string; targetUserName?: string; comment?: string }) =>
    request<void>(`/api/v1/workflow/tasks/${id}/transfer`, {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 对审批任务执行前加签或后加签 */
  addSignTask: (
    id: string,
    body: { mode: 'BEFORE' | 'AFTER'; userId: string; userName?: string; comment?: string }
  ) =>
    request<void>(`/api/v1/workflow/tasks/${id}/add-sign`, {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 将审批任务退回至指定历史节点 */
  returnTask: (id: string, body: { targetNodeId: string; comment?: string }) =>
    request<WorkflowTaskActionResult>(`/api/v1/workflow/tasks/${id}/return`, {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 分页查询抄送给我的流程记录 */
  pageMyCc: (params?: { keyword?: string; pageNum?: number; pageSize?: number }) => {
    const query = new URLSearchParams()
    if (params?.keyword?.trim()) query.set('keyword', params.keyword.trim())
    query.set('pageNum', String(params?.pageNum ?? 1))
    query.set('pageSize', String(params?.pageSize ?? 10))
    return request<PageResult<WorkflowCcRecord>>(`/api/v1/workflow/cc/my?${query.toString()}`)
  },
  /** 标记单条抄送记录为已读 */
  markCcRead: (id: string) => request<void>(`/api/v1/workflow/cc/${id}/read`, { method: 'POST' }),
  /** 将我的全部抄送标记为已读 */
  markAllCcRead: () => request<void>('/api/v1/workflow/cc/read-all', { method: 'POST' }),

  // 业务监听器元数据与日志
  /** 查询可用业务微服务列表 */
  listListenerServices: () => request<string[]>('/api/v1/workflow/listeners/services'),
  /** 查询指定业务微服务注册的业务监听处理器列表 */
  listListenerHandlers: (serviceName: string) =>
    request<WorkflowListenerHandlerMeta[]>(
      `/api/v1/workflow/listeners/services/${encodeURIComponent(serviceName)}/handlers`
    ),
  /** 查询外部接口集成中心已启用的外部接口列表 */
  listListenerIntegrationEndpoints: () =>
    request<WorkflowIntegrationEndpointOption[]>('/api/v1/workflow/listeners/integration-endpoints'),
  /** 查询指定流程实例的业务监听执行日志 */
  listInstanceListenerLogs: (instanceId: string) =>
    request<WorkflowListenerLog[]>(`/api/v1/workflow/listeners/logs?instanceId=${encodeURIComponent(instanceId)}`),
  /** 重试失败的业务监听执行记录 */
  retryListenerLog: (logId: string) =>
    request<WorkflowListenerLog>(`/api/v1/workflow/listeners/logs/${logId}/retry`, { method: 'POST' }),
  /** 人工核实对账结果未确认（IN_PROGRESS）的业务监听执行记录 */
  reconcileListenerLog: (logId: string, body: WorkflowListenerLogReconcileRequest) =>
    request<WorkflowListenerLog>(`/api/v1/workflow/listeners/logs/${logId}/reconcile`, {
      method: 'POST',
      body: JSON.stringify(body)
    })
}

export type WorkflowListenerEventType =
  | 'NODE_ENTER'
  | 'NODE_COMPLETE'
  | 'TASK_CREATED'
  | 'TASK_APPROVED'
  | 'TASK_REJECTED'

export type WorkflowListenerTargetType = 'SERVICE' | 'INTEGRATION'
export type WorkflowListenerExecMode = 'SYNC' | 'ASYNC'
export type WorkflowListenerFailurePolicy = 'BLOCK' | 'IGNORE' | 'RETRY'

export interface WorkflowNodeListenerConfig {
  id: string
  name?: string
  enabled: boolean
  eventType: WorkflowListenerEventType
  targetType: WorkflowListenerTargetType
  targetService?: string
  handlerCode?: string
  endpointCode?: string
  execMode: WorkflowListenerExecMode
  failurePolicy: WorkflowListenerFailurePolicy
  extraParams?: string
}

export interface WorkflowListenerHandlerMeta {
  code: string
  name: string
  description: string
}

export interface WorkflowIntegrationEndpointOption {
  id: string
  systemId: string
  systemCode: string
  systemName: string
  endpointCode: string
  endpointName: string
  protocol: string
  httpMethod: string
  path: string
}

export interface WorkflowListenerLog {
  id: string
  tenantId: string
  eventId: string
  instanceId: string
  nodeId: string
  nodeName: string
  eventType: WorkflowListenerEventType
  targetType: WorkflowListenerTargetType
  targetService: string
  handlerCode: string
  endpointCode: string
  execMode: WorkflowListenerExecMode
  failurePolicy: WorkflowListenerFailurePolicy
  status: 'SUCCESS' | 'FAILED' | 'IN_PROGRESS'
  requestPayload: string
  responsePayload: string
  errorMessage: string
  durationMs: number
  retryCount: number
  createdAt: string
}

export interface WorkflowListenerLogReconcileRequest {
  outcome: 'SUCCESS' | 'FAILED'
  variables?: Record<string, unknown>
  remark?: string
}

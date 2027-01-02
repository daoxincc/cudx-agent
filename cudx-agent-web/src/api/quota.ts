import { request, type PageResult } from '@/utils/http'

export type QuotaScopeType = 'TENANT_DEFAULT' | 'ORG' | 'ROLE' | 'USER' | 'WORKFLOW_ORG'
export type QuotaExceedAction = 'BLOCK' | 'WARN'
export type AiUsageScene = 'CHAT' | 'WORKFLOW' | 'SYSTEM'

export interface TokenQuotaPolicy {
  id: string
  tenantId: string
  scopeType: QuotaScopeType
  targetId: string
  targetName: string
  dailyTokenLimit: number
  monthlyTokenLimit: number
  exceedAction: QuotaExceedAction
  warnThresholdPct: number
  status: 'ACTIVE' | 'DISABLED'
  remark: string
  createdBy: string
  createdAt: string
  updatedAt: string
}

export interface TokenQuotaPolicySavePayload {
  scopeType: QuotaScopeType
  targetId?: string
  targetName?: string
  dailyTokenLimit: number
  monthlyTokenLimit: number
  exceedAction: QuotaExceedAction
  warnThresholdPct?: number
  status?: 'ACTIVE' | 'DISABLED'
  remark?: string
}

export interface TokenUsageLedgerItem {
  id: string
  tenantId: string
  usageScene: AiUsageScene
  ownerType: string
  ownerId: string
  ownerName: string
  periodType: 'DAILY' | 'MONTHLY'
  periodKey: string
  promptTokens: number
  completionTokens: number
  cachedTokens: number
  totalTokens: number
  estimatedCost: number
  requestCount: number
  updatedAt: string
}

export interface TokenUsageLogItem {
  id: string
  tenantId: string
  usageScene: AiUsageScene
  costOrgId: string | null
  costOrgName: string
  userId: string
  username: string
  bizType: string
  bizId: string
  bizName: string
  runId: string
  traceId: string
  modelDefinitionId: string | null
  modelName: string
  providerType: string
  promptTokens: number
  completionTokens: number
  cachedTokens: number
  totalTokens: number
  estimatedCost: number
  latencyMs: number
  createdAt: string
}

export interface UsageSummaryStats {
  totalRequests: number
  totalPromptTokens: number
  totalCompletionTokens: number
  totalCachedTokens: number
  totalTokens: number
  totalEstimatedCost: number
}

export interface UsageLogPageResponse {
  page: PageResult<TokenUsageLogItem>
  summary: UsageSummaryStats
}

export interface MyQuotaOverview {
  matchedScope: QuotaScopeType | null
  dailyTokenLimit: number
  dailyUsedTokens: number
  monthlyTokenLimit: number
  monthlyUsedTokens: number
  exceedAction: QuotaExceedAction
}

export const quotaApi = {
  /** 查询当前登录用户生效的个人对话额度与当日/当月已用量 */
  getMyQuota: () => request<MyQuotaOverview>('/api/v1/quotas/my'),

  /** 分页查询 Token 配额规则列表 */
  pagePolicies: (params: {
    scopeType?: QuotaScopeType | ''
    keyword?: string
    status?: string
    pageNum?: number
    pageSize?: number
  }) => {
    const q = new URLSearchParams()
    if (params.scopeType) q.set('scopeType', params.scopeType)
    if (params.keyword?.trim()) q.set('keyword', params.keyword.trim())
    if (params.status) q.set('status', params.status)
    q.set('pageNum', String(params.pageNum || 1))
    q.set('pageSize', String(params.pageSize || 20))
    return request<PageResult<TokenQuotaPolicy>>(`/api/v1/quotas/policies?${q.toString()}`)
  },

  /** 新增 Token 配额规则 */
  createPolicy: (body: TokenQuotaPolicySavePayload) =>
    request<TokenQuotaPolicy>('/api/v1/quotas/policies', {
      method: 'POST',
      body: JSON.stringify(body)
    }),

  /** 编辑既有 Token 配额规则 */
  updatePolicy: (id: string, body: TokenQuotaPolicySavePayload) =>
    request<TokenQuotaPolicy>(`/api/v1/quotas/policies/${id}`, {
      method: 'PUT',
      body: JSON.stringify(body)
    }),

  /** 切换配额规则启停状态 */
  togglePolicyStatus: (id: string, status: 'ACTIVE' | 'DISABLED') =>
    request<void>(`/api/v1/quotas/policies/${id}/status`, {
      method: 'PUT',
      body: JSON.stringify({ status })
    }),

  /** 删除配额规则 */
  deletePolicy: (id: string) =>
    request<void>(`/api/v1/quotas/policies/${id}`, { method: 'DELETE' }),

  /** 分页查询日/月周期用量汇总账本 */
  pageLedger: (params: {
    usageScene?: AiUsageScene | ''
    periodType?: 'DAILY' | 'MONTHLY'
    periodKey?: string
    keyword?: string
    pageNum?: number
    pageSize?: number
  }) => {
    const q = new URLSearchParams()
    if (params.usageScene) q.set('usageScene', params.usageScene)
    q.set('periodType', params.periodType || 'DAILY')
    if (params.periodKey?.trim()) q.set('periodKey', params.periodKey.trim())
    if (params.keyword?.trim()) q.set('keyword', params.keyword.trim())
    q.set('pageNum', String(params.pageNum || 1))
    q.set('pageSize', String(params.pageSize || 20))
    return request<PageResult<TokenUsageLedgerItem>>(`/api/v1/quotas/ledger?${q.toString()}`)
  },

  /** 分页查询逐笔 Token 消耗明细流水（含筛选汇总统计） */
  pageLogs: (params: {
    usageScene?: AiUsageScene | ''
    costOrgId?: string
    username?: string
    modelName?: string
    startTime?: string
    endTime?: string
    pageNum?: number
    pageSize?: number
  }) => {
    const q = new URLSearchParams()
    if (params.usageScene) q.set('usageScene', params.usageScene)
    if (params.costOrgId) q.set('costOrgId', params.costOrgId)
    if (params.username?.trim()) q.set('username', params.username.trim())
    if (params.modelName?.trim()) q.set('modelName', params.modelName.trim())
    if (params.startTime) q.set('startTime', params.startTime)
    if (params.endTime) q.set('endTime', params.endTime)
    q.set('pageNum', String(params.pageNum || 1))
    q.set('pageSize', String(params.pageSize || 20))
    return request<UsageLogPageResponse>(`/api/v1/quotas/logs?${q.toString()}`)
  }
}

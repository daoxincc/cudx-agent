import { downloadFile, request, type PageResult } from '@/utils/http'

export interface FieldDiffItem {
  field: string
  changeType: 'ADDED' | 'MODIFIED' | 'REMOVED' | string
  beforeValue: unknown
  afterValue: unknown
}

export interface DataChangeAuditItem {
  id: string
  seqNo: number
  tenantId: string
  bizModule: string
  bizTable: string
  bizId?: string | null
  action: 'CREATE' | 'UPDATE' | 'DELETE' | string
  actorType: 'USER' | 'AGENT' | 'SYSTEM' | string
  actorId?: string | null
  actorName?: string | null
  actorRole?: string | null
  traceId?: string | null
  sessionId?: string | null
  clientIp?: string | null
  requestUri?: string | null
  beforeData?: Record<string, unknown> | null
  afterData?: Record<string, unknown> | null
  changedFields: FieldDiffItem[]
  executedSql?: string | null
  affectedRows?: number | null
  reason?: string | null
  ticketNo?: string | null
  prevHash: string
  recordHash: string
  archived: boolean
  createdAt: string
}

export interface AgentTraceAuditItem {
  id: string
  seqNo: number
  tenantId: string
  sessionId?: string | null
  turnId?: string | null
  stepId?: string | null
  stepType: string
  traceId?: string | null
  actorId?: string | null
  actorName?: string | null
  agentName?: string | null
  sourceAgent?: string | null
  targetAgent?: string | null
  handoffSummary?: string | null
  handoffStatus?: string | null
  toolName?: string | null
  toolArgs?: Record<string, unknown> | null
  toolResult?: string | null
  riskLevel: 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL' | string
  modelName?: string | null
  promptVersion?: string | null
  modelParams?: Record<string, unknown> | null
  inputTokens: number
  outputTokens: number
  totalTokens: number
  estimatedCost: number
  latencyMs: number
  status: string
  errorMessage?: string | null
  approvalStatus?: string | null
  approverId?: string | null
  approverName?: string | null
  approvalComment?: string | null
  guardrailType?: string | null
  blocked: boolean
  guardrailDetail?: string | null
  inputSummary?: string | null
  outputSummary?: string | null
  prevHash: string
  recordHash: string
  archived: boolean
  createdAt: string
}

export interface LoginLogAuditItem {
  id: string
  tenantId: string
  orgId?: string | null
  userId?: string | null
  username: string
  eventType: 'LOGIN' | 'LOGOUT' | 'SWITCH_ORG' | string
  loginMethod: 'PASSWORD' | 'OAUTH2' | string
  clientId?: string | null
  status: 'SUCCESS' | 'FAILED' | string
  failureReason?: string | null
  clientIp?: string | null
  userAgent?: string | null
  browser?: string | null
  os?: string | null
  traceId?: string | null
  archived: boolean
  createdAt: string
}

export interface AuditAlertItem {
  id: string
  tenantId: string
  alertType: string
  severity: string
  title: string
  detail?: string | null
  traceId?: string | null
  sessionId?: string | null
  actorName?: string | null
  status: 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED' | 'IGNORED' | string
  handledBy?: string | null
  handledComment?: string | null
  handledAt?: string | null
  createdAt: string
}

export interface AuditArchiveLogItem {
  id: string
  auditType: string
  cutoffTime: string
  recordCount: number
  archivePath?: string | null
  fileSha256?: string | null
  triggeredBy: string
  status: string
  createdAt: string
}

export interface AuditDashboardStats {
  totalDataChanges: number
  todayDataChanges: number
  totalAgentSteps: number
  totalTokens: number
  totalEstimatedCost: number
  highRiskOrBlockedCount: number
  openAlertCount: number
  totalLoginLogs: number
  todayLoginLogs: number
  todayFailedLogins: number
  hotRetentionDays: number
  stepTypeDistribution: Record<string, number>
  riskDistribution: Record<string, number>
}

export interface IntegrityChainReport {
  chainName: string
  totalChecked: number
  intact: boolean
  brokenRecordId?: string | null
  brokenSeqNo?: number | null
  message: string
}

export interface IntegrityVerifyResult {
  allIntact: boolean
  verifiedAt: string
  dataChangeChain: IntegrityChainReport
  agentTraceChain: IntegrityChainReport
}

function buildQuery(params: Record<string, unknown>): string {
  const qs = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') {
      qs.set(k, String(v))
    }
  }
  const s = qs.toString()
  return s ? `?${s}` : ''
}

/** 查询审计统计看板概览指标 */
export async function fetchAuditDashboard(): Promise<AuditDashboardStats> {
  return request<AuditDashboardStats>('/api/v1/audit/dashboard')
}

/** 分页查询数据变更审计日志 */
export async function fetchDataChangeAudits(
  params: Record<string, unknown> = {}
): Promise<PageResult<DataChangeAuditItem>> {
  return request<PageResult<DataChangeAuditItem>>(`/api/v1/audit/data-changes${buildQuery(params)}`)
}

/** 分页查询 Agent 专属审计轨迹 */
export async function fetchAgentTraceAudits(
  params: Record<string, unknown> = {}
): Promise<PageResult<AgentTraceAuditItem>> {
  return request<PageResult<AgentTraceAuditItem>>(`/api/v1/audit/agent-traces${buildQuery(params)}`)
}

/** 按会话 ID 查询 Agent 全链路时间轴 */
export async function fetchSessionAuditTimeline(sessionId: string): Promise<AgentTraceAuditItem[]> {
  return request<AgentTraceAuditItem[]>(`/api/v1/audit/agent-traces/session/${encodeURIComponent(sessionId)}`)
}

/** 执行防篡改哈希链完整性校验 */
export async function verifyAuditIntegrity(): Promise<IntegrityVerifyResult> {
  return request<IntegrityVerifyResult>('/api/v1/audit/integrity/verify')
}

/** 查询最近一次防篡改哈希链完整性校验结果快照 */
export async function fetchLatestAuditIntegrity(): Promise<IntegrityVerifyResult | null> {
  return request<IntegrityVerifyResult | null>('/api/v1/audit/integrity/latest')
}

/** 分页查询实时异常告警列表 */
export async function fetchAuditAlerts(
  params: Record<string, unknown> = {}
): Promise<PageResult<AuditAlertItem>> {
  return request<PageResult<AuditAlertItem>>(`/api/v1/audit/alerts${buildQuery(params)}`)
}

/** 处置指定异常告警（确认、解决或忽略） */
export async function handleAuditAlert(
  id: string,
  payload: { status: string; comment?: string }
): Promise<AuditAlertItem> {
  return request<AuditAlertItem>(`/api/v1/audit/alerts/${encodeURIComponent(id)}/handle`, {
    method: 'POST',
    body: JSON.stringify(payload)
  })
}

/** 查询冷热分离归档历史记录列表 */
export async function fetchAuditArchives(): Promise<AuditArchiveLogItem[]> {
  return request<AuditArchiveLogItem[]>('/api/v1/audit/archives')
}

/** 手动触发冷热分离归档任务 */
export async function runAuditArchive(retentionDays?: number): Promise<AuditArchiveLogItem[]> {
  return request<AuditArchiveLogItem[]>('/api/v1/audit/archives/run', {
    method: 'POST',
    body: JSON.stringify(retentionDays ? { retentionDays } : {})
  })
}

/** 受控下载指定冷归档批次的 JSONL 归档文件 */
export async function downloadAuditArchiveFile(id: string, filename?: string): Promise<void> {
  await downloadFile(
    `/api/v1/audit/archives/${encodeURIComponent(id)}/download`,
    filename || `audit-archive-${id}.jsonl`
  )
}

/** 带水印合规导出数据变更审计日志（支持 XLSX / JSON） */
export async function exportDataChangesFile(
  format: 'xlsx' | 'json',
  params: Record<string, unknown> = {}
): Promise<void> {
  await downloadFile(
    `/api/v1/audit/data-changes/export${buildQuery({ ...params, format })}`,
    `data-changes.${format}`
  )
}

/** 带水印合规导出 Agent 审计轨迹（支持 XLSX / JSON） */
export async function exportAgentTracesFile(
  format: 'xlsx' | 'json',
  params: Record<string, unknown> = {}
): Promise<void> {
  await downloadFile(
    `/api/v1/audit/agent-traces/export${buildQuery({ ...params, format })}`,
    `agent-traces.${format}`
  )
}

/** 分页查询用户登录/登出/切换组织审计日志 */
export async function fetchLoginLogAudits(
  params: Record<string, unknown> = {}
): Promise<PageResult<LoginLogAuditItem>> {
  return request<PageResult<LoginLogAuditItem>>(`/api/v1/audit/login-logs${buildQuery(params)}`)
}

/** 带水印合规导出登录审计日志（支持 XLSX / JSON） */
export async function exportLoginLogsFile(
  format: 'xlsx' | 'json',
  params: Record<string, unknown> = {}
): Promise<void> {
  await downloadFile(
    `/api/v1/audit/login-logs/export${buildQuery({ ...params, format })}`,
    `login-logs.${format}`
  )
}

export interface AuditPolicyConfig {
  sessionTokenSpikeThreshold: number
  toolFailureWindowMinutes: number
  toolFailureThreshold: number
  guardrailWindowMinutes: number
  guardrailThreshold: number
  loginFailureWindowMinutes: number
  loginFailureThreshold: number
  hotRetentionDays: number
  updatedBy?: string | null
  updatedAt?: string | null
}

/** 查询当前租户生效的审计告警规则阈值与热数据保留策略 */
export async function fetchAuditPolicy(): Promise<AuditPolicyConfig> {
  return request<AuditPolicyConfig>('/api/v1/audit/policy')
}

/** 更新当前租户的审计告警规则阈值与热数据保留策略 */
export async function updateAuditPolicy(
  payload: Omit<AuditPolicyConfig, 'updatedBy' | 'updatedAt'>
): Promise<AuditPolicyConfig> {
  return request<AuditPolicyConfig>('/api/v1/audit/policy', {
    method: 'PUT',
    body: JSON.stringify(payload)
  })
}

export interface SessionPolicyConfig {
  clientId: string
  accessTokenTtlSeconds: number
  refreshTokenTtlSeconds: number
  loginCaptchaMode: 'ALWAYS' | 'ADAPTIVE' | 'DISABLED'
  loginCaptchaFailThreshold: number
}

/** 查询登录会话令牌有效期与登录人机验证策略 */
export async function fetchSessionPolicy(): Promise<SessionPolicyConfig> {
  return request<SessionPolicyConfig>('/api/v1/auth/sessions/policy')
}

/** 更新登录会话令牌有效期与登录人机验证策略 */
export async function updateSessionPolicy(payload: {
  accessTokenTtlSeconds: number
  refreshTokenTtlSeconds: number
  loginCaptchaMode: 'ALWAYS' | 'ADAPTIVE' | 'DISABLED'
  loginCaptchaFailThreshold: number
}): Promise<SessionPolicyConfig> {
  return request<SessionPolicyConfig>('/api/v1/auth/sessions/policy', {
    method: 'PUT',
    body: JSON.stringify(payload)
  })
}

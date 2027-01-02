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

export async function fetchAuditDashboard(): Promise<AuditDashboardStats> {
  return request<AuditDashboardStats>('/api/v1/audit/dashboard')
}

export async function fetchDataChangeAudits(
  params: Record<string, unknown> = {}
): Promise<PageResult<DataChangeAuditItem>> {
  return request<PageResult<DataChangeAuditItem>>(`/api/v1/audit/data-changes${buildQuery(params)}`)
}

export async function fetchAgentTraceAudits(
  params: Record<string, unknown> = {}
): Promise<PageResult<AgentTraceAuditItem>> {
  return request<PageResult<AgentTraceAuditItem>>(`/api/v1/audit/agent-traces${buildQuery(params)}`)
}

export async function fetchSessionAuditTimeline(sessionId: string): Promise<AgentTraceAuditItem[]> {
  return request<AgentTraceAuditItem[]>(`/api/v1/audit/agent-traces/session/${encodeURIComponent(sessionId)}`)
}

export async function verifyAuditIntegrity(): Promise<IntegrityVerifyResult> {
  return request<IntegrityVerifyResult>('/api/v1/audit/integrity/verify')
}

export async function fetchLatestAuditIntegrity(): Promise<IntegrityVerifyResult | null> {
  return request<IntegrityVerifyResult | null>('/api/v1/audit/integrity/latest')
}

export async function fetchAuditAlerts(
  params: Record<string, unknown> = {}
): Promise<PageResult<AuditAlertItem>> {
  return request<PageResult<AuditAlertItem>>(`/api/v1/audit/alerts${buildQuery(params)}`)
}

export async function handleAuditAlert(
  id: string,
  payload: { status: string; comment?: string }
): Promise<AuditAlertItem> {
  return request<AuditAlertItem>(`/api/v1/audit/alerts/${encodeURIComponent(id)}/handle`, {
    method: 'POST',
    body: JSON.stringify(payload)
  })
}

export async function fetchAuditArchives(): Promise<AuditArchiveLogItem[]> {
  return request<AuditArchiveLogItem[]>('/api/v1/audit/archives')
}

export async function runAuditArchive(retentionDays?: number): Promise<AuditArchiveLogItem[]> {
  return request<AuditArchiveLogItem[]>('/api/v1/audit/archives/run', {
    method: 'POST',
    body: JSON.stringify(retentionDays ? { retentionDays } : {})
  })
}

export async function downloadAuditArchiveFile(id: string, filename?: string): Promise<void> {
  await downloadFile(
    `/api/v1/audit/archives/${encodeURIComponent(id)}/download`,
    filename || `audit-archive-${id}.jsonl`
  )
}

export async function exportDataChangesFile(
  format: 'xlsx' | 'json',
  params: Record<string, unknown> = {}
): Promise<void> {
  await downloadFile(
    `/api/v1/audit/data-changes/export${buildQuery({ ...params, format })}`,
    `data-changes.${format}`
  )
}

export async function exportAgentTracesFile(
  format: 'xlsx' | 'json',
  params: Record<string, unknown> = {}
): Promise<void> {
  await downloadFile(
    `/api/v1/audit/agent-traces/export${buildQuery({ ...params, format })}`,
    `agent-traces.${format}`
  )
}

export async function fetchLoginLogAudits(
  params: Record<string, unknown> = {}
): Promise<PageResult<LoginLogAuditItem>> {
  return request<PageResult<LoginLogAuditItem>>(`/api/v1/audit/login-logs${buildQuery(params)}`)
}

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

export async function fetchAuditPolicy(): Promise<AuditPolicyConfig> {
  return request<AuditPolicyConfig>('/api/v1/audit/policy')
}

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
}

export async function fetchSessionPolicy(): Promise<SessionPolicyConfig> {
  return request<SessionPolicyConfig>('/api/v1/auth/sessions/policy')
}

export async function updateSessionPolicy(payload: {
  accessTokenTtlSeconds: number
  refreshTokenTtlSeconds: number
}): Promise<SessionPolicyConfig> {
  return request<SessionPolicyConfig>('/api/v1/auth/sessions/policy', {
    method: 'PUT',
    body: JSON.stringify(payload)
  })
}

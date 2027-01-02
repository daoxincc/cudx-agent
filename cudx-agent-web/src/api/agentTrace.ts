import { request, type PageResult } from '@/utils/http'

export interface TraceRunSummary {
  runId: string
  traceId?: string | null
  sessionId?: string | null
  sourceScene: string
  agentAppId?: string | null
  agentCode?: string | null
  agentVersion?: string | null
  promptVersion?: string | null
  modelName?: string | null
  providerType?: string | null
  userId?: string | null
  username?: string | null
  status: string
  errorMessage?: string | null
  hasError: boolean
  hasHitl: boolean
  inputPreview?: string | null
  outputPreview?: string | null
  ttftMs?: number | null
  totalDurationMs: number
  promptTokens: number
  completionTokens: number
  cachedTokens: number
  totalTokens: number
  estimatedCost: number
  spanCount: number
  toolCallCount: number
  toolErrorCount: number
  ragCallCount: number
  ragHitCount: number
  startedAt: string
  endedAt?: string | null
}

export interface TraceSpanNode {
  spanId: string
  parentSpanId?: string | null
  spanType: string
  spanName: string
  status: string
  seqNo: number
  depth: number
  offsetMs: number
  durationMs: number
  ttftMs?: number | null
  startedAt: string
  endedAt?: string | null
  modelName?: string | null
  promptVersion?: string | null
  promptTokens: number
  completionTokens: number
  cachedTokens: number
  totalTokens: number
  estimatedCost: number
  toolName?: string | null
  idempotentHit: boolean
  ragHitCount?: number | null
  errorCode?: string | null
  errorMessage?: string | null
  inputPayload: Record<string, unknown>
  outputPayload: Record<string, unknown>
  metadata: Record<string, unknown>
  children: TraceSpanNode[]
}

export interface TraceRunDetail {
  run: TraceRunSummary
  spans: TraceSpanNode[]
  spanTree: TraceSpanNode[]
}

export interface TraceMetricsTrendPoint {
  bucketLabel: string
  totalRuns: number
  successRuns: number
  errorRuns: number
  avgTtftMs: number
  avgDurationMs: number
  totalTokens: number
  totalCost: number
}

export interface TraceMetricsOverview {
  rangeHours: number
  bucketGranularity: 'hour' | 'day' | string
  totalRuns: number
  successRuns: number
  errorRuns: number
  hitlRuns: number
  taskSuccessRate: number
  modelErrorRate: number
  ttftP50Ms: number
  ttftP95Ms: number
  ttftP99Ms: number
  avgDurationMs: number
  p95DurationMs: number
  totalToolCalls: number
  totalToolErrors: number
  toolSuccessRate: number
  totalRagCalls: number
  ragHitRate: number
  totalPromptTokens: number
  totalCompletionTokens: number
  totalCachedTokens: number
  totalTokens: number
  totalCost: number
  trend: TraceMetricsTrendPoint[]
}

export interface TraceEvalCaseExport {
  runId: string
  caseTitle: string
  agentCode?: string | null
  modelName?: string | null
  promptVersion?: string | null
  userInput: string
  actualOutput: string
  invokedTools: string[]
  toolAssertions: Record<string, unknown>[]
  retrievedSources: string[]
  baselineDurationMs: number
  baselineCost: number
  jsonlLine: string
}

export interface TraceRunQueryParams {
  pageNum?: number
  pageSize?: number
  startTime?: string
  endTime?: string
  agentCode?: string
  agentVersion?: string
  userKeyword?: string
  modelName?: string
  status?: string
  sourceScene?: string
  minDurationMs?: number
  hasError?: boolean
  hasHitl?: boolean
  keyword?: string
}

/** 多条件分页查询 Agent 运行轨迹列表 */
export function pageTraceRuns(params: TraceRunQueryParams) {
  return request<PageResult<TraceRunSummary>>('/api/v1/traces/runs', {
    method: 'GET',
    params: params as Record<string, unknown>
  })
}

/** 获取单次运行轨迹详情及层级化 Span 瀑布树 */
export function fetchTraceRunDetail(runId: string) {
  return request<TraceRunDetail>(`/api/v1/traces/runs/${encodeURIComponent(runId)}`, {
    method: 'GET'
  })
}

/** 查询指定时间窗口内的运行监控大盘核心指标与趋势序列 */
export function fetchTraceMetrics(params: { hours?: number; agentCode?: string }) {
  return request<TraceMetricsOverview>('/api/v1/traces/metrics', {
    method: 'GET',
    params
  })
}

/** 将单次运行轨迹一键转化为标准 Eval 评测用例（含 JSONL 行） */
export function exportTraceEvalCase(runId: string) {
  return request<TraceEvalCaseExport>(`/api/v1/traces/runs/${encodeURIComponent(runId)}/export-eval-case`, {
    method: 'POST'
  })
}

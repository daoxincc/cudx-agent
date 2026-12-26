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

export function pageTraceRuns(params: TraceRunQueryParams) {
  return request<PageResult<TraceRunSummary>>('/api/v1/traces/runs', {
    method: 'GET',
    params: params as Record<string, unknown>
  })
}

export function fetchTraceRunDetail(runId: string) {
  return request<TraceRunDetail>(`/api/v1/traces/runs/${encodeURIComponent(runId)}`, {
    method: 'GET'
  })
}

export function fetchTraceMetrics(params: { hours?: number; agentCode?: string }) {
  return request<TraceMetricsOverview>('/api/v1/traces/metrics', {
    method: 'GET',
    params
  })
}

export function exportTraceEvalCase(runId: string) {
  return request<TraceEvalCaseExport>(`/api/v1/traces/runs/${encodeURIComponent(runId)}/export-eval-case`, {
    method: 'POST'
  })
}

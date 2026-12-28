import type { AgentTraceAuditItem } from '@/api/audit'

export type AuditViewMode = 'turn' | 'step'
export type QuickFilterKey = 'ALL' | 'BLOCKED' | 'HIGH_RISK' | 'TOOL' | 'APPROVAL' | 'FAILED'

export interface AuditTurnGroup {
  /** 轮次唯一键（优先 turnId，其次 traceId，兜底单步 id） */
  turnKey: string
  sessionId?: string | null
  turnId?: string | null
  traceId?: string | null
  actorName?: string | null
  agentName?: string | null
  modelName?: string | null
  promptVersion?: string | null
  /** 该轮中最早 / 最新时间 */
  startedAt: string
  latestAt: string
  /** 提问摘要（优先 USER_INPUT，其次首条含 inputSummary 的步骤） */
  inputSummary: string
  /** 回复/结果摘要（优先 LLM_CALL / FINAL_RESPONSE 的 outputSummary） */
  outputSummary: string
  /** 汇总指标 */
  totalTokens: number
  inputTokens: number
  outputTokens: number
  estimatedCost: number
  totalLatencyMs: number
  /** 最高风险等级 */
  highestRiskLevel: string
  /** 综合状态（BLOCKED > FAILED > SUCCESS） */
  overallStatus: string
  hasBlocked: boolean
  hasError: boolean
  hasApproval: boolean
  toolCount: number
  guardrailSummary?: string | null
  errorSummary?: string | null
  approvalSummary?: string | null
  /** 该轮包含的所有步骤（按时间/序号升序排列，便于顺序回放） */
  steps: AgentTraceAuditItem[]
  /** 推荐默认展示的核心步骤（优先被拦截/失败步骤，其次 LLM_CALL，否则首步） */
  primaryStep: AgentTraceAuditItem
}

const RISK_PRIORITY: Record<string, number> = {
  CRITICAL: 4,
  HIGH: 3,
  MEDIUM: 2,
  LOW: 1
}

export function getRiskWeight(level?: string | null): number {
  if (!level) return 0
  return RISK_PRIORITY[level.toUpperCase()] ?? 0
}

export function formatLatency(ms?: number | null): string {
  if (ms == null || ms <= 0) return '-'
  return ms >= 1000 ? `${(ms / 1000).toFixed(2)}s` : `${ms}ms`
}

export function formatCostCny(cost?: number | null): string {
  const num = Number(cost || 0)
  return `¥${num.toFixed(4)}`
}

/**
 * 将平铺的 Agent 审计步骤按轮次（turnId -> traceId -> id）聚合，保留轮次内完整步骤链路。
 *
 * @param rows       原始审计步骤列表
 * @param sortOrder  轮次排序方向：desc 用于主列表（最新在前），asc 用于会话回放（从第 1 轮开始）
 */
export function groupAuditStepsByTurn(
  rows: AgentTraceAuditItem[],
  sortOrder: 'desc' | 'asc' = 'desc'
): AuditTurnGroup[] {
  const bucketMap = new Map<string, AgentTraceAuditItem[]>()

  for (const row of rows) {
    const key = row.turnId || row.traceId || row.id
    const list = bucketMap.get(key)
    if (list) {
      list.push(row)
    } else {
      bucketMap.set(key, [row])
    }
  }

  const groups: AuditTurnGroup[] = []

  for (const [turnKey, rawSteps] of bucketMap.entries()) {
    const steps = [...rawSteps].sort((a, b) => {
      const ta = new Date(a.createdAt).getTime()
      const tb = new Date(b.createdAt).getTime()
      if (ta !== tb) return ta - tb
      return (a.seqNo || 0) - (b.seqNo || 0)
    })

    const first = steps[0]
    const last = steps[steps.length - 1]

    let inputSummary = ''
    let outputSummary = ''
    let modelName: string | null | undefined = null
    let promptVersion: string | null | undefined = null
    let agentName: string | null | undefined = null
    let actorName: string | null | undefined = null
    let totalTokens = 0
    let inputTokens = 0
    let outputTokens = 0
    let estimatedCost = 0
    let totalLatencyMs = 0
    let highestRiskLevel = 'LOW'
    let hasBlocked = false
    let hasError = false
    let hasApproval = false
    let toolCount = 0
    let guardrailSummary: string | null = null
    let errorSummary: string | null = null
    let approvalSummary: string | null = null

    for (const s of steps) {
      if (!actorName && s.actorName) actorName = s.actorName
      if (!agentName && s.agentName) agentName = s.agentName
      if (!modelName && s.modelName) modelName = s.modelName
      if (!promptVersion && s.promptVersion) promptVersion = s.promptVersion

      if (s.stepType === 'USER_INPUT' && s.inputSummary && !inputSummary) {
        inputSummary = s.inputSummary
      }
      if ((s.stepType === 'LLM_CALL' || s.stepType === 'FINAL_RESPONSE') && s.outputSummary) {
        outputSummary = s.outputSummary
      }
      if (s.stepType === 'TOOL_CALL' || s.toolName) {
        toolCount += 1
      }
      if (s.blocked) {
        hasBlocked = true
        if (!guardrailSummary) {
          guardrailSummary = s.guardrailDetail || s.guardrailType || 'BLOCKED'
        }
      }
      if (s.status === 'FAILED' || s.status === 'ERROR' || s.errorMessage) {
        hasError = true
        if (!errorSummary && s.errorMessage) {
          errorSummary = s.errorMessage
        }
      }
      if (s.approvalStatus || s.stepType === 'HITL_APPROVAL') {
        hasApproval = true
        if (!approvalSummary && s.approvalStatus) {
          approvalSummary = s.approvalStatus
        }
      }
      if (getRiskWeight(s.riskLevel) > getRiskWeight(highestRiskLevel)) {
        highestRiskLevel = s.riskLevel
      }

      totalTokens += Number(s.totalTokens || 0)
      inputTokens += Number(s.inputTokens || 0)
      outputTokens += Number(s.outputTokens || 0)
      estimatedCost += Number(s.estimatedCost || 0)
      totalLatencyMs += Number(s.latencyMs || 0)
    }

    if (!inputSummary) {
      inputSummary = steps.find((s) => s.inputSummary)?.inputSummary || ''
    }
    if (!outputSummary) {
      outputSummary = [...steps].reverse().find((s) => s.outputSummary)?.outputSummary || ''
    }

    const overallStatus = hasBlocked ? 'BLOCKED' : hasError ? 'FAILED' : last.status || 'SUCCESS'
    const primaryStep =
      steps.find((s) => s.blocked) ||
      steps.find((s) => s.status === 'FAILED' || s.status === 'ERROR') ||
      steps.find((s) => s.stepType === 'LLM_CALL') ||
      last

    groups.push({
      turnKey,
      sessionId: steps.find((s) => s.sessionId)?.sessionId,
      turnId: steps.find((s) => s.turnId)?.turnId,
      traceId: steps.find((s) => s.traceId)?.traceId,
      actorName,
      agentName,
      modelName,
      promptVersion,
      startedAt: first.createdAt,
      latestAt: last.createdAt,
      inputSummary,
      outputSummary,
      totalTokens,
      inputTokens,
      outputTokens,
      estimatedCost,
      totalLatencyMs,
      highestRiskLevel,
      overallStatus,
      hasBlocked,
      hasError,
      hasApproval,
      toolCount,
      guardrailSummary,
      errorSummary,
      approvalSummary,
      steps,
      primaryStep
    })
  }

  groups.sort((a, b) => {
    const ta = new Date(a.latestAt).getTime()
    const tb = new Date(b.latestAt).getTime()
    return sortOrder === 'desc' ? tb - ta : ta - tb
  })

  return groups
}

/** 根据快捷筛选胶囊过滤单条审计步骤 */
export function matchesQuickFilter(row: AgentTraceAuditItem, filter: QuickFilterKey): boolean {
  switch (filter) {
    case 'BLOCKED':
      return Boolean(row.blocked)
    case 'HIGH_RISK':
      return row.riskLevel === 'HIGH' || row.riskLevel === 'CRITICAL'
    case 'TOOL':
      return row.stepType === 'TOOL_CALL' || Boolean(row.toolName)
    case 'APPROVAL':
      return row.stepType === 'HITL_APPROVAL' || Boolean(row.approvalStatus)
    case 'FAILED':
      return row.status === 'FAILED' || row.status === 'ERROR' || Boolean(row.errorMessage)
    default:
      return true
  }
}

/** 根据快捷筛选胶囊过滤聚合后的轮次 */
export function matchesTurnQuickFilter(turn: AuditTurnGroup, filter: QuickFilterKey): boolean {
  switch (filter) {
    case 'BLOCKED':
      return turn.hasBlocked
    case 'HIGH_RISK':
      return turn.highestRiskLevel === 'HIGH' || turn.highestRiskLevel === 'CRITICAL'
    case 'TOOL':
      return turn.toolCount > 0
    case 'APPROVAL':
      return turn.hasApproval
    case 'FAILED':
      return turn.hasError
    default:
      return true
  }
}

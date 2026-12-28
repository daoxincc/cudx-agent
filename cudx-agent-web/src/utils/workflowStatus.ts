import type { WorkflowGraphData, WorkflowGraphEdge, WorkflowGraphNode } from '@/api/workflow'
import { logWarn } from './errorLog'

/**
 * 工作流实例、节点轨迹、状态画布与审批任务的统一状态文案映射。
 */
export const WORKFLOW_STATUS_LABEL: Record<string, string> = {
  RUNNING: '执行中',
  WAITING_HUMAN: '等待审批',
  WAITING: '等待审批',
  WAITING_JOIN: '等待汇聚',
  COMPLETED: '已完成',
  REJECTED: '已驳回',
  RETURNED: '已退回',
  CANCELLED: '已终止',
  FAILED: '执行失败',
  PENDING: '待处理',
  WAITING_TURN: '待轮到',
  APPROVED: '已同意',
  TRANSFERRED: '已转办'
}

export type WorkflowStatusTagType = 'primary' | 'success' | 'warning' | 'danger' | 'info'

/**
 * 获取统一状态中文文案（供流程详情页、画布节点与执行轨迹共同复用）。
 */
export function getWorkflowStatusLabel(status?: string, nodeType?: string): string {
  if (!status) return '-'
  const normalized = status.toUpperCase()
  if (normalized === 'WAITING' && nodeType?.toUpperCase() === 'START') {
    return '待重新提交'
  }
  return WORKFLOW_STATUS_LABEL[normalized] || status
}

/**
 * 获取统一状态对应的语义色类型。
 */
export function getWorkflowStatusTagType(status?: string): WorkflowStatusTagType {
  const normalized = (status || '').toUpperCase()
  if (normalized === 'COMPLETED' || normalized === 'APPROVED') return 'success'
  if (
    normalized === 'WAITING_HUMAN' ||
    normalized === 'WAITING' ||
    normalized === 'WAITING_JOIN' ||
    normalized === 'PENDING'
  ) {
    return 'warning'
  }
  if (normalized === 'RUNNING') return 'primary'
  if (normalized === 'REJECTED' || normalized === 'FAILED' || normalized === 'RETURNED') return 'danger'
  return 'info'
}

const NODE_TYPE_BASE_LABEL: Record<string, string> = {
  START: '开始节点',
  END: '结束节点',
  APPROVAL: '人工审批',
  CONDITION: '条件分支',
  AI_LLM: 'AI 大模型',
  AI_RAG: 'AI 知识检索',
  AI_SKILL: 'AI 技能',
  AI_AGENT: 'AI 智能体',
  CC: '抄送节点',
  PARALLEL: '并行网关',
  HTTP: '外部接口'
}

const APPROVAL_MODE_LABEL: Record<string, string> = {
  ANY: '或签',
  ALL: '会签',
  SEQUENTIAL: '依次审批'
}

export interface WorkflowNodeDisplayMeta {
  /** 业务中文类型名（如 并行分叉、并行汇聚、人工审批） */
  typeLabel: string
  /** 模式/策略补充标签（如 或签、全部到达、多路广播） */
  modeLabel: string
  /** 组合展示文案（如 人工审批 · 会签） */
  badgeLabel: string
  /** 是否为并行汇聚节点 */
  isParallelJoin: boolean
  /** 是否为并行分叉节点 */
  isParallelFork: boolean
}

/**
 * 根据节点类型、图配置与执行输出提取面向业务视图的中文节点类型与模式说明。
 */
export function resolveWorkflowNodeDisplayMeta(
  nodeType?: string,
  config?: Record<string, unknown>,
  output?: Record<string, unknown>
): WorkflowNodeDisplayMeta {
  const normalizedType = (nodeType || '').toUpperCase()
  if (normalizedType === 'PARALLEL') {
    const rawMode = String(config?.mode || output?.mode || 'FORK').toUpperCase()
    if (rawMode === 'JOIN') {
      const strategy = String(config?.joinStrategy || output?.joinStrategy || 'ALL').toUpperCase()
      const modeLabel = strategy === 'ANY' ? '任一到达' : '全部到达'
      return {
        typeLabel: '并行汇聚',
        modeLabel,
        badgeLabel: `并行汇聚 · ${modeLabel}`,
        isParallelJoin: true,
        isParallelFork: false
      }
    }
    return {
      typeLabel: '并行分叉',
      modeLabel: '多路广播',
      badgeLabel: '并行分叉',
      isParallelJoin: false,
      isParallelFork: true
    }
  }

  if (normalizedType === 'APPROVAL') {
    const mode = String(config?.approvalMode || 'ANY').toUpperCase()
    const modeLabel = APPROVAL_MODE_LABEL[mode] || '或签'
    return {
      typeLabel: '人工审批',
      modeLabel,
      badgeLabel: `人工审批 · ${modeLabel}`,
      isParallelJoin: false,
      isParallelFork: false
    }
  }

  const base = NODE_TYPE_BASE_LABEL[normalizedType] || nodeType || '流程节点'
  return {
    typeLabel: base,
    modeLabel: '',
    badgeLabel: base,
    isParallelJoin: false,
    isParallelFork: false
  }
}

export interface ParallelBranchInfo {
  forkNodeId: string
  branchIndex: number
  totalBranches: number
  label: string
}

/**
 * 解析流程 DAG 图中处于并行分叉与并行汇聚之间的节点所属分支，用于在轨迹视图中清晰标识并发关系。
 */
export function resolveParallelBranchMap(graphJson?: string): Record<string, ParallelBranchInfo> {
  if (!graphJson) return {}
  let parsed: WorkflowGraphData
  try {
    parsed = JSON.parse(graphJson)
  } catch (err: unknown) {
    logWarn('WorkflowStatus', '解析流程图 DAG JSON 失败，已回退为空分支映射', err)
    return {}
  }
  const nodes: WorkflowGraphNode[] = Array.isArray(parsed?.nodes) ? parsed.nodes : []
  const edges: WorkflowGraphEdge[] = Array.isArray(parsed?.edges) ? parsed.edges : []
  if (nodes.length === 0 || edges.length === 0) return {}

  const nodeMap = new Map<string, WorkflowGraphNode>()
  for (const n of nodes) {
    nodeMap.set(n.id, n)
  }

  const outgoingMap = new Map<string, WorkflowGraphEdge[]>()
  for (const e of edges) {
    const list = outgoingMap.get(e.source) || []
    list.push(e)
    outgoingMap.set(e.source, list)
  }

  const isJoinNode = (node?: WorkflowGraphNode): boolean =>
    Boolean(node && node.type === 'PARALLEL' && String(node.config?.mode || 'FORK').toUpperCase() === 'JOIN')

  const isForkNode = (node?: WorkflowGraphNode): boolean =>
    Boolean(node && node.type === 'PARALLEL' && String(node.config?.mode || 'FORK').toUpperCase() !== 'JOIN')

  const result: Record<string, ParallelBranchInfo> = {}

  for (const node of nodes) {
    if (!isForkNode(node)) continue
    const outEdges = outgoingMap.get(node.id) || []
    if (outEdges.length <= 1) continue

    const totalBranches = outEdges.length
    outEdges.forEach((edge, idx) => {
      const branchIndex = idx + 1
      const customLabel = edge.label?.trim()
      const label = customLabel ? `并行分支 ${branchIndex} · ${customLabel}` : `并行分支 ${branchIndex}`
      const queue: string[] = [edge.target]
      const visited = new Set<string>([node.id])

      while (queue.length > 0) {
        const currId = queue.shift()!
        if (visited.has(currId)) continue
        visited.add(currId)

        const currNode = nodeMap.get(currId)
        if (!currNode || isJoinNode(currNode) || currNode.type === 'END') {
          continue
        }

        if (!result[currId]) {
          result[currId] = {
            forkNodeId: node.id,
            branchIndex,
            totalBranches,
            label
          }
        }

        const nextEdges = outgoingMap.get(currId) || []
        for (const nextEdge of nextEdges) {
          if (!visited.has(nextEdge.target)) {
            queue.push(nextEdge.target)
          }
        }
      }
    })
  }

  return result
}

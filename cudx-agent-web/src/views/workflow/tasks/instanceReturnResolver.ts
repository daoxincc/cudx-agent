import type { WorkflowGraphData, WorkflowInstanceDetail, WorkflowTask } from '@/api/workflow'
import { logWarn } from '@/utils/errorLog'
import { getReturnTargetIds } from '@/utils/workflowReturn'
import type { RejectStrategy, ReturnableNodeItem } from './TaskAdvancedActionDialog.vue'

/** 审批节点的驳回策略配置 */
export interface NodeRejectConfig {
  strategy: RejectStrategy
  targetNodeId: string
  selectableNodeIds: string[]
}

/**
 * 解析流程实例保存的图结构 JSON，解析失败时记录告警并降级为空图。
 */
export function parseInstanceGraph(graphJson?: string | null): WorkflowGraphData {
  try {
    const parsed = JSON.parse(graphJson || '{}')
    return {
      nodes: Array.isArray(parsed.nodes) ? parsed.nodes : [],
      edges: Array.isArray(parsed.edges) ? parsed.edges : []
    }
  } catch (err: unknown) {
    logWarn('InstanceDetailDrawer', '解析流程实例图失败，已清空退回候选', err)
    return { nodes: [], edges: [] }
  }
}

/**
 * 从流程图中提取当前任务节点配置的驳回策略。
 */
export function resolveNodeRejectConfig(
  graph: WorkflowGraphData,
  nodeId?: string | null
): NodeRejectConfig {
  const node = graph.nodes.find((n) => n.id === nodeId)
  const cfg = node?.config || {}
  const rawStrategy = String(cfg.rejectStrategy || 'USER_SELECT').trim().toUpperCase()
  const strategy: RejectStrategy =
    rawStrategy === 'START' ||
    rawStrategy === 'PREVIOUS' ||
    rawStrategy === 'SPECIFIC' ||
    rawStrategy === 'USER_SELECT'
      ? rawStrategy
      : 'USER_SELECT'

  return {
    strategy,
    targetNodeId: typeof cfg.rejectTargetNodeId === 'string' ? cfg.rejectTargetNodeId : '',
    selectableNodeIds: Array.isArray(cfg.rejectSelectableNodeIds)
      ? (cfg.rejectSelectableNodeIds as string[]).filter(Boolean)
      : []
  }
}

/**
 * 根据节点驳回策略、图拓扑与已执行轨迹计算当前任务允许驳回的目标节点列表。
 */
export function resolveReturnableNodes(params: {
  graph: WorkflowGraphData
  detail: WorkflowInstanceDetail | null
  activeTask: WorkflowTask | null
  rejectConfig: NodeRejectConfig
  defaultStartLabel: string
}): ReturnableNodeItem[] {
  const { graph, detail, activeTask, rejectConfig, defaultStartLabel } = params
  const { strategy, targetNodeId, selectableNodeIds } = rejectConfig
  const currentId = activeTask?.nodeId
  const startNode = graph.nodes.find((n) => n.type === 'START')

  if (strategy === 'START') {
    return startNode
      ? [{ nodeId: startNode.id, nodeName: startNode.label || defaultStartLabel, nodeType: 'START' }]
      : []
  }

  if (!currentId) return []
  const candidates = getReturnTargetIds(currentId, graph.nodes, graph.edges)

  if (strategy === 'PREVIOUS') {
    let prev: ReturnableNodeItem | null = null
    for (const exec of detail?.executions || []) {
      if (activeTask?.nodeExecutionId && exec.id === activeTask.nodeExecutionId) break
      if (!candidates.has(exec.nodeId) || exec.status !== 'COMPLETED') continue
      if (exec.nodeType === 'START' || exec.nodeType === 'APPROVAL') {
        prev = { nodeId: exec.nodeId, nodeName: exec.nodeName, nodeType: exec.nodeType }
      }
    }
    if (prev) return [prev]
    return startNode
      ? [{ nodeId: startNode.id, nodeName: startNode.label || defaultStartLabel, nodeType: 'START' }]
      : []
  }

  if (strategy === 'SPECIFIC') {
    const target = graph.nodes.find((n) => n.id === targetNodeId && candidates.has(n.id))
    return target
      ? [{ nodeId: target.id, nodeName: target.label || target.id, nodeType: target.type }]
      : []
  }

  const allowed = selectableNodeIds.length > 0 ? new Set(selectableNodeIds) : null
  const seen = new Set<string>()
  const list: ReturnableNodeItem[] = []
  for (const exec of detail?.executions || []) {
    if (!candidates.has(exec.nodeId)) continue
    if (exec.nodeType !== 'START' && exec.nodeType !== 'APPROVAL') continue
    if (allowed && !allowed.has(exec.nodeId)) continue
    if (!seen.has(exec.nodeId)) {
      seen.add(exec.nodeId)
      list.push({ nodeId: exec.nodeId, nodeName: exec.nodeName, nodeType: exec.nodeType })
    }
  }
  return list
}

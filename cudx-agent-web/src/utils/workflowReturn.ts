import type { WorkflowGraphData, WorkflowGraphNode } from '@/api/workflow'

type ReturnNode = Pick<WorkflowGraphNode, 'id' | 'type' | 'config'>
type ReturnEdge = Pick<WorkflowGraphData['edges'][number], 'source' | 'target'>

/** 退回会取消其他待办，所选节点必须能重新触发下游全量汇聚的每条入边。 */
export function getReturnTargetIds(current: string, nodes: ReturnNode[], edges: ReturnEdge[]): Set<string> {
  const inputs = new Map<string, Set<string>>()
  for (const edge of edges) {
    if (!inputs.has(edge.target)) inputs.set(edge.target, new Set())
    inputs.get(edge.target)!.add(edge.source)
  }
  const ancestors = (id: string) => {
    const result = new Set<string>()
    const queue = [id]
    while (queue.length) {
      for (const source of inputs.get(queue.pop()!) ?? []) {
        if (source === id || result.has(source)) continue
        result.add(source)
        queue.push(source)
      }
    }
    return result
  }
  const upstream = ancestors(current)
  const candidates = new Set(
    nodes.filter((node) => upstream.has(node.id) && ['START', 'APPROVAL'].includes(node.type)).map((node) => node.id)
  )
  for (const node of nodes) {
    if (node.type !== 'PARALLEL' || String(node.config?.mode).trim().toUpperCase() !== 'JOIN' ||
        String(node.config?.joinStrategy).trim().toUpperCase() === 'ANY') continue
    const beforeJoin = ancestors(node.id)
    for (const source of inputs.get(node.id) ?? []) {
      const coversSource = ancestors(source)
      coversSource.add(source)
      for (const id of candidates) {
        if (beforeJoin.has(id) && !coversSource.has(id)) candidates.delete(id)
      }
    }
  }
  return candidates
}

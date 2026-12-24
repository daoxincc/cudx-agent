import type { Node } from '@xyflow/vue'
import type { WorkflowNodeType } from '@/api/workflow'

/**
 * 工作流画布节点的业务数据结构（挂载在 Vue Flow {@code Node.data} 上）。
 */
export interface WorkflowFlowNodeData {
  nodeType: WorkflowNodeType
  label: string
  config: Record<string, any>
  [key: string]: any
}

export type WorkflowFlowNode = Node<WorkflowFlowNodeData>

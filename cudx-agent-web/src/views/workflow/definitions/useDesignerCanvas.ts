import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { setupVueFlow, type Connection as FlowConnection, type Edge } from '@xyflow/vue'
import type { WorkflowConditionBranch, WorkflowNodeType } from '@/api/workflow'
import { getReturnTargetIds } from '@/utils/workflowReturn'
import {
  buildDefaultNodeConfig,
  buildDefaultNodeLabel,
  parseDesignerGraph,
  serializeDesignerGraph,
  type DesignerTranslator
} from './designerGraphCodec'
import type { WorkflowFlowNode } from './flowTypes'
import type { RejectCandidateNode } from './NodeApprovalConfig.vue'

interface UseDesignerCanvasOptions {
  t: DesignerTranslator
  isCanvasActive: () => boolean
  onFocusNodeTab: () => void
}

function isEditableElement(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false
  const tag = target.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true
  return target.isContentEditable || Boolean(target.closest('[contenteditable="true"]'))
}

/**
 * 封装流程设计器画布交互能力：节点/连线状态、选中节点深度同步、拖拽落点、条件分支编辑、键盘删除与可驳回上游计算。
 */
export function useDesignerCanvas(options: UseDesignerCanvasOptions) {
  const { t, isCanvasActive, onFocusNodeTab } = options

  const nodes = ref<WorkflowFlowNode[]>([])
  const edges = ref<Edge[]>([])
  const selectedNodeId = shallowRef<string | null>(null)
  const selectedEdgeId = shallowRef<string | null>(null)
  const isDraggingOver = shallowRef(false)

  /**
   * 当前选中节点的深度响应式副本。
   * 注意：@xyflow/vue 内部对 GraphNode 使用浅层管理，直接对 nodes 中节点做 v-model 修改
   * 不会触发属性面板重渲染；通过独立 ref 双向同步保证所有节点类型的响应式一致。
   */
  const selectedNode = ref<WorkflowFlowNode | null>(null)
  let syncingSelectedNode = false

  watch(
    selectedNodeId,
    (id) => {
      syncingSelectedNode = true
      if (!id) {
        selectedNode.value = null
      } else {
        const target = nodes.value.find((n) => n.id === id)
        selectedNode.value = target
          ? { ...target, data: JSON.parse(JSON.stringify(target.data || {})) }
          : null
      }
      nextTick(() => {
        syncingSelectedNode = false
      })
    },
    { immediate: true }
  )

  watch(
    () => selectedNode.value?.data,
    (newData) => {
      if (syncingSelectedNode || !selectedNode.value || !newData) return
      const targetId = selectedNode.value.id
      const clonedData = JSON.parse(JSON.stringify(newData))
      nodes.value = nodes.value.map((n) => (n.id === targetId ? { ...n, data: clonedData } : n))
    },
    { deep: true }
  )

  const effectiveFlowNodes = computed(() => {
    const activeNode = selectedNode.value
    return nodes.value.map((n) => ({
      id: n.id,
      data: activeNode && activeNode.id === n.id ? activeNode.data : n.data
    }))
  })

  const { screenToFlowPosition } = setupVueFlow({ id: 'wf-designer-flow' })

  function resetCanvas() {
    nodes.value = []
    edges.value = []
    selectedNodeId.value = null
    selectedEdgeId.value = null
    selectedNode.value = null
  }

  function loadGraph(graphJson: string) {
    const parsed = parseDesignerGraph(graphJson)
    nodes.value = parsed.nodes
    edges.value = parsed.edges
  }

  function serializeGraph(): string {
    return serializeDesignerGraph(nodes.value, edges.value, selectedNode.value)
  }

  function addNode(type: WorkflowNodeType, position?: { x: number; y: number }) {
    const id = `${type.toLowerCase()}_${Date.now().toString(36).slice(-4)}`
    const offset = nodes.value.length * 36
    nodes.value = [
      ...nodes.value,
      {
        id,
        type: 'workflowNode',
        position: position || { x: 240 + (offset % 320), y: 120 + (offset % 200) },
        data: {
          nodeType: type,
          label: buildDefaultNodeLabel(type, t),
          config: buildDefaultNodeConfig(type, t)
        }
      }
    ]
    selectedNodeId.value = id
    onFocusNodeTab()
  }

  function onCanvasDragOver(event: DragEvent) {
    event.preventDefault()
    isDraggingOver.value = true
    if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy'
  }

  function onCanvasDrop(event: DragEvent) {
    event.preventDefault()
    isDraggingOver.value = false
    const type = event.dataTransfer?.getData('application/x-wf-node-type') as WorkflowNodeType | undefined
    if (!type) return
    const flowPos = screenToFlowPosition({ x: event.clientX, y: event.clientY })
    addNode(type, { x: Math.round(flowPos.x - 105), y: Math.round(flowPos.y - 42) })
  }

  function handleConnect(conn: FlowConnection) {
    if (!conn.source || !conn.target || conn.source === conn.target) return
    const exists = edges.value.some(
      (e) =>
        e.source === conn.source &&
        e.target === conn.target &&
        (e.sourceHandle || '') === (conn.sourceHandle || '')
    )
    if (exists) return
    const sourceNode = nodes.value.find((n) => n.id === conn.source)
    let edgeLabel: string | undefined
    if (sourceNode?.data?.nodeType === 'CONDITION' && conn.sourceHandle) {
      const branch = (sourceNode.data.config?.branches || []).find(
        (b: WorkflowConditionBranch) => b.id === conn.sourceHandle
      )
      edgeLabel = branch?.label
    }
    edges.value = [
      ...edges.value,
      {
        id: `e_${conn.source}_${conn.target}_${Date.now().toString(36).slice(-3)}`,
        source: conn.source,
        target: conn.target,
        sourceHandle: conn.sourceHandle || undefined,
        label: edgeLabel,
        animated: true
      }
    ]
  }

  function cleanupDeletedRejectRefs(deletedIds: Set<string>) {
    if (deletedIds.size === 0) return
    for (const n of nodes.value) {
      if (n.data?.nodeType !== 'APPROVAL' || !n.data?.config) continue
      if (n.data.config.rejectTargetNodeId && deletedIds.has(n.data.config.rejectTargetNodeId)) {
        n.data.config.rejectTargetNodeId = ''
      }
      if (Array.isArray(n.data.config.rejectSelectableNodeIds)) {
        n.data.config.rejectSelectableNodeIds = n.data.config.rejectSelectableNodeIds.filter(
          (id: string) => !deletedIds.has(id)
        )
      }
    }
  }

  function handleDeleteSelectedNode() {
    if (!selectedNode.value) return
    if (selectedNode.value.data.nodeType === 'START') {
      // 开始节点不可删除
      ElMessage.warning(t('workflow.definitions.startNodeCannotDelete'))
      return
    }
    const targetId = selectedNode.value.id
    nodes.value = nodes.value.filter((n) => n.id !== targetId)
    edges.value = edges.value.filter((e) => e.source !== targetId && e.target !== targetId)
    cleanupDeletedRejectRefs(new Set([targetId]))
    selectedNodeId.value = null
  }

  function handleCanvasKeyDown(event: KeyboardEvent) {
    if (!isCanvasActive()) return
    if (event.key !== 'Delete' && event.key !== 'Backspace') return
    if (isEditableElement(event.target) || isEditableElement(document.activeElement)) return

    const edgeIdsToDelete = new Set<string>()
    for (const e of edges.value) {
      if ((e as Edge & { selected?: boolean }).selected) edgeIdsToDelete.add(e.id)
    }
    if (selectedEdgeId.value) edgeIdsToDelete.add(selectedEdgeId.value)

    const selectedNodesList = nodes.value.filter(
      (n) => (n as WorkflowFlowNode & { selected?: boolean }).selected || n.id === selectedNodeId.value
    )
    const nodeIdsToDelete = new Set<string>()
    let triedDeleteStart = false
    for (const n of selectedNodesList) {
      if (n.data?.nodeType === 'START') {
        triedDeleteStart = true
        continue
      }
      nodeIdsToDelete.add(n.id)
    }

    if (edgeIdsToDelete.size === 0 && nodeIdsToDelete.size === 0) {
      if (triedDeleteStart) {
        event.preventDefault()
        // 开始节点不可删除
        ElMessage.warning(t('workflow.definitions.startNodeCannotDelete'))
      }
      return
    }

    event.preventDefault()
    if (nodeIdsToDelete.size > 0) {
      nodes.value = nodes.value.filter((n) => !nodeIdsToDelete.has(n.id))
      cleanupDeletedRejectRefs(nodeIdsToDelete)
    }
    edges.value = edges.value.filter(
      (e) =>
        !edgeIdsToDelete.has(e.id) &&
        !nodeIdsToDelete.has(e.source) &&
        !nodeIdsToDelete.has(e.target)
    )
    if (selectedNodeId.value && nodeIdsToDelete.has(selectedNodeId.value)) selectedNodeId.value = null
    if (selectedEdgeId.value && edgeIdsToDelete.has(selectedEdgeId.value)) selectedEdgeId.value = null
  }

  onMounted(() => window.addEventListener('keydown', handleCanvasKeyDown))
  onBeforeUnmount(() => window.removeEventListener('keydown', handleCanvasKeyDown))

  function addConditionBranch() {
    if (!selectedNode.value) return
    const cfg = selectedNode.value.data.config
    if (!Array.isArray(cfg.branches)) cfg.branches = []
    const newBranch: WorkflowConditionBranch = {
      id: `b_${Date.now().toString(36).slice(-4)}`,
      // 分支 {n}
      label: t('workflow.definitions.branchNLabel', { n: cfg.branches.length + 1 }),
      expression: 'start.amount',
      operator: 'GTE',
      value: ''
    }
    const defaultIdx = cfg.branches.findIndex((b: WorkflowConditionBranch) => b.isDefault)
    if (defaultIdx >= 0) cfg.branches.splice(defaultIdx, 0, newBranch)
    else cfg.branches.push(newBranch)
  }

  function removeConditionBranch(idx: number) {
    if (!selectedNode.value) return
    const cfg = selectedNode.value.data.config
    const removed = cfg.branches[idx]
    if (removed?.isDefault) {
      // 默认分支不可删除
      ElMessage.warning(t('workflow.definitions.defaultBranchCannotDelete'))
      return
    }
    cfg.branches.splice(idx, 1)
    edges.value = edges.value.filter(
      (e) => !(e.source === selectedNode.value?.id && e.sourceHandle === removed.id)
    )
  }

  const rejectCandidateNodes = computed<RejectCandidateNode[]>(() => {
    const currentId = selectedNode.value?.id
    if (!currentId) return []
    const graphNodes = nodes.value.map((node) => {
      const data = selectedNode.value?.id === node.id ? selectedNode.value.data : node.data
      return { id: node.id, type: data.nodeType as WorkflowNodeType, config: data.config ?? {} }
    })
    const ancestorIds = getReturnTargetIds(currentId, graphNodes, edges.value)
    const list = nodes.value
      .filter(
        (n) =>
          ancestorIds.has(n.id) &&
          (n.data?.nodeType === 'START' || n.data?.nodeType === 'APPROVAL')
      )
      .map((n) => ({
        id: n.id,
        nodeType: n.data.nodeType as WorkflowNodeType,
        label:
          n.data.nodeType === 'START'
            // {label}（起始节点） / 开始
            ? t('workflow.definitions.startNodeSuffix', {
                label: n.data.label || t('workflow.definitions.nodeLabels.START')
              })
            : n.data.label || n.id
      }))
    list.sort((a, b) => (a.nodeType === 'START' ? -1 : b.nodeType === 'START' ? 1 : 0))
    return list
  })

  return {
    nodes,
    edges,
    selectedNodeId,
    selectedEdgeId,
    selectedNode,
    isDraggingOver,
    effectiveFlowNodes,
    rejectCandidateNodes,
    resetCanvas,
    loadGraph,
    serializeGraph,
    addNode,
    onCanvasDragOver,
    onCanvasDrop,
    handleConnect,
    handleDeleteSelectedNode,
    addConditionBranch,
    removeConditionBranch
  }
}

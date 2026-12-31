<script setup lang="ts">
import { computed, markRaw, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Check, Upload } from '@element-plus/icons-vue'
import {
  Background,
  Controls,
  MiniMap,
  VueFlow,
  setupVueFlow,
  type Connection as FlowConnection,
  type Edge
} from '@xyflow/vue'
import type { WorkflowFlowNode } from './flowTypes'
import '@xyflow/vue/dist/style.css'
import {
  workflowApi,
  type WorkflowConditionBranch,
  type WorkflowDefinition,
  type WorkflowGraphData,
  type WorkflowNodeType
} from '@/api/workflow'
import { modelApi, type ModelDefinition } from '@/api/model'
import { promptApi, type PromptTemplateItem } from '@/api/prompt'
import { agentAppApi, type AgentAppItem } from '@/api/agentApp'
import { showApiError } from '@/utils/http'
import { logWarn, withFallback } from '@/utils/errorLog'
import {
  collectConditionFieldReferences,
  createEmptyFormSchema,
  flattenFormFields,
  isSupportedConditionOperator,
  hasInvalidFormPath,
  parseFormSchema,
  validateConditionFormFieldReferences,
  validateFormSchemaFields,
  type FormSchemaV2
} from '@/utils/workflowForm'
import CudxDrawer from '@/components/CudxDrawer.vue'
import type { FormUserFieldOption, ParticipantItem } from '@/components/BizParticipantSelector.vue'
import FlowNodeCard from './FlowNodeCard.vue'
import WorkflowFormDesigner from './WorkflowFormDesigner.vue'
import DesignerNodePalette from './DesignerNodePalette.vue'
import DesignerNodeInspector from './DesignerNodeInspector.vue'
import type { RejectCandidateNode } from './NodeApprovalConfig.vue'

const emit = defineEmits<{
  saved: []
}>()

const { t } = useI18n()

const nodeTypes = {
  workflowNode: markRaw(FlowNodeCard) as any
}

const visible = shallowRef(false)
const loading = shallowRef(false)
const saving = shallowRef(false)
const publishing = shallowRef(false)
const activeDef = ref<WorkflowDefinition | null>(null)
const loadedDefId = shallowRef<string | null>(null)
let sessionSeq = 0
const designMode = shallowRef<'flow' | 'form'>('flow')
const nodes = ref<WorkflowFlowNode[]>([])
const edges = ref<Edge[]>([])
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const selectedNodeId = shallowRef<string | null>(null)
const selectedEdgeId = shallowRef<string | null>(null)
const rightTab = shallowRef<'node' | 'perm'>('node')
const chatModels = ref<ModelDefinition[]>([])
const promptTemplates = ref<PromptTemplateItem[]>([])
const publishedAgentApps = ref<AgentAppItem[]>([])

const canPersist = computed(
  () => Boolean(activeDef.value && !loading.value && loadedDefId.value === activeDef.value.id)
)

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

const allFormFields = computed(() => flattenFormFields(formSchema.value))
const effectiveFlowNodes = computed(() => {
  const activeNode = selectedNode.value
  return nodes.value.map((n) => ({
    id: n.id,
    data: activeNode && activeNode.id === n.id ? activeNode.data : n.data
  }))
})
const conditionFieldReferences = computed(() =>
  collectConditionFieldReferences(effectiveFlowNodes.value)
)
const formUserFields = computed<FormUserFieldOption[]>(() =>
  allFormFields.value
    .filter((f) => f.widget === 'USER_SELECT')
    .map((f) => ({ field: f.field, label: f.label || f.field }))
)

const { screenToFlowPosition } = setupVueFlow({ id: 'wf-designer-flow' })
const isDraggingOver = shallowRef(false)

function resetCanvasState() {
  loadedDefId.value = null
  nodes.value = []
  edges.value = []
  formSchema.value = createEmptyFormSchema()
  selectedNodeId.value = null
  selectedEdgeId.value = null
  selectedNode.value = null
}

watch(visible, (openNow) => {
  if (!openNow) {
    sessionSeq += 1
    loading.value = false
    saving.value = false
    publishing.value = false
    resetCanvasState()
  }
})

async function open(def: WorkflowDefinition) {
  const currentSeq = ++sessionSeq
  loading.value = true
  saving.value = false
  publishing.value = false
  activeDef.value = def
  designMode.value = 'flow'
  rightTab.value = 'node'
  resetCanvasState()
  visible.value = true

  try {
    const [latest, models, prompts, apps] = await Promise.all([
      workflowApi.getDefinition(def.id),
      withFallback(modelApi.listModels(), [] as ModelDefinition[], 'WorkflowDesigner.listModels'),
      withFallback(promptApi.listTemplates(), [] as PromptTemplateItem[], 'WorkflowDesigner.listTemplates'),
      withFallback(agentAppApi.listApps(), [] as AgentAppItem[], 'WorkflowDesigner.listApps')
    ])
    if (currentSeq !== sessionSeq || !visible.value || activeDef.value?.id !== def.id) {
      return
    }
    activeDef.value = latest
    chatModels.value = models.filter((m) => m.enabled !== false && (!m.model_type || m.model_type === 'CHAT'))
    promptTemplates.value = prompts.filter((p) => Boolean(p.publishedVersionId))
    publishedAgentApps.value = apps.filter((a) => a.status === 'ACTIVE' && Boolean(a.publishedVersionId))
    loadGraphAndForm(latest.draftGraph, latest.draftForm)
    loadedDefId.value = latest.id
  } catch (err: unknown) {
    if (currentSeq !== sessionSeq) return
    // 加载流程画布失败
    showApiError(err, t('workflow.definitions.loadCanvasFailed'))
  } finally {
    if (currentSeq === sessionSeq) {
      loading.value = false
    }
  }
}

function loadGraphAndForm(graphJson: string, formJson: string) {
  let parsedGraph: WorkflowGraphData
  try {
    parsedGraph = JSON.parse(graphJson || '{"nodes":[],"edges":[]}')
  } catch (err: unknown) {
    logWarn('WorkflowDesigner', '解析流程图草稿 JSON 失败，已回退为空画布', err)
    parsedGraph = { nodes: [], edges: [] }
  }
  nodes.value = (parsedGraph.nodes || []).map((n) => {
    const cfg = n.config ? JSON.parse(JSON.stringify(n.config)) : {}
    if (n.type === 'AI_LLM') {
      if (!cfg.promptSource) cfg.promptSource = cfg.promptCode ? 'TEMPLATE' : 'CUSTOM'
      if (!cfg.promptVariables || typeof cfg.promptVariables !== 'object') cfg.promptVariables = {}
    }
    if (n.type === 'APPROVAL') {
      if (!Array.isArray(cfg.assignees) && Array.isArray(cfg.assigneeIds) && cfg.assigneeIds.length > 0) {
        const names = Array.isArray(cfg.assigneeNames) ? cfg.assigneeNames : []
        cfg.assignees = cfg.assigneeIds.map((uid: string, idx: number): ParticipantItem => ({
          type: 'USER',
          id: uid,
          name: names[idx] || uid
        }))
      }
      if (!cfg.rejectStrategy) cfg.rejectStrategy = 'USER_SELECT'
      if (typeof cfg.rejectTargetNodeId !== 'string') cfg.rejectTargetNodeId = ''
      if (!Array.isArray(cfg.rejectSelectableNodeIds)) cfg.rejectSelectableNodeIds = []
    }
    if (n.type === 'CC' && !Array.isArray(cfg.ccTargets) && Array.isArray(cfg.ccUserIds) && cfg.ccUserIds.length > 0) {
      const names = Array.isArray(cfg.ccUserNames) ? cfg.ccUserNames : []
      cfg.ccTargets = cfg.ccUserIds.map((uid: string, idx: number): ParticipantItem => ({
        type: 'USER',
        id: uid,
        name: names[idx] || uid
      }))
    }
    return {
      id: n.id,
      type: 'workflowNode',
      position: n.position || { x: 120, y: 160 },
      data: { nodeType: n.type, label: n.label, config: cfg }
    }
  })
  edges.value = (parsedGraph.edges || []).map((e) => ({
    id: e.id,
    source: e.source,
    target: e.target,
    sourceHandle: e.sourceHandle || undefined,
    label: e.label || undefined,
    animated: true
  }))
  formSchema.value = parseFormSchema(formJson)
}

function buildDefaultNodeConfig(type: WorkflowNodeType): Record<string, unknown> {
  if (type === 'APPROVAL') {
    return {
      approvalMode: 'ANY',
      passRatio: 100,
      timeoutAction: 'REMIND',
      assignees: [],
      rejectStrategy: 'USER_SELECT',
      rejectTargetNodeId: '',
      rejectSelectableNodeIds: []
    }
  }
  if (type === 'AI_LLM') {
    return {
      modelDefinitionId: '',
      promptSource: 'CUSTOM',
      promptCode: '',
      promptVariables: {},
      // 你是企业智能审批助手，请分析上下文并输出结构化结论。
      systemPrompt: t('workflow.definitions.defaultSystemPrompt'),
      // 申请信息：{expr}
      userPrompt: t('workflow.definitions.defaultUserPrompt', { expr: '{{start.summary}}' }),
      outputJson: true
    }
  }
  if (type === 'AI_AGENT') {
    return {
      agentAppId: '',
      agentAppCode: '',
      agentAppName: '',
      modelDefinitionId: '',
      // 请结合申请信息分析并处理：{expr}
      inputTemplate: t('workflow.definitions.defaultAgentInput', { expr: '{{start.summary}}' }),
      enableTools: true,
      outputJson: false
    }
  }
  if (type === 'AI_RAG') {
    return { queryTemplate: '{{start.summary}}', kbIds: [], topK: 5, enableRerank: false }
  }
  if (type === 'AI_SKILL') {
    // 请结合申请信息执行分析：{expr}
    return { skillName: '', modelDefinitionId: '', inputTemplate: t('workflow.definitions.defaultSkillInput', { expr: '{{start.summary}}' }) }
  }
  if (type === 'CC') return { ccTargets: [] }
  if (type === 'PARALLEL') return { mode: 'FORK', joinStrategy: 'ALL' }
  if (type === 'HTTP') {
    return {
      method: 'POST',
      url: '',
      timeoutSeconds: 15,
      headers: '{}',
      bodyTemplate: '{"title":"{{start.summary}}"}'
    }
  }
  if (type === 'CONDITION') {
    return {
      branches: [
        // 条件1
        { id: `b_${Date.now().toString(36).slice(-3)}`, label: t('workflow.definitions.conditionBranchDefault'), expression: 'start.amount', operator: 'GTE', value: '10000' },
        // 默认分支
        { id: 'b_default', label: t('workflow.definitions.defaultBranchLabel'), isDefault: true }
      ]
    }
  }
  return {}
}

function addNode(type: WorkflowNodeType, position?: { x: number; y: number }) {
  const id = `${type.toLowerCase()}_${Date.now().toString(36).slice(-4)}`
  const offset = nodes.value.length * 36
  const labelMap: Record<WorkflowNodeType, string> = {
    // 开始
    START: t('workflow.definitions.nodeLabels.START'),
    // 结束
    END: t('workflow.definitions.nodeLabels.END'),
    // 人工审批
    APPROVAL: t('workflow.definitions.nodeLabels.APPROVAL'),
    // 条件分支
    CONDITION: t('workflow.definitions.nodeLabels.CONDITION'),
    // AI 大模型
    AI_LLM: t('workflow.definitions.nodeLabels.AI_LLM'),
    // AI 智能体
    AI_AGENT: t('workflow.definitions.nodeLabels.AI_AGENT'),
    // AI 知识检索
    AI_RAG: t('workflow.definitions.nodeLabels.AI_RAG'),
    // AI 技能执行
    AI_SKILL: t('workflow.definitions.nodeLabels.AI_SKILL'),
    // 抄送节点
    CC: t('workflow.definitions.nodeLabels.CC'),
    // 并行网关
    PARALLEL: t('workflow.definitions.nodeLabels.PARALLEL'),
    // HTTP 调用
    HTTP: t('workflow.definitions.nodeLabels.HTTP')
  }
  nodes.value = [
    ...nodes.value,
    {
      id,
      type: 'workflowNode',
      position: position || { x: 240 + (offset % 320), y: 120 + (offset % 200) },
      data: { nodeType: type, label: labelMap[type], config: buildDefaultNodeConfig(type) }
    }
  ]
  selectedNodeId.value = id
  rightTab.value = 'node'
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

function isEditableElement(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false
  const tag = target.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true
  return target.isContentEditable || Boolean(target.closest('[contenteditable="true"]'))
}

function handleCanvasKeyDown(event: KeyboardEvent) {
  if (!visible.value || designMode.value !== 'flow') return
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

function getAncestorNodeIds(nodeId: string): Set<string> {
  const ancestors = new Set<string>()
  const queue: string[] = [nodeId]
  while (queue.length > 0) {
    const curr = queue.shift()!
    for (const edge of edges.value) {
      if (edge.target === curr && edge.source && edge.source !== nodeId && !ancestors.has(edge.source)) {
        ancestors.add(edge.source)
        queue.push(edge.source)
      }
    }
  }
  return ancestors
}

const rejectCandidateNodes = computed<RejectCandidateNode[]>(() => {
  const currentId = selectedNode.value?.id
  if (!currentId) return []
  const ancestorIds = getAncestorNodeIds(currentId)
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
          ? t('workflow.definitions.startNodeSuffix', { label: n.data.label || t('workflow.definitions.nodeLabels.START') })
          : n.data.label || n.id
    }))
  list.sort((a, b) => (a.nodeType === 'START' ? -1 : b.nodeType === 'START' ? 1 : 0))
  return list
})

function serializeGraph(): string {
  const activeNode = selectedNode.value
  const payload: WorkflowGraphData = {
    nodes: nodes.value.map((n) => {
      const effectiveData = activeNode && activeNode.id === n.id ? activeNode.data : n.data
      return {
        id: n.id,
        type: effectiveData.nodeType,
        label: effectiveData.label,
        position: { x: Math.round(n.position.x), y: Math.round(n.position.y) },
        config: effectiveData.config || {}
      }
    }),
    edges: edges.value.map((e) => ({
      id: e.id,
      source: e.source,
      target: e.target,
      sourceHandle: e.sourceHandle || undefined,
      label: typeof e.label === 'string' ? e.label : undefined
    }))
  }
  return JSON.stringify(payload)
}

async function saveDraftForSession(
  expectedSeq: number,
  targetDefId: string
): Promise<WorkflowDefinition | null> {
  if (
    !activeDef.value ||
    !canPersist.value ||
    expectedSeq !== sessionSeq ||
    activeDef.value.id !== targetDefId
  ) {
    // 当前流程画布尚未加载完成，请稍后再试
    ElMessage.warning(t('workflow.definitions.designerNotReady'))
    return null
  }
  const expectedUpdatedAt = activeDef.value.updatedAt ?? null
  saving.value = true
  try {
    const updated = await workflowApi.saveGraph(targetDefId, {
      draftGraph: serializeGraph(),
      draftForm: JSON.stringify(formSchema.value),
      expectedUpdatedAt
    })
    if (expectedSeq !== sessionSeq || !visible.value || activeDef.value?.id !== targetDefId) {
      return null
    }
    activeDef.value = updated
    loadedDefId.value = updated.id
    // 画布与表单草稿已保存
    ElMessage.success(t('workflow.definitions.draftSavedSuccess'))
    emit('saved')
    return updated
  } catch (err: unknown) {
    if (expectedSeq === sessionSeq) {
      // 保存草稿失败
      showApiError(err, t('workflow.definitions.saveDraftFailed'))
    }
    return null
  } finally {
    if (expectedSeq === sessionSeq) {
      saving.value = false
    }
  }
}

async function handleSaveDraft(): Promise<boolean> {
  if (saving.value || publishing.value) return false
  if (!activeDef.value || !canPersist.value) {
    // 当前流程画布尚未加载完成，请稍后再试
    ElMessage.warning(t('workflow.definitions.designerNotReady'))
    return false
  }
  const saved = await saveDraftForSession(sessionSeq, activeDef.value.id)
  return Boolean(saved)
}

async function handlePublish() {
  if (saving.value || publishing.value) return
  if (!activeDef.value || !canPersist.value) {
    // 当前流程画布尚未加载完成，请稍后再试
    ElMessage.warning(t('workflow.definitions.designerNotReady'))
    return
  }
  for (const n of nodes.value) {
    const effectiveData =
      selectedNode.value && selectedNode.value.id === n.id ? selectedNode.value.data : n.data
    if (effectiveData?.nodeType === 'CONDITION') {
      const nodeDisplay = effectiveData.label || n.id
      const branches = Array.isArray(effectiveData?.config?.branches)
        ? (effectiveData.config.branches as WorkflowConditionBranch[])
        : []
      if (branches.length === 0) {
        ElMessage.warning(
          // 条件分支节点「{node}」至少需要配置一条条件分支与默认分支
          t('workflow.definitions.conditionBranchesRequired', { node: nodeDisplay })
        )
        selectedNodeId.value = n.id
        rightTab.value = 'node'
        return
      }
      let defaultCount = 0
      for (let i = 0; i < branches.length; i += 1) {
        const branch = branches[i]
        const branchId = (branch?.id || '').trim()
        if (!branchId) {
          ElMessage.warning(
            // 条件分支节点「{node}」的第 {index} 条分支缺少有效的分支标识，请修正后再发布
            t('workflow.definitions.conditionBranchIdRequired', {
              node: nodeDisplay,
              index: i + 1
            })
          )
          selectedNodeId.value = n.id
          rightTab.value = 'node'
          return
        }
        if (branch.isDefault) {
          defaultCount += 1
          if (defaultCount > 1) {
            ElMessage.warning(
              // 条件分支节点「{node}」只能配置一个默认分支
              t('workflow.definitions.conditionDefaultBranchDuplicate', { node: nodeDisplay })
            )
            selectedNodeId.value = n.id
            rightTab.value = 'node'
            return
          }
          continue
        }
        const branchLabel = (branch.label || '').trim() || branchId
        const expr = typeof branch.expression === 'string' ? branch.expression.trim() : ''
        if (!expr) {
          ElMessage.warning(
            // 条件分支节点「{node}」的分支「{branch}」缺少变量路径，请补充后再发布
            t('workflow.definitions.conditionExprRequired', {
              node: nodeDisplay,
              branch: branchLabel
            })
          )
          selectedNodeId.value = n.id
          rightTab.value = 'node'
          return
        }
        if (hasInvalidFormPath(expr)) {
          // 条件变量路径格式错误，请检查模板括号、空段和段首尾空白
          ElMessage.warning(t('workflow.definitions.invalidPath', { node: nodeDisplay, branch: branchLabel }))
          selectedNodeId.value = n.id
          rightTab.value = 'node'
          return
        }
        const rawOp = typeof branch.operator === 'string' ? branch.operator.trim() : ''
        if (!isSupportedConditionOperator(rawOp)) {
          ElMessage.warning(
            // 条件分支节点「{node}」的分支「{branch}」使用了不支持的运算符「{operator}」，请修正后再发布
            t('workflow.definitions.conditionOperatorUnsupported', {
              node: nodeDisplay,
              branch: branchLabel,
              operator: rawOp
            })
          )
          selectedNodeId.value = n.id
          rightTab.value = 'node'
          return
        }
        const op = (rawOp || 'EQ').toUpperCase()
        if (op !== 'EMPTY' && op !== 'NOT_EMPTY' && !(branch.value ?? '').trim()) {
          ElMessage.warning(
            // 条件分支节点「{node}」的分支「{branch}」使用运算符「{operator}」时必须填写比较值
            t('workflow.definitions.conditionValueRequired', {
              node: nodeDisplay,
              branch: branchLabel,
              operator: op
            })
          )
          selectedNodeId.value = n.id
          rightTab.value = 'node'
          return
        }
      }
      if (defaultCount === 0) {
        ElMessage.warning(
          // 条件分支节点「{node}」必须配置一个默认分支作为未命中兜底
          t('workflow.definitions.conditionDefaultBranchRequired', { node: nodeDisplay })
        )
        selectedNodeId.value = n.id
        rightTab.value = 'node'
        return
      }
      continue
    }
    if (effectiveData?.nodeType !== 'APPROVAL') continue
    const { timeoutHours, remindHours, approvalMode, passRatio } = effectiveData.config ?? {}
    const invalidHours = [timeoutHours, remindHours].some(
      (value) => value != null && (!Number.isInteger(Number(value)) || Number(value) < 0)
    )
    const invalidRatio = approvalMode === 'ALL' && passRatio != null &&
      (!Number.isInteger(Number(passRatio)) || Number(passRatio) < 1 || Number(passRatio) > 100)
    if (invalidHours || invalidRatio) {
      // 审批时长须为非负整数小时，会签比例须为 1 至 100 的整数
      ElMessage.warning(t('workflow.definitions.approvalNumbersInvalid', { name: effectiveData.label || n.id }))
      selectedNodeId.value = n.id
      rightTab.value = 'node'
      return
    }
    const strategy = effectiveData?.config?.rejectStrategy
    const ancestors = getAncestorNodeIds(n.id)
    if (strategy === 'SPECIFIC') {
      const tid = effectiveData.config.rejectTargetNodeId
      if (!tid || !ancestors.has(tid)) {
        ElMessage.warning(
          // 审批节点「{name}」配置了“驳回到指定节点”，请选择有效的上游目标节点
          t('workflow.definitions.rejectSpecificInvalid', { name: effectiveData.label || n.id })
        )
        selectedNodeId.value = n.id
        rightTab.value = 'node'
        return
      }
    } else if (strategy === 'USER_SELECT' && Array.isArray(effectiveData?.config?.rejectSelectableNodeIds)) {
      const invalid = (effectiveData.config.rejectSelectableNodeIds as string[]).filter(
        (id) => !ancestors.has(id)
      )
      if (invalid.length > 0) {
        ElMessage.warning(
          // 审批节点「{name}」的允许驳回范围包含非上游节点，请重新确认
          t('workflow.definitions.rejectSelectableInvalid', { name: effectiveData.label || n.id })
        )
        selectedNodeId.value = n.id
        rightTab.value = 'node'
        return
      }
    }
  }
  const formFieldErr = validateFormSchemaFields(formSchema.value)
  if (formFieldErr) {
    ElMessage.warning(formFieldErr.message)
    designMode.value = 'form'
    return
  }
  const missingConditionFieldRef = validateConditionFormFieldReferences(
    effectiveFlowNodes.value,
    formSchema.value
  )
  if (missingConditionFieldRef) {
    ElMessage.warning(
      // 条件分支节点「{node}」的分支「{branch}」引用了不存在的表单字段「{field}」，请同步修改条件表达式或表单字段后再发布
      t('workflow.definitions.conditionFormFieldMissing', {
        node: missingConditionFieldRef.nodeName,
        branch: missingConditionFieldRef.branchLabel,
        field: missingConditionFieldRef.fieldKey
      })
    )
    designMode.value = 'flow'
    selectedNodeId.value = missingConditionFieldRef.nodeId
    rightTab.value = 'node'
    return
  }

  const expectedSeq = sessionSeq
  const targetDefId = activeDef.value.id
  const savedDef = await saveDraftForSession(expectedSeq, targetDefId)
  if (!savedDef || expectedSeq !== sessionSeq || !visible.value || activeDef.value?.id !== targetDefId) {
    return
  }
  publishing.value = true
  try {
    const published = await workflowApi.publishDefinition(targetDefId, {
      expectedUpdatedAt: savedDef.updatedAt ?? null
    })
    if (expectedSeq !== sessionSeq || !visible.value || activeDef.value?.id !== targetDefId) {
      return
    }
    activeDef.value = published
    loadedDefId.value = published.id
    // 已发布 v{version} 版本，现在可前往「发起流程」使用
    ElMessage.success(t('workflow.definitions.publishedAndReady', { version: published.currentVersion }))
    emit('saved')
  } catch (err: unknown) {
    if (expectedSeq === sessionSeq) {
      // 发布失败
      showApiError(err, t('workflow.definitions.publishFailed'))
    }
  } finally {
    if (expectedSeq === sessionSeq) {
      publishing.value = false
    }
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    size="100%"
    class="wf-designer-drawer"
    :close-on-click-modal="false"
    :destroy-on-close="true"
  >
    <template #header>
      <div class="designer-header">
        <div class="designer-header__title">
          <!-- 流程与表单设计：{name} -->
          <span>{{ t('workflow.definitions.designerHeaderTitle', { name: activeDef?.flowName || '' }) }}</span>
          <el-tag size="small" type="info">{{ activeDef?.flowCode }}</el-tag>
          <el-tag v-if="activeDef?.currentVersion" size="small" type="success">
            <!-- 当前版本 v{version} -->
            {{ t('workflow.definitions.designerVersionTag', { version: activeDef.currentVersion }) }}
          </el-tag>
        </div>
        <div class="designer-header__switch">
          <el-radio-group v-model="designMode" size="small">
            <!-- 流程画布 -->
            <el-radio-button value="flow">{{ t('workflow.definitions.modeFlow') }}</el-radio-button>
            <!-- 表单设计 ({count}) -->
            <el-radio-button value="form">{{ t('workflow.definitions.modeForm', { count: allFormFields.length }) }}</el-radio-button>
          </el-radio-group>
        </div>
        <div class="designer-header__actions">
          <!-- 保存草稿 -->
          <el-button :icon="Check" :loading="saving" :disabled="!canPersist || publishing" @click="handleSaveDraft">{{ t('workflow.definitions.saveDraft') }}</el-button>
          <AuthPermission perm="wf:def:publish">
            <el-button type="primary" :icon="Upload" :loading="publishing" :disabled="!canPersist || saving" @click="handlePublish">
              <!-- 保存并发布 -->
              {{ t('workflow.definitions.saveAndPublish') }}
            </el-button>
          </AuthPermission>
        </div>
      </div>
    </template>

    <div v-if="designMode === 'form'" class="form-designer-shell">
      <WorkflowFormDesigner
        :schema="formSchema"
        :condition-references="conditionFieldReferences"
      />
    </div>

    <div v-else class="designer-shell">
      <DesignerNodePalette @add-node="(type) => addNode(type)" />

      <main
        class="designer-canvas"
        :class="{ 'is-drag-over': isDraggingOver }"
        @dragover="onCanvasDragOver"
        @dragleave="isDraggingOver = false"
        @drop="onCanvasDrop"
      >
        <VueFlow
          id="wf-designer-flow"
          v-model:nodes="nodes"
          v-model:edges="edges"
          :node-types="nodeTypes"
          :nodes-connectable="true"
          no-drag-class-name="nodrag"
          :connection-radius="28"
          :connection-drag-threshold="0"
          :delete-key-code="null"
          :default-viewport="{ zoom: 0.95, x: 40, y: 40 }"
          fit-view
          @connect="handleConnect"
          @node-click="({ node }) => { selectedNodeId = node.id; selectedEdgeId = null; rightTab = 'node' }"
          @edge-click="({ edge }) => { selectedEdgeId = edge.id; selectedNodeId = null }"
          @pane-click="() => { selectedNodeId = null; selectedEdgeId = null }"
        >
          <Background color="#cbd5e1" :gap="18" />
          <Controls />
          <MiniMap />
        </VueFlow>
      </main>

      <DesignerNodeInspector
        v-model:active-tab="rightTab"
        :selected-node="selectedNode"
        :all-form-fields="allFormFields"
        :form-user-fields="formUserFields"
        :reject-candidate-nodes="rejectCandidateNodes"
        :chat-models="chatModels"
        :prompt-templates="promptTemplates"
        :published-agent-apps="publishedAgentApps"
        @delete-node="handleDeleteSelectedNode"
        @add-branch="addConditionBranch"
        @remove-branch="removeConditionBranch"
        @go-form-design="designMode = 'form'"
      />
    </div>
  </CudxDrawer>
</template>

<style scoped>
.designer-header {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.designer-header__title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
}

.designer-header__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.designer-shell {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  overflow: hidden;
  background: var(--cudx-bg-subtle);
}

.designer-canvas {
  flex: 1;
  min-width: 0;
  min-height: 0;
  position: relative;
  transition: box-shadow 0.15s ease;
}

.designer-canvas.is-drag-over {
  box-shadow: inset 0 0 0 2px #3b82f6;
}

.designer-canvas :deep(.vue-flow__edge.selected .vue-flow__edge-path) {
  stroke: #2563eb;
  stroke-width: 2.5;
}

.form-designer-shell {
  flex: 1;
  min-height: 0;
  height: 100%;
  padding: 12px;
  background: var(--cudx-bg-muted);
  box-sizing: border-box;
}
</style>

<style>
.wf-designer-drawer .el-drawer__body {
  padding: 0 !important;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
</style>

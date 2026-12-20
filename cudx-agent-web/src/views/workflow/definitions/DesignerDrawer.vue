<script setup lang="ts">
import { computed, markRaw, nextTick, onBeforeUnmount, onMounted, ref, watch, type Component } from 'vue'
import { ElMessage } from 'element-plus'
import {
  Check,
  CircleCheck,
  Connection,
  Cpu,
  Delete,
  MagicStick,
  Message,
  Operation,
  Plus,
  Promotion,
  Reading,
  Share,
  Stamp,
  Upload
} from '@element-plus/icons-vue'
import {
  Background,
  Controls,
  MiniMap,
  VueFlow,
  setupVueFlow,
  type Connection as FlowConnection,
  type Edge,
  type Node
} from '@xyflow/vue'
import '@xyflow/vue/dist/style.css'
import {
  workflowApi,
  type FieldPermission,
  type WorkflowConditionBranch,
  type WorkflowDefinition,
  type WorkflowGraphData,
  type WorkflowNodeType
} from '../../../api/workflow'
import { modelApi, type ModelDefinition } from '../../../api/model'
import { promptApi, type PromptTemplateItem } from '../../../api/prompt'
import { agentAppApi, type AgentAppItem } from '../../../api/agentApp'
import { showApiError } from '../../../utils/http'
import {
  createEmptyFormSchema,
  FIELD_PERMISSION_OPTIONS,
  flattenFormFields,
  parseFormSchema,
  type FormSchemaV2
} from '../../../utils/workflowForm'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import NodeListenerConfig from '../../../components/workflow/NodeListenerConfig.vue'
import BizParticipantSelector, {
  type FormUserFieldOption,
  type ParticipantItem,
  type ParticipantType
} from '../../../components/BizParticipantSelector.vue'
import FlowNodeCard from './FlowNodeCard.vue'
import WorkflowFormDesigner from './WorkflowFormDesigner.vue'

const emit = defineEmits<{
  (e: 'saved'): void
}>()

const nodeTypes = {
  workflowNode: markRaw(FlowNodeCard) as any
}

const visible = ref(false)
const saving = ref(false)
const publishing = ref(false)
const activeDef = ref<WorkflowDefinition | null>(null)
const designMode = ref<'flow' | 'form'>('flow')
const nodes = ref<Node[]>([])
const edges = ref<Edge[]>([])
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const selectedNodeId = ref<string | null>(null)
const selectedEdgeId = ref<string | null>(null)
const rightTab = ref<'node' | 'perm'>('node')
const chatModels = ref<ModelDefinition[]>([])
const promptTemplates = ref<PromptTemplateItem[]>([])
const publishedAgentApps = ref<AgentAppItem[]>([])

/**
 * 当前选中节点的深度响应式副本。
 * 注意：@xyflow/vue 内部对 GraphNode 使用了浅层/markRaw 管理，直接对 nodes 中节点做 v-model 修改
 * 不会触发属性面板重渲染；通过独立 ref 双向同步可彻底解决所有节点类型的响应式失效问题。
 */
const selectedNode = ref<Node | null>(null)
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
        ? {
            ...target,
            data: JSON.parse(JSON.stringify(target.data || {}))
          }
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

const activeLlmPromptTemplate = computed(() => {
  const code = selectedNode.value?.data?.config?.promptCode
  if (!code) return null
  return promptTemplates.value.find((p) => p.code === code) || null
})

const selectedLlmPromptSource = computed<'TEMPLATE' | 'CUSTOM'>({
  get() {
    const cfg = selectedNode.value?.data?.config
    if (!cfg) return 'CUSTOM'
    return cfg.promptSource === 'TEMPLATE' || (!cfg.promptSource && Boolean(cfg.promptCode))
      ? 'TEMPLATE'
      : 'CUSTOM'
  },
  set(val) {
    if (!selectedNode.value) return
    if (!selectedNode.value.data.config) selectedNode.value.data.config = {}
    selectedNode.value.data.config.promptSource = val
    if (!selectedNode.value.data.config.promptVariables || typeof selectedNode.value.data.config.promptVariables !== 'object') {
      selectedNode.value.data.config.promptVariables = {}
    }
  }
})

function handleLlmPromptTemplateChange(code: string) {
  if (!selectedNode.value) return
  if (!selectedNode.value.data.config) selectedNode.value.data.config = {}
  const cfg = selectedNode.value.data.config
  cfg.promptSource = 'TEMPLATE'
  cfg.promptCode = code || ''
  if (!cfg.promptVariables || typeof cfg.promptVariables !== 'object') {
    cfg.promptVariables = {}
  }
  const tpl = promptTemplates.value.find((p) => p.code === code)
  if (tpl?.publishedVariables) {
    for (const v of tpl.publishedVariables) {
      if (!(v in cfg.promptVariables)) {
        cfg.promptVariables[v] = ''
      }
    }
  }
}

function handleAgentAppSelect(appId: string) {
  if (!selectedNode.value) return
  if (!selectedNode.value.data.config) selectedNode.value.data.config = {}
  const app = publishedAgentApps.value.find((a) => a.id === appId)
  selectedNode.value.data.config.agentAppId = appId || ''
  selectedNode.value.data.config.agentAppCode = app?.appCode || ''
  selectedNode.value.data.config.agentAppName = app?.name || ''
}

const allFormFields = computed(() => flattenFormFields(formSchema.value))
const WORKFLOW_PARTICIPANT_TYPES: ParticipantType[] = ['USER', 'ROLE', 'ORG', 'STARTER', 'FORM_USER']
const formUserFields = computed<FormUserFieldOption[]>(() =>
  allFormFields.value
    .filter((f) => f.widget === 'USER_SELECT')
    .map((f) => ({ field: f.field, label: f.label || f.field }))
)
const canConfigFieldPerm = computed(
  () => selectedNode.value?.data?.nodeType === 'START' || selectedNode.value?.data?.nodeType === 'APPROVAL'
)
const defaultPermForSelectedNode = computed<FieldPermission>(() =>
  selectedNode.value?.data?.nodeType === 'START' ? 'EDIT' : 'READONLY'
)

const { screenToFlowPosition } = setupVueFlow({ id: 'wf-designer-flow' })
const isDraggingOver = ref(false)

interface PaletteItem {
  type: WorkflowNodeType
  label: string
  desc: string
  icon: Component
  color: string
  bg: string
}

const PALETTE_GROUPS: Array<{ title: string; badge?: string; items: PaletteItem[] }> = [
  {
    title: '普通节点',
    items: [
      { type: 'APPROVAL', label: '人工审批', desc: '单签/会签/或签/依次/超时', icon: Stamp, color: '#d97706', bg: '#fffbeb' },
      { type: 'CC', label: '抄送节点', desc: '站内信抄送并记录抄送单', icon: Message, color: '#0d9488', bg: '#f0fdfa' },
      { type: 'CONDITION', label: '条件分支', desc: '按表单或 AI 输出分流', icon: Share, color: '#7c3aed', bg: '#f5f3ff' },
      { type: 'PARALLEL', label: '并行网关', desc: '多路并行分叉与汇聚等待', icon: Operation, color: '#db2777', bg: '#fdf2f8' },
      { type: 'HTTP', label: 'HTTP 调用', desc: '外部/内部 Webhook 接口调用', icon: Connection, color: '#ea580c', bg: '#fff7ed' },
      { type: 'END', label: '结束节点', desc: '流程归档终点', icon: CircleCheck, color: '#475569', bg: '#f1f5f9' }
    ]
  },
  {
    title: 'AI 编排节点',
    badge: 'AI',
    items: [
      { type: 'AI_LLM', label: 'AI 大模型', desc: 'Prompt 工坊或自定义 JSON 推理', icon: Cpu, color: '#2563eb', bg: '#eff6ff' },
      { type: 'AI_AGENT', label: 'AI 智能体', desc: '调用已发布 Agent（知识库+业务工具）', icon: Promotion, color: '#0284c7', bg: '#f0f9ff' },
      { type: 'AI_RAG', label: 'AI 知识检索', desc: '知识库混合检索生成上下文', icon: Reading, color: '#0891b2', bg: '#ecfeff' },
      { type: 'AI_SKILL', label: 'AI 技能执行', desc: '加载技能中心规范执行任务', icon: MagicStick, color: '#4f46e5', bg: '#eef2ff' }
    ]
  }
]

async function open(def: WorkflowDefinition) {
  activeDef.value = def
  designMode.value = 'flow'
  selectedNodeId.value = null
  selectedEdgeId.value = null
  rightTab.value = 'node'
  visible.value = true

  try {
    const [latest, models, prompts, apps] = await Promise.all([
      workflowApi.getDefinition(def.id),
      modelApi.listModels().catch(() => [] as ModelDefinition[]),
      promptApi.listTemplates().catch(() => [] as PromptTemplateItem[]),
      agentAppApi.listApps().catch(() => [] as AgentAppItem[])
    ])
    activeDef.value = latest
    chatModels.value = models.filter((m) => m.enabled !== false && (!m.model_type || m.model_type === 'CHAT'))
    promptTemplates.value = prompts.filter((p) => Boolean(p.publishedVersionId))
    publishedAgentApps.value = apps.filter((a) => a.status === 'ACTIVE' && Boolean(a.publishedVersionId))
    loadGraphAndForm(latest.draftGraph, latest.draftForm)
  } catch (err: any) {
    showApiError(err, '加载流程画布失败')
  }
}

function loadGraphAndForm(graphJson: string, formJson: string) {
  let parsedGraph: WorkflowGraphData = { nodes: [], edges: [] }
  try {
    parsedGraph = JSON.parse(graphJson || '{"nodes":[],"edges":[]}')
  } catch {
    parsedGraph = { nodes: [], edges: [] }
  }
  nodes.value = (parsedGraph.nodes || []).map((n) => {
    const cfg = n.config ? JSON.parse(JSON.stringify(n.config)) : {}
    // 兼容旧版 AI_LLM 节点补齐 promptSource 与 promptVariables
    if (n.type === 'AI_LLM') {
      if (!cfg.promptSource) {
        cfg.promptSource = cfg.promptCode ? 'TEMPLATE' : 'CUSTOM'
      }
      if (!cfg.promptVariables || typeof cfg.promptVariables !== 'object') {
        cfg.promptVariables = {}
      }
    }
    // 兼容旧版 assigneeIds -> assignees 与 ccUserIds -> ccTargets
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
      data: {
        nodeType: n.type,
        label: n.label,
        config: cfg
      }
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

function addNode(type: WorkflowNodeType, position?: { x: number; y: number }) {
  const id = `${type.toLowerCase()}_${Date.now().toString(36).slice(-4)}`
  const offset = nodes.value.length * 36
  const defaultConfig: Record<string, any> =
    type === 'APPROVAL'
      ? {
          approvalMode: 'ANY',
          passRatio: 100,
          timeoutAction: 'REMIND',
          assignees: [],
          rejectStrategy: 'USER_SELECT',
          rejectTargetNodeId: '',
          rejectSelectableNodeIds: []
        }
      : type === 'AI_LLM'
        ? {
            modelDefinitionId: '',
            promptSource: 'CUSTOM',
            promptCode: '',
            promptVariables: {},
            systemPrompt: '你是企业智能审批助手，请分析上下文并输出结构化结论。',
            userPrompt: '申请信息：{{start.summary}}',
            outputJson: true
          }
        : type === 'AI_AGENT'
          ? {
              agentAppId: '',
              agentAppCode: '',
              agentAppName: '',
              modelDefinitionId: '',
              inputTemplate: '请结合申请信息分析并处理：{{start.summary}}',
              enableTools: true,
              outputJson: false
            }
          : type === 'AI_RAG'
          ? {
              queryTemplate: '{{start.summary}}',
              kbIds: [],
              topK: 5,
              enableRerank: false
            }
          : type === 'AI_SKILL'
            ? {
                skillName: '',
                modelDefinitionId: '',
                inputTemplate: '请结合申请信息执行分析：{{start.summary}}'
              }
            : type === 'CC'
              ? { ccTargets: [] }
              : type === 'PARALLEL'
                ? { mode: 'FORK', joinStrategy: 'ALL' }
                : type === 'HTTP'
                  ? {
                      method: 'POST',
                      url: '',
                      timeoutSeconds: 15,
                      headers: '{}',
                      bodyTemplate: '{"title":"{{start.summary}}"}'
                    }
                  : type === 'CONDITION'
                    ? {
                        branches: [
                          { id: `b_${Date.now().toString(36).slice(-3)}`, label: '条件1', expression: 'start.amount', operator: 'GTE', value: '10000' },
                          { id: 'b_default', label: '默认分支', isDefault: true }
                        ]
                      }
                    : {}
  const labelMap: Record<WorkflowNodeType, string> = {
    START: '开始',
    END: '结束',
    APPROVAL: '人工审批',
    CONDITION: '条件分支',
    AI_LLM: 'AI 大模型',
    AI_AGENT: 'AI 智能体',
    AI_RAG: 'AI 知识检索',
    AI_SKILL: 'AI 技能执行',
    CC: '抄送节点',
    PARALLEL: '并行网关',
    HTTP: 'HTTP 调用'
  }
  nodes.value = [
    ...nodes.value,
    {
      id,
      type: 'workflowNode',
      position: position || { x: 240 + (offset % 320), y: 120 + (offset % 200) },
      data: {
        nodeType: type,
        label: labelMap[type],
        config: defaultConfig
      }
    }
  ]
  selectedNodeId.value = id
  rightTab.value = 'node'
}

function onPaletteDragStart(event: DragEvent, type: WorkflowNodeType) {
  event.dataTransfer?.setData('application/x-wf-node-type', type)
  event.dataTransfer?.setData('text/plain', type)
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'copy'
  }
}

function onCanvasDragOver(event: DragEvent) {
  event.preventDefault()
  isDraggingOver.value = true
  if (event.dataTransfer) {
    event.dataTransfer.dropEffect = 'copy'
  }
}

function onCanvasDragLeave() {
  isDraggingOver.value = false
}

function onCanvasDrop(event: DragEvent) {
  event.preventDefault()
  isDraggingOver.value = false
  const type = event.dataTransfer?.getData('application/x-wf-node-type') as WorkflowNodeType | undefined
  if (!type) return
  const flowPos = screenToFlowPosition({
    x: event.clientX,
    y: event.clientY
  })
  addNode(type, {
    x: Math.round(flowPos.x - 105),
    y: Math.round(flowPos.y - 42)
  })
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
    const branch = (sourceNode.data.config?.branches || []).find((b: WorkflowConditionBranch) => b.id === conn.sourceHandle)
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

function handleNodeClick(event: { node: Node }) {
  selectedNodeId.value = event.node.id
  selectedEdgeId.value = null
  rightTab.value = 'node'
}

function handleEdgeClick(event: { edge: Edge }) {
  selectedEdgeId.value = event.edge.id
  selectedNodeId.value = null
}

function handlePaneClick() {
  selectedNodeId.value = null
  selectedEdgeId.value = null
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
    return ElMessage.warning('开始节点不可删除')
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

  // 收集已选中的连线（兼容 Vue Flow 内部选中态与点击选中态）
  const edgeIdsToDelete = new Set<string>()
  for (const e of edges.value) {
    if ((e as any).selected) edgeIdsToDelete.add(e.id)
  }
  if (selectedEdgeId.value) {
    edgeIdsToDelete.add(selectedEdgeId.value)
  }

  // 收集已选中的节点（保护 START 节点）
  const selectedNodesList = nodes.value.filter(
    (n) => (n as any).selected || n.id === selectedNodeId.value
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
      ElMessage.warning('开始节点不可删除')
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
  if (selectedNodeId.value && nodeIdsToDelete.has(selectedNodeId.value)) {
    selectedNodeId.value = null
  }
  if (selectedEdgeId.value && edgeIdsToDelete.has(selectedEdgeId.value)) {
    selectedEdgeId.value = null
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleCanvasKeyDown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleCanvasKeyDown)
})

function addConditionBranch() {
  if (!selectedNode.value) return
  const cfg = selectedNode.value.data.config
  if (!Array.isArray(cfg.branches)) cfg.branches = []
  const newBranch: WorkflowConditionBranch = {
    id: `b_${Date.now().toString(36).slice(-4)}`,
    label: `分支 ${cfg.branches.length + 1}`,
    expression: 'start.amount',
    operator: 'GTE',
    value: ''
  }
  const defaultIdx = cfg.branches.findIndex((b: WorkflowConditionBranch) => b.isDefault)
  if (defaultIdx >= 0) {
    cfg.branches.splice(defaultIdx, 0, newBranch)
  } else {
    cfg.branches.push(newBranch)
  }
}

function removeConditionBranch(idx: number) {
  if (!selectedNode.value) return
  const cfg = selectedNode.value.data.config
  const removed = cfg.branches[idx]
  if (removed?.isDefault) {
    return ElMessage.warning('默认分支不可删除')
  }
  cfg.branches.splice(idx, 1)
  edges.value = edges.value.filter(
    (e) => !(e.source === selectedNode.value?.id && e.sourceHandle === removed.id)
  )
}

function getNodeFieldPermission(field: string): FieldPermission {
  if (!selectedNode.value) return 'READONLY'
  const map = selectedNode.value.data.config?.fieldPermissions as Record<string, FieldPermission> | undefined
  return map?.[field] || defaultPermForSelectedNode.value
}

function setNodeFieldPermission(field: string, perm: FieldPermission) {
  if (!selectedNode.value) return
  if (!selectedNode.value.data.config) selectedNode.value.data.config = {}
  if (!selectedNode.value.data.config.fieldPermissions) {
    selectedNode.value.data.config.fieldPermissions = {}
  }
  selectedNode.value.data.config.fieldPermissions[field] = perm
}

function setAllNodeFieldPermissions(perm: FieldPermission) {
  if (!selectedNode.value) return
  if (!selectedNode.value.data.config) selectedNode.value.data.config = {}
  const next: Record<string, FieldPermission> = {}
  for (const f of allFormFields.value) {
    next[f.field] = perm
  }
  selectedNode.value.data.config.fieldPermissions = next
}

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

async function handleSaveDraft(): Promise<boolean> {
  if (!activeDef.value) return false
  saving.value = true
  try {
    const updated = await workflowApi.saveGraph(activeDef.value.id, {
      draftGraph: serializeGraph(),
      draftForm: JSON.stringify(formSchema.value)
    })
    activeDef.value = updated
    ElMessage.success('画布与表单草稿已保存')
    emit('saved')
    return true
  } catch (err: any) {
    showApiError(err, '保存草稿失败')
    return false
  } finally {
    saving.value = false
  }
}

/** 沿连线入边反向 BFS，获取严格位于 nodeId 上游的所有祖先节点 ID（不含自身） */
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

const rejectCandidateNodes = computed(() => {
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
          ? `${n.data.label || '开始'}（起始节点）`
          : n.data.label || n.id
    }))
  list.sort((a, b) => (a.nodeType === 'START' ? -1 : b.nodeType === 'START' ? 1 : 0))
  return list
})

async function handlePublish() {
  if (!activeDef.value) return
  for (const n of nodes.value) {
    if (n.data?.nodeType !== 'APPROVAL') continue
    const strategy = n.data?.config?.rejectStrategy
    const ancestors = getAncestorNodeIds(n.id)
    if (strategy === 'SPECIFIC') {
      const tid = n.data.config.rejectTargetNodeId
      if (!tid || !ancestors.has(tid)) {
        ElMessage.warning(
          `审批节点「${n.data.label || n.id}」配置了“驳回到指定节点”，请选择有效的上游目标节点`
        )
        selectedNodeId.value = n.id
        rightTab.value = 'node'
        return
      }
    } else if (strategy === 'USER_SELECT' && Array.isArray(n.data?.config?.rejectSelectableNodeIds)) {
      const invalid = (n.data.config.rejectSelectableNodeIds as string[]).filter(
        (id) => !ancestors.has(id)
      )
      if (invalid.length > 0) {
        ElMessage.warning(
          `审批节点「${n.data.label || n.id}」的允许驳回范围包含非上游节点，请重新确认`
        )
        selectedNodeId.value = n.id
        rightTab.value = 'node'
        return
      }
    }
  }
  const ok = await handleSaveDraft()
  if (!ok) return
  publishing.value = true
  try {
    const published = await workflowApi.publishDefinition(activeDef.value.id)
    activeDef.value = published
    ElMessage.success(`已发布 v${published.currentVersion} 版本，现在可前往「发起流程」使用`)
    emit('saved')
  } catch (err: any) {
    showApiError(err, '发布失败')
  } finally {
    publishing.value = false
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
          <span>流程与表单设计：{{ activeDef?.flowName }}</span>
          <el-tag size="small" type="info">{{ activeDef?.flowCode }}</el-tag>
          <el-tag v-if="activeDef?.currentVersion" size="small" type="success">
            当前版本 v{{ activeDef.currentVersion }}
          </el-tag>
        </div>
        <div class="designer-header__switch">
          <el-radio-group v-model="designMode" size="small">
            <el-radio-button value="flow">流程画布</el-radio-button>
            <el-radio-button value="form">表单设计 ({{ allFormFields.length }})</el-radio-button>
          </el-radio-group>
        </div>
        <div class="designer-header__actions">
          <el-button :icon="Check" :loading="saving" @click="handleSaveDraft">保存草稿</el-button>
          <AuthPermission perm="wf:def:publish">
            <el-button type="primary" :icon="Upload" :loading="publishing" @click="handlePublish">
              保存并发布
            </el-button>
          </AuthPermission>
        </div>
      </div>
    </template>

    <div v-if="designMode === 'form'" class="form-designer-shell">
      <WorkflowFormDesigner :schema="formSchema" />
    </div>

    <div v-else class="designer-shell">
      <!-- 左侧节点组件面板（分组 + 图标 + 支持拖拽到画布） -->
      <aside class="designer-palette">
        <div class="palette-title">添加编排节点</div>
        <div v-for="group in PALETTE_GROUPS" :key="group.title" class="palette-group">
          <div class="palette-group__header">
            <span>{{ group.title }}</span>
            <el-tag v-if="group.badge" size="small" type="primary" effect="light">{{ group.badge }}</el-tag>
          </div>
          <div class="palette-group__list">
            <div
              v-for="item in group.items"
              :key="item.type"
              class="palette-item"
              draggable="true"
              @dragstart="onPaletteDragStart($event, item.type)"
              @click="addNode(item.type)"
            >
              <div class="palette-item__icon" :style="{ color: item.color, background: item.bg }">
                <el-icon :size="16"><component :is="item.icon" /></el-icon>
              </div>
              <div class="palette-item__body">
                <div class="palette-item__name">{{ item.label }}</div>
                <div class="palette-item__desc">{{ item.desc }}</div>
              </div>
            </div>
          </div>
        </div>
        <div class="palette-tip">
          提示：可直接将左侧节点拖拽到右侧画布（或点击快速添加）；拖拽节点右端圆点连接到下一节点即可编排，选中连线按 Delete 删除。
        </div>
      </aside>

      <!-- 中间 Vue Flow 自由连线画布 -->
      <main
        class="designer-canvas"
        :class="{ 'is-drag-over': isDraggingOver }"
        @dragover="onCanvasDragOver"
        @dragleave="onCanvasDragLeave"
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
          @node-click="handleNodeClick"
          @edge-click="handleEdgeClick"
          @pane-click="handlePaneClick"
        >
          <Background color="#cbd5e1" :gap="18" />
          <Controls />
          <MiniMap />
        </VueFlow>
      </main>

      <!-- 右侧属性配置与发起表单面板 -->
      <aside class="designer-inspector">
        <el-tabs v-model="rightTab" class="inspector-tabs">
          <el-tab-pane label="节点属性" name="node">
            <div v-if="selectedNode" class="inspector-body">
              <div class="inspector-node-bar">
                <el-tag size="small">{{ selectedNode.data.nodeType }}</el-tag>
                <el-button
                  v-if="selectedNode.data.nodeType !== 'START'"
                  type="danger"
                  link
                  size="small"
                  :icon="Delete"
                  @click="handleDeleteSelectedNode"
                >
                  删除节点
                </el-button>
              </div>
              <el-form label-position="top" size="small">
                <el-form-item label="节点名称">
                  <el-input v-model="selectedNode.data.label" />
                </el-form-item>

                <!-- 人工审批节点配置 -->
                <template v-if="selectedNode.data.nodeType === 'APPROVAL'">
                  <el-form-item label="审批方式">
                    <el-radio-group v-model="selectedNode.data.config.approvalMode">
                      <el-radio value="ANY">或签 / 单签</el-radio>
                      <el-radio value="ALL">会签（全票）</el-radio>
                      <el-radio value="SEQUENTIAL">依次审批</el-radio>
                    </el-radio-group>
                  </el-form-item>
                  <el-form-item v-if="selectedNode.data.config.approvalMode === 'ALL'" label="会签通过比例（%，默认 100 全票通过）">
                    <el-input-number v-model="selectedNode.data.config.passRatio" :min="1" :max="100" />
                  </el-form-item>
                  <el-form-item label="审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员可并列）">
                    <BizParticipantSelector
                      v-model="selectedNode.data.config.assignees"
                      :allowed-types="WORKFLOW_PARTICIPANT_TYPES"
                      :form-user-fields="formUserFields"
                      title="选择审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员）"
                      placeholder="点击选择审批人、角色、组织、发起人相关或表单人员"
                    />
                  </el-form-item>
                  <el-form-item label="驳回策略">
                    <el-select v-model="selectedNode.data.config.rejectStrategy" style="width: 100%">
                      <el-option label="驳回上一级" value="PREVIOUS" />
                      <el-option label="驳回到起始节点（发起人修改重提）" value="START" />
                      <el-option label="驳回到指定节点" value="SPECIFIC" />
                      <el-option label="用户自选" value="USER_SELECT" />
                    </el-select>
                  </el-form-item>
                  <el-form-item
                    v-if="selectedNode.data.config.rejectStrategy === 'SPECIFIC'"
                    label="指定驳回目标节点（仅限上游节点）"
                  >
                    <el-select
                      v-model="selectedNode.data.config.rejectTargetNodeId"
                      placeholder="请选择上游驳回目标节点"
                      no-data-text="请先在画布中连接上游节点"
                      style="width: 100%"
                    >
                      <el-option
                        v-for="item in rejectCandidateNodes"
                        :key="item.id"
                        :label="item.label"
                        :value="item.id"
                      />
                    </el-select>
                  </el-form-item>
                  <el-form-item
                    v-if="selectedNode.data.config.rejectStrategy === 'USER_SELECT'"
                    label="允许驳回范围（仅限上游节点，留空表示不限）"
                  >
                    <el-select
                      v-model="selectedNode.data.config.rejectSelectableNodeIds"
                      multiple
                      clearable
                      collapse-tags
                      collapse-tags-tooltip
                      placeholder="不限（默认允许驳回至全部已走过的上游节点）"
                      no-data-text="请先在画布中连接上游节点"
                      style="width: 100%"
                    >
                      <el-option
                        v-for="item in rejectCandidateNodes"
                        :key="item.id"
                        :label="item.label"
                        :value="item.id"
                      />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="超时时长（小时，0 表示不限）">
                    <el-input-number v-model="selectedNode.data.config.timeoutHours" :min="0" :max="720" />
                  </el-form-item>
                  <el-form-item v-if="selectedNode.data.config.timeoutHours > 0" label="超时自动动作">
                    <el-select v-model="selectedNode.data.config.timeoutAction" style="width: 100%">
                      <el-option label="发送催办站内信" value="REMIND" />
                      <el-option label="超时自动通过" value="AUTO_APPROVE" />
                      <el-option label="超时自动驳回" value="AUTO_REJECT" />
                    </el-select>
                  </el-form-item>
                </template>

                <!-- 抄送节点配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'CC'">
                  <el-form-item label="抄送对象（人员 / 角色 / 组织 / 发起人 / 表单人员可并列）">
                    <BizParticipantSelector
                      v-model="selectedNode.data.config.ccTargets"
                      :allowed-types="WORKFLOW_PARTICIPANT_TYPES"
                      :form-user-fields="formUserFields"
                      title="选择抄送对象（人员 / 角色 / 组织 / 发起人 / 表单人员）"
                      placeholder="点击选择抄送人、角色、组织、发起人相关或表单人员"
                    />
                  </el-form-item>
                </template>

                <!-- 并行网关配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'PARALLEL'">
                  <el-form-item label="网关模式">
                    <el-radio-group v-model="selectedNode.data.config.mode">
                      <el-radio value="FORK">并行分叉（Fork）</el-radio>
                      <el-radio value="JOIN">并行汇聚（Join）</el-radio>
                    </el-radio-group>
                  </el-form-item>
                  <el-form-item v-if="selectedNode.data.config.mode === 'JOIN'" label="汇聚等待策略">
                    <el-radio-group v-model="selectedNode.data.config.joinStrategy">
                      <el-radio value="ALL">全部上游分支到达后继续</el-radio>
                      <el-radio value="ANY">任一上游分支到达即继续</el-radio>
                    </el-radio-group>
                  </el-form-item>
                </template>

                <!-- AI 知识检索节点配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'AI_RAG'">
                  <el-form-item label="检索查询模板（支持 {{start.字段}}）">
                    <el-input v-model="selectedNode.data.config.queryTemplate" type="textarea" :rows="3" />
                  </el-form-item>
                  <el-form-item label="召回条数（Top-K）">
                    <el-input-number v-model="selectedNode.data.config.topK" :min="1" :max="20" />
                  </el-form-item>
                  <el-form-item label="启用精排（Rerank）">
                    <el-switch v-model="selectedNode.data.config.enableRerank" />
                  </el-form-item>
                </template>

                <!-- AI 技能节点配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'AI_SKILL'">
                  <el-form-item label="技能名称（技能中心已上线技能编码）">
                    <el-input v-model="selectedNode.data.config.skillName" placeholder="如 contract-audit" />
                  </el-form-item>
                  <el-form-item label="对话模型（留空使用默认模型）">
                    <el-select v-model="selectedNode.data.config.modelDefinitionId" clearable placeholder="平台默认对话模型" style="width: 100%">
                      <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="输入参数模板（支持 {{start.字段}}）">
                    <el-input v-model="selectedNode.data.config.inputTemplate" type="textarea" :rows="4" />
                  </el-form-item>
                </template>

                <!-- HTTP 调用节点配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'HTTP'">
                  <el-form-item label="请求方法">
                    <el-select v-model="selectedNode.data.config.method" style="width: 100%">
                      <el-option label="POST" value="POST" />
                      <el-option label="GET" value="GET" />
                      <el-option label="PUT" value="PUT" />
                      <el-option label="DELETE" value="DELETE" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="请求 URL（支持变量模板）">
                    <el-input v-model="selectedNode.data.config.url" placeholder="https://example.com/webhook" />
                  </el-form-item>
                  <el-form-item label="超时时间（秒）">
                    <el-input-number v-model="selectedNode.data.config.timeoutSeconds" :min="1" :max="120" />
                  </el-form-item>
                  <el-form-item label="请求头 JSON（选填）">
                    <el-input v-model="selectedNode.data.config.headers" type="textarea" :rows="2" placeholder='{"X-Token":"xxx"}' />
                  </el-form-item>
                  <el-form-item v-if="selectedNode.data.config.method !== 'GET'" label="请求体 JSON 模板">
                    <el-input v-model="selectedNode.data.config.bodyTemplate" type="textarea" :rows="4" />
                  </el-form-item>
                </template>

                <!-- AI 智能体应用节点配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'AI_AGENT'">
                  <el-form-item label="已发布 Agent 应用">
                    <el-select
                      v-model="selectedNode.data.config.agentAppId"
                      filterable
                      clearable
                      placeholder="选择已发布的业务 Agent 应用"
                      style="width: 100%"
                      @change="handleAgentAppSelect"
                    >
                      <el-option
                        v-for="app in publishedAgentApps"
                        :key="app.id"
                        :label="`${app.name} (${app.appCode} · v${app.publishedVersionNo})`"
                        :value="app.id"
                      />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="对话模型覆盖（留空继承应用默认模型）">
                    <el-select v-model="selectedNode.data.config.modelDefinitionId" clearable placeholder="继承 Agent 应用绑定模型" style="width: 100%">
                      <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="任务输入模板（支持 {{start.字段}}）">
                    <el-input v-model="selectedNode.data.config.inputTemplate" type="textarea" :rows="4" />
                  </el-form-item>
                  <el-form-item label="启用应用绑定的知识库与业务接口工具">
                    <el-switch v-model="selectedNode.data.config.enableTools" />
                  </el-form-item>
                  <el-form-item label="结构化 JSON 输出（自动解析字段供下游分支判断）">
                    <el-switch v-model="selectedNode.data.config.outputJson" />
                  </el-form-item>
                </template>

                <!-- AI 大模型节点配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'AI_LLM'">
                  <el-form-item label="对话模型（留空使用平台默认模型）">
                    <el-select v-model="selectedNode.data.config.modelDefinitionId" clearable placeholder="平台默认对话模型" style="width: 100%">
                      <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="提示词来源">
                    <el-radio-group v-model="selectedLlmPromptSource">
                      <el-radio-button value="TEMPLATE">引用 Prompt 工坊</el-radio-button>
                      <el-radio-button value="CUSTOM">自定义手写</el-radio-button>
                    </el-radio-group>
                  </el-form-item>
                  <template v-if="selectedLlmPromptSource === 'TEMPLATE'">
                    <el-form-item label="Prompt 模板（跟随线上发布版本）">
                      <el-select
                        v-model="selectedNode.data.config.promptCode"
                        filterable
                        clearable
                        placeholder="选择 Prompt 工坊已发布模板"
                        style="width: 100%"
                        @change="handleLlmPromptTemplateChange"
                      >
                        <el-option
                          v-for="p in promptTemplates"
                          :key="p.id"
                          :label="`${p.name} (${p.code} · v${p.publishedVersionNo})`"
                          :value="p.code"
                        />
                      </el-select>
                    </el-form-item>
                    <template v-if="activeLlmPromptTemplate && (activeLlmPromptTemplate.publishedVariables || []).length > 0">
                      <el-form-item
                        v-for="v in activeLlmPromptTemplate.publishedVariables"
                        :key="v"
                        :label="`模板变量 {{${v}}}（支持 {{start.字段}}）`"
                      >
                        <el-input
                          v-model="selectedNode.data.config.promptVariables[v]"
                          placeholder="如 {{start.itemName}}"
                        />
                      </el-form-item>
                    </template>
                    <el-form-item label="补充用户输入（可选，支持 {{start.字段}}）">
                      <el-input v-model="selectedNode.data.config.userPrompt" type="textarea" :rows="2" placeholder="若模板未定义用户提示词模板，将使用此处内容" />
                    </el-form-item>
                  </template>
                  <template v-else>
                    <el-form-item label="System Prompt（角色设定）">
                      <el-input v-model="selectedNode.data.config.systemPrompt" type="textarea" :rows="4" />
                    </el-form-item>
                    <el-form-item label="User Prompt（支持 {{start.字段}} 引用）">
                      <el-input v-model="selectedNode.data.config.userPrompt" type="textarea" :rows="4" />
                    </el-form-item>
                  </template>
                  <el-form-item label="结构化 JSON 输出（自动解析字段供下游分支判断）">
                    <el-switch v-model="selectedNode.data.config.outputJson" />
                  </el-form-item>
                </template>

                <!-- 条件分支节点配置 -->
                <template v-else-if="selectedNode.data.nodeType === 'CONDITION'">
                  <div class="branch-header">
                    <span>分支规则列表</span>
                    <el-button type="primary" link size="small" :icon="Plus" @click="addConditionBranch">添加分支</el-button>
                  </div>
                  <div
                    v-for="(branch, idx) in selectedNode.data.config.branches"
                    :key="branch.id"
                    class="branch-card"
                  >
                    <div class="branch-card__top">
                      <el-input v-model="branch.label" size="small" placeholder="分支名称" />
                      <el-button
                        v-if="!branch.isDefault"
                        type="danger"
                        link
                        size="small"
                        :icon="Delete"
                        @click="removeConditionBranch(idx)"
                      />
                    </div>
                    <template v-if="!branch.isDefault">
                      <el-input v-model="branch.expression" size="small" placeholder="变量路径，如 start.amount 或 ai_1.riskLevel" />
                      <div class="branch-card__expr">
                        <el-select v-model="branch.operator" size="small" style="width: 110px">
                          <el-option label="等于" value="EQ" />
                          <el-option label="不等于" value="NE" />
                          <el-option label="大于" value="GT" />
                          <el-option label="大于等于" value="GTE" />
                          <el-option label="小于" value="LT" />
                          <el-option label="小于等于" value="LTE" />
                          <el-option label="包含" value="CONTAINS" />
                          <el-option label="非空" value="NOT_EMPTY" />
                        </el-select>
                        <el-input v-model="branch.value" size="small" placeholder="期望值" />
                      </div>
                    </template>
                    <div v-else class="branch-default-tip">未命中上述任何条件时自动走此默认分支</div>
                  </div>
                </template>
              </el-form>

              <!-- 节点业务监听配置（平台内部服务 / 外部接口中心联动） -->
              <NodeListenerConfig
                v-model="selectedNode.data.config.listeners"
                :node-type="selectedNode.data.nodeType"
              />
            </div>
            <el-empty v-else description="点击画布中的节点以配置属性" :image-size="68" />
          </el-tab-pane>

          <el-tab-pane label="表单权限" name="perm">
            <div v-if="!selectedNode" class="inspector-body">
              <el-empty description="请先在画布中选中「开始」或「人工审批」节点" :image-size="60" />
            </div>
            <div v-else-if="!canConfigFieldPerm" class="inspector-body">
              <el-empty description="仅「开始」与「人工审批」节点支持配置字段显隐与编辑权限" :image-size="60" />
            </div>
            <div v-else-if="allFormFields.length === 0" class="inspector-body">
              <el-empty description="尚未配置任何表单字段" :image-size="60">
                <el-button type="primary" size="small" @click="designMode = 'form'">前往表单设计</el-button>
              </el-empty>
            </div>
            <div v-else class="inspector-body">
              <div class="perm-tip">
                当前节点：<strong>{{ selectedNode.data.label }}</strong>（未显式配置的字段默认
                {{ defaultPermForSelectedNode === 'EDIT' ? '可修改' : '只读' }}）
              </div>
              <div class="perm-batch-bar">
                <span>批量设置：</span>
                <el-button link type="primary" size="small" @click="setAllNodeFieldPermissions('EDIT')">全可改</el-button>
                <el-button link type="info" size="small" @click="setAllNodeFieldPermissions('READONLY')">全只读</el-button>
                <el-button link type="warning" size="small" @click="setAllNodeFieldPermissions('HIDDEN')">全隐藏</el-button>
              </div>
              <div v-for="field in allFormFields" :key="field.id" class="perm-row">
                <div class="perm-row__meta">
                  <span class="perm-row__label" :title="field.label">{{ field.label }}</span>
                  <span class="perm-row__code">{{ field.field }}</span>
                </div>
                <el-select
                  :model-value="getNodeFieldPermission(field.field)"
                  size="small"
                  style="width: 108px"
                  @update:model-value="(val: FieldPermission) => setNodeFieldPermission(field.field, val)"
                >
                  <el-option
                    v-for="opt in FIELD_PERMISSION_OPTIONS"
                    :key="opt.value"
                    :label="opt.label"
                    :value="opt.value"
                  />
                </el-select>
              </div>
            </div>
          </el-tab-pane>
        </el-tabs>
      </aside>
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
  background: #f8fafc;
}

.designer-palette {
  width: 244px;
  flex-shrink: 0;
  border-right: 1px solid #e2e8f0;
  background: #ffffff;
  padding: 14px 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow-y: auto;
}

.palette-title {
  font-size: 13.5px;
  font-weight: 600;
  color: #0f172a;
}

.palette-group {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.palette-group__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
  color: #64748b;
  padding: 2px 2px 0;
}

.palette-group__list {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.palette-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  cursor: grab;
  transition: all 0.15s ease;
}

.palette-item:active {
  cursor: grabbing;
}

.palette-item:hover {
  border-color: #3b82f6;
  background: #eff6ff;
  transform: translateY(-1px);
}

.palette-item__icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.palette-item__body {
  min-width: 0;
  flex: 1;
}

.palette-item__name {
  font-size: 12.5px;
  font-weight: 600;
  color: #0f172a;
}

.palette-item__desc {
  margin-top: 2px;
  font-size: 11px;
  color: #64748b;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.palette-tip {
  margin-top: auto;
  padding: 10px;
  border-radius: 8px;
  background: #f1f5f9;
  font-size: 11.5px;
  line-height: 1.5;
  color: #64748b;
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

.designer-inspector {
  width: 340px;
  flex-shrink: 0;
  border-left: 1px solid #e2e8f0;
  background: #ffffff;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.inspector-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.inspector-tabs :deep(.el-tabs__header) {
  margin: 0;
  padding: 0 14px;
}

.inspector-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.inspector-body {
  padding: 14px;
}

.inspector-node-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.branch-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
  color: #334155;
  margin-bottom: 10px;
}

.branch-card {
  padding: 10px;
  border-radius: 8px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 10px;
}

.branch-card__top,
.branch-card__expr {
  display: flex;
  align-items: center;
  gap: 6px;
}

.branch-default-tip {
  font-size: 11.5px;
  color: #64748b;
}

.form-designer-shell {
  flex: 1;
  min-height: 0;
  height: 100%;
  padding: 12px;
  background: #f1f5f9;
  box-sizing: border-box;
}

.perm-tip {
  font-size: 12px;
  color: #475569;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  padding: 8px 10px;
  margin-bottom: 10px;
  line-height: 1.5;
}

.perm-batch-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #64748b;
  margin-bottom: 10px;
}

.perm-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  margin-bottom: 8px;
}

.perm-row__meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.perm-row__label {
  font-size: 12.5px;
  font-weight: 600;
  color: #1e293b;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.perm-row__code {
  font-size: 11px;
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, monospace;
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

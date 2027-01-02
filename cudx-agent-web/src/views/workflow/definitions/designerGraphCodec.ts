import type { Edge } from '@xyflow/vue'
import type { WorkflowGraphData, WorkflowNodeType } from '@/api/workflow'
import type { ParticipantItem } from '@/components/BizParticipantSelector.vue'
import { logWarn } from '@/utils/errorLog'
import type { WorkflowFlowNode } from './flowTypes'

/** 设计器多语言翻译函数类型 */
export type DesignerTranslator = (key: string, params?: Record<string, unknown>) => string

/**
 * 将后端流程图草稿 JSON 解析并归一化为 VueFlow 节点与连线列表。
 */
export function parseDesignerGraph(graphJson: string): {
  nodes: WorkflowFlowNode[]
  edges: Edge[]
} {
  let parsedGraph: WorkflowGraphData
  try {
    parsedGraph = JSON.parse(graphJson || '{"nodes":[],"edges":[]}')
  } catch (err: unknown) {
    logWarn('WorkflowDesigner', '解析流程图草稿 JSON 失败，已回退为空画布', err)
    parsedGraph = { nodes: [], edges: [] }
  }

  const nodes: WorkflowFlowNode[] = (parsedGraph.nodes || []).map((n) => {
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

  const edges: Edge[] = (parsedGraph.edges || []).map((e) => ({
    id: e.id,
    source: e.source,
    target: e.target,
    sourceHandle: e.sourceHandle || undefined,
    label: e.label || undefined,
    animated: true
  }))

  return { nodes, edges }
}

/**
 * 构建不同流程节点类型的默认配置对象。
 */
export function buildDefaultNodeConfig(
  type: WorkflowNodeType,
  t: DesignerTranslator
): Record<string, unknown> {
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
    return {
      skillName: '',
      modelDefinitionId: '',
      // 请结合申请信息执行分析：{expr}
      inputTemplate: t('workflow.definitions.defaultSkillInput', { expr: '{{start.summary}}' })
    }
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
        {
          id: `b_${Date.now().toString(36).slice(-3)}`,
          // 条件1
          label: t('workflow.definitions.conditionBranchDefault'),
          expression: 'start.amount',
          operator: 'GTE',
          value: '10000'
        },
        {
          id: 'b_default',
          // 默认分支
          label: t('workflow.definitions.defaultBranchLabel'),
          isDefault: true
        }
      ]
    }
  }
  return {}
}

/**
 * 获取流程节点类型对应的默认显示名称。
 */
export function buildDefaultNodeLabel(type: WorkflowNodeType, t: DesignerTranslator): string {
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
  return labelMap[type]
}

/**
 * 将画布节点与连线序列化为后端保存格式 JSON 字符串。
 */
export function serializeDesignerGraph(
  nodes: WorkflowFlowNode[],
  edges: Edge[],
  activeNode: WorkflowFlowNode | null
): string {
  const payload: WorkflowGraphData = {
    nodes: nodes.map((n) => {
      const effectiveData = activeNode && activeNode.id === n.id ? activeNode.data : n.data
      return {
        id: n.id,
        type: effectiveData.nodeType,
        label: effectiveData.label,
        position: { x: Math.round(n.position.x), y: Math.round(n.position.y) },
        config: effectiveData.config || {}
      }
    }),
    edges: edges.map((e) => ({
      id: e.id,
      source: e.source,
      target: e.target,
      sourceHandle: e.sourceHandle || undefined,
      label: typeof e.label === 'string' ? e.label : undefined
    }))
  }
  return JSON.stringify(payload)
}

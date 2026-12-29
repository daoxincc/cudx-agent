<script setup lang="ts">
import { computed, type Component } from 'vue'
import { Handle, Position } from '@xyflow/vue'
import {
  CircleCheck,
  Connection,
  Cpu,
  MagicStick,
  Message,
  Operation,
  Promotion,
  Reading,
  Share,
  Stamp,
  VideoPlay
} from '@element-plus/icons-vue'
import type { WorkflowConditionBranch, WorkflowNodeType } from '@/api/workflow'
import { useDict } from '@/composables/useDict'
import { getWorkflowStatusLabel } from '@/utils/workflowStatus'

defineOptions({
  name: 'FlowNodeCard',
  inheritAttrs: false
})

const props = defineProps<{
  id: string
  data: {
    nodeType: WorkflowNodeType
    label: string
    config: Record<string, any>
    execStatus?: string
  }
  selected?: boolean
}>()

const META_MAP: Record<
  WorkflowNodeType,
  { tag: string; color: string; bg: string; border: string; icon: Component }
> = {
  START: { tag: '开始', color: '#059669', bg: '#ecfdf5', border: '#6ee7b7', icon: VideoPlay },
  END: { tag: '结束', color: '#475569', bg: '#f1f5f9', border: '#cbd5e1', icon: CircleCheck },
  APPROVAL: { tag: '人工审批', color: '#d97706', bg: '#fffbeb', border: '#fcd34d', icon: Stamp },
  CONDITION: { tag: '条件分支', color: '#7c3aed', bg: '#f5f3ff', border: '#c4b5fd', icon: Share },
  AI_LLM: { tag: 'AI 大模型', color: '#2563eb', bg: '#eff6ff', border: '#93c5fd', icon: Cpu },
  AI_RAG: { tag: 'AI 知识检索', color: '#0891b2', bg: '#ecfeff', border: '#67e8f9', icon: Reading },
  AI_SKILL: { tag: 'AI 技能', color: '#4f46e5', bg: '#eef2ff', border: '#a5b4fc', icon: MagicStick },
  AI_AGENT: { tag: 'AI 智能体', color: '#0284c7', bg: '#f0f9ff', border: '#7dd3fc', icon: Promotion },
  CC: { tag: '抄送', color: '#0d9488', bg: '#f0fdfa', border: '#5eead4', icon: Message },
  PARALLEL: { tag: '并行网关', color: '#db2777', bg: '#fdf2f8', border: '#f9a8d4', icon: Operation },
  HTTP: { tag: 'HTTP 调用', color: '#ea580c', bg: '#fff7ed', border: '#fdba74', icon: Connection }
}

const meta = computed(() => META_MAP[props.data.nodeType] || META_MAP.START)
const execStatusLabel = computed(() => getWorkflowStatusLabel(props.data.execStatus, props.data.nodeType))
const { getLabel: getDictLabel } = useDict('wf_approval_mode')

const branches = computed<WorkflowConditionBranch[]>(() => {
  if (props.data.nodeType !== 'CONDITION') return []
  const list = props.data.config?.branches
  return Array.isArray(list) && list.length > 0 ? list : [{ id: 'b_default', label: '默认分支', isDefault: true }]
})

function formatParticipantsSummary(targets: any[]): string {
  return targets
    .slice(0, 3)
    .map((t) => {
      if (t.type === 'ROLE') return `角色:${t.name}`
      if (t.type === 'ORG') return `${t.name}(${t.extra?.orgMode === 'LEADER' ? '负责人' : '全员'})`
      if (t.type === 'STARTER') {
        const suffix = t.extra?.escalateIfStarter ? '·顺延' : ''
        if (t.id === 'UPPER_LEADER') return `第${t.extra?.level || 1}级上级负责人${suffix}`
        if (t.id === 'DEPT_LEADER') return `发起人部门负责人${suffix}`
        if (t.id === 'DEPT_MEMBERS') return '发起人同部门'
        return '发起人本人'
      }
      if (t.type === 'FORM_USER') return `表单:${t.name}`
      return t.name
    })
    .join('、') + (targets.length > 3 ? ` 等${targets.length}项` : '')
}

const summaryText = computed(() => {
  const cfg = props.data.config || {}
  if (props.data.nodeType === 'APPROVAL') {
    const modeLabel = getDictLabel('wf_approval_mode', cfg.approvalMode || 'ANY', '或签')
    if (Array.isArray(cfg.assignees) && cfg.assignees.length > 0) {
      return `${modeLabel} · ${formatParticipantsSummary(cfg.assignees)}`
    }
    const names = Array.isArray(cfg.assigneeNames) ? cfg.assigneeNames.join('、') : ''
    return `${modeLabel}${names ? ` · ${names}` : ' · 未选审批对象'}`
  }
  if (props.data.nodeType === 'AI_LLM') {
    if (cfg.promptSource === 'TEMPLATE' && cfg.promptCode) {
      return `Prompt 工坊：${cfg.promptCode}${cfg.outputJson ? ' · JSON' : ''}`
    }
    return cfg.outputJson ? '结构化 JSON 输出' : '自然语言推理'
  }
  if (props.data.nodeType === 'AI_RAG') {
    return `Top-${cfg.topK || 5} 混合知识检索`
  }
  if (props.data.nodeType === 'AI_SKILL') {
    return cfg.skillName ? `技能：${cfg.skillName}` : '未选择技能'
  }
  if (props.data.nodeType === 'AI_AGENT') {
    return cfg.agentAppName
      ? `智能体：${cfg.agentAppName}`
      : cfg.agentAppCode
        ? `智能体：${cfg.agentAppCode}`
        : '未选择 Agent 应用'
  }
  if (props.data.nodeType === 'CC') {
    if (Array.isArray(cfg.ccTargets) && cfg.ccTargets.length > 0) {
      return `抄送 · ${formatParticipantsSummary(cfg.ccTargets)}`
    }
    const count = Array.isArray(cfg.ccUserIds) ? cfg.ccUserIds.length : 0
    return count > 0 ? `抄送 ${count} 人` : '未选择抄送对象'
  }
  if (props.data.nodeType === 'PARALLEL') {
    if (cfg.mode === 'JOIN') {
      return cfg.joinStrategy === 'ANY' ? '并行汇聚 · 任一到达' : '并行汇聚 · 全部到达'
    }
    return '并行分叉 · 多路广播'
  }
  if (props.data.nodeType === 'HTTP') {
    return `${cfg.method || 'POST'} ${cfg.url || '未配置 URL'}`
  }
  if (props.data.nodeType === 'CONDITION') {
    return `共 ${branches.value.length} 条分支`
  }
  return props.data.nodeType === 'START' ? '流程发起入口' : '流程归档终点'
})
</script>

<template>
  <div
    class="wf-node-card"
    :class="[
      { 'is-selected': selected },
      data.execStatus ? `is-exec-${data.execStatus.toLowerCase()}` : ''
    ]"
    :style="{ '--node-color': meta.color, '--node-bg': meta.bg, '--node-border': meta.border }"
    @dragstart.prevent
  >
    <Handle
      v-if="data.nodeType !== 'START'"
      type="target"
      :position="Position.Left"
      class="wf-handle nodrag nopan"
      @mousedown.stop
      @touchstart.stop
    />

    <div class="wf-node-card__header">
      <span class="wf-node-card__tag">
        <el-icon :size="12"><component :is="meta.icon" /></el-icon>
        <span>{{ meta.tag }}</span>
      </span>
      <span v-if="data.execStatus" class="wf-node-card__exec">
        {{ execStatusLabel }}
      </span>
      <span v-else class="wf-node-card__id">{{ id }}</span>
    </div>
    <div class="wf-node-card__title" :title="data.label">{{ data.label || meta.tag }}</div>
    <div class="wf-node-card__summary" :title="summaryText">{{ summaryText }}</div>

    <template v-if="data.nodeType === 'CONDITION'">
      <div class="wf-node-card__branches">
        <div v-for="branch in branches" :key="branch.id" class="wf-branch-row">
          <span class="wf-branch-label" :title="branch.label">{{ branch.label || branch.id }}</span>
          <Handle
            :id="branch.id"
            type="source"
            :position="Position.Right"
            class="wf-handle wf-handle--branch nodrag nopan"
            @mousedown.stop
            @touchstart.stop
          />
        </div>
      </div>
    </template>
    <Handle
      v-else-if="data.nodeType !== 'END'"
      type="source"
      :position="Position.Right"
      class="wf-handle nodrag nopan"
      @mousedown.stop
      @touchstart.stop
    />
  </div>
</template>

<style scoped>
.wf-node-card {
  width: 210px;
  background: var(--cudx-bg-surface);
  border: 1px solid var(--cudx-border-color);
  border-radius: var(--cudx-radius-card, 10px);
  padding: 10px 12px;
  box-shadow: 0 2px 8px rgba(11, 25, 46, 0.06);
  transition: box-shadow var(--cudx-transition-fast, 150ms) ease, border-color var(--cudx-transition-fast, 150ms) ease;
}

.wf-node-card.is-selected {
  border-color: var(--cudx-interactive-primary);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--cudx-interactive-primary) 24%, transparent);
}

.wf-node-card.is-exec-completed {
  border-color: var(--cudx-success-text);
  background: var(--cudx-success-bg);
}

.wf-node-card.is-exec-waiting,
.wf-node-card.is-exec-waiting_join {
  border-color: var(--cudx-warning-text);
  background: var(--cudx-warning-bg);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--cudx-warning-text) 20%, transparent);
}

.wf-node-card.is-exec-running {
  border-color: var(--cudx-interactive-primary);
  background: var(--cudx-accent-bg);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--cudx-interactive-primary) 20%, transparent);
}

.wf-node-card.is-exec-failed,
.wf-node-card.is-exec-rejected,
.wf-node-card.is-exec-returned {
  border-color: var(--cudx-danger-text);
  background: var(--cudx-danger-bg);
}

.wf-node-card__exec {
  font-size: 11px;
  font-weight: 600;
  color: var(--cudx-text-regular);
}

.wf-node-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-bottom: 6px;
}

.wf-node-card__tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  font-weight: 600;
  color: var(--node-color);
  background: var(--node-bg);
  padding: 2px 7px;
  border-radius: 999px;
}

.wf-node-card__id {
  font-size: 11px;
  color: var(--cudx-text-placeholder);
  font-family: var(--cudx-font-mono);
}

.wf-node-card__title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cudx-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-node-card__summary {
  margin-top: 4px;
  font-size: 12px;
  color: var(--cudx-text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-node-card__branches {
  margin-top: 8px;
  padding-top: 6px;
  border-top: 1px dashed var(--cudx-border-color);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.wf-branch-row {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  padding-right: 4px;
  font-size: 11.5px;
  color: var(--cudx-text-secondary);
  min-height: 20px;
}

.wf-branch-label {
  max-width: 165px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-handle {
  width: 12px;
  height: 12px;
  background: var(--node-color);
  border: 2px solid #ffffff;
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--node-color) 40%, transparent);
  z-index: 20;
  transition: box-shadow 0.15s ease, width 0.15s ease, height 0.15s ease;
}

.wf-handle.connectable,
.wf-handle.connectionindicator {
  pointer-events: all !important;
  cursor: crosshair !important;
}

/* 扩大不可见点击热区至 28x28px，避免缩放画布时误触节点卡片触发整卡拖动 */
.wf-handle.connectable::before,
.wf-handle.connectionindicator::before {
  content: '';
  position: absolute;
  inset: -8px;
  border-radius: 50%;
}

.wf-handle.connectable:hover,
.wf-handle.connectionindicator:hover {
  width: 15px;
  height: 15px;
  box-shadow: 0 0 0 4px color-mix(in srgb, var(--node-color) 28%, transparent);
}

.wf-handle--branch {
  right: -17px !important;
}
</style>

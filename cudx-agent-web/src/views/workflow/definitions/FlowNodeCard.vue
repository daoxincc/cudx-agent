<script setup lang="ts">
import { computed } from 'vue'
import { Handle, Position } from '@vue-flow/core'
import type { WorkflowConditionBranch, WorkflowNodeType } from '../../../api/workflow'

const props = defineProps<{
  id: string
  data: {
    nodeType: WorkflowNodeType
    label: string
    config: Record<string, any>
  }
  selected?: boolean
}>()

const META_MAP: Record<WorkflowNodeType, { tag: string; color: string; bg: string; border: string }> = {
  START: { tag: '开始', color: '#059669', bg: '#ecfdf5', border: '#6ee7b7' },
  END: { tag: '结束', color: '#475569', bg: '#f1f5f9', border: '#cbd5e1' },
  APPROVAL: { tag: '人工审批', color: '#d97706', bg: '#fffbeb', border: '#fcd34d' },
  CONDITION: { tag: '条件分支', color: '#7c3aed', bg: '#f5f3ff', border: '#c4b5fd' },
  AI_LLM: { tag: 'AI 大模型', color: '#2563eb', bg: '#eff6ff', border: '#93c5fd' }
}

const meta = computed(() => META_MAP[props.data.nodeType] || META_MAP.START)

const branches = computed<WorkflowConditionBranch[]>(() => {
  if (props.data.nodeType !== 'CONDITION') return []
  const list = props.data.config?.branches
  return Array.isArray(list) && list.length > 0 ? list : [{ id: 'b_default', label: '默认分支', isDefault: true }]
})

const summaryText = computed(() => {
  const cfg = props.data.config || {}
  if (props.data.nodeType === 'APPROVAL') {
    const modeMap: Record<string, string> = { ANY: '或签', ALL: '会签', SEQUENTIAL: '依次审批' }
    const names = Array.isArray(cfg.assigneeNames) ? cfg.assigneeNames.join('、') : ''
    return `${modeMap[cfg.approvalMode] || '或签'}${names ? ` · ${names}` : ' · 未选审批人'}`
  }
  if (props.data.nodeType === 'AI_LLM') {
    return cfg.outputJson ? '结构化 JSON 输出' : '自然语言推理'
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
    :class="{ 'is-selected': selected }"
    :style="{ '--node-color': meta.color, '--node-bg': meta.bg, '--node-border': meta.border }"
  >
    <Handle v-if="data.nodeType !== 'START'" type="target" :position="Position.Left" class="wf-handle" />

    <div class="wf-node-card__header">
      <span class="wf-node-card__tag">{{ meta.tag }}</span>
      <span class="wf-node-card__id">{{ id }}</span>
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
            class="wf-handle wf-handle--branch"
          />
        </div>
      </div>
    </template>
    <Handle v-else-if="data.nodeType !== 'END'" type="source" :position="Position.Right" class="wf-handle" />
  </div>
</template>

<style scoped>
.wf-node-card {
  width: 210px;
  background: #ffffff;
  border: 1.5px solid var(--node-border);
  border-radius: 10px;
  padding: 10px 12px;
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.06);
  transition: box-shadow 0.15s ease, border-color 0.15s ease;
}

.wf-node-card.is-selected {
  border-color: var(--node-color);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--node-color) 20%, transparent);
}

.wf-node-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-bottom: 6px;
}

.wf-node-card__tag {
  font-size: 11px;
  font-weight: 600;
  color: var(--node-color);
  background: var(--node-bg);
  padding: 1px 7px;
  border-radius: 999px;
}

.wf-node-card__id {
  font-size: 11px;
  color: #94a3b8;
  font-family: ui-monospace, SFMono-Regular, monospace;
}

.wf-node-card__title {
  font-size: 13.5px;
  font-weight: 600;
  color: #0f172a;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-node-card__summary {
  margin-top: 4px;
  font-size: 12px;
  color: #64748b;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-node-card__branches {
  margin-top: 8px;
  padding-top: 6px;
  border-top: 1px dashed #e2e8f0;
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
  color: #475569;
  min-height: 20px;
}

.wf-branch-label {
  max-width: 165px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-handle {
  width: 10px;
  height: 10px;
  background: var(--node-color);
  border: 2px solid #ffffff;
}

.wf-handle--branch {
  right: -17px !important;
}
</style>

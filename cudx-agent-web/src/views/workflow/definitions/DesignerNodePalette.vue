<script setup lang="ts">
import { computed, type Component } from 'vue'
import { useI18n } from 'vue-i18n'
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
  Stamp
} from '@element-plus/icons-vue'
import type { WorkflowNodeType } from '@/api/workflow'

const emit = defineEmits<{
  'add-node': [type: WorkflowNodeType]
}>()

interface PaletteItem {
  type: WorkflowNodeType
  label: string
  desc: string
  icon: Component
  color: string
  bg: string
}

const { t } = useI18n()

const paletteGroups = computed<Array<{ title: string; badge?: string; items: PaletteItem[] }>>(() => [
  {
    // 普通节点
    title: t('workflow.definitions.palette.normalGroup'),
    items: [
      // 人工审批 / 单签/会签/或签/依次/超时
      { type: 'APPROVAL', label: t('workflow.definitions.palette.items.APPROVAL.label'), desc: t('workflow.definitions.palette.items.APPROVAL.desc'), icon: Stamp, color: '#d97706', bg: '#fffbeb' },
      // 抄送节点 / 站内信抄送并记录抄送单
      { type: 'CC', label: t('workflow.definitions.palette.items.CC.label'), desc: t('workflow.definitions.palette.items.CC.desc'), icon: Message, color: '#0d9488', bg: '#f0fdfa' },
      // 条件分支 / 按表单或 AI 输出分流
      { type: 'CONDITION', label: t('workflow.definitions.palette.items.CONDITION.label'), desc: t('workflow.definitions.palette.items.CONDITION.desc'), icon: Share, color: '#7c3aed', bg: '#f5f3ff' },
      // 并行网关 / 多路并行分叉与汇聚等待
      { type: 'PARALLEL', label: t('workflow.definitions.palette.items.PARALLEL.label'), desc: t('workflow.definitions.palette.items.PARALLEL.desc'), icon: Operation, color: '#db2777', bg: '#fdf2f8' },
      // HTTP 调用 / 外部/内部 Webhook 接口调用
      { type: 'HTTP', label: t('workflow.definitions.palette.items.HTTP.label'), desc: t('workflow.definitions.palette.items.HTTP.desc'), icon: Connection, color: '#ea580c', bg: '#fff7ed' },
      // 结束节点 / 流程归档终点
      { type: 'END', label: t('workflow.definitions.palette.items.END.label'), desc: t('workflow.definitions.palette.items.END.desc'), icon: CircleCheck, color: '#475569', bg: '#f1f5f9' }
    ]
  },
  {
    // AI 编排节点
    title: t('workflow.definitions.palette.aiGroup'),
    badge: 'AI',
    items: [
      // AI 大模型 / Prompt 工坊或自定义 JSON 推理
      { type: 'AI_LLM', label: t('workflow.definitions.palette.items.AI_LLM.label'), desc: t('workflow.definitions.palette.items.AI_LLM.desc'), icon: Cpu, color: '#2563eb', bg: '#eff6ff' },
      // AI 智能体 / 调用已发布 Agent（知识库+业务工具）
      { type: 'AI_AGENT', label: t('workflow.definitions.palette.items.AI_AGENT.label'), desc: t('workflow.definitions.palette.items.AI_AGENT.desc'), icon: Promotion, color: '#0284c7', bg: '#f0f9ff' },
      // AI 知识检索 / 知识库混合检索生成上下文
      { type: 'AI_RAG', label: t('workflow.definitions.palette.items.AI_RAG.label'), desc: t('workflow.definitions.palette.items.AI_RAG.desc'), icon: Reading, color: '#0891b2', bg: '#ecfeff' },
      // AI 技能执行 / 加载技能中心规范执行任务
      { type: 'AI_SKILL', label: t('workflow.definitions.palette.items.AI_SKILL.label'), desc: t('workflow.definitions.palette.items.AI_SKILL.desc'), icon: MagicStick, color: '#4f46e5', bg: '#eef2ff' }
    ]
  }
])

function onPaletteDragStart(event: DragEvent, type: WorkflowNodeType) {
  event.dataTransfer?.setData('application/x-wf-node-type', type)
  event.dataTransfer?.setData('text/plain', type)
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'copy'
  }
}
</script>

<template>
  <aside class="designer-palette">
    <!-- 添加编排节点 -->
    <div class="palette-title">{{ t('workflow.definitions.palette.title') }}</div>
    <div v-for="group in paletteGroups" :key="group.title" class="palette-group">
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
          @click="emit('add-node', item.type)"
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
      <!-- 提示：可直接将左侧节点拖拽到右侧画布（或点击快速添加）；拖拽节点右端圆点连接到下一节点即可编排，选中连线按 Delete 删除。 -->
      {{ t('workflow.definitions.palette.tip') }}
    </div>
  </aside>
</template>

<style scoped>
.designer-palette {
  width: 244px;
  flex-shrink: 0;
  border-right: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-surface);
  padding: 14px 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow-y: auto;
}

.palette-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cudx-text-primary);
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
  color: var(--cudx-text-muted);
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
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  cursor: grab;
  transition: all 0.15s ease;
}

.palette-item:active {
  cursor: grabbing;
}

.palette-item:hover {
  border-color: #3b82f6;
  background: var(--cudx-accent-bg);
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
  color: var(--cudx-text-primary);
}

.palette-item__desc {
  margin-top: 2px;
  font-size: 11px;
  color: var(--cudx-text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.palette-tip {
  margin-top: auto;
  padding: 10px;
  border-radius: 8px;
  background: var(--cudx-bg-muted);
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--cudx-text-muted);
}
</style>

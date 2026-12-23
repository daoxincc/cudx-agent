<script setup lang="ts">
import type { Component } from 'vue'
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
import type { WorkflowNodeType } from '../../../api/workflow'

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
      提示：可直接将左侧节点拖拽到右侧画布（或点击快速添加）；拖拽节点右端圆点连接到下一节点即可编排，选中连线按 Delete 删除。
    </div>
  </aside>
</template>

<style scoped>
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
</style>

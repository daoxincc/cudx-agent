<script setup lang="ts">
import type { FormWidgetType } from '../../../utils/workflowForm'

const emit = defineEmits<{
  'add-widget': [widget: FormWidgetType]
}>()

const PALETTE_GROUPS: Array<{
  title: string
  items: Array<{ widget: FormWidgetType; label: string }>
}> = [
  {
    title: '排版布局',
    items: [
      { widget: 'GRID', label: '栅格分栏' },
      { widget: 'SECTION', label: '分组区块' },
      { widget: 'DIVIDER', label: '分割线' }
    ]
  },
  {
    title: '基础控件',
    items: [
      { widget: 'INPUT', label: '单行文本' },
      { widget: 'TEXTAREA', label: '多行文本' },
      { widget: 'NUMBER', label: '数字 / 金额' },
      { widget: 'SELECT', label: '下拉选择' },
      { widget: 'RADIO', label: '单选框组' },
      { widget: 'CHECKBOX', label: '多选框组' },
      { widget: 'SWITCH', label: '开关' },
      { widget: 'DATE', label: '日期选择' },
      { widget: 'DATERANGE', label: '日期范围' }
    ]
  },
  {
    title: '平台业务控件',
    items: [
      { widget: 'DICT_SELECT', label: '数据字典' },
      { widget: 'USER_SELECT', label: '人员选择' }
    ]
  }
]

function onDragStart(event: DragEvent, widget: FormWidgetType) {
  event.dataTransfer?.setData('application/x-wf-widget', widget)
  event.dataTransfer?.setData('text/plain', widget)
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'copy'
  }
}
</script>

<template>
  <div class="wf-fd-palette">
    <div v-for="group in PALETTE_GROUPS" :key="group.title" class="wf-fd-group">
      <div class="wf-fd-group__title">{{ group.title }}</div>
      <div class="wf-fd-grid">
        <button
          v-for="item in group.items"
          :key="item.widget"
          type="button"
          class="wf-fd-chip"
          draggable="true"
          @dragstart="onDragStart($event, item.widget)"
          @click="emit('add-widget', item.widget)"
        >
          {{ item.label }}
        </button>
      </div>
    </div>
    <div class="wf-fd-tip">
      提示：可直接拖拽控件到画布或栅格列中，或先点击选中目标栅格列/分组再点击左侧控件添加。
    </div>
  </div>
</template>

<style scoped>
.wf-fd-palette {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  padding: 12px;
  overflow-y: auto;
}

.wf-fd-group {
  margin-bottom: 14px;
}

.wf-fd-group__title {
  font-size: 12.5px;
  font-weight: 600;
  color: #334155;
  margin-bottom: 8px;
}

.wf-fd-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.wf-fd-chip {
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #f8fafc;
  padding: 7px 8px;
  font-size: 12px;
  color: #1e293b;
  cursor: grab;
  text-align: center;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.wf-fd-chip:hover {
  border-color: #3b82f6;
  background: #eff6ff;
  color: #1d4ed8;
}

.wf-fd-tip {
  font-size: 11.5px;
  line-height: 1.5;
  color: #64748b;
  background: #f8fafc;
  border-radius: 6px;
  padding: 8px;
  margin-top: 8px;
}
</style>

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormWidgetType } from '@/utils/workflowForm'

const emit = defineEmits<{
  'add-widget': [widget: FormWidgetType]
}>()

const { t } = useI18n()

const paletteGroups = computed<Array<{
  title: string
  items: Array<{ widget: FormWidgetType; label: string }>
}>>(() => [
  {
    // 排版布局
    title: t('workflow.formDesigner.palette.layoutGroup'),
    items: [
      // 栅格分栏
      { widget: 'GRID', label: t('workflow.formDesigner.widgets.GRID') },
      // 分组区块
      { widget: 'SECTION', label: t('workflow.formDesigner.widgets.SECTION') },
      // 分割线
      { widget: 'DIVIDER', label: t('workflow.formDesigner.widgets.DIVIDER') }
    ]
  },
  {
    // 基础控件
    title: t('workflow.formDesigner.palette.basicGroup'),
    items: [
      // 单行文本
      { widget: 'INPUT', label: t('workflow.formDesigner.widgets.INPUT') },
      // 多行文本
      { widget: 'TEXTAREA', label: t('workflow.formDesigner.widgets.TEXTAREA') },
      // 数字 / 金额
      { widget: 'NUMBER', label: t('workflow.formDesigner.widgets.NUMBER') },
      // 下拉选择
      { widget: 'SELECT', label: t('workflow.formDesigner.widgets.SELECT') },
      // 单选框组
      { widget: 'RADIO', label: t('workflow.formDesigner.widgets.RADIO') },
      // 多选框组
      { widget: 'CHECKBOX', label: t('workflow.formDesigner.widgets.CHECKBOX') },
      // 开关
      { widget: 'SWITCH', label: t('workflow.formDesigner.widgets.SWITCH') },
      // 日期选择
      { widget: 'DATE', label: t('workflow.formDesigner.widgets.DATE') },
      // 日期范围
      { widget: 'DATERANGE', label: t('workflow.formDesigner.widgets.DATERANGE') }
    ]
  },
  {
    // 平台业务控件
    title: t('workflow.formDesigner.palette.bizGroup'),
    items: [
      // 数据字典
      { widget: 'DICT_SELECT', label: t('workflow.formDesigner.widgets.DICT_SELECT') },
      // 人员选择
      { widget: 'USER_SELECT', label: t('workflow.formDesigner.widgets.USER_SELECT') }
    ]
  }
])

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
    <div v-for="group in paletteGroups" :key="group.title" class="wf-fd-group">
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
      <!-- 提示：可直接拖拽控件到画布或栅格列中，或先点击选中目标栅格列/分组再点击左侧控件添加。 -->
      {{ t('workflow.formDesigner.palette.tip') }}
    </div>
  </div>
</template>

<style scoped>
.wf-fd-palette {
  background: var(--cudx-bg-surface);
  border: 1px solid var(--cudx-border-color);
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
  color: var(--cudx-text-regular);
  margin-bottom: 8px;
}

.wf-fd-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.wf-fd-chip {
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  background: var(--cudx-bg-subtle);
  padding: 7px 8px;
  font-size: 12px;
  color: var(--cudx-text-heading);
  cursor: grab;
  text-align: center;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.wf-fd-chip:hover {
  border-color: #3b82f6;
  background: var(--cudx-accent-bg);
  color: #1d4ed8;
}

.wf-fd-tip {
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--cudx-text-muted);
  background: var(--cudx-bg-subtle);
  border-radius: 6px;
  padding: 8px;
  margin-top: 8px;
}
</style>

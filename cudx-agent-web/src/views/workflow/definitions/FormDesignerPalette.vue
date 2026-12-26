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
    title: t('workflow.formDesigner.palette.layoutGroup'),
    items: [
      { widget: 'GRID', label: t('workflow.formDesigner.widgets.GRID') },
      { widget: 'SECTION', label: t('workflow.formDesigner.widgets.SECTION') },
      { widget: 'DIVIDER', label: t('workflow.formDesigner.widgets.DIVIDER') }
    ]
  },
  {
    title: t('workflow.formDesigner.palette.basicGroup'),
    items: [
      { widget: 'INPUT', label: t('workflow.formDesigner.widgets.INPUT') },
      { widget: 'TEXTAREA', label: t('workflow.formDesigner.widgets.TEXTAREA') },
      { widget: 'NUMBER', label: t('workflow.formDesigner.widgets.NUMBER') },
      { widget: 'SELECT', label: t('workflow.formDesigner.widgets.SELECT') },
      { widget: 'RADIO', label: t('workflow.formDesigner.widgets.RADIO') },
      { widget: 'CHECKBOX', label: t('workflow.formDesigner.widgets.CHECKBOX') },
      { widget: 'SWITCH', label: t('workflow.formDesigner.widgets.SWITCH') },
      { widget: 'DATE', label: t('workflow.formDesigner.widgets.DATE') },
      { widget: 'DATERANGE', label: t('workflow.formDesigner.widgets.DATERANGE') }
    ]
  },
  {
    title: t('workflow.formDesigner.palette.bizGroup'),
    items: [
      { widget: 'DICT_SELECT', label: t('workflow.formDesigner.widgets.DICT_SELECT') },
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

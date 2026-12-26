<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { ArrowDown, ArrowUp, CopyDocument, Delete } from '@element-plus/icons-vue'
import { type FormItem, type FormWidgetType } from '@/utils/workflowForm'

defineOptions({
  name: 'FormDesignerCanvasNode'
})

defineProps<{
  items: FormItem[]
  selectedId: string | null
  activeContainerId: string | null
  containerId: string
}>()

const emit = defineEmits<{
  (e: 'select', id: string): void
  (e: 'activate-container', containerId: string): void
  (e: 'move', containerId: string, index: number, delta: -1 | 1): void
  (e: 'duplicate', containerId: string, index: number): void
  (e: 'remove', containerId: string, index: number): void
  (e: 'drop-widget', payload: { widget: FormWidgetType; containerId: string; targetIndex?: number }): void
  (e: 'drop-move', payload: { itemId: string; containerId: string; targetIndex?: number }): void
}>()

const { t } = useI18n()

function getWidgetLabel(widget: FormWidgetType): string {
  return t(`workflow.formDesigner.widgets.${widget}`)
}

function onItemDragStart(event: DragEvent, item: FormItem) {
  event.stopPropagation()
  event.dataTransfer?.setData('application/x-wf-move-id', item.id)
  event.dataTransfer?.setData('text/plain', item.id)
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
  }
}

function onContainerDragOver(event: DragEvent) {
  event.preventDefault()
  event.stopPropagation()
}

function onDropInto(event: DragEvent, targetContainerId: string, targetIndex?: number) {
  event.preventDefault()
  event.stopPropagation()
  const widget = event.dataTransfer?.getData('application/x-wf-widget') as FormWidgetType | undefined
  if (widget) {
    emit('drop-widget', { widget, containerId: targetContainerId, targetIndex })
    return
  }
  const moveId = event.dataTransfer?.getData('application/x-wf-move-id')
  if (moveId) {
    emit('drop-move', { itemId: moveId, containerId: targetContainerId, targetIndex })
  }
}
</script>

<template>
  <div class="designer-node-list">
    <div
      v-for="(item, idx) in items"
      :key="item.id"
      class="designer-item"
      :class="{ 'is-selected': selectedId === item.id, 'is-layout': item.widget === 'GRID' || item.widget === 'SECTION' }"
      draggable="true"
      @dragstart="onItemDragStart($event, item)"
      @dragover="onContainerDragOver"
      @drop="onDropInto($event, containerId, idx)"
      @click.stop="emit('select', item.id)"
    >
      <div class="designer-item__bar">
        <span class="designer-item__badge">{{ getWidgetLabel(item.widget) }}</span>
        <span v-if="'field' in item" class="designer-item__field">{{ item.field }}</span>
        <div class="designer-item__actions" @click.stop>
          <!-- 上移 -->
          <el-button
            link
            size="small"
            :icon="ArrowUp"
            :disabled="idx === 0"
            :title="t('workflow.formDesigner.canvas.moveUp')"
            @click="emit('move', containerId, idx, -1)"
          />
          <!-- 下移 -->
          <el-button
            link
            size="small"
            :icon="ArrowDown"
            :disabled="idx === items.length - 1"
            :title="t('workflow.formDesigner.canvas.moveDown')"
            @click="emit('move', containerId, idx, 1)"
          />
          <!-- 复制 -->
          <el-button
            link
            size="small"
            :icon="CopyDocument"
            :title="t('common.copy')"
            @click="emit('duplicate', containerId, idx)"
          />
          <!-- 删除 -->
          <el-button
            link
            type="danger"
            size="small"
            :icon="Delete"
            :title="t('common.delete')"
            @click="emit('remove', containerId, idx)"
          />
        </div>
      </div>

      <!-- 分割线 -->
      <div v-if="item.widget === 'DIVIDER'" class="designer-item__content">
        <!-- 分割标题 -->
        <el-divider content-position="left" style="margin: 8px 0">{{ item.label || t('workflow.formDesigner.canvas.dividerDefault') }}</el-divider>
      </div>

      <!-- 分组区块 -->
      <div v-else-if="item.widget === 'SECTION'" class="designer-section">
        <div class="designer-section__header">
          <!-- 分组信息 -->
          <strong>{{ item.label || t('workflow.formDesigner.canvas.sectionDefault') }}</strong>
          <span v-if="item.description" class="designer-section__desc">{{ item.description }}</span>
        </div>
        <div
          class="designer-dropzone"
          :class="{ 'is-active': activeContainerId === item.id }"
          @click.stop="emit('activate-container', item.id)"
          @dragover="onContainerDragOver"
          @drop="onDropInto($event, item.id)"
        >
          <FormDesignerCanvasNode
            v-if="item.children.length > 0"
            :items="item.children"
            :selected-id="selectedId"
            :active-container-id="activeContainerId"
            :container-id="item.id"
            @select="emit('select', $event)"
            @activate-container="emit('activate-container', $event)"
            @move="(cid, i, d) => emit('move', cid, i, d)"
            @duplicate="(cid, i) => emit('duplicate', cid, i)"
            @remove="(cid, i) => emit('remove', cid, i)"
            @drop-widget="emit('drop-widget', $event)"
            @drop-move="emit('drop-move', $event)"
          />
          <div v-else class="designer-dropzone__empty">
            <!-- 拖拽或选中此区域后点击左侧控件添加到分组中 -->
            {{ t('workflow.formDesigner.canvas.sectionDropEmpty') }}
          </div>
        </div>
      </div>

      <!-- 24 栅格分栏 -->
      <div v-else-if="item.widget === 'GRID'" class="designer-grid">
        <el-row :gutter="item.gutter ?? 12">
          <el-col v-for="(col, colIdx) in item.cols" :key="col.id" :span="col.span || 12">
            <div
              class="designer-grid-col"
              :class="{ 'is-active': activeContainerId === col.id }"
              @click.stop="emit('activate-container', col.id)"
              @dragover="onContainerDragOver"
              @drop="onDropInto($event, col.id)"
            >
              <!-- 列 {index}（span={span}） -->
              <div class="designer-grid-col__tag">{{ t('workflow.formDesigner.canvas.gridColTag', { index: colIdx + 1, span: col.span }) }}</div>
              <FormDesignerCanvasNode
                v-if="col.children.length > 0"
                :items="col.children"
                :selected-id="selectedId"
                :active-container-id="activeContainerId"
                :container-id="col.id"
                @select="emit('select', $event)"
                @activate-container="emit('activate-container', $event)"
                @move="(cid, i, d) => emit('move', cid, i, d)"
                @duplicate="(cid, i) => emit('duplicate', cid, i)"
                @remove="(cid, i) => emit('remove', cid, i)"
                @drop-widget="emit('drop-widget', $event)"
                @drop-move="emit('drop-move', $event)"
              />
              <!-- 拖入控件 -->
              <div v-else class="designer-dropzone__empty">{{ t('workflow.formDesigner.canvas.gridDropEmpty') }}</div>
            </div>
          </el-col>
        </el-row>
      </div>

      <!-- 字段控件预览 -->
      <div v-else class="designer-field-preview">
        <div class="designer-field-preview__label">
          <span v-if="item.rules?.required" class="req-star">*</span>
          <span>{{ item.label }}</span>
        </div>
        <div class="designer-field-preview__control">
          <!-- 单行文本 -->
          <el-input
            v-if="item.widget === 'INPUT'"
            :placeholder="item.placeholder || t('workflow.formDesigner.widgets.INPUT')"
            disabled
            size="small"
          />
          <!-- 多行文本 -->
          <el-input
            v-else-if="item.widget === 'TEXTAREA'"
            type="textarea"
            :rows="2"
            :placeholder="item.placeholder || t('workflow.formDesigner.widgets.TEXTAREA')"
            disabled
            size="small"
          />
          <!-- 数字 -->
          <el-input-number
            v-else-if="item.widget === 'NUMBER'"
            :placeholder="item.placeholder || t('workflow.formDesigner.canvas.numberPlaceholder')"
            disabled
            size="small"
            style="width: 100%"
          />
          <el-select
            v-else-if="item.widget === 'SELECT' || item.widget === 'DICT_SELECT' || item.widget === 'USER_SELECT'"
            :placeholder="item.placeholder || getWidgetLabel(item.widget)"
            disabled
            size="small"
            style="width: 100%"
          />
          <el-radio-group v-else-if="item.widget === 'RADIO'" disabled size="small">
            <el-radio v-for="opt in (item.options || []).slice(0, 3)" :key="opt.value" :value="opt.value">
              {{ opt.label }}
            </el-radio>
          </el-radio-group>
          <el-checkbox-group v-else-if="item.widget === 'CHECKBOX'" disabled size="small">
            <el-checkbox v-for="opt in (item.options || []).slice(0, 3)" :key="opt.value" :value="opt.value">
              {{ opt.label }}
            </el-checkbox>
          </el-checkbox-group>
          <el-switch v-else-if="item.widget === 'SWITCH'" disabled size="small" />
          <!-- 选择日期 -->
          <el-date-picker
            v-else-if="item.widget === 'DATE'"
            :placeholder="item.placeholder || t('workflow.formDesigner.canvas.datePlaceholder')"
            disabled
            size="small"
            style="width: 100%"
          />
          <!-- 开始日期 / 结束日期 -->
          <el-date-picker
            v-else-if="item.widget === 'DATERANGE'"
            type="daterange"
            :start-placeholder="t('workflow.formDesigner.canvas.startDatePlaceholder')"
            :end-placeholder="t('workflow.formDesigner.canvas.endDatePlaceholder')"
            disabled
            size="small"
            style="width: 100%"
          />
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.designer-node-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.designer-item {
  border: 1px dashed var(--cudx-border-strong);
  border-radius: 8px;
  background: var(--cudx-bg-surface);
  padding: 8px 10px;
  cursor: grab;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.designer-item:hover {
  border-color: var(--cudx-accent-border);
}

.designer-item.is-selected {
  border: 1.5px solid #2563eb;
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.12);
}

.designer-item.is-layout {
  background: var(--cudx-bg-subtle);
}

.designer-item__bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.designer-item__badge {
  font-size: 11px;
  font-weight: 600;
  color: #2563eb;
  background: var(--cudx-accent-bg);
  padding: 1px 6px;
  border-radius: 4px;
}

.designer-item__field {
  font-size: 11px;
  color: var(--cudx-text-muted);
  font-family: ui-monospace, SFMono-Regular, monospace;
}

.designer-item__actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 2px;
}

.designer-section__header {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 13px;
  color: var(--cudx-text-heading);
}

.designer-section__desc {
  font-size: 11.5px;
  color: var(--cudx-text-muted);
}

.designer-dropzone,
.designer-grid-col {
  min-height: 62px;
  border: 1px dashed var(--cudx-border-strong);
  border-radius: 6px;
  background: var(--cudx-bg-surface);
  padding: 8px;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.designer-dropzone.is-active,
.designer-grid-col.is-active {
  border-color: #2563eb;
  background: var(--cudx-accent-bg);
}

.designer-grid-col__tag {
  font-size: 11px;
  color: var(--cudx-text-placeholder);
  margin-bottom: 6px;
}

.designer-dropzone__empty {
  font-size: 12px;
  color: var(--cudx-text-placeholder);
  text-align: center;
  padding: 14px 6px;
}

.designer-field-preview {
  display: flex;
  align-items: center;
  gap: 10px;
}

.designer-field-preview__label {
  width: 96px;
  flex-shrink: 0;
  font-size: 12.5px;
  color: var(--cudx-text-regular);
  text-align: right;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.req-star {
  color: #ef4444;
  margin-right: 2px;
}

.designer-field-preview__control {
  flex: 1;
  min-width: 0;
  pointer-events: none;
}
</style>

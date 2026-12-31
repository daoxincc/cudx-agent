<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessageBox } from 'element-plus'
import { Delete, View } from '@element-plus/icons-vue'
import { isUserCancelError, logWarn } from '@/utils/errorLog'
import {
  createDefaultFormItem,
  findConditionReferencesForFields,
  flattenFormFields,
  generateUniqueFieldKey,
  nextFormUid,
  type ConditionFieldReference,
  type FormItem,
  type FormSchemaV2,
  type FormWidgetType
} from '@/utils/workflowForm'
import FormDesignerCanvasNode from './FormDesignerCanvasNode.vue'
import FormDesignerPalette from './FormDesignerPalette.vue'
import FormDesignerInspector from './FormDesignerInspector.vue'
import FormPreviewDialog from './FormPreviewDialog.vue'

defineOptions({
  name: 'WorkflowFormDesigner'
})

const props = defineProps<{
  schema: FormSchemaV2
  conditionReferences?: ConditionFieldReference[]
}>()

const { t } = useI18n()

const selectedId = shallowRef<string | null>(null)
const activeContainerId = shallowRef<string | null>('root')
const propTab = shallowRef<'item' | 'form'>('item')
const previewDialogRef = ref<InstanceType<typeof FormPreviewDialog> | null>(null)

function findListByContainerId(items: FormItem[], containerId: string): FormItem[] | null {
  if (containerId === 'root') return items
  for (const item of items) {
    if (item.widget === 'SECTION') {
      if (item.id === containerId) return item.children
      const nested = findListByContainerId(item.children, containerId)
      if (nested) return nested
    } else if (item.widget === 'GRID') {
      for (const col of item.cols) {
        if (col.id === containerId) return col.children
        const nested = findListByContainerId(col.children, containerId)
        if (nested) return nested
      }
    }
  }
  return null
}

function findItemById(items: FormItem[], id: string): FormItem | null {
  for (const item of items) {
    if (item.id === id) return item
    if (item.widget === 'SECTION') {
      const found = findItemById(item.children, id)
      if (found) return found
    } else if (item.widget === 'GRID') {
      for (const col of item.cols) {
        const found = findItemById(col.children, id)
        if (found) return found
      }
    }
  }
  return null
}

function detachItemById(items: FormItem[], id: string): FormItem | null {
  const idx = items.findIndex((i) => i.id === id)
  if (idx >= 0) {
    return items.splice(idx, 1)[0]
  }
  for (const item of items) {
    if (item.widget === 'SECTION') {
      const found = detachItemById(item.children, id)
      if (found) return found
    } else if (item.widget === 'GRID') {
      for (const col of item.cols) {
        const found = detachItemById(col.children, id)
        if (found) return found
      }
    }
  }
  return null
}

function containsId(item: FormItem, targetId: string): boolean {
  if (item.id === targetId) return true
  if (item.widget === 'SECTION') {
    return item.children.some((c) => containsId(c, targetId))
  }
  if (item.widget === 'GRID') {
    return item.cols.some(
      (col) => col.id === targetId || col.children.some((c) => containsId(c, targetId))
    )
  }
  return false
}

const selectedItem = computed<FormItem | null>(() => {
  if (!selectedId.value) return null
  return findItemById(props.schema.items, selectedId.value)
})

function addWidget(widget: FormWidgetType, targetContainerId?: string, targetIndex?: number) {
  const cid = targetContainerId || activeContainerId.value || 'root'
  const list = findListByContainerId(props.schema.items, cid) || props.schema.items
  const item = createDefaultFormItem(widget)
  if (targetIndex !== undefined && targetIndex >= 0 && targetIndex <= list.length) {
    list.splice(targetIndex, 0, item)
  } else {
    list.push(item)
  }
  selectedId.value = item.id
  propTab.value = 'item'
}

function onRootDrop(event: DragEvent) {
  event.preventDefault()
  const widget = event.dataTransfer?.getData('application/x-wf-widget') as FormWidgetType | undefined
  if (widget) {
    addWidget(widget, 'root')
    return
  }
  const moveId = event.dataTransfer?.getData('application/x-wf-move-id')
  if (moveId) {
    handleDropMove({ itemId: moveId, containerId: 'root' })
  }
}

function handleDropWidget(payload: {
  widget: FormWidgetType
  containerId: string
  targetIndex?: number
}) {
  addWidget(payload.widget, payload.containerId, payload.targetIndex)
}

function handleDropMove(payload: { itemId: string; containerId: string; targetIndex?: number }) {
  const moving = findItemById(props.schema.items, payload.itemId)
  if (!moving || containsId(moving, payload.containerId)) return
  const detached = detachItemById(props.schema.items, payload.itemId)
  if (!detached) return
  const targetList = findListByContainerId(props.schema.items, payload.containerId) || props.schema.items
  if (
    payload.targetIndex !== undefined &&
    payload.targetIndex >= 0 &&
    payload.targetIndex <= targetList.length
  ) {
    targetList.splice(payload.targetIndex, 0, detached)
  } else {
    targetList.push(detached)
  }
  selectedId.value = detached.id
}

function handleMove(containerId: string, index: number, delta: -1 | 1) {
  const list = findListByContainerId(props.schema.items, containerId)
  if (!list) return
  const targetIdx = index + delta
  if (targetIdx < 0 || targetIdx >= list.length) return
  const [moved] = list.splice(index, 1)
  list.splice(targetIdx, 0, moved)
}

function cloneWithFreshIds(item: FormItem): FormItem {
  const copy = JSON.parse(JSON.stringify(item)) as FormItem
  const usedFields = new Set(
    flattenFormFields(props.schema)
      .map((f) => f.field)
      .filter((k): k is string => Boolean(k))
  )
  const refresh = (node: FormItem) => {
    node.id = nextFormUid(node.widget.toLowerCase())
    if (node.widget === 'GRID') {
      for (const col of node.cols) {
        col.id = nextFormUid('col')
        for (const child of col.children) refresh(child)
      }
    } else if (node.widget === 'SECTION') {
      for (const child of node.children) refresh(child)
    } else if (node.widget !== 'DIVIDER') {
      node.field = generateUniqueFieldKey(node.field, usedFields)
    }
  }
  refresh(copy)
  return copy
}

function handleDuplicate(containerId: string, index: number) {
  const list = findListByContainerId(props.schema.items, containerId)
  if (!list || !list[index]) return
  const copy = cloneWithFreshIds(list[index])
  list.splice(index + 1, 0, copy)
  selectedId.value = copy.id
}

function collectFieldKeysInItems(items: FormItem[]): string[] {
  const keys: string[] = []
  for (const item of items) {
    if (item.widget === 'GRID') {
      for (const col of item.cols) {
        keys.push(...collectFieldKeysInItems(col.children))
      }
    } else if (item.widget === 'SECTION') {
      keys.push(...collectFieldKeysInItems(item.children))
    } else if (item.widget !== 'DIVIDER' && item.field) {
      keys.push(item.field)
    }
  }
  return keys
}

async function confirmRemoveIfReferenced(itemsToRemove: FormItem[]): Promise<boolean> {
  if (!props.conditionReferences?.length) return true
  const fieldKeys = collectFieldKeysInItems(itemsToRemove)
  const affected = findConditionReferencesForFields(props.conditionReferences, fieldKeys)
  if (affected.length === 0) return true
  const summary = affected
    .map((ref) => `• ${ref.nodeName} / ${ref.branchLabel}（${ref.expression}）`)
    .join('\n')
  try {
    await ElMessageBox.confirm(
      // 以下条件分支正在引用待删除字段，删除后需同步更新条件表达式，是否继续？
      t('workflow.formDesigner.removeReferencedConfirmMessage', { refs: summary }),
      // 确认删除被条件引用的字段
      t('workflow.formDesigner.removeReferencedConfirmTitle'),
      { type: 'warning' }
    )
    return true
  } catch (err: unknown) {
    if (!isUserCancelError(err)) {
      logWarn('WorkflowFormDesigner', '确认删除被条件引用字段时发生异常', err)
    }
    return false
  }
}

async function handleRemove(containerId: string, index: number) {
  const list = findListByContainerId(props.schema.items, containerId)
  if (!list || !list[index]) return
  const target = list[index]
  const confirmed = await confirmRemoveIfReferenced([target])
  if (!confirmed) return
  const currentIdx = list.indexOf(target)
  if (currentIdx < 0) return
  const removed = list.splice(currentIdx, 1)[0]
  if (selectedId.value === removed.id) {
    selectedId.value = null
  }
}

async function clearCanvas() {
  if (props.schema.items.length === 0) return
  const confirmed = await confirmRemoveIfReferenced(props.schema.items)
  if (!confirmed) return
  props.schema.items.splice(0, props.schema.items.length)
  selectedId.value = null
  activeContainerId.value = 'root'
}
</script>

<template>
  <div class="wf-form-designer">
    <FormDesignerPalette @add-widget="(w) => addWidget(w)" />

    <div
      class="wf-fd-canvas-wrap"
      @click="activeContainerId = 'root'"
      @dragover.prevent
      @drop="onRootDrop"
    >
      <div class="wf-fd-canvas-toolbar" @click.stop>
        <span class="wf-fd-canvas-toolbar__hint">
          <!-- 当前投放目标：{target} / 表单根画布 / 已选容器内部 -->
          {{
            t('workflow.formDesigner.dropTargetHint', {
              target: activeContainerId === 'root' ? t('workflow.formDesigner.targetRoot') : t('workflow.formDesigner.targetContainer')
            })
          }}
        </span>
        <div class="wf-fd-canvas-toolbar__actions">
          <!-- + 插入双栏 -->
          <el-button @click="addWidget('GRID', 'root')">{{ t('workflow.formDesigner.insertTwoCols') }}</el-button>
          <el-button :icon="View" @click="previewDialogRef?.open()">
            <!-- 实时预览与校验测试 -->
            {{ t('workflow.formDesigner.previewAndValidate') }}
          </el-button>
          <!-- 清空 -->
          <el-button type="danger" plain :icon="Delete" @click="clearCanvas">{{ t('workflow.formDesigner.clear') }}</el-button>
        </div>
      </div>

      <div class="wf-fd-canvas">
        <FormDesignerCanvasNode
          v-if="schema.items.length > 0"
          :items="schema.items"
          :selected-id="selectedId"
          :active-container-id="activeContainerId"
          container-id="root"
          @select="
            (id) => {
              selectedId = id
              propTab = 'item'
            }
          "
          @activate-container="(cid) => (activeContainerId = cid)"
          @move="handleMove"
          @duplicate="handleDuplicate"
          @remove="handleRemove"
          @drop-widget="handleDropWidget"
          @drop-move="handleDropMove"
        />
        <!-- 从左侧点击或拖拽布局/字段控件到此处开始排版设计 -->
        <el-empty
          v-else
          :description="t('workflow.formDesigner.canvasEmpty')"
          :image-size="64"
        />
      </div>
    </div>

    <FormDesignerInspector
      v-model:active-tab="propTab"
      :schema="schema"
      :selected-item="selectedItem"
      :condition-references="conditionReferences"
    />

    <FormPreviewDialog ref="previewDialogRef" :schema="schema" />
  </div>
</template>

<style scoped>
.wf-form-designer {
  display: grid;
  grid-template-columns: 230px 1fr 330px;
  gap: 12px;
  height: 100%;
  min-height: 0;
}

.wf-fd-canvas-wrap {
  display: flex;
  flex-direction: column;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 10px;
  overflow: hidden;
  min-height: 0;
}

.wf-fd-canvas-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  background: var(--cudx-bg-surface);
  border-bottom: 1px solid var(--cudx-border-color);
  flex-shrink: 0;
}

.wf-fd-canvas-toolbar__hint {
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.wf-fd-canvas-toolbar__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.wf-fd-canvas {
  flex: 1;
  overflow-y: auto;
  padding: 14px;
}
</style>

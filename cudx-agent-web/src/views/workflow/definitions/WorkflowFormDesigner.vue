<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Delete, Plus, View } from '@element-plus/icons-vue'
import {
  buildInitialFormData,
  createDefaultFormItem,
  isFieldWidget,
  nextFormUid,
  PATTERN_PRESETS,
  type FormFieldItem,
  type FormGridItem,
  type FormItem,
  type FormSchemaV2,
  type FormSectionItem,
  type FormWidgetType
} from '../../../utils/workflowForm'
import CudxDialog from '../../../components/CudxDialog.vue'
import WorkflowFormRenderer from '../../../components/workflow/WorkflowFormRenderer.vue'
import FormDesignerCanvasNode from './FormDesignerCanvasNode.vue'

defineOptions({
  name: 'WorkflowFormDesigner'
})

const props = defineProps<{
  schema: FormSchemaV2
}>()

const selectedId = ref<string | null>(null)
const activeContainerId = ref<string | null>('root')
const propTab = ref<'item' | 'form'>('item')
const previewVisible = ref(false)
const previewData = reactive<Record<string, any>>({})
const previewRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)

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

const GRID_PRESETS: Array<{ label: string; spans: number[] }> = [
  { label: '单列 (24)', spans: [24] },
  { label: '两列均分 (12+12)', spans: [12, 12] },
  { label: '三列均分 (8+8+8)', spans: [8, 8, 8] },
  { label: '左宽右窄 (16+8)', spans: [16, 8] },
  { label: '左窄右宽 (8+16)', spans: [8, 16] }
]

function findListByContainerId(items: FormItem[], containerId: string): FormItem[] | null {
  if (containerId === 'root') {
    return items
  }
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
    return item.cols.some((col) => col.id === targetId || col.children.some((c) => containsId(c, targetId)))
  }
  return false
}

const selectedItem = computed<FormItem | null>(() => {
  if (!selectedId.value) return null
  return findItemById(props.schema.items, selectedId.value)
})

const selectedField = computed<FormFieldItem | null>(() =>
  selectedItem.value && isFieldWidget(selectedItem.value) ? selectedItem.value : null
)

const selectedGrid = computed<FormGridItem | null>(() =>
  selectedItem.value && selectedItem.value.widget === 'GRID' ? selectedItem.value : null
)

const selectedSection = computed<FormSectionItem | null>(() =>
  selectedItem.value && selectedItem.value.widget === 'SECTION' ? selectedItem.value : null
)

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

function onPaletteDragStart(event: DragEvent, widget: FormWidgetType) {
  event.dataTransfer?.setData('application/x-wf-widget', widget)
  event.dataTransfer?.setData('text/plain', widget)
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'copy'
  }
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

function handleDropWidget(payload: { widget: FormWidgetType; containerId: string; targetIndex?: number }) {
  addWidget(payload.widget, payload.containerId, payload.targetIndex)
}

function handleDropMove(payload: { itemId: string; containerId: string; targetIndex?: number }) {
  const moving = findItemById(props.schema.items, payload.itemId)
  if (!moving) return
  if (containsId(moving, payload.containerId)) {
    return
  }
  const detached = detachItemById(props.schema.items, payload.itemId)
  if (!detached) return
  const targetList = findListByContainerId(props.schema.items, payload.containerId) || props.schema.items
  if (payload.targetIndex !== undefined && payload.targetIndex >= 0 && payload.targetIndex <= targetList.length) {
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
      node.field = `${node.field}_copy`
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

function handleRemove(containerId: string, index: number) {
  const list = findListByContainerId(props.schema.items, containerId)
  if (!list || !list[index]) return
  const removed = list.splice(index, 1)[0]
  if (selectedId.value === removed.id) {
    selectedId.value = null
  }
}

function applyGridPreset(spans: number[]) {
  if (!selectedGrid.value) return
  const existingCols = selectedGrid.value.cols
  selectedGrid.value.cols = spans.map((span, idx) => ({
    id: existingCols[idx]?.id || nextFormUid('col'),
    span,
    children: existingCols[idx]?.children || []
  }))
}

function addGridCol() {
  if (!selectedGrid.value) return
  selectedGrid.value.cols.push({ id: nextFormUid('col'), span: 8, children: [] })
}

function removeGridCol(index: number) {
  if (!selectedGrid.value || selectedGrid.value.cols.length <= 1) return
  selectedGrid.value.cols.splice(index, 1)
}

function addOption() {
  if (!selectedField.value) return
  if (!selectedField.value.options) selectedField.value.options = []
  const nextIdx = selectedField.value.options.length + 1
  selectedField.value.options.push({ label: `选项${nextIdx}`, value: `opt${nextIdx}` })
}

function removeOption(index: number) {
  if (!selectedField.value?.options) return
  selectedField.value.options.splice(index, 1)
}

function applyPatternPreset(presetKey: string) {
  if (!selectedField.value) return
  if (!selectedField.value.rules) selectedField.value.rules = {}
  selectedField.value.rules.patternPreset = presetKey
  const preset = PATTERN_PRESETS.find((p) => p.key === presetKey)
  if (preset && preset.key) {
    selectedField.value.rules.pattern = preset.pattern
    selectedField.value.rules.patternMessage = preset.message
  } else {
    selectedField.value.rules.pattern = ''
    selectedField.value.rules.patternMessage = ''
  }
}

function openPreview() {
  for (const key of Object.keys(previewData)) {
    delete previewData[key]
  }
  Object.assign(previewData, buildInitialFormData(props.schema))
  previewVisible.value = true
}

async function testPreviewValidate() {
  const ok = await previewRendererRef.value?.validate()
  if (ok) {
    ElMessage.success('表单校验通过！')
  }
}

function clearCanvas() {
  props.schema.items.splice(0, props.schema.items.length)
  selectedId.value = null
  activeContainerId.value = 'root'
}
</script>

<template>
  <div class="wf-form-designer">
    <!-- 左栏：控件库 -->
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
            @dragstart="onPaletteDragStart($event, item.widget)"
            @click="addWidget(item.widget)"
          >
            {{ item.label }}
          </button>
        </div>
      </div>
      <div class="wf-fd-tip">
        提示：可直接拖拽控件到画布或栅格列中，或先点击选中目标栅格列/分组再点击左侧控件添加。
      </div>
    </div>

    <!-- 中栏：可视化排版画布 -->
    <div
      class="wf-fd-canvas-wrap"
      @click="activeContainerId = 'root'"
      @dragover.prevent
      @drop="onRootDrop"
    >
      <div class="wf-fd-canvas-toolbar" @click.stop>
        <span class="wf-fd-canvas-toolbar__hint">
          当前投放目标：{{ activeContainerId === 'root' ? '表单根画布' : '已选容器内部' }}
        </span>
        <div class="wf-fd-canvas-toolbar__actions">
          <el-button size="small" @click="addWidget('GRID', 'root')">+ 插入双栏</el-button>
          <el-button size="small" :icon="View" @click="openPreview">实时预览与校验测试</el-button>
          <el-button size="small" type="danger" plain :icon="Delete" @click="clearCanvas">清空</el-button>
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
        <el-empty
          v-else
          description="从左侧点击或拖拽布局/字段控件到此处开始排版设计"
          :image-size="64"
        />
      </div>
    </div>

    <!-- 右栏：属性配置 -->
    <div class="wf-fd-inspector">
      <el-tabs v-model="propTab" stretch>
        <el-tab-pane label="控件属性" name="item">
          <div v-if="!selectedItem" class="wf-fd-empty-tip">
            点击画布中的控件或布局容器以配置属性与校验规则
          </div>

          <!-- 栅格属性 -->
          <el-form v-else-if="selectedGrid" label-position="top" size="small">
            <el-form-item label="快捷分栏预设（24 栅格）">
              <div class="preset-btns">
                <el-button
                  v-for="preset in GRID_PRESETS"
                  :key="preset.label"
                  size="small"
                  @click="applyGridPreset(preset.spans)"
                >
                  {{ preset.label }}
                </el-button>
              </div>
            </el-form-item>
            <el-form-item label="列间距 (px)">
              <el-input-number v-model="selectedGrid.gutter" :min="0" :max="48" :step="4" style="width: 100%" />
            </el-form-item>
            <el-form-item label="各列宽度 (span 1~24)">
              <div class="col-editor-list">
                <div v-for="(col, idx) in selectedGrid.cols" :key="col.id" class="col-editor-row">
                  <span>列 {{ idx + 1 }}</span>
                  <el-input-number v-model="col.span" :min="1" :max="24" size="small" />
                  <el-button
                    link
                    type="danger"
                    :icon="Delete"
                    :disabled="selectedGrid.cols.length <= 1"
                    @click="removeGridCol(idx)"
                  />
                </div>
                <el-button size="small" plain :icon="Plus" @click="addGridCol">新增一列</el-button>
              </div>
            </el-form-item>
          </el-form>

          <!-- 分组区块属性 -->
          <el-form v-else-if="selectedSection" label-position="top" size="small">
            <el-form-item label="分组标题">
              <el-input v-model="selectedSection.label" />
            </el-form-item>
            <el-form-item label="分组说明">
              <el-input v-model="selectedSection.description" placeholder="选填，显示在分组标题右侧" />
            </el-form-item>
          </el-form>

          <!-- 分割线属性 -->
          <el-form v-else-if="selectedItem.widget === 'DIVIDER'" label-position="top" size="small">
            <el-form-item label="分割线文字">
              <el-input v-model="selectedItem.label" />
            </el-form-item>
          </el-form>

          <!-- 字段控件属性 + 校验规则 -->
          <el-form v-else-if="selectedField" label-position="top" size="small">
            <el-form-item label="字段标识（field，用于条件/AI 表达式）">
              <el-input v-model="selectedField.field" placeholder="如 amount、itemName" />
            </el-form-item>
            <el-form-item label="显示标题">
              <el-input v-model="selectedField.label" />
            </el-form-item>
            <el-form-item
              v-if="selectedField.widget !== 'SWITCH' && selectedField.widget !== 'RADIO' && selectedField.widget !== 'CHECKBOX'"
              label="占位提示语"
            >
              <el-input v-model="selectedField.placeholder" />
            </el-form-item>

            <template v-if="selectedField.widget === 'DICT_SELECT'">
              <el-form-item label="字典类型编码">
                <el-input v-model="selectedField.dictCode" placeholder="如 sys_common_status" />
              </el-form-item>
              <el-form-item label="允许复选">
                <el-switch v-model="selectedField.multiple" />
              </el-form-item>
            </template>

            <template v-if="selectedField.widget === 'USER_SELECT' || selectedField.widget === 'SELECT'">
              <el-form-item label="允许复选">
                <el-switch v-model="selectedField.multiple" />
              </el-form-item>
            </template>

            <template
              v-if="
                selectedField.widget === 'SELECT' ||
                selectedField.widget === 'RADIO' ||
                selectedField.widget === 'CHECKBOX'
              "
            >
              <el-form-item label="选项列表">
                <div class="option-list">
                  <div v-for="(opt, idx) in selectedField.options || []" :key="idx" class="option-row">
                    <el-input v-model="opt.label" placeholder="显示文本" />
                    <el-input v-model="opt.value" placeholder="选项值" />
                    <el-button link type="danger" :icon="Delete" @click="removeOption(idx)" />
                  </div>
                  <el-button size="small" plain :icon="Plus" @click="addOption">添加选项</el-button>
                </div>
              </el-form-item>
            </template>

            <template v-if="selectedField.widget === 'NUMBER'">
              <el-form-item label="小数精度">
                <el-input-number
                  :model-value="selectedField.props?.precision ?? 2"
                  :min="0"
                  :max="6"
                  style="width: 100%"
                  @update:model-value="(v) => ((selectedField.props ||= {}).precision = v)"
                />
              </el-form-item>
            </template>

            <template v-if="selectedField.widget === 'TEXTAREA'">
              <el-form-item label="默认行数">
                <el-input-number
                  :model-value="selectedField.props?.rows ?? 3"
                  :min="2"
                  :max="10"
                  style="width: 100%"
                  @update:model-value="(v) => ((selectedField.props ||= {}).rows = v)"
                />
              </el-form-item>
            </template>

            <el-divider content-position="left">表单校验规则</el-divider>

            <el-form-item label="默认必填">
              <el-switch
                :model-value="Boolean(selectedField.rules?.required)"
                @update:model-value="(v) => ((selectedField.rules ||= {}).required = Boolean(v))"
              />
            </el-form-item>
            <el-form-item v-if="selectedField.rules?.required" label="必填提示语">
              <el-input
                v-model="selectedField.rules.requiredMessage"
                placeholder="留空默认提示：请填写「字段名」"
              />
            </el-form-item>

            <template v-if="selectedField.widget === 'INPUT' || selectedField.widget === 'TEXTAREA'">
              <el-row :gutter="8">
                <el-col :span="12">
                  <el-form-item label="最小长度">
                    <el-input-number
                      :model-value="selectedField.rules?.minLength"
                      :min="0"
                      style="width: 100%"
                      @update:model-value="(v) => ((selectedField.rules ||= {}).minLength = v ?? undefined)"
                    />
                  </el-form-item>
                </el-col>
                <el-col :span="12">
                  <el-form-item label="最大长度">
                    <el-input-number
                      :model-value="selectedField.rules?.maxLength"
                      :min="1"
                      style="width: 100%"
                      @update:model-value="(v) => ((selectedField.rules ||= {}).maxLength = v ?? undefined)"
                    />
                  </el-form-item>
                </el-col>
              </el-row>
              <el-form-item label="常用格式校验">
                <el-select
                  :model-value="selectedField.rules?.patternPreset || ''"
                  style="width: 100%"
                  @update:model-value="applyPatternPreset"
                >
                  <el-option
                    v-for="p in PATTERN_PRESETS"
                    :key="p.key"
                    :label="p.label"
                    :value="p.key"
                  />
                </el-select>
              </el-form-item>
              <el-form-item label="正则表达式">
                <el-input
                  :model-value="selectedField.rules?.pattern || ''"
                  placeholder="可选，如 ^[A-Z0-9-]+$"
                  @update:model-value="(v) => ((selectedField.rules ||= {}).pattern = v)"
                />
              </el-form-item>
              <el-form-item v-if="selectedField.rules?.pattern" label="格式错误提示">
                <el-input
                  v-model="selectedField.rules.patternMessage"
                  placeholder="格式校验失败时的提示文本"
                />
              </el-form-item>
            </template>

            <template v-if="selectedField.widget === 'NUMBER'">
              <el-row :gutter="8">
                <el-col :span="12">
                  <el-form-item label="最小值">
                    <el-input-number
                      :model-value="selectedField.rules?.min"
                      style="width: 100%"
                      @update:model-value="(v) => ((selectedField.rules ||= {}).min = v ?? undefined)"
                    />
                  </el-form-item>
                </el-col>
                <el-col :span="12">
                  <el-form-item label="最大值">
                    <el-input-number
                      :model-value="selectedField.rules?.max"
                      style="width: 100%"
                      @update:model-value="(v) => ((selectedField.rules ||= {}).max = v ?? undefined)"
                    />
                  </el-form-item>
                </el-col>
              </el-row>
            </template>
          </el-form>
        </el-tab-pane>

        <el-tab-pane label="表单全局" name="form">
          <el-form label-position="top" size="small">
            <el-form-item label="标签宽度 (px)">
              <el-input-number v-model="schema.formConfig.labelWidth" :min="60" :max="240" :step="10" style="width: 100%" />
            </el-form-item>
            <el-form-item label="标签对齐方式">
              <el-radio-group v-model="schema.formConfig.labelPosition">
                <el-radio-button value="right">右对齐</el-radio-button>
                <el-radio-button value="left">左对齐</el-radio-button>
                <el-radio-button value="top">顶部</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item label="默认栅格间距 (px)">
              <el-input-number v-model="schema.formConfig.gutter" :min="0" :max="40" :step="4" style="width: 100%" />
            </el-form-item>
          </el-form>
        </el-tab-pane>
      </el-tabs>
    </div>

    <!-- 实时预览与校验测试弹窗 -->
    <CudxDialog v-model="previewVisible" title="自定义表单预览（发起态校验测试）" width="760px">
      <WorkflowFormRenderer ref="previewRendererRef" :schema="schema" :model-value="previewData" />
      <template #footer>
        <el-button @click="previewVisible = false">关闭</el-button>
        <el-button type="primary" @click="testPreviewValidate">测试表单校验</el-button>
      </template>
    </CudxDialog>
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

.wf-fd-palette,
.wf-fd-inspector {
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

.wf-fd-canvas-wrap {
  display: flex;
  flex-direction: column;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  overflow: hidden;
  min-height: 0;
}

.wf-fd-canvas-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  background: #ffffff;
  border-bottom: 1px solid #e2e8f0;
  flex-shrink: 0;
}

.wf-fd-canvas-toolbar__hint {
  font-size: 12px;
  color: #64748b;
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

.wf-fd-empty-tip {
  color: #94a3b8;
  font-size: 12.5px;
  padding: 20px 8px;
  text-align: center;
}

.preset-btns {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.col-editor-list,
.option-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
}

.col-editor-row,
.option-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
</style>

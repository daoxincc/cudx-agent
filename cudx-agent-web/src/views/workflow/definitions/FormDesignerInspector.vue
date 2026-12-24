<script setup lang="ts">
import { computed } from 'vue'
import { Delete, Plus } from '@element-plus/icons-vue'
import {
  isFieldWidget,
  nextFormUid,
  PATTERN_PRESETS,
  type FormFieldItem,
  type FormGridItem,
  type FormItem,
  type FormSchemaV2,
  type FormSectionItem
} from '@/utils/workflowForm'

const props = defineProps<{
  schema: FormSchemaV2
  selectedItem: FormItem | null
}>()

const activeTab = defineModel<'item' | 'form'>('activeTab', { required: true })

const GRID_PRESETS: Array<{ label: string; spans: number[] }> = [
  { label: '单列 (24)', spans: [24] },
  { label: '两列均分 (12+12)', spans: [12, 12] },
  { label: '三列均分 (8+8+8)', spans: [8, 8, 8] },
  { label: '左宽右窄 (16+8)', spans: [16, 8] },
  { label: '左窄右宽 (8+16)', spans: [8, 16] }
]

const selectedField = computed<FormFieldItem | null>(() =>
  props.selectedItem && isFieldWidget(props.selectedItem) ? props.selectedItem : null
)

const selectedGrid = computed<FormGridItem | null>(() =>
  props.selectedItem && props.selectedItem.widget === 'GRID' ? props.selectedItem : null
)

const selectedSection = computed<FormSectionItem | null>(() =>
  props.selectedItem && props.selectedItem.widget === 'SECTION' ? props.selectedItem : null
)

function updateFieldProp(key: string, value: unknown) {
  if (!selectedField.value) return
  const propsObj = (selectedField.value.props ||= {}) as Record<string, unknown>
  propsObj[key] = value
}

function updateFieldRule(key: string, value: unknown) {
  if (!selectedField.value) return
  const rulesObj = (selectedField.value.rules ||= {}) as Record<string, unknown>
  rulesObj[key] = value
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
</script>

<template>
  <div class="wf-fd-inspector">
    <el-tabs v-model="activeTab" stretch>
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
            v-if="
              selectedField.widget !== 'SWITCH' &&
              selectedField.widget !== 'RADIO' &&
              selectedField.widget !== 'CHECKBOX'
            "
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
                @update:model-value="(v: number | undefined) => updateFieldProp('precision', v)"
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
                @update:model-value="(v: number | undefined) => updateFieldProp('rows', v)"
              />
            </el-form-item>
          </template>

          <el-divider content-position="left">表单校验规则</el-divider>

          <el-form-item label="默认必填">
            <el-switch
              :model-value="Boolean(selectedField.rules?.required)"
              @update:model-value="(v: string | number | boolean) => updateFieldRule('required', Boolean(v))"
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
                    @update:model-value="(v: number | undefined) => updateFieldRule('minLength', v ?? undefined)"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="最大长度">
                  <el-input-number
                    :model-value="selectedField.rules?.maxLength"
                    :min="1"
                    style="width: 100%"
                    @update:model-value="(v: number | undefined) => updateFieldRule('maxLength', v ?? undefined)"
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
                <el-option v-for="p in PATTERN_PRESETS" :key="p.key" :label="p.label" :value="p.key" />
              </el-select>
            </el-form-item>
            <el-form-item label="正则表达式">
              <el-input
                :model-value="selectedField.rules?.pattern || ''"
                placeholder="可选，如 ^[A-Z0-9-]+$"
                @update:model-value="(v: string) => updateFieldRule('pattern', v)"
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
                    @update:model-value="(v: number | undefined) => updateFieldRule('min', v ?? undefined)"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="最大值">
                  <el-input-number
                    :model-value="selectedField.rules?.max"
                    style="width: 100%"
                    @update:model-value="(v: number | undefined) => updateFieldRule('max', v ?? undefined)"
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
            <el-input-number
              v-model="schema.formConfig.labelWidth"
              :min="60"
              :max="240"
              :step="10"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="标签对齐方式">
            <el-radio-group v-model="schema.formConfig.labelPosition">
              <el-radio-button value="right">右对齐</el-radio-button>
              <el-radio-button value="left">左对齐</el-radio-button>
              <el-radio-button value="top">顶部</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="默认栅格间距 (px)">
            <el-input-number
              v-model="schema.formConfig.gutter"
              :min="0"
              :max="40"
              :step="4"
              style="width: 100%"
            />
          </el-form-item>
        </el-form>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.wf-fd-inspector {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  padding: 12px;
  overflow-y: auto;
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

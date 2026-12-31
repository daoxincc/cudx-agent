<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { Delete, Plus } from '@element-plus/icons-vue'
import {
  findConditionReferencesForFields,
  flattenFormFields,
  generateUniqueOptionValue,
  isFieldWidget,
  nextFormUid,
  PATTERN_PRESETS,
  removeGridColumn,
  resizeGridColumns,
  validateFormFieldKey,
  validateStaticOptionValues,
  type ConditionFieldReference,
  type FormFieldItem,
  type FormGridItem,
  type FormItem,
  type FormSchemaV2,
  type FormSectionItem
} from '@/utils/workflowForm'

const props = defineProps<{
  schema: FormSchemaV2
  selectedItem: FormItem | null
  conditionReferences?: ConditionFieldReference[]
}>()

const activeTab = defineModel<'item' | 'form'>('activeTab', { required: true })

const { t } = useI18n()

const gridPresets = computed<Array<{ label: string; spans: number[] }>>(() => [
  // 单列 (24)
  { label: t('workflow.formDesigner.inspector.gridPresets.single'), spans: [24] },
  // 两列均分 (12+12)
  { label: t('workflow.formDesigner.inspector.gridPresets.twoEqual'), spans: [12, 12] },
  // 三列均分 (8+8+8)
  { label: t('workflow.formDesigner.inspector.gridPresets.threeEqual'), spans: [8, 8, 8] },
  // 左宽右窄 (16+8)
  { label: t('workflow.formDesigner.inspector.gridPresets.leftWide'), spans: [16, 8] },
  // 左窄右宽 (8+16)
  { label: t('workflow.formDesigner.inspector.gridPresets.rightWide'), spans: [8, 16] }
])

function getPatternPresetLabel(key: string, fallback: string): string {
  const map: Record<string, string> = {
    // 无限制
    '': t('workflow.formDesigner.inspector.patternPresets.none'),
    // 中国大陆手机号
    PHONE: t('workflow.formDesigner.inspector.patternPresets.phone'),
    // 电子邮箱
    EMAIL: t('workflow.formDesigner.inspector.patternPresets.email'),
    // 身份证号（18位）
    ID_CARD: t('workflow.formDesigner.inspector.patternPresets.idCard'),
    // 网址（http/https）
    URL: t('workflow.formDesigner.inspector.patternPresets.url'),
    // 正整数
    POS_INT: t('workflow.formDesigner.inspector.patternPresets.integer')
  }
  return map[key] || fallback
}

function getPatternPresetMessage(key: string, fallback: string): string {
  const map: Record<string, string> = {
    // 请输入有效的 11 位手机号
    PHONE: t('workflow.formDesigner.inspector.patternPresets.phoneMsg'),
    // 请输入有效的电子邮箱地址
    EMAIL: t('workflow.formDesigner.inspector.patternPresets.emailMsg'),
    // 请输入有效的 18 位身份证号
    ID_CARD: t('workflow.formDesigner.inspector.patternPresets.idCardMsg'),
    // 请输入以 http:// 或 https:// 开头的有效网址
    URL: t('workflow.formDesigner.inspector.patternPresets.urlMsg'),
    // 请输入正整数
    POS_INT: t('workflow.formDesigner.inspector.patternPresets.integerMsg')
  }
  return map[key] || fallback
}

const selectedField = computed<FormFieldItem | null>(() =>
  props.selectedItem && isFieldWidget(props.selectedItem) ? props.selectedItem : null
)

const selectedFieldKeyError = computed<string | null>(() => {
  if (!selectedField.value) return null
  const currentId = selectedField.value.id
  const otherFields = flattenFormFields(props.schema)
    .filter((f) => f.id !== currentId)
    .map((f) => f.field)
  return validateFormFieldKey(selectedField.value.field, otherFields)
})

const selectedFieldOptionsError = computed<string | null>(() => {
  if (!selectedField.value) return null
  const w = selectedField.value.widget
  if (w !== 'SELECT' && w !== 'RADIO' && w !== 'CHECKBOX') return null
  return validateStaticOptionValues(selectedField.value.options)
})

const selectedFieldConditionRefs = computed<ConditionFieldReference[]>(() => {
  if (!selectedField.value?.field || !props.conditionReferences?.length) return []
  return findConditionReferencesForFields(props.conditionReferences, [selectedField.value.field])
})

const selectedFieldConditionRefSummary = computed<string>(() =>
  selectedFieldConditionRefs.value
    .map((ref) => `${ref.nodeName}/${ref.branchLabel} (${ref.expression})`)
    .join('、')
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
  // 数值上下限以 rules.min / rules.max 为唯一真相源，清理历史残留的 props.min / props.max 防止双轨漂移
  if ((key === 'min' || key === 'max') && selectedField.value.props) {
    delete selectedField.value.props[key]
  }
}

function applyGridPreset(spans: number[]) {
  if (!selectedGrid.value) return
  selectedGrid.value.cols = resizeGridColumns(selectedGrid.value.cols, spans)
}

function addGridCol() {
  if (!selectedGrid.value) return
  selectedGrid.value.cols.push({ id: nextFormUid('col'), span: 8, children: [] })
}

function removeGridCol(index: number) {
  if (!selectedGrid.value || selectedGrid.value.cols.length <= 1) return
  selectedGrid.value.cols = removeGridColumn(selectedGrid.value.cols, index)
}

function addOption() {
  if (!selectedField.value) return
  if (!selectedField.value.options) selectedField.value.options = []
  const { value, index } = generateUniqueOptionValue(selectedField.value.options)
  selectedField.value.options.push({
    // 选项{index}
    label: t('workflow.formDesigner.inspector.optionDefaultLabel', { index }),
    value
  })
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
    selectedField.value.rules.patternMessage = getPatternPresetMessage(preset.key, preset.message)
  } else {
    selectedField.value.rules.pattern = ''
    selectedField.value.rules.patternMessage = ''
  }
}
</script>

<template>
  <div class="wf-fd-inspector">
    <el-tabs v-model="activeTab" stretch>
      <!-- 控件属性 -->
      <el-tab-pane :label="t('workflow.formDesigner.inspector.itemTab')" name="item">
        <div v-if="!selectedItem" class="wf-fd-empty-tip">
          <!-- 点击画布中的控件或布局容器以配置属性与校验规则 -->
          {{ t('workflow.formDesigner.inspector.emptyTip') }}
        </div>

        <!-- 栅格属性 -->
        <el-form v-else-if="selectedGrid" label-position="top" size="small">
          <!-- 快捷分栏预设（24 栅格） -->
          <el-form-item :label="t('workflow.formDesigner.inspector.gridPresetsLabel')">
            <div class="preset-btns">
              <el-button
                v-for="preset in gridPresets"
                :key="preset.label"
                size="small"
                @click="applyGridPreset(preset.spans)"
              >
                {{ preset.label }}
              </el-button>
            </div>
          </el-form-item>
          <!-- 列间距 (px) -->
          <el-form-item :label="t('workflow.formDesigner.inspector.gutterLabel')">
            <el-input-number v-model="selectedGrid.gutter" :min="0" :max="48" :step="4" style="width: 100%" />
          </el-form-item>
          <!-- 各列宽度 (span 1~24) -->
          <el-form-item :label="t('workflow.formDesigner.inspector.colWidthLabel')">
            <div class="col-editor-list">
              <div v-for="(col, idx) in selectedGrid.cols" :key="col.id" class="col-editor-row">
                <!-- 列 {index} -->
                <span>{{ t('workflow.formDesigner.inspector.colIndex', { index: idx + 1 }) }}</span>
                <el-input-number v-model="col.span" :min="1" :max="24" size="small" />
                <el-button
                  link
                  type="danger"
                  :icon="Delete"
                  :disabled="selectedGrid.cols.length <= 1"
                  @click="removeGridCol(idx)"
                />
              </div>
              <!-- 新增一列 -->
              <el-button size="small" plain :icon="Plus" @click="addGridCol">{{ t('workflow.formDesigner.inspector.addCol') }}</el-button>
            </div>
          </el-form-item>
        </el-form>

        <!-- 分组区块属性 -->
        <el-form v-else-if="selectedSection" label-position="top" size="small">
          <!-- 分组标题 -->
          <el-form-item :label="t('workflow.formDesigner.inspector.sectionTitle')">
            <el-input v-model="selectedSection.label" />
          </el-form-item>
          <!-- 分组说明 -->
          <el-form-item :label="t('workflow.formDesigner.inspector.sectionDesc')">
            <!-- 选填，显示在分组标题右侧 -->
            <el-input v-model="selectedSection.description" :placeholder="t('workflow.formDesigner.inspector.sectionDescPlaceholder')" />
          </el-form-item>
        </el-form>

        <!-- 分割线属性 -->
        <el-form v-else-if="selectedItem.widget === 'DIVIDER'" label-position="top" size="small">
          <!-- 分割线文字 -->
          <el-form-item :label="t('workflow.formDesigner.inspector.dividerText')">
            <el-input v-model="selectedItem.label" />
          </el-form-item>
        </el-form>

        <!-- 字段控件属性 + 校验规则 -->
        <el-form v-else-if="selectedField" label-position="top" size="small">
          <!-- 字段标识（field，用于条件/AI 表达式） -->
          <el-form-item :label="t('workflow.formDesigner.inspector.fieldKeyLabel')" :error="selectedFieldKeyError || undefined">
            <!-- 如 amount、itemName -->
            <el-input v-model="selectedField.field" :placeholder="t('workflow.formDesigner.inspector.fieldKeyPlaceholder')" />
            <!-- 正被条件分支引用：{refs}。修改标识或删除后请同步更新对应条件表达式。 -->
            <div v-if="selectedFieldConditionRefSummary" class="wf-fd-cond-ref-tip">
              {{ t('workflow.formDesigner.inspector.fieldConditionRefTip', { refs: selectedFieldConditionRefSummary }) }}
            </div>
          </el-form-item>
          <!-- 显示标题 -->
          <el-form-item :label="t('workflow.formDesigner.inspector.fieldLabel')">
            <el-input v-model="selectedField.label" />
          </el-form-item>
          <!-- 占位提示语 -->
          <el-form-item
            v-if="
              selectedField.widget !== 'SWITCH' &&
              selectedField.widget !== 'RADIO' &&
              selectedField.widget !== 'CHECKBOX'
            "
            :label="t('workflow.formDesigner.inspector.placeholderLabel')"
          >
            <el-input v-model="selectedField.placeholder" />
          </el-form-item>

          <template v-if="selectedField.widget === 'DICT_SELECT'">
            <!-- 字典类型编码 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.dictCodeLabel')">
              <!-- 如 sys_common_status -->
              <el-input v-model="selectedField.dictCode" :placeholder="t('workflow.formDesigner.inspector.dictCodePlaceholder')" />
            </el-form-item>
            <!-- 允许复选 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.allowMultiple')">
              <el-switch v-model="selectedField.multiple" />
            </el-form-item>
          </template>

          <template v-if="selectedField.widget === 'USER_SELECT' || selectedField.widget === 'SELECT'">
            <!-- 允许复选 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.allowMultiple')">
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
            <!-- 选项列表 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.optionsLabel')" :error="selectedFieldOptionsError || undefined">
              <div class="option-list">
                <div v-for="(opt, idx) in selectedField.options || []" :key="idx" class="option-row">
                  <!-- 显示文本 -->
                  <el-input v-model="opt.label" :placeholder="t('workflow.formDesigner.inspector.optionLabelPlaceholder')" />
                  <!-- 选项值 -->
                  <el-input v-model="opt.value" :placeholder="t('workflow.formDesigner.inspector.optionValuePlaceholder')" />
                  <el-button link type="danger" :icon="Delete" @click="removeOption(idx)" />
                </div>
                <!-- 添加选项 -->
                <el-button size="small" plain :icon="Plus" @click="addOption">{{ t('workflow.formDesigner.inspector.addOption') }}</el-button>
              </div>
            </el-form-item>
          </template>

          <template v-if="selectedField.widget === 'NUMBER'">
            <!-- 小数精度 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.precisionLabel')">
              <el-input-number
                :model-value="selectedField.props?.precision"
                :min="0"
                :max="6"
                style="width: 100%"
                @update:model-value="(v: number | undefined) => updateFieldProp('precision', v ?? undefined)"
              />
            </el-form-item>
          </template>

          <template v-if="selectedField.widget === 'TEXTAREA'">
            <!-- 默认行数 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.defaultRowsLabel')">
              <el-input-number
                :model-value="selectedField.props?.rows ?? 3"
                :min="2"
                :max="10"
                style="width: 100%"
                @update:model-value="(v: number | undefined) => updateFieldProp('rows', v)"
              />
            </el-form-item>
          </template>

          <el-divider content-position="left">{{ t('workflow.formDesigner.inspector.validationDivider') }}</el-divider>

          <el-form-item :label="t('workflow.formDesigner.inspector.defaultRequired')">
            <el-switch
              :model-value="Boolean(selectedField.rules?.required)"
              @update:model-value="(v: string | number | boolean) => updateFieldRule('required', Boolean(v))"
            />
          </el-form-item>
          <el-form-item v-if="selectedField.rules?.required" :label="t('workflow.formDesigner.inspector.requiredMessageLabel')">
            <el-input
              v-model="selectedField.rules.requiredMessage"
              :placeholder="t('workflow.formDesigner.inspector.requiredMessagePlaceholder')"
            />
          </el-form-item>

          <template v-if="selectedField.widget === 'INPUT' || selectedField.widget === 'TEXTAREA'">
            <el-row :gutter="8">
              <el-col :span="12">
                <!-- 最小长度 -->
                <el-form-item :label="t('workflow.formDesigner.inspector.minLength')">
                  <el-input-number
                    :model-value="selectedField.rules?.minLength"
                    :min="0"
                    style="width: 100%"
                    @update:model-value="(v: number | undefined) => updateFieldRule('minLength', v ?? undefined)"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <!-- 最大长度 -->
                <el-form-item :label="t('workflow.formDesigner.inspector.maxLength')">
                  <el-input-number
                    :model-value="selectedField.rules?.maxLength"
                    :min="1"
                    style="width: 100%"
                    @update:model-value="(v: number | undefined) => updateFieldRule('maxLength', v ?? undefined)"
                  />
                </el-form-item>
              </el-col>
            </el-row>
            <!-- 常用格式校验 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.patternPresetLabel')">
              <el-select
                :model-value="selectedField.rules?.patternPreset || ''"
                style="width: 100%"
                @update:model-value="applyPatternPreset"
              >
                <el-option
                  v-for="p in PATTERN_PRESETS"
                  :key="p.key"
                  :label="getPatternPresetLabel(p.key, p.label)"
                  :value="p.key"
                />
              </el-select>
            </el-form-item>
            <!-- 正则表达式 -->
            <el-form-item :label="t('workflow.formDesigner.inspector.regexLabel')">
              <!-- 可选，如 ^[A-Z0-9-]+$ -->
              <el-input
                :model-value="selectedField.rules?.pattern || ''"
                :placeholder="t('workflow.formDesigner.inspector.regexPlaceholder')"
                @update:model-value="(v: string) => updateFieldRule('pattern', v)"
              />
            </el-form-item>
            <!-- 格式错误提示 -->
            <el-form-item v-if="selectedField.rules?.pattern" :label="t('workflow.formDesigner.inspector.patternMessageLabel')">
              <!-- 格式校验失败时的提示文本 -->
              <el-input
                v-model="selectedField.rules.patternMessage"
                :placeholder="t('workflow.formDesigner.inspector.patternMessagePlaceholder')"
              />
            </el-form-item>
          </template>

          <template v-if="selectedField.widget === 'NUMBER'">
            <el-row :gutter="8">
              <el-col :span="12">
                <!-- 最小值 -->
                <el-form-item :label="t('workflow.formDesigner.inspector.minValue')">
                  <el-input-number
                    :model-value="selectedField.rules?.min"
                    style="width: 100%"
                    @update:model-value="(v: number | undefined) => updateFieldRule('min', v ?? undefined)"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <!-- 最大值 -->
                <el-form-item :label="t('workflow.formDesigner.inspector.maxValue')">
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

      <el-tab-pane :label="t('workflow.formDesigner.inspector.formTab')" name="form">
        <el-form label-position="top" size="small">
          <el-form-item :label="t('workflow.formDesigner.inspector.labelWidthLabel')">
            <el-input-number
              v-model="schema.formConfig.labelWidth"
              :min="60"
              :max="240"
              :step="10"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item :label="t('workflow.formDesigner.inspector.labelPositionLabel')">
            <el-radio-group v-model="schema.formConfig.labelPosition">
              <el-radio-button value="right">{{ t('workflow.formDesigner.inspector.alignRight') }}</el-radio-button>
              <el-radio-button value="left">{{ t('workflow.formDesigner.inspector.alignLeft') }}</el-radio-button>
              <el-radio-button value="top">{{ t('workflow.formDesigner.inspector.alignTop') }}</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item :label="t('workflow.formDesigner.inspector.defaultGutterLabel')">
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
  background: var(--cudx-bg-surface);
  border: 1px solid var(--cudx-border-color);
  border-radius: 10px;
  padding: 12px;
  overflow-y: auto;
}

.wf-fd-empty-tip {
  color: var(--cudx-text-placeholder);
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

.wf-fd-cond-ref-tip {
  margin-top: 4px;
  font-size: 11.5px;
  line-height: 1.4;
  color: var(--el-color-warning);
}
</style>

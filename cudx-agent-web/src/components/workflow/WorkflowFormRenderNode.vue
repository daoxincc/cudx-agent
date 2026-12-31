<script setup lang="ts">
import { ref } from 'vue'
import type { FieldPermission } from '@/api/workflow'
import {
  getEffectivePermission,
  normalizeExactDecimal,
  type FormFieldItem,
  type FormItem
} from '@/utils/workflowForm'
import { i18n } from '@/locales'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizUserSelector from '@/components/BizUserSelector.vue'

defineOptions({
  name: 'WorkflowFormRenderNode'
})

const t = i18n.global.t

const props = withDefaults(
  defineProps<{
    items: FormItem[]
    model: Record<string, any>
    permissions?: Record<string, FieldPermission>
    defaultPermission?: FieldPermission
    readonlyAll?: boolean
    defaultGutter?: number
  }>(),
  {
    defaultPermission: 'EDIT',
    readonlyAll: false,
    defaultGutter: 16
  }
)

function permOf(field: string): FieldPermission {
  return getEffectivePermission(field, props.permissions, props.defaultPermission, props.readonlyAll)
}

/** 记录本轮渲染中需要以无损十进制文本方式编辑的数字字段，避免编辑中途控件类型来回切换丢焦点 */
const decimalTextFields = ref<Set<string>>(new Set())

function isDisabled(item: FormFieldItem): boolean {
  return permOf(item.field) === 'READONLY'
}

/**
 * 判断 NUMBER 字段是否应使用无损十进制文本输入框，防止 el-input-number 挂载时将高精度小数或超精度值静默舍入回写。
 */
function shouldUseDecimalTextInput(item: FormFieldItem): boolean {
  if (decimalTextFields.value.has(item.field)) {
    return true
  }
  const val = props.model[item.field]
  if (typeof val === 'string' && val.trim() !== '') {
    decimalTextFields.value.add(item.field)
    return true
  }
  const configuredPrecision = item.props?.precision
  if (typeof val === 'number' && Number.isFinite(val) && typeof configuredPrecision === 'number') {
    const normalized = normalizeExactDecimal(String(val))
    const fracLen = normalized && normalized.includes('.') ? normalized.split('.')[1].length : 0
    if (fracLen > configuredPrecision) {
      decimalTextFields.value.add(item.field)
      return true
    }
  }
  return false
}

function hasVisibleChildren(list: FormItem[]): boolean {
  for (const child of list) {
    if (child.widget === 'DIVIDER') return true
    if (child.widget === 'SECTION') {
      if (hasVisibleChildren(child.children || [])) return true
    } else if (child.widget === 'GRID') {
      for (const col of child.cols || []) {
        if (hasVisibleChildren(col.children || [])) return true
      }
    } else if (permOf(child.field) !== 'HIDDEN') {
      return true
    }
  }
  return false
}
</script>

<template>
  <template v-for="item in items" :key="item.id">
    <el-divider v-if="item.widget === 'DIVIDER'" content-position="left" class="wf-form-divider">
      {{ item.label }}
    </el-divider>

    <div
      v-else-if="item.widget === 'SECTION' && hasVisibleChildren(item.children || [])"
      class="wf-form-section"
    >
      <div class="wf-form-section__header">
        <!-- 分组信息 -->
        <span class="wf-form-section__title">{{ item.label || t('components.workflow.defaultSectionTitle') }}</span>
        <span v-if="item.description" class="wf-form-section__desc">{{ item.description }}</span>
      </div>
      <div class="wf-form-section__body">
        <WorkflowFormRenderNode
          :items="item.children || []"
          :model="model"
          :permissions="permissions"
          :default-permission="defaultPermission"
          :readonly-all="readonlyAll"
          :default-gutter="defaultGutter"
        />
      </div>
    </div>

    <el-row
      v-else-if="item.widget === 'GRID' && hasVisibleChildren([item])"
      :gutter="item.gutter ?? defaultGutter"
      class="wf-form-grid"
    >
      <el-col v-for="col in item.cols" :key="col.id" :span="col.span || 12">
        <WorkflowFormRenderNode
          :items="col.children || []"
          :model="model"
          :permissions="permissions"
          :default-permission="defaultPermission"
          :readonly-all="readonlyAll"
          :default-gutter="defaultGutter"
        />
      </el-col>
    </el-row>

    <el-form-item
      v-else-if="item.widget !== 'SECTION' && item.widget !== 'GRID' && permOf(item.field) !== 'HIDDEN'"
      :label="item.label"
      :prop="item.field"
    >
      <el-input
        v-if="item.widget === 'NUMBER' && shouldUseDecimalTextInput(item)"
        v-model="model[item.field]"
        inputmode="decimal"
        clearable
        :disabled="isDisabled(item)"
        :placeholder="item.placeholder"
        style="width: 100%"
      />

      <el-input-number
        v-else-if="item.widget === 'NUMBER'"
        v-model="model[item.field]"
        :disabled="isDisabled(item)"
        :precision="item.props?.precision"
        :min="item.props?.min"
        :max="item.props?.max"
        :step="item.props?.step ?? 1"
        :placeholder="item.placeholder"
        controls-position="right"
        style="width: 100%"
      />

      <el-input
        v-else-if="item.widget === 'TEXTAREA'"
        v-model="model[item.field]"
        type="textarea"
        :rows="item.props?.rows || 3"
        :disabled="isDisabled(item)"
        :maxlength="item.rules?.maxLength || undefined"
        :show-word-limit="Boolean(item.rules?.maxLength)"
        :placeholder="item.placeholder"
      />

      <!-- 请选择 -->
      <el-select
        v-else-if="item.widget === 'SELECT'"
        v-model="model[item.field]"
        :disabled="isDisabled(item)"
        :multiple="Boolean(item.multiple)"
        clearable
        filterable
        :placeholder="item.placeholder || t('components.workflow.selectPlaceholder')"
        style="width: 100%"
      >
        <el-option
          v-for="opt in item.options || []"
          :key="opt.value"
          :label="opt.label"
          :value="opt.value"
        />
      </el-select>

      <el-radio-group
        v-else-if="item.widget === 'RADIO'"
        v-model="model[item.field]"
        :disabled="isDisabled(item)"
      >
        <el-radio v-for="opt in item.options || []" :key="opt.value" :value="opt.value">
          {{ opt.label }}
        </el-radio>
      </el-radio-group>

      <el-checkbox-group
        v-else-if="item.widget === 'CHECKBOX'"
        v-model="model[item.field]"
        :disabled="isDisabled(item)"
      >
        <el-checkbox v-for="opt in item.options || []" :key="opt.value" :value="opt.value">
          {{ opt.label }}
        </el-checkbox>
      </el-checkbox-group>

      <el-switch
        v-else-if="item.widget === 'SWITCH'"
        v-model="model[item.field]"
        :disabled="isDisabled(item)"
      />

      <!-- 请选择日期 -->
      <el-date-picker
        v-else-if="item.widget === 'DATE'"
        v-model="model[item.field]"
        :type="item.props?.type || 'date'"
        :value-format="item.props?.valueFormat || 'YYYY-MM-DD'"
        :disabled="isDisabled(item)"
        :placeholder="item.placeholder || t('components.workflow.datePlaceholder')"
        style="width: 100%"
      />

      <!-- 开始日期 / 结束日期 -->
      <el-date-picker
        v-else-if="item.widget === 'DATERANGE'"
        v-model="model[item.field]"
        type="daterange"
        :value-format="item.props?.valueFormat || 'YYYY-MM-DD'"
        :disabled="isDisabled(item)"
        :start-placeholder="t('components.workflow.startDatePlaceholder')"
        :end-placeholder="t('components.workflow.endDatePlaceholder')"
        style="width: 100%"
      />

      <!-- 请选择字典项 -->
      <BizDictSelect
        v-else-if="item.widget === 'DICT_SELECT'"
        v-model="model[item.field]"
        :code="item.dictCode || ''"
        :multiple="Boolean(item.multiple)"
        :disabled="isDisabled(item)"
        :placeholder="item.placeholder || t('components.workflow.dictSelectPlaceholder')"
        style="width: 100%"
      />

      <!-- 请选择人员 -->
      <BizUserSelector
        v-else-if="item.widget === 'USER_SELECT'"
        v-model="model[item.field]"
        :multiple="Boolean(item.multiple)"
        :disabled="isDisabled(item)"
        :placeholder="item.placeholder || t('components.workflow.userSelectPlaceholder')"
        style="width: 100%"
      />

      <el-input
        v-else
        v-model="model[item.field]"
        :disabled="isDisabled(item)"
        :maxlength="item.rules?.maxLength || undefined"
        :show-word-limit="Boolean(item.rules?.maxLength)"
        :placeholder="item.placeholder"
      />
    </el-form-item>
  </template>
</template>

<style scoped>
.wf-form-divider {
  margin: 12px 0 18px;
}

.wf-form-section {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  background: var(--cudx-bg-subtle);
  margin-bottom: 16px;
  overflow: hidden;
}

.wf-form-section__header {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 10px 14px;
  background: var(--cudx-bg-muted);
  border-bottom: 1px solid var(--cudx-border-color);
}

.wf-form-section__title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.wf-form-section__desc {
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.wf-form-section__body {
  padding: 14px 14px 2px;
  background: var(--cudx-bg-surface);
}

.wf-form-grid {
  width: 100%;
}
</style>

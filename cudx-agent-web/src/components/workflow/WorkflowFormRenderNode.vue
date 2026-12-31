<script setup lang="ts">
import type { FieldPermission } from '@/api/workflow'
import {
  getEffectivePermission,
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
    /** 可选回调：用户主动与控件交互修改某字段时触发，用于区分未操作与显式选择默认值 */
    onFieldTouched?: (field: string) => void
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

function isDisabled(item: FormFieldItem): boolean {
  return permOf(item.field) === 'READONLY'
}

/**
 * 格式化数字字段用于无损文本输入框展示（不修改原 model 值，避免挂载回写）。
 */
function formatDecimalDisplay(val: unknown): string {
  if (val === undefined || val === null) {
    return ''
  }
  return String(val)
}

/**
 * 处理数字字段的用户输入：以纯十进制文本原样保留高精度小数与超大整数，绝不经过 JS double 截断。
 */
function handleDecimalInput(field: string, raw: string) {
  props.onFieldTouched?.(field)
  const trimmed = raw.trim()
  props.model[field] = trimmed === '' ? undefined : trimmed
}

/**
 * 标记指定字段已被用户主动交互。
 */
function markTouched(field: string) {
  props.onFieldTouched?.(field)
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
          :on-field-touched="onFieldTouched"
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
          :on-field-touched="onFieldTouched"
        />
      </el-col>
    </el-row>

    <el-form-item
      v-else-if="item.widget !== 'SECTION' && item.widget !== 'GRID' && permOf(item.field) !== 'HIDDEN'"
      :label="item.label"
      :prop="item.field"
    >
      <el-input
        v-if="item.widget === 'NUMBER'"
        :model-value="formatDecimalDisplay(model[item.field])"
        inputmode="decimal"
        clearable
        :disabled="isDisabled(item)"
        :placeholder="item.placeholder"
        style="width: 100%"
        @update:model-value="(val: string) => handleDecimalInput(item.field, val)"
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
        @change="markTouched(item.field)"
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

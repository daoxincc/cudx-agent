<script setup lang="ts">
import { computed, ref } from 'vue'
import type { FormInstance } from 'element-plus'
import type { FieldPermission } from '@/api/workflow'
import {
  compileFormRules,
  flattenFormFields,
  type FormSchemaV2
} from '@/utils/workflowForm'
import WorkflowFormRenderNode from './WorkflowFormRenderNode.vue'

defineOptions({
  name: 'WorkflowFormRenderer'
})

const props = withDefaults(
  defineProps<{
    schema: FormSchemaV2
    modelValue: Record<string, any>
    permissions?: Record<string, FieldPermission>
    defaultPermission?: FieldPermission
    readonlyAll?: boolean
    emptyText?: string
    onFieldTouched?: (field: string) => void
    /** 可选：服务端原始表单快照，用于在审批态保留未编辑的存量高精度原值 */
    preservedRawValues?: Record<string, unknown>
  }>(),
  {
    defaultPermission: 'EDIT',
    readonlyAll: false,
    emptyText: '该流程未配置表单字段'
  }
)

const formRef = ref<FormInstance>()

const computedRules = computed(() =>
  compileFormRules(
    props.schema,
    props.permissions,
    props.defaultPermission,
    props.readonlyAll,
    props.preservedRawValues
  )
)

const hasAnyItems = computed(() => (props.schema?.items || []).length > 0)

const hasEditableField = computed(() => {
  if (props.readonlyAll) return false
  const fields = flattenFormFields(props.schema)
  return fields.some((f) => {
    const p = props.permissions?.[f.field] || props.defaultPermission
    return p === 'EDIT' || p === 'REQUIRED'
  })
})

async function validate(): Promise<boolean> {
  if (!formRef.value) return true
  try {
    await formRef.value.validate()
    return true
  } catch {
    return false
  }
}

function clearValidate() {
  formRef.value?.clearValidate()
}

defineExpose({ validate, clearValidate, hasEditableField })
</script>

<template>
  <el-form
    v-if="hasAnyItems"
    ref="formRef"
    :model="modelValue"
    :rules="computedRules"
    :label-width="`${schema.formConfig?.labelWidth || 110}px`"
    :label-position="schema.formConfig?.labelPosition || 'right'"
    class="wf-form-renderer"
  >
    <WorkflowFormRenderNode
      :items="schema.items || []"
      :model="modelValue"
      :permissions="permissions"
      :default-permission="defaultPermission"
      :readonly-all="readonlyAll"
      :default-gutter="schema.formConfig?.gutter ?? 16"
      :on-field-touched="onFieldTouched"
    />
  </el-form>
  <el-empty v-else :description="emptyText" :image-size="56" />
</template>

<style scoped>
.wf-form-renderer {
  width: 100%;
}
</style>

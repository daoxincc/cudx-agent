<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import {
  workflowApi,
  type FieldPermission,
  type WorkflowDefinition
} from '@/api/workflow'
import { showApiError } from '@/utils/http'
import {
  buildInitialFormData,
  createEmptyFormSchema,
  parseFormSchema,
  type FormSchemaV2
} from '@/utils/workflowForm'
import CudxDialog from '@/components/CudxDialog.vue'
import WorkflowFormRenderer from '@/components/workflow/WorkflowFormRenderer.vue'

const emit = defineEmits<{
  (e: 'started'): void
}>()

const { t } = useI18n()

const visible = ref(false)
const loading = ref(false)
const submitting = ref(false)
const activeDef = ref<WorkflowDefinition | null>(null)
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const fieldPermissions = ref<Record<string, FieldPermission>>({})
const title = ref('')
const bizKey = ref('')
const formData = reactive<Record<string, any>>({})
const formRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)

const dialogTitle = computed(() =>
  activeDef.value
    ? t('workflow.start.dialogTitleWithName', { name: activeDef.value.flowName })
    : t('workflow.start.dialogTitleDefault')
)

async function open(def: WorkflowDefinition) {
  activeDef.value = def
  title.value = ''
  bizKey.value = ''
  fieldPermissions.value = {}
  for (const key of Object.keys(formData)) {
    delete formData[key]
  }
  visible.value = true
  loading.value = true
  try {
    const meta = await workflowApi.getStartMeta(def.id)
    formSchema.value = parseFormSchema(meta.formSchema)
    fieldPermissions.value = meta.fieldPermissions || {}
  } catch {
    formSchema.value = parseFormSchema(def.draftForm)
    fieldPermissions.value = {}
  } finally {
    Object.assign(formData, buildInitialFormData(formSchema.value))
    loading.value = false
  }
}

async function handleSubmit() {
  if (!activeDef.value) return
  const valid = await formRendererRef.value?.validate()
  if (valid === false) {
    ElMessage.warning(t('workflow.start.fixFormErrors'))
    return
  }
  submitting.value = true
  try {
    const instance = await workflowApi.startInstance({
      definitionId: activeDef.value.id,
      title: title.value.trim() || undefined,
      bizKey: bizKey.value.trim() || undefined,
      formData: { ...formData }
    })
    ElMessage.success(t('workflow.start.startedSuccess', { title: instance.title, status: instance.status }))
    visible.value = false
    emit('started')
  } catch (err: any) {
    showApiError(err, t('workflow.start.startFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="760px">
    <div v-loading="loading">
      <el-form label-width="110px">
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item :label="t('workflow.start.flowTitle')">
              <el-input v-model="title" :placeholder="t('workflow.start.flowTitlePlaceholder')" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item :label="t('workflow.start.bizKey')">
              <el-input v-model="bizKey" :placeholder="t('workflow.start.bizKeyPlaceholder')" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>

      <el-divider content-position="left">{{ t('workflow.start.applicationForm') }}</el-divider>

      <WorkflowFormRenderer
        ref="formRendererRef"
        :schema="formSchema"
        :model-value="formData"
        :permissions="fieldPermissions"
        default-permission="EDIT"
        :empty-text="t('workflow.start.noExtraFormTip')"
      />
    </div>

    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" :disabled="loading" @click="handleSubmit">
        {{ t('workflow.start.submitStart') }}
      </el-button>
    </template>
  </CudxDialog>
</template>

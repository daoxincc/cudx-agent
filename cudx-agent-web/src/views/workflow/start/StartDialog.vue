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
import { logWarn } from '@/utils/errorLog'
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
    // 发起流程：{name}
    ? t('workflow.start.dialogTitleWithName', { name: activeDef.value.flowName })
    // 发起流程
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
  } catch (err: unknown) {
    logWarn('WorkflowStartDialog', '加载流程发起元数据失败，已降级使用草稿表单定义', err)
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
    // 请先修正表单中的校验错误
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
    // 流程「{title}」已发起（当前状态：{status}）
    ElMessage.success(t('workflow.start.startedSuccess', { title: instance.title, status: instance.status }))
    visible.value = false
    emit('started')
  } catch (err: any) {
    // 发起流程失败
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
            <!-- 流程标题 -->
            <el-form-item :label="t('workflow.start.flowTitle')">
              <!-- 选填，留空自动生成默认标题 -->
              <el-input v-model="title" :placeholder="t('workflow.start.flowTitlePlaceholder')" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <!-- 业务单号 -->
            <el-form-item :label="t('workflow.start.bizKey')">
              <!-- 选填，可关联业务单据编号 -->
              <el-input v-model="bizKey" :placeholder="t('workflow.start.bizKeyPlaceholder')" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>

      <!-- 申请表单 -->
      <el-divider content-position="left">{{ t('workflow.start.applicationForm') }}</el-divider>

      <!-- 该流程无需填写额外表单字段，可直接提交发起 -->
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
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" :disabled="loading" @click="handleSubmit">
        <!-- 提交发起 -->
        {{ t('workflow.start.submitStart') }}
      </el-button>
    </template>
  </CudxDialog>
</template>

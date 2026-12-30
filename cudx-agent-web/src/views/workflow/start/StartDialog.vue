<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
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
const loadError = ref('')
const activeDef = ref<WorkflowDefinition | null>(null)
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const fieldPermissions = ref<Record<string, FieldPermission>>({})
const title = ref('')
const bizKey = ref('')
const pendingRequestId = ref('')
const formData = reactive<Record<string, any>>({})
const formRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)

function generateRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `wf-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

// 业务单号或表单内容被修改后刷新幂等键，避免复用旧 requestId 触发参数摘要冲突；未修改直接重试则复用同一 requestId 去重
watch([bizKey, () => formData], () => {
  if (!loading.value && !submitting.value) {
    pendingRequestId.value = ''
  }
}, { deep: true })

const dialogTitle = computed(() =>
  activeDef.value
    // 发起流程：{name}
    ? t('workflow.start.dialogTitleWithName', { name: activeDef.value.flowName })
    // 发起流程
    : t('workflow.start.dialogTitleDefault')
)

async function loadStartMeta(def: WorkflowDefinition) {
  loadError.value = ''
  formSchema.value = createEmptyFormSchema()
  fieldPermissions.value = {}
  for (const key of Object.keys(formData)) {
    delete formData[key]
  }
  loading.value = true
  try {
    const meta = await workflowApi.getStartMeta(def.id)
    formSchema.value = parseFormSchema(meta.formSchema)
    fieldPermissions.value = meta.fieldPermissions || {}
    Object.assign(formData, buildInitialFormData(formSchema.value))
  } catch (err: unknown) {
    // 加载已发布流程表单失败
    showApiError(err, t('workflow.start.loadMetaFailed'))
    // 无法获取当前已发布版本的发起表单与字段权限，为避免提交错误版本表单，已禁止提交。请点击重试。
    loadError.value = t('workflow.start.loadMetaFailedTip')
  } finally {
    loading.value = false
  }
}

async function open(def: WorkflowDefinition) {
  activeDef.value = def
  title.value = ''
  bizKey.value = ''
  pendingRequestId.value = ''
  visible.value = true
  await loadStartMeta(def)
}

async function handleRetryLoad() {
  if (!activeDef.value) return
  await loadStartMeta(activeDef.value)
}

async function handleSubmit() {
  if (!activeDef.value || loadError.value) return
  const valid = await formRendererRef.value?.validate()
  if (valid === false) {
    // 请先修正表单中的校验错误
    ElMessage.warning(t('workflow.start.fixFormErrors'))
    return
  }
  if (!pendingRequestId.value) {
    pendingRequestId.value = generateRequestId()
  }
  submitting.value = true
  try {
    const instance = await workflowApi.startInstance({
      definitionId: activeDef.value.id,
      title: title.value.trim() || undefined,
      bizKey: bizKey.value.trim() || undefined,
      requestId: pendingRequestId.value,
      formData: { ...formData }
    })
    pendingRequestId.value = ''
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

      <div v-if="loadError" class="start-meta-error">
        <!-- 加载已发布流程表单失败 -->
        <el-alert :title="t('workflow.start.loadMetaFailed')" :description="loadError" type="error" :closable="false" show-icon />
        <div class="start-meta-error-actions">
          <el-button type="primary" plain :loading="loading" @click="handleRetryLoad">
            <!-- 重新加载 -->
            {{ t('workflow.start.retryLoadMeta') }}
          </el-button>
        </div>
      </div>

      <!-- 该流程无需填写额外表单字段，可直接提交发起 -->
      <WorkflowFormRenderer
        v-else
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
      <el-button type="primary" :loading="submitting" :disabled="loading || Boolean(loadError)" @click="handleSubmit">
        <!-- 提交发起 -->
        {{ t('workflow.start.submitStart') }}
      </el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.start-meta-error {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.start-meta-error-actions {
  display: flex;
  justify-content: flex-end;
}
</style>

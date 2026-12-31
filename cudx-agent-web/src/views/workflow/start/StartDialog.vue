<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  workflowApi,
  type FieldPermission,
  type WorkflowDefinition
} from '@/api/workflow'
import { ApiError, showApiError } from '@/utils/http'
import { isUserCancelError } from '@/utils/errorLog'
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
const pendingRequest = ref<{ requestId: string; snapshotKey: string } | null>(null)
const lastSubmitOutcomeUnknown = ref(false)
const formData = reactive<Record<string, any>>({})
const formRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)

function generateRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `wf-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

function canonicalizeValue(value: unknown): unknown {
  if (Array.isArray(value)) {
    return value.map((item) => canonicalizeValue(item))
  }
  if (value !== null && typeof value === 'object') {
    const sorted: Record<string, unknown> = {}
    for (const key of Object.keys(value as Record<string, unknown>).sort()) {
      sorted[key] = canonicalizeValue((value as Record<string, unknown>)[key])
    }
    return sorted
  }
  return value
}

function buildNormalizedSubmitSnapshot(
  definitionId: string,
  rawTitle: string,
  rawBizKey: string,
  rawFormData: Record<string, unknown>
): string {
  return JSON.stringify({
    definitionId,
    title: rawTitle.trim(),
    bizKey: rawBizKey.trim(),
    formData: canonicalizeValue(rawFormData)
  })
}

function isOutcomeUncertainError(err: unknown): boolean {
  if (err instanceof ApiError) {
    if (err.code === 409 || err.status === 409) {
      return true
    }
    return err.kind === 'NETWORK' || err.kind === 'TIMEOUT' || err.kind === 'SERVER' || err.kind === 'ABORT'
  }
  return true
}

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
  pendingRequest.value = null
  lastSubmitOutcomeUnknown.value = false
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
  const normalizedTitle = title.value.trim()
  const normalizedBizKey = bizKey.value.trim()
  const currentSnapshotKey = buildNormalizedSubmitSnapshot(
    activeDef.value.id,
    normalizedTitle,
    normalizedBizKey,
    formData
  )
  let requestId: string
  if (pendingRequest.value && pendingRequest.value.snapshotKey === currentSnapshotKey) {
    // 与上次提交的规范化快照完全一致（含仅增减首尾空格），复用原 requestId 实现安全幂等重试
    requestId = pendingRequest.value.requestId
  } else {
    if (pendingRequest.value && lastSubmitOutcomeUnknown.value) {
      try {
        await ElMessageBox.confirm(
          // 上一次提交结果尚未确认，您已修改提交内容。继续提交将使用新的请求号，可能导致重复申请。请先在「我发起的」核对原申请状态，确认仍要继续提交吗？
          t('workflow.start.confirmNewRequestMessage'),
          // 确认作为新申请提交
          t('workflow.start.confirmNewRequestTitle'),
          {
            type: 'warning',
            // 确认新发起
            confirmButtonText: t('workflow.start.confirmNewRequestButton'),
            // 取消
            cancelButtonText: t('common.cancel')
          }
        )
      } catch (confirmErr: unknown) {
        if (isUserCancelError(confirmErr)) {
          return
        }
        return
      }
    }
    requestId = generateRequestId()
    pendingRequest.value = { requestId, snapshotKey: currentSnapshotKey }
    lastSubmitOutcomeUnknown.value = false
  }
  submitting.value = true
  try {
    const instance = await workflowApi.startInstance({
      definitionId: activeDef.value.id,
      title: normalizedTitle || undefined,
      bizKey: normalizedBizKey || undefined,
      requestId,
      formData: { ...formData }
    })
    pendingRequest.value = null
    lastSubmitOutcomeUnknown.value = false
    // 流程「{title}」已发起（当前状态：{status}）
    ElMessage.success(t('workflow.start.startedSuccess', { title: instance.title, status: instance.status }))
    visible.value = false
    emit('started')
  } catch (err: unknown) {
    lastSubmitOutcomeUnknown.value = isOutcomeUncertainError(err)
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

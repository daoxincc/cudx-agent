<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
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

interface PendingUncertainRecord {
  definitionId: string
  requestId: string
  snapshotKey: string
  title: string
  bizKey: string
  formData: Record<string, unknown>
  savedAt: number
}

const UNCERTAIN_STORAGE_PREFIX = 'cudx:wf:uncertain-start:'

const emit = defineEmits<{
  (e: 'started'): void
  (e: 'check-started'): void
}>()

const { t } = useI18n()

const visible = ref(false)
const loading = ref(false)
const loadError = ref('')
const activeDef = ref<WorkflowDefinition | null>(null)
const loadedDefinitionId = ref<string | null>(null)
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const fieldPermissions = ref<Record<string, FieldPermission>>({})
const title = ref('')
const bizKey = ref('')
const pendingRequest = ref<{ requestId: string; snapshotKey: string } | null>(null)
const lastSubmitOutcomeUnknown = ref(false)
const restorableRecord = ref<PendingUncertainRecord | null>(null)
const formData = reactive<Record<string, any>>({})
const formRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)

/** 递增会话世代号：每次打开、重试加载或关闭弹窗递增，隔离跨流程/跨会话的乱序异步回调 */
const activeMetaSeq = ref(0)
/** 当前在途提交所属的世代号，避免上一轮提交状态阻塞或清空新打开的弹窗 */
const submittingMetaSeq = ref<number | null>(null)

const isCurrentSessionSubmitting = computed(
  () => submittingMetaSeq.value !== null && submittingMetaSeq.value === activeMetaSeq.value
)

const canSubmit = computed(
  () =>
    visible.value &&
    !loading.value &&
    !loadError.value &&
    Boolean(activeDef.value) &&
    loadedDefinitionId.value === activeDef.value?.id &&
    !isCurrentSessionSubmitting.value
)

watch(visible, (isOpen) => {
  if (!isOpen) {
    activeMetaSeq.value += 1
    loading.value = false
    loadedDefinitionId.value = null
  }
})

function storageKeyForDefinition(definitionId: string): string {
  return `${UNCERTAIN_STORAGE_PREFIX}${definitionId}`
}

function readUncertainRecord(definitionId: string): PendingUncertainRecord | null {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return null
  }
  try {
    const raw = window.sessionStorage.getItem(storageKeyForDefinition(definitionId))
    if (!raw) return null
    const parsed = JSON.parse(raw) as Partial<PendingUncertainRecord>
    if (
      parsed &&
      parsed.definitionId === definitionId &&
      typeof parsed.requestId === 'string' &&
      parsed.requestId.length > 0 &&
      typeof parsed.snapshotKey === 'string'
    ) {
      return {
        definitionId: parsed.definitionId,
        requestId: parsed.requestId,
        snapshotKey: parsed.snapshotKey,
        title: typeof parsed.title === 'string' ? parsed.title : '',
        bizKey: typeof parsed.bizKey === 'string' ? parsed.bizKey : '',
        formData: parsed.formData && typeof parsed.formData === 'object' ? parsed.formData : {},
        savedAt: typeof parsed.savedAt === 'number' ? parsed.savedAt : Date.now()
      }
    }
    return null
  } catch {
    return null
  }
}

function saveUncertainRecord(record: PendingUncertainRecord): void {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return
  }
  try {
    window.sessionStorage.setItem(storageKeyForDefinition(record.definitionId), JSON.stringify(record))
  } catch {
    // 浏览器禁用存储或配额不足时静默降级，不影响当前内存态重试保护
  }
}

function clearUncertainRecord(definitionId: string, expectedRequestId?: string): void {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return
  }
  try {
    if (expectedRequestId) {
      const existing = readUncertainRecord(definitionId)
      if (!existing || existing.requestId !== expectedRequestId) {
        return
      }
    }
    window.sessionStorage.removeItem(storageKeyForDefinition(definitionId))
  } catch {
    // 忽略存储访问异常
  }
}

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

function clearFormData() {
  for (const key of Object.keys(formData)) {
    delete formData[key]
  }
}

async function loadStartMeta(def: WorkflowDefinition) {
  const currentSeq = activeMetaSeq.value + 1
  activeMetaSeq.value = currentSeq
  loadedDefinitionId.value = null
  loadError.value = ''
  formSchema.value = createEmptyFormSchema()
  fieldPermissions.value = {}
  clearFormData()
  loading.value = true
  try {
    const meta = await workflowApi.getStartMeta(def.id)
    if (currentSeq !== activeMetaSeq.value || !visible.value || activeDef.value?.id !== def.id) {
      return
    }
    formSchema.value = parseFormSchema(meta.formSchema)
    fieldPermissions.value = meta.fieldPermissions || {}
    Object.assign(formData, buildInitialFormData(formSchema.value))
    loadedDefinitionId.value = def.id
  } catch (err: unknown) {
    if (currentSeq !== activeMetaSeq.value || !visible.value || activeDef.value?.id !== def.id) {
      return
    }
    // 加载已发布流程表单失败
    showApiError(err, t('workflow.start.loadMetaFailed'))
    // 无法获取当前已发布版本的发起表单与字段权限，为避免提交错误版本表单，已禁止提交。请点击重试。
    loadError.value = t('workflow.start.loadMetaFailedTip')
  } finally {
    if (currentSeq === activeMetaSeq.value) {
      loading.value = false
    }
  }
}

async function open(def: WorkflowDefinition) {
  activeDef.value = def
  title.value = ''
  bizKey.value = ''
  pendingRequest.value = null
  lastSubmitOutcomeUnknown.value = false
  restorableRecord.value = readUncertainRecord(def.id)
  visible.value = true
  await loadStartMeta(def)
}

async function handleRetryLoad() {
  if (!activeDef.value) return
  await loadStartMeta(activeDef.value)
}

function handleRestoreUncertainRecord() {
  const record = restorableRecord.value
  if (!record || !activeDef.value || activeDef.value.id !== record.definitionId) return
  title.value = record.title
  bizKey.value = record.bizKey
  clearFormData()
  Object.assign(formData, buildInitialFormData(formSchema.value, record.formData))
  pendingRequest.value = {
    requestId: record.requestId,
    snapshotKey: record.snapshotKey
  }
  lastSubmitOutcomeUnknown.value = true
  restorableRecord.value = null
  // 已恢复上次提交内容与请求号，确认后可直接点击提交重试
  ElMessage.info(t('workflow.start.uncertainRecordRestored'))
}

function handleDismissUncertainRecord() {
  if (activeDef.value) {
    clearUncertainRecord(activeDef.value.id)
  }
  restorableRecord.value = null
}

function handleGoCheckStarted() {
  visible.value = false
  emit('check-started')
}

async function handleSubmit() {
  if (!canSubmit.value || !activeDef.value) return
  const submitSeq = activeMetaSeq.value
  const submitDefId = activeDef.value.id
  const valid = await formRendererRef.value?.validate()
  if (valid === false) {
    // 请先修正表单中的校验错误
    ElMessage.warning(t('workflow.start.fixFormErrors'))
    return
  }
  // 异步表单校验后再次核对当前弹窗与已加载定义归属，防止切换流程后误提交
  if (
    submitSeq !== activeMetaSeq.value ||
    !canSubmit.value ||
    activeDef.value?.id !== submitDefId ||
    loadedDefinitionId.value !== submitDefId
  ) {
    return
  }
  const normalizedTitle = title.value.trim()
  const normalizedBizKey = bizKey.value.trim()
  const formDataSnapshot = { ...formData }
  const currentSnapshotKey = buildNormalizedSubmitSnapshot(
    submitDefId,
    normalizedTitle,
    normalizedBizKey,
    formDataSnapshot
  )
  let requestId: string
  if (pendingRequest.value && pendingRequest.value.snapshotKey === currentSnapshotKey) {
    // 与上次提交的规范化快照完全一致（含仅增减首尾空格），复用原 requestId 实现安全幂等重试
    requestId = pendingRequest.value.requestId
  } else {
    const hasUncertainHistory =
      (pendingRequest.value && lastSubmitOutcomeUnknown.value) || Boolean(restorableRecord.value)
    if (hasUncertainHistory) {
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
      // 确认弹窗返回后再次核对世代号与流程定义，防止中途切换弹窗
      if (
        submitSeq !== activeMetaSeq.value ||
        !canSubmit.value ||
        activeDef.value?.id !== submitDefId ||
        loadedDefinitionId.value !== submitDefId
      ) {
        return
      }
      clearUncertainRecord(submitDefId)
      restorableRecord.value = null
    }
    requestId = generateRequestId()
    pendingRequest.value = { requestId, snapshotKey: currentSnapshotKey }
    lastSubmitOutcomeUnknown.value = false
  }
  submittingMetaSeq.value = submitSeq
  try {
    const instance = await workflowApi.startInstance({
      definitionId: submitDefId,
      title: normalizedTitle || undefined,
      bizKey: normalizedBizKey || undefined,
      requestId,
      formData: formDataSnapshot
    })
    clearUncertainRecord(submitDefId, requestId)
    // 流程「{title}」已发起（当前状态：{status}）
    ElMessage.success(t('workflow.start.startedSuccess', { title: instance.title, status: instance.status }))
    if (submitSeq === activeMetaSeq.value && visible.value && activeDef.value?.id === submitDefId) {
      pendingRequest.value = null
      lastSubmitOutcomeUnknown.value = false
      restorableRecord.value = null
      visible.value = false
    }
    emit('started')
  } catch (err: unknown) {
    const uncertain = isOutcomeUncertainError(err)
    if (uncertain) {
      saveUncertainRecord({
        definitionId: submitDefId,
        requestId,
        snapshotKey: currentSnapshotKey,
        title: normalizedTitle,
        bizKey: normalizedBizKey,
        formData: formDataSnapshot,
        savedAt: Date.now()
      })
    } else {
      clearUncertainRecord(submitDefId, requestId)
    }
    if (submitSeq === activeMetaSeq.value && visible.value && activeDef.value?.id === submitDefId) {
      lastSubmitOutcomeUnknown.value = uncertain
    }
    // 发起流程失败
    showApiError(err, t('workflow.start.startFailed'))
  } finally {
    if (submittingMetaSeq.value === submitSeq) {
      submittingMetaSeq.value = null
    }
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="760px">
    <div v-loading="loading">
      <div v-if="restorableRecord && !loadError" class="uncertain-record-banner">
        <!-- 检测到上一次发起结果尚未确认 -->
        <el-alert
          :title="t('workflow.start.uncertainRecordTitle')"
          :description="t('workflow.start.uncertainRecordDesc')"
          type="warning"
          :closable="false"
          show-icon
        />
        <div class="uncertain-record-actions">
          <el-button type="warning" plain size="small" :disabled="loading" @click="handleRestoreUncertainRecord">
            <!-- 恢复上次内容重试 -->
            {{ t('workflow.start.restoreAndRetry') }}
          </el-button>
          <el-button size="small" @click="handleGoCheckStarted">
            <!-- 前往「我发起的」核对 -->
            {{ t('workflow.start.goCheckMyStarted') }}
          </el-button>
          <el-button size="small" text @click="handleDismissUncertainRecord">
            <!-- 忽略，发起新申请 -->
            {{ t('workflow.start.dismissUncertainRecord') }}
          </el-button>
        </div>
      </div>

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
      <el-button type="primary" :loading="isCurrentSessionSubmitting" :disabled="!canSubmit" @click="handleSubmit">
        <!-- 提交发起 -->
        {{ t('workflow.start.submitStart') }}
      </el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.uncertain-record-banner {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 16px;
}

.uncertain-record-actions {
  display: flex;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}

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

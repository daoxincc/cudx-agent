<script setup lang="ts">
import { computed, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Check, Close, Plus, Switch } from '@element-plus/icons-vue'
import {
  workflowApi,
  type FieldPermission,
  type WorkflowGraphData,
  type WorkflowInstanceDetail,
  type WorkflowListenerLog,
  type WorkflowTask
} from '@/api/workflow'
import { ApiError, showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import { formatDateTime } from '@/utils/date'
import { getWorkflowStatusLabel, getWorkflowStatusTagType } from '@/utils/workflowStatus'
import {
  buildInitialFormData,
  cloneFormValue,
  computeApprovalFormDiff,
  createEmptyFormSchema,
  flattenFormFields,
  parseFormDataPreservingDecimals,
  parseFormSchema,
  type FormSchemaV2
} from '@/utils/workflowForm'
import { getReturnTargetIds } from '@/utils/workflowReturn'
import CudxDrawer from '@/components/CudxDrawer.vue'
import WorkflowFormRenderer from '@/components/workflow/WorkflowFormRenderer.vue'
import WorkflowStatusGraph from '@/components/workflow/WorkflowStatusGraph.vue'
import InstanceExecutionTimeline from './InstanceExecutionTimeline.vue'
import InstanceListenerLogs from './InstanceListenerLogs.vue'
import TaskAdvancedActionDialog, {
  type RejectStrategy,
  type ReturnableNodeItem
} from './TaskAdvancedActionDialog.vue'

const props = withDefaults(
  defineProps<{
    /** 是否展示节点执行原始输出 JSON 与表单修改留痕（仅流程监控管理视图开启） */
    showExecutionJson?: boolean
  }>(),
  {
    showExecutionJson: false
  }
)

const emit = defineEmits<{
  handled: []
}>()

const { t } = useI18n()

const FIELD_CONFLICT_CODE = 'workflow.form.field_concurrent_conflict'

const visible = shallowRef(false)
const loading = shallowRef(false)
const loadError = shallowRef('')
const fieldConflictNotice = shallowRef('')
const detail = ref<WorkflowInstanceDetail | null>(null)
const activeInstanceId = shallowRef('')
const activeTask = ref<WorkflowTask | null>(null)
const comment = shallowRef('')
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const fieldPermissions = ref<Record<string, FieldPermission>>({})
const editableFormData = reactive<Record<string, unknown>>({})
/** 加载详情时的控件初始快照：用于判断用户是否真正改动了可编辑控件 */
const initialEditableSnapshot = ref<Record<string, unknown>>({})
/** 加载详情时的服务端原始表单快照：不含控件补入的默认值，用于生成准确的 baseFormData */
const rawServerSnapshot = ref<Record<string, unknown>>({})
/** 记录本轮详情会话中用户主动操作过的字段，用于区分“未操作开关”与“显式选择关闭” */
const touchedEditableFields = ref<Set<string>>(new Set())
const formRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)
const actionDialogRef = ref<InstanceType<typeof TaskAdvancedActionDialog> | null>(null)
const listenerLogs = ref<WorkflowListenerLog[]>([])
const retryingListenerId = shallowRef<string | null>(null)

/** 递增请求序号：每次打开、重载或关闭抽屉递增，防止乱序异步响应与在途提交覆盖当前任务上下文 */
const activeRequestSeq = shallowRef(0)
/** 按请求序号隔离在途提交状态，避免旧任务提交阻塞或清理新任务状态 */
const submittingSeqs = ref<Set<number>>(new Set())

const isCurrentSubmitting = computed(() => submittingSeqs.value.has(activeRequestSeq.value))

watch(visible, (isOpen) => {
  if (!isOpen) {
    activeRequestSeq.value += 1
    loading.value = false
  }
})

const parsedGraph = computed<WorkflowGraphData>(() => {
  try {
    const parsed = JSON.parse(detail.value?.graphJson || '{}')
    return {
      nodes: Array.isArray(parsed.nodes) ? parsed.nodes : [],
      edges: Array.isArray(parsed.edges) ? parsed.edges : []
    }
  } catch (err: unknown) {
    logWarn('InstanceDetailDrawer', '解析流程实例图失败，已清空退回候选', err)
    return { nodes: [], edges: [] }
  }
})

const activeNodeRejectConfig = computed(() => {
  const node = parsedGraph.value.nodes.find((n) => n.id === activeTask.value?.nodeId)
  const cfg = node?.config || {}
  const rawStrategy = String(cfg.rejectStrategy || 'USER_SELECT').trim().toUpperCase()
  const strategy: RejectStrategy =
    rawStrategy === 'START' ||
    rawStrategy === 'PREVIOUS' ||
    rawStrategy === 'SPECIFIC' ||
    rawStrategy === 'USER_SELECT'
      ? rawStrategy
      : 'USER_SELECT'
  return {
    strategy,
    targetNodeId: typeof cfg.rejectTargetNodeId === 'string' ? cfg.rejectTargetNodeId : '',
    selectableNodeIds: Array.isArray(cfg.rejectSelectableNodeIds)
      ? (cfg.rejectSelectableNodeIds as string[]).filter(Boolean)
      : []
  }
})

const returnableNodes = computed<ReturnableNodeItem[]>(() => {
  const { strategy, targetNodeId, selectableNodeIds } = activeNodeRejectConfig.value
  const currentId = activeTask.value?.nodeId
  const startNode = parsedGraph.value.nodes.find((n) => n.type === 'START')

  if (strategy === 'START') {
    return startNode
      // 开始
      ? [{ nodeId: startNode.id, nodeName: startNode.label || t('workflow.definitions.nodeLabels.START'), nodeType: 'START' }]
      : []
  }

  if (!currentId) return []
  const candidates = getReturnTargetIds(currentId, parsedGraph.value.nodes, parsedGraph.value.edges)
  if (strategy === 'PREVIOUS') {
    let prev: ReturnableNodeItem | null = null
    for (const exec of detail.value?.executions || []) {
      if (activeTask.value?.nodeExecutionId && exec.id === activeTask.value.nodeExecutionId) break
      if (!candidates.has(exec.nodeId) || exec.status !== 'COMPLETED') continue
      if (exec.nodeType === 'START' || exec.nodeType === 'APPROVAL') {
        prev = { nodeId: exec.nodeId, nodeName: exec.nodeName, nodeType: exec.nodeType }
      }
    }
    if (prev) return [prev]
    return startNode
      // 开始
      ? [{ nodeId: startNode.id, nodeName: startNode.label || t('workflow.definitions.nodeLabels.START'), nodeType: 'START' }]
      : []
  }

  if (strategy === 'SPECIFIC') {
    const target = parsedGraph.value.nodes.find((n) => n.id === targetNodeId && candidates.has(n.id))
    return target
      ? [{ nodeId: target.id, nodeName: target.label || target.id, nodeType: target.type }]
      : []
  }

  const allowed = selectableNodeIds.length > 0 ? new Set(selectableNodeIds) : null
  const seen = new Set<string>()
  const list: ReturnableNodeItem[] = []
  for (const exec of detail.value?.executions || []) {
    if (!candidates.has(exec.nodeId)) continue
    if (exec.nodeType !== 'START' && exec.nodeType !== 'APPROVAL') continue
    if (allowed && !allowed.has(exec.nodeId)) continue
    if (!seen.has(exec.nodeId)) {
      seen.add(exec.nodeId)
      list.push({ nodeId: exec.nodeId, nodeName: exec.nodeName, nodeType: exec.nodeType })
    }
  }
  return list
})

const isDetailMatched = computed(() => {
  if (!detail.value || !activeTask.value) return false
  if (detail.value.instance.id !== activeTask.value.instanceId) return false
  const matchedTask = detail.value.tasks.find((item) => item.id === activeTask.value?.id)
  return Boolean(matchedTask && matchedTask.status === 'PENDING')
})
const isPendingTask = computed(
  () =>
    visible.value &&
    !loading.value &&
    !loadError.value &&
    Boolean(activeTask.value && activeTask.value.status === 'PENDING') &&
    isDetailMatched.value
)
const canSubmitHandle = computed(() => isPendingTask.value && !isCurrentSubmitting.value)
const isStartNodeTask = computed(() => {
  if (!activeTask.value || !detail.value) return false
  const exec = detail.value.executions.find((e) => e.id === activeTask.value?.nodeExecutionId)
  return exec?.nodeType === 'START'
})
const hasSchemaFields = computed(() => flattenFormFields(formSchema.value).length > 0)
const hasEditableFields = computed(() => {
  if (!isPendingTask.value) return false
  return Object.values(fieldPermissions.value).some((p) => p === 'EDIT' || p === 'REQUIRED')
})

const parsedRawFormData = computed<Record<string, unknown>>(() => {
  try {
    return parseFormDataPreservingDecimals(detail.value?.instance?.formData || '{}')
  } catch (err: unknown) {
    logWarn('InstanceDetailDrawer', '解析流程实例表单数据 JSON 失败，已降级为空对象', err)
    return {}
  }
})

async function handleRetryListenerLog(logItem: WorkflowListenerLog) {
  retryingListenerId.value = logItem.id
  try {
    const updated = await workflowApi.retryListenerLog(logItem.id)
    const idx = listenerLogs.value.findIndex((item) => item.id === logItem.id)
    if (idx >= 0) {
      listenerLogs.value.splice(idx, 1, updated)
    }
    if (updated.status === 'SUCCESS') {
      // 监听重试成功（耗时 {ms}ms）
      ElMessage.success(t('workflow.tasks.detail.listenerRetrySuccess', { ms: updated.durationMs }))
    } else {
      ElMessage.warning(
        // 监听重试仍失败：{error}
        t('workflow.tasks.detail.listenerRetryFailed', {
          // 未知错误
          error: updated.errorMessage || t('workflow.tasks.detail.unknownError')
        })
      )
    }
  } catch (err: unknown) {
    // 重试监听失败
    showApiError(err, t('workflow.tasks.detail.retryListenerFailed'))
  } finally {
    retryingListenerId.value = null
  }
}

function handleReconciledListenerLog(updated: WorkflowListenerLog) {
  const idx = listenerLogs.value.findIndex((item) => item.id === updated.id)
  if (idx >= 0) {
    listenerLogs.value.splice(idx, 1, updated)
  }
}

function resetDetailState() {
  loadError.value = ''
  fieldConflictNotice.value = ''
  detail.value = null
  listenerLogs.value = []
  fieldPermissions.value = {}
  formSchema.value = createEmptyFormSchema()
  initialEditableSnapshot.value = {}
  rawServerSnapshot.value = {}
  touchedEditableFields.value = new Set()
  for (const key of Object.keys(editableFormData)) {
    delete editableFormData[key]
  }
}

async function loadDetail(instanceId: string, task?: WorkflowTask) {
  const currentSeq = activeRequestSeq.value + 1
  activeRequestSeq.value = currentSeq
  resetDetailState()
  loading.value = true
  try {
    const res = await workflowApi.getInstanceDetail(instanceId, task?.id)
    if (currentSeq !== activeRequestSeq.value || !visible.value) {
      return
    }
    detail.value = res
    if (props.showExecutionJson) {
      workflowApi
        .listInstanceListenerLogs(instanceId)
        .then((logs) => {
          if (currentSeq !== activeRequestSeq.value || !visible.value) {
            return
          }
          listenerLogs.value = logs || []
        })
        .catch((err: unknown) => {
          if (currentSeq !== activeRequestSeq.value || !visible.value) {
            return
          }
          logWarn('InstanceDetailDrawer', '加载流程实例监听器日志失败，已降级为空列表', err)
          listenerLogs.value = []
        })
    }
    formSchema.value = parseFormSchema(res.formSchema)
    fieldPermissions.value = res.fieldPermissions || {}
    let rawData: Record<string, unknown> = {}
    try {
      rawData = parseFormDataPreservingDecimals(res.instance.formData || '{}')
    } catch (err: unknown) {
      logWarn('InstanceDetailDrawer', '初始化可编辑表单数据 JSON 解析失败，已降级为空对象', err)
      rawData = {}
    }
    const initialized = buildInitialFormData(formSchema.value, rawData)
    rawServerSnapshot.value = cloneFormValue(rawData)
    Object.assign(editableFormData, initialized)
    initialEditableSnapshot.value = cloneFormValue(initialized)
  } catch (err: unknown) {
    if (currentSeq !== activeRequestSeq.value || !visible.value) {
      return
    }
    // 加载流程详情失败
    showApiError(err, t('workflow.tasks.detail.loadFailed'))
    // 流程详情加载失败，为避免误操作已禁用审批操作，请点击重新加载。
    loadError.value = t('workflow.tasks.detail.loadFailedTip')
  } finally {
    if (currentSeq === activeRequestSeq.value) {
      loading.value = false
    }
  }
}

async function open(instanceId: string, task?: WorkflowTask) {
  activeInstanceId.value = instanceId
  activeTask.value = task || null
  comment.value = ''
  visible.value = true
  await loadDetail(instanceId, task)
}

async function handleRetryLoad() {
  if (!activeInstanceId.value) return
  await loadDetail(activeInstanceId.value, activeTask.value || undefined)
}

function openAdvancedAction(mode: 'TRANSFER' | 'ADD_SIGN' | 'RETURN', initialComment = '') {
  if (!canSubmitHandle.value || !activeTask.value) return
  actionDialogRef.value?.open(mode, initialComment, {
    requestSeq: activeRequestSeq.value,
    taskId: activeTask.value.id
  })
}

function addSubmittingSeq(seq: number) {
  const next = new Set(submittingSeqs.value)
  next.add(seq)
  submittingSeqs.value = next
}

function removeSubmittingSeq(seq: number) {
  if (!submittingSeqs.value.has(seq)) return
  const next = new Set(submittingSeqs.value)
  next.delete(seq)
  submittingSeqs.value = next
}

function handleEditableFieldTouched(field: string) {
  touchedEditableFields.value.add(field)
}

async function handleApprove() {
  if (!canSubmitHandle.value || !activeTask.value || !detail.value) return
  const submitSeq = activeRequestSeq.value
  const submitTaskId = activeTask.value.id
  const submitInstanceId = detail.value.instance.id
  const submitIsStartNode = isStartNodeTask.value
  const submitComment = comment.value.trim()
  if (hasEditableFields.value) {
    const valid = await formRendererRef.value?.validate()
    if (valid === false) {
      // 请先修正当前节点可修改表单字段的校验错误
      ElMessage.warning(t('workflow.tasks.detail.fixEditableFormErrors'))
      return
    }
    // 异步表单校验完成后再次核对当前任务与实例归属，防止切换抽屉后误提交
    if (
      submitSeq !== activeRequestSeq.value ||
      !visible.value ||
      !canSubmitHandle.value ||
      activeTask.value?.id !== submitTaskId ||
      detail.value?.instance?.id !== submitInstanceId
    ) {
      return
    }
  }
  const formDiff = hasEditableFields.value
    ? computeApprovalFormDiff(
        formSchema.value,
        fieldPermissions.value,
        initialEditableSnapshot.value,
        editableFormData,
        'READONLY',
        rawServerSnapshot.value,
        touchedEditableFields.value
      )
    : {}
  fieldConflictNotice.value = ''
  addSubmittingSeq(submitSeq)
  try {
    await workflowApi.handleTask(submitTaskId, {
      action: 'APPROVE',
      comment: submitComment,
      formData: formDiff.formData,
      baseFormData: formDiff.baseFormData
    })
    // 已修改并重新提交流程 / 已同意并推进流程
    ElMessage.success(
      submitIsStartNode ? t('workflow.tasks.detail.resubmitSuccess') : t('workflow.tasks.detail.approveSuccess')
    )
    if (
      submitSeq === activeRequestSeq.value &&
      visible.value &&
      activeTask.value?.id === submitTaskId &&
      detail.value?.instance?.id === submitInstanceId
    ) {
      visible.value = false
    }
    emit('handled')
  } catch (err: unknown) {
    if (
      err instanceof ApiError &&
      err.messageCode === FIELD_CONFLICT_CODE &&
      submitSeq === activeRequestSeq.value &&
      visible.value &&
      activeTask.value?.id === submitTaskId
    ) {
      // 您修改的字段已被其他审批人更新，请刷新最新详情核对后再提交。
      fieldConflictNotice.value = err.message || t('workflow.tasks.detail.fieldConflictDesc')
    }
    // 重新提交失败 / 审批提交失败
    showApiError(
      err,
      submitIsStartNode ? t('workflow.tasks.detail.resubmitFailed') : t('workflow.tasks.detail.approveFailed')
    )
  } finally {
    removeSubmittingSeq(submitSeq)
  }
}

function handleAdvancedSubmitted(payload?: { requestSeq: number; taskId: string }) {
  if (
    !payload ||
    (payload.requestSeq === activeRequestSeq.value && visible.value && activeTask.value?.id === payload.taskId)
  ) {
    visible.value = false
  }
  emit('handled')
}

defineExpose({ open })
</script>

<template>
  <!-- 流程实例详情 -->
  <CudxDrawer
    v-model="visible"
    :title="detail?.instance?.title || t('workflow.tasks.detail.defaultTitle')"
    size="920px"
  >
    <div v-loading="loading" class="detail-container">
      <div v-if="loadError && !loading" class="detail-load-error">
        <!-- 加载流程详情失败 -->
        <el-alert
          :title="t('workflow.tasks.detail.loadFailed')"
          :description="loadError"
          type="error"
          :closable="false"
          show-icon
        />
        <div class="detail-load-error__actions">
          <el-button type="primary" plain :loading="loading" @click="handleRetryLoad">
            <!-- 重新加载 -->
            {{ t('workflow.tasks.detail.retryLoad') }}
          </el-button>
        </div>
      </div>
      <template v-else-if="detail">
        <div v-if="fieldConflictNotice" class="detail-load-error">
          <!-- 表单字段存在并发修改冲突 -->
          <el-alert
            :title="t('workflow.tasks.detail.fieldConflictTitle')"
            :description="fieldConflictNotice"
            type="warning"
            :closable="false"
            show-icon
          />
          <div class="detail-load-error__actions">
            <el-button type="primary" plain size="small" :loading="loading" @click="handleRetryLoad">
              <!-- 刷新最新详情 -->
              {{ t('workflow.tasks.detail.refreshLatestDetail') }}
            </el-button>
          </div>
        </div>

        <el-descriptions :column="2" border size="small">
          <!-- 流程名称 -->
          <el-descriptions-item :label="t('workflow.tasks.detail.flowName')">
            {{ detail.instance.flowName }} (v{{ detail.instance.version }})
          </el-descriptions-item>
          <!-- 当前状态 -->
          <el-descriptions-item :label="t('workflow.tasks.detail.currentStatus')">
            <el-tag :type="getWorkflowStatusTagType(detail.instance.status)" size="small">
              {{ getWorkflowStatusLabel(detail.instance.status) }}
            </el-tag>
          </el-descriptions-item>
          <!-- 发起人 -->
          <el-descriptions-item :label="t('workflow.tasks.detail.starter')">{{ detail.instance.starterName }}</el-descriptions-item>
          <!-- 发起时间 -->
          <el-descriptions-item :label="t('workflow.tasks.detail.startedAt')">{{ formatDateTime(detail.instance.startedAt) }}</el-descriptions-item>
          <!-- 说明 / 原因 -->
          <el-descriptions-item v-if="detail.instance.errorMessage" :label="t('workflow.tasks.detail.errorReason')" :span="2">
            <span class="error-text">{{ detail.instance.errorMessage }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-header">
          <!-- 申请表单 -->
          <span class="section-title">{{ t('workflow.tasks.detail.applicationForm') }}</span>
          <el-tag v-if="isPendingTask && isStartNodeTask" type="warning" size="small" effect="light">
            <!-- 当前流程已被驳回，请修改申请表单后重新提交 -->
            {{ t('workflow.tasks.detail.rejectedResubmitTip') }}
          </el-tag>
          <el-tag v-else-if="hasEditableFields" type="primary" size="small" effect="light">
            <!-- 当前审批节点包含可修改字段，提交审批时将同步保存并记录变更 -->
            {{ t('workflow.tasks.detail.editableFieldsTip') }}
          </el-tag>
        </div>

        <div v-if="hasSchemaFields" class="form-card">
          <WorkflowFormRenderer
            :key="activeRequestSeq"
            ref="formRendererRef"
            :schema="formSchema"
            :model-value="editableFormData"
            :permissions="fieldPermissions"
            default-permission="READONLY"
            :readonly-all="!isPendingTask"
            :on-field-touched="handleEditableFieldTouched"
            :preserved-raw-values="rawServerSnapshot"
          />
        </div>
        <el-descriptions
          v-else-if="Object.keys(parsedRawFormData).length > 0"
          :column="1"
          border
          size="small"
        >
          <el-descriptions-item v-for="(val, key) in parsedRawFormData" :key="key" :label="String(key)">
            {{ val }}
          </el-descriptions-item>
        </el-descriptions>
        <!-- 无表单字段 -->
        <el-empty v-else :description="t('workflow.tasks.detail.noFormFields')" :image-size="48" />

        <!-- 流程实时状态图 -->
        <div class="section-title">{{ t('workflow.tasks.detail.statusGraphTitle') }}</div>
        <WorkflowStatusGraph :graph-json="detail.graphJson" :executions="detail.executions" />

        <div class="section-title">
          <!-- 节点执行轨迹（含输出 JSON 与表单修改留痕） / 节点执行轨迹 -->
          {{ props.showExecutionJson ? t('workflow.tasks.detail.timelineWithJsonTitle') : t('workflow.tasks.detail.timelineTitle') }}
        </div>
        <InstanceExecutionTimeline
          :executions="detail.executions"
          :tasks="detail.tasks"
          :graph-json="detail.graphJson"
          :starter-name="detail.instance.starterName"
          :show-execution-json="props.showExecutionJson"
        />

        <template v-if="detail.tasks.length > 0">
          <!-- 人工审批记录 -->
          <div class="section-title">{{ t('workflow.tasks.detail.approvalRecordsTitle') }}</div>
          <div v-for="task in detail.tasks" :key="task.id" class="task-row">
            <div class="task-row__main">
              <strong>{{ task.nodeName }}</strong>
              <!-- 审批人：{name} -->
              <span>{{ t('workflow.tasks.detail.approver', { name: task.assigneeName }) }}</span>
              <el-tag :type="getWorkflowStatusTagType(task.status)" size="small">
                {{ getWorkflowStatusLabel(task.status) }}
              </el-tag>
              <span v-if="task.handledAt" class="task-row__time">
                <!-- 处理时间：{time} -->
                {{ t('workflow.tasks.detail.handledAt', { time: formatDateTime(task.handledAt) }) }}
              </span>
            </div>
            <!-- 意见：{comment} -->
            <div v-if="task.comment" class="task-row__comment">{{ t('workflow.tasks.detail.commentPrefix', { comment: task.comment }) }}</div>
          </div>
        </template>

        <template v-if="props.showExecutionJson && listenerLogs.length > 0">
          <!-- 业务监听执行记录 -->
          <div class="section-title">{{ t('workflow.tasks.detail.listenerLogsTitle') }}</div>
          <InstanceListenerLogs
            :logs="listenerLogs"
            :retrying-id="retryingListenerId"
            @retry="handleRetryListenerLog"
            @reconciled="handleReconciledListenerLog"
          />
        </template>

        <template v-if="isPendingTask">
          <!-- 重新提交说明 / 审批意见 -->
          <div class="section-title">{{ isStartNodeTask ? t('workflow.tasks.detail.resubmitCommentTitle') : t('workflow.tasks.detail.approvalCommentTitle') }}</div>
          <!-- 请输入本次修改说明（选填） / 请输入审批意见（驳回时必填） -->
          <el-input
            v-model="comment"
            type="textarea"
            :rows="3"
            :placeholder="isStartNodeTask ? t('workflow.tasks.detail.resubmitCommentPlaceholder') : t('workflow.tasks.detail.approvalCommentPlaceholder')"
          />
        </template>
      </template>
    </div>

    <template v-if="isPendingTask" #footer>
      <div class="drawer-footer-bar">
        <div class="drawer-footer-bar__left">
          <AuthPermission v-if="!isStartNodeTask" perm="wf:task:handle">
            <!-- 转办 -->
            <el-button :icon="Switch" :disabled="!canSubmitHandle" @click="openAdvancedAction('TRANSFER')">{{ t('workflow.tasks.detail.transfer') }}</el-button>
            <!-- 加签 -->
            <el-button :icon="Plus" :disabled="!canSubmitHandle" @click="openAdvancedAction('ADD_SIGN')">{{ t('workflow.tasks.detail.addSign') }}</el-button>
          </AuthPermission>
        </div>
        <div class="drawer-footer-bar__right">
          <AuthPermission perm="wf:task:handle">
            <el-button
              v-if="!isStartNodeTask && returnableNodes.length > 0"
              type="danger"
              :icon="Close"
              :disabled="!canSubmitHandle"
              @click="openAdvancedAction('RETURN', comment)"
            >
              <!-- 驳回 -->
              {{ t('workflow.tasks.detail.reject') }}
            </el-button>
            <el-button type="primary" :icon="Check" :loading="isCurrentSubmitting" :disabled="!canSubmitHandle" @click="handleApprove">
              <!-- 重新提交 / 同意 -->
              {{ isStartNodeTask ? t('workflow.tasks.detail.resubmit') : t('workflow.tasks.detail.approve') }}
            </el-button>
          </AuthPermission>
        </div>
      </div>
    </template>

    <TaskAdvancedActionDialog
      ref="actionDialogRef"
      :active-task="activeTask"
      :returnable-nodes="returnableNodes"
      :reject-strategy="activeNodeRejectConfig.strategy"
      :selectable-node-ids="activeNodeRejectConfig.selectableNodeIds"
      @submitted="handleAdvancedSubmitted"
    />
  </CudxDrawer>
</template>

<style scoped>
.detail-container {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.detail-load-error {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.detail-load-error__actions {
  display: flex;
  justify-content: flex-end;
}

.error-text {
  color: #dc2626;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 6px;
}

.section-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cudx-text-heading);
  margin-top: 6px;
}

.section-header .section-title {
  margin-top: 0;
}

.form-card {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 16px 16px 2px;
  background: var(--cudx-bg-surface);
}

.task-row {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--cudx-bg-surface);
}

.task-row__main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 13px;
}

.task-row__time {
  margin-left: auto;
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.task-row__comment {
  margin-top: 6px;
  font-size: 12.5px;
  color: var(--cudx-text-secondary);
}

.drawer-footer-bar {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.drawer-footer-bar__left,
.drawer-footer-bar__right {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>

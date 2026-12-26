<script setup lang="ts">
import { computed, reactive, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Check, Close, Plus, Switch } from '@element-plus/icons-vue'
import {
  workflowApi,
  type FieldPermission,
  type WorkflowInstanceDetail,
  type WorkflowListenerLog,
  type WorkflowTask
} from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import { getWorkflowStatusLabel, getWorkflowStatusTagType } from '@/utils/workflowStatus'
import {
  buildInitialFormData,
  createEmptyFormSchema,
  flattenFormFields,
  parseFormSchema,
  type FormSchemaV2
} from '@/utils/workflowForm'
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

const visible = shallowRef(false)
const loading = shallowRef(false)
const submitting = shallowRef(false)
const detail = ref<WorkflowInstanceDetail | null>(null)
const activeTask = ref<WorkflowTask | null>(null)
const comment = shallowRef('')
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const fieldPermissions = ref<Record<string, FieldPermission>>({})
const editableFormData = reactive<Record<string, unknown>>({})
const formRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)
const actionDialogRef = ref<InstanceType<typeof TaskAdvancedActionDialog> | null>(null)
const listenerLogs = ref<WorkflowListenerLog[]>([])
const retryingListenerId = shallowRef<string | null>(null)

const parsedGraphNodes = computed<
  Array<{ id: string; type: string; label?: string; config?: Record<string, unknown> }>
>(() => {
  try {
    const parsed = JSON.parse(detail.value?.graphJson || '{}')
    return Array.isArray(parsed.nodes) ? parsed.nodes : []
  } catch {
    return []
  }
})

const activeNodeRejectConfig = computed(() => {
  const node = parsedGraphNodes.value.find((n) => n.id === activeTask.value?.nodeId)
  const cfg = node?.config || {}
  const rawStrategy = String(cfg.rejectStrategy || 'USER_SELECT').toUpperCase()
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
  const startNode = parsedGraphNodes.value.find((n) => n.type === 'START')

  if (strategy === 'START') {
    return startNode
      ? [{ nodeId: startNode.id, nodeName: startNode.label || t('workflow.definitions.nodeLabels.START'), nodeType: 'START' }]
      : []
  }

  if (strategy === 'PREVIOUS') {
    let prev: ReturnableNodeItem | null = null
    for (const exec of detail.value?.executions || []) {
      if (activeTask.value?.nodeExecutionId && exec.id === activeTask.value.nodeExecutionId) break
      if (exec.nodeId === currentId) continue
      if (exec.nodeType === 'START' || exec.nodeType === 'APPROVAL') {
        prev = { nodeId: exec.nodeId, nodeName: exec.nodeName, nodeType: exec.nodeType }
      }
    }
    if (prev) return [prev]
    return startNode
      ? [{ nodeId: startNode.id, nodeName: startNode.label || t('workflow.definitions.nodeLabels.START'), nodeType: 'START' }]
      : []
  }

  if (strategy === 'SPECIFIC') {
    const target = parsedGraphNodes.value.find((n) => n.id === targetNodeId && n.id !== currentId)
    return target
      ? [{ nodeId: target.id, nodeName: target.label || target.id, nodeType: target.type }]
      : []
  }

  const allowed = selectableNodeIds.length > 0 ? new Set(selectableNodeIds) : null
  const seen = new Set<string>()
  const list: ReturnableNodeItem[] = []
  for (const exec of detail.value?.executions || []) {
    if (exec.nodeId === currentId) continue
    if (exec.nodeType !== 'START' && exec.nodeType !== 'APPROVAL') continue
    if (allowed && !allowed.has(exec.nodeId)) continue
    if (!seen.has(exec.nodeId)) {
      seen.add(exec.nodeId)
      list.push({ nodeId: exec.nodeId, nodeName: exec.nodeName, nodeType: exec.nodeType })
    }
  }
  return list
})

const isPendingTask = computed(() => Boolean(activeTask.value && activeTask.value.status === 'PENDING'))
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
    return JSON.parse(detail.value?.instance?.formData || '{}')
  } catch {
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
      ElMessage.success(t('workflow.tasks.detail.listenerRetrySuccess', { ms: updated.durationMs }))
    } else {
      ElMessage.warning(
        t('workflow.tasks.detail.listenerRetryFailed', {
          error: updated.errorMessage || t('workflow.tasks.detail.unknownError')
        })
      )
    }
  } catch (err: unknown) {
    showApiError(err, t('workflow.tasks.detail.retryListenerFailed'))
  } finally {
    retryingListenerId.value = null
  }
}

async function open(instanceId: string, task?: WorkflowTask) {
  activeTask.value = task || null
  comment.value = ''
  detail.value = null
  listenerLogs.value = []
  fieldPermissions.value = {}
  formSchema.value = createEmptyFormSchema()
  for (const key of Object.keys(editableFormData)) {
    delete editableFormData[key]
  }
  visible.value = true
  loading.value = true
  try {
    const res = await workflowApi.getInstanceDetail(instanceId, task?.id)
    detail.value = res
    if (props.showExecutionJson) {
      workflowApi
        .listInstanceListenerLogs(instanceId)
        .then((logs) => {
          listenerLogs.value = logs || []
        })
        .catch(() => {
          listenerLogs.value = []
        })
    }
    formSchema.value = parseFormSchema(res.formSchema)
    fieldPermissions.value = res.fieldPermissions || {}
    let rawData: Record<string, unknown> = {}
    try {
      rawData = JSON.parse(res.instance.formData || '{}')
    } catch {
      rawData = {}
    }
    Object.assign(editableFormData, buildInitialFormData(formSchema.value, rawData))
  } catch (err: unknown) {
    showApiError(err, t('workflow.tasks.detail.loadFailed'))
  } finally {
    loading.value = false
  }
}

async function handleApprove() {
  if (!activeTask.value) return
  if (hasEditableFields.value) {
    const valid = await formRendererRef.value?.validate()
    if (valid === false) {
      ElMessage.warning(t('workflow.tasks.detail.fixEditableFormErrors'))
      return
    }
  }
  submitting.value = true
  try {
    await workflowApi.handleTask(activeTask.value.id, {
      action: 'APPROVE',
      comment: comment.value.trim(),
      formData: hasEditableFields.value ? { ...editableFormData } : undefined
    })
    ElMessage.success(isStartNodeTask.value ? t('workflow.tasks.detail.resubmitSuccess') : t('workflow.tasks.detail.approveSuccess'))
    visible.value = false
    emit('handled')
  } catch (err: unknown) {
    showApiError(err, isStartNodeTask.value ? t('workflow.tasks.detail.resubmitFailed') : t('workflow.tasks.detail.approveFailed'))
  } finally {
    submitting.value = false
  }
}

function handleAdvancedSubmitted() {
  visible.value = false
  emit('handled')
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="detail?.instance?.title || t('workflow.tasks.detail.defaultTitle')"
    size="920px"
  >
    <div v-loading="loading" class="detail-container">
      <template v-if="detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item :label="t('workflow.tasks.detail.flowName')">
            {{ detail.instance.flowName }} (v{{ detail.instance.version }})
          </el-descriptions-item>
          <el-descriptions-item :label="t('workflow.tasks.detail.currentStatus')">
            <el-tag :type="getWorkflowStatusTagType(detail.instance.status)" size="small">
              {{ getWorkflowStatusLabel(detail.instance.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item :label="t('workflow.tasks.detail.starter')">{{ detail.instance.starterName }}</el-descriptions-item>
          <el-descriptions-item :label="t('workflow.tasks.detail.startedAt')">{{ formatDateTime(detail.instance.startedAt) }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.instance.errorMessage" :label="t('workflow.tasks.detail.errorReason')" :span="2">
            <span class="error-text">{{ detail.instance.errorMessage }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-header">
          <span class="section-title">{{ t('workflow.tasks.detail.applicationForm') }}</span>
          <el-tag v-if="isPendingTask && isStartNodeTask" type="warning" size="small" effect="light">
            {{ t('workflow.tasks.detail.rejectedResubmitTip') }}
          </el-tag>
          <el-tag v-else-if="hasEditableFields" type="primary" size="small" effect="light">
            {{ t('workflow.tasks.detail.editableFieldsTip') }}
          </el-tag>
        </div>

        <div v-if="hasSchemaFields" class="form-card">
          <WorkflowFormRenderer
            ref="formRendererRef"
            :schema="formSchema"
            :model-value="editableFormData"
            :permissions="fieldPermissions"
            default-permission="READONLY"
            :readonly-all="!isPendingTask"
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
        <el-empty v-else :description="t('workflow.tasks.detail.noFormFields')" :image-size="48" />

        <div class="section-title">{{ t('workflow.tasks.detail.statusGraphTitle') }}</div>
        <WorkflowStatusGraph :graph-json="detail.graphJson" :executions="detail.executions" />

        <div class="section-title">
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
          <div class="section-title">{{ t('workflow.tasks.detail.approvalRecordsTitle') }}</div>
          <div v-for="task in detail.tasks" :key="task.id" class="task-row">
            <div class="task-row__main">
              <strong>{{ task.nodeName }}</strong>
              <span>{{ t('workflow.tasks.detail.approver', { name: task.assigneeName }) }}</span>
              <el-tag :type="getWorkflowStatusTagType(task.status)" size="small">
                {{ getWorkflowStatusLabel(task.status) }}
              </el-tag>
              <span v-if="task.handledAt" class="task-row__time">
                {{ t('workflow.tasks.detail.handledAt', { time: formatDateTime(task.handledAt) }) }}
              </span>
            </div>
            <div v-if="task.comment" class="task-row__comment">{{ t('workflow.tasks.detail.commentPrefix', { comment: task.comment }) }}</div>
          </div>
        </template>

        <template v-if="props.showExecutionJson && listenerLogs.length > 0">
          <div class="section-title">{{ t('workflow.tasks.detail.listenerLogsTitle') }}</div>
          <InstanceListenerLogs
            :logs="listenerLogs"
            :retrying-id="retryingListenerId"
            @retry="handleRetryListenerLog"
          />
        </template>

        <template v-if="isPendingTask">
          <div class="section-title">{{ isStartNodeTask ? t('workflow.tasks.detail.resubmitCommentTitle') : t('workflow.tasks.detail.approvalCommentTitle') }}</div>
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
            <el-button :icon="Switch" @click="actionDialogRef?.open('TRANSFER')">{{ t('workflow.tasks.detail.transfer') }}</el-button>
            <el-button :icon="Plus" @click="actionDialogRef?.open('ADD_SIGN')">{{ t('workflow.tasks.detail.addSign') }}</el-button>
          </AuthPermission>
        </div>
        <div class="drawer-footer-bar__right">
          <AuthPermission perm="wf:task:handle">
            <el-button
              v-if="!isStartNodeTask && returnableNodes.length > 0"
              type="danger"
              :icon="Close"
              @click="actionDialogRef?.open('RETURN', comment)"
            >
              {{ t('workflow.tasks.detail.reject') }}
            </el-button>
            <el-button type="primary" :icon="Check" :loading="submitting" @click="handleApprove">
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

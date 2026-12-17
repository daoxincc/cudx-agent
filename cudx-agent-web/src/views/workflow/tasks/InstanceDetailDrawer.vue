<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Check, Close, Plus, RefreshRight, Switch } from '@element-plus/icons-vue'
import {
  workflowApi,
  type FieldPermission,
  type WorkflowInstanceDetail,
  type WorkflowListenerLog,
  type WorkflowNodeExecution,
  type WorkflowTask
} from '../../../api/workflow'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import {
  buildInitialFormData,
  createEmptyFormSchema,
  flattenFormFields,
  parseFormSchema,
  type FormSchemaV2
} from '../../../utils/workflowForm'
import CudxDialog from '../../../components/CudxDialog.vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import BizUserSelector from '../../../components/BizUserSelector.vue'
import WorkflowFormRenderer from '../../../components/workflow/WorkflowFormRenderer.vue'
import WorkflowStatusGraph from '../../../components/workflow/WorkflowStatusGraph.vue'

interface FormChangeItem {
  field: string
  label: string
  oldValue: any
  newValue: any
}

interface FormChangeEntry {
  operatorName: string
  handledAt: string
  changes: FormChangeItem[]
}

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
  (e: 'handled'): void
}>()

const visible = ref(false)
const loading = ref(false)
const submitting = ref(false)
const detail = ref<WorkflowInstanceDetail | null>(null)
const activeTask = ref<WorkflowTask | null>(null)
const comment = ref('')
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const fieldPermissions = ref<Record<string, FieldPermission>>({})
const editableFormData = reactive<Record<string, any>>({})
const formRendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)
const listenerLogs = ref<WorkflowListenerLog[]>([])
const retryingListenerId = ref<string | null>(null)

const LISTENER_EVENT_LABEL: Record<string, string> = {
  NODE_ENTER: '节点进入前',
  NODE_COMPLETE: '节点完成后',
  TASK_CREATED: '待办生成时',
  TASK_APPROVED: '审批同意时',
  TASK_REJECTED: '审批驳回时'
}

async function handleRetryListenerLog(logItem: WorkflowListenerLog) {
  retryingListenerId.value = logItem.id
  try {
    const updated = await workflowApi.retryListenerLog(logItem.id)
    const idx = listenerLogs.value.findIndex((item) => item.id === logItem.id)
    if (idx >= 0) {
      listenerLogs.value.splice(idx, 1, updated)
    }
    if (updated.status === 'SUCCESS') {
      ElMessage.success(`监听重试成功（耗时 ${updated.durationMs}ms）`)
    } else {
      ElMessage.warning(`监听重试仍失败：${updated.errorMessage || '未知错误'}`)
    }
  } catch (err: any) {
    showApiError(err, '重试监听失败')
  } finally {
    retryingListenerId.value = null
  }
}

// 高级审批弹窗状态（转办 / 加签 / 退回）
const actionDialogVisible = ref(false)
const actionMode = ref<'TRANSFER' | 'ADD_SIGN' | 'RETURN'>('TRANSFER')
const actionSubmitting = ref(false)
const actionForm = reactive({
  userId: '' as string | null,
  userName: '',
  addSignMode: 'BEFORE' as 'BEFORE' | 'AFTER',
  targetNodeId: '',
  comment: ''
})

type RejectStrategy = 'START' | 'PREVIOUS' | 'SPECIFIC' | 'USER_SELECT'

const REJECT_STRATEGY_LABEL: Record<RejectStrategy, string> = {
  PREVIOUS: '驳回上一级',
  START: '驳回到起始节点',
  SPECIFIC: '驳回到指定节点',
  USER_SELECT: '用户自选'
}

const parsedGraphNodes = computed<
  Array<{ id: string; type: string; label?: string; config?: Record<string, any> }>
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

const isFixedRejectTarget = computed(() => activeNodeRejectConfig.value.strategy !== 'USER_SELECT')

const returnableNodes = computed(() => {
  const { strategy, targetNodeId, selectableNodeIds } = activeNodeRejectConfig.value
  const currentId = activeTask.value?.nodeId
  const startNode = parsedGraphNodes.value.find((n) => n.type === 'START')

  if (strategy === 'START') {
    return startNode
      ? [{ nodeId: startNode.id, nodeName: startNode.label || '开始', nodeType: 'START' }]
      : []
  }

  if (strategy === 'PREVIOUS') {
    let prev: { nodeId: string; nodeName: string; nodeType: string } | null = null
    for (const exec of detail.value?.executions || []) {
      if (activeTask.value?.nodeExecutionId && exec.id === activeTask.value.nodeExecutionId) break
      if (exec.nodeId === currentId) continue
      if (exec.nodeType === 'START' || exec.nodeType === 'APPROVAL') {
        prev = { nodeId: exec.nodeId, nodeName: exec.nodeName, nodeType: exec.nodeType }
      }
    }
    if (prev) return [prev]
    return startNode
      ? [{ nodeId: startNode.id, nodeName: startNode.label || '开始', nodeType: 'START' }]
      : []
  }

  if (strategy === 'SPECIFIC') {
    const target = parsedGraphNodes.value.find((n) => n.id === targetNodeId && n.id !== currentId)
    return target
      ? [{ nodeId: target.id, nodeName: target.label || target.id, nodeType: target.type }]
      : []
  }

  // USER_SELECT：仅允许本实例已走过的上游历史 START / APPROVAL 节点；若配置了范围则再取交集
  const allowed = selectableNodeIds.length > 0 ? new Set(selectableNodeIds) : null
  const seen = new Set<string>()
  const list: Array<{ nodeId: string; nodeName: string; nodeType: string }> = []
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

function openActionDialog(mode: 'TRANSFER' | 'ADD_SIGN' | 'RETURN') {
  actionMode.value = mode
  actionForm.userId = ''
  actionForm.userName = ''
  actionForm.addSignMode = 'BEFORE'
  actionForm.targetNodeId = returnableNodes.value[0]?.nodeId || ''
  actionForm.comment = mode === 'RETURN' ? comment.value.trim() : ''
  actionDialogVisible.value = true
}

function formatReturnNodeLabel(item: { nodeName: string; nodeType: string }) {
  if (item.nodeType === 'START') {
    return `${item.nodeName}（退回给发起人修改重提）`
  }
  return item.nodeName
}

function handleSelectUserChange(_val: any, selected: any) {
  actionForm.userName = selected?.nickname || selected?.username || ''
}

async function submitAdvancedAction() {
  if (!activeTask.value) return
  if (actionMode.value === 'TRANSFER') {
    if (!actionForm.userId) return ElMessage.warning('请选择转办接收人')
  } else if (actionMode.value === 'ADD_SIGN') {
    if (!actionForm.userId) return ElMessage.warning('请选择被加签人')
  } else if (actionMode.value === 'RETURN') {
    if (!actionForm.targetNodeId) return ElMessage.warning('请选择驳回退回的目标节点')
    if (!actionForm.comment.trim()) return ElMessage.warning('驳回时请填写驳回意见')
  }
  actionSubmitting.value = true
  try {
    if (actionMode.value === 'TRANSFER') {
      await workflowApi.transferTask(activeTask.value.id, {
        targetUserId: String(actionForm.userId),
        targetUserName: actionForm.userName,
        comment: actionForm.comment.trim()
      })
      ElMessage.success('任务已转办')
    } else if (actionMode.value === 'ADD_SIGN') {
      await workflowApi.addSignTask(activeTask.value.id, {
        mode: actionForm.addSignMode,
        userId: String(actionForm.userId),
        userName: actionForm.userName,
        comment: actionForm.comment.trim()
      })
      ElMessage.success(actionForm.addSignMode === 'BEFORE' ? '已发起前加签' : '已添加后加签')
    } else {
      await workflowApi.returnTask(activeTask.value.id, {
        targetNodeId: actionForm.targetNodeId,
        comment: actionForm.comment.trim()
      })
      const target = returnableNodes.value.find((item) => item.nodeId === actionForm.targetNodeId)
      ElMessage.success(
        target?.nodeType === 'START' ? '已驳回给发起人修改后重新提交' : '已驳回至目标节点'
      )
    }
    actionDialogVisible.value = false
    visible.value = false
    emit('handled')
  } catch (err: any) {
    showApiError(err, '操作提交失败')
  } finally {
    actionSubmitting.value = false
  }
}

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

const parsedRawFormData = computed<Record<string, any>>(() => {
  try {
    return JSON.parse(detail.value?.instance?.formData || '{}')
  } catch {
    return {}
  }
})

const STATUS_LABEL: Record<string, string> = {
  RUNNING: '执行中',
  WAITING_HUMAN: '待审批',
  WAITING: '等待审批',
  COMPLETED: '已完成',
  REJECTED: '已驳回',
  CANCELLED: '已终止',
  FAILED: '执行失败',
  PENDING: '待处理',
  WAITING_TURN: '待轮到',
  APPROVED: '已同意'
}

function statusTagType(status: string) {
  if (status === 'COMPLETED' || status === 'APPROVED') return 'success'
  if (status === 'WAITING_HUMAN' || status === 'WAITING' || status === 'PENDING') return 'warning'
  if (status === 'REJECTED' || status === 'FAILED') return 'danger'
  return 'info'
}

function parseOutputObject(raw?: string): Record<string, any> {
  if (!raw || raw === '{}') return {}
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? parsed : {}
  } catch {
    return {}
  }
}

function extractFormChanges(exec: WorkflowNodeExecution): FormChangeEntry[] {
  const obj = parseOutputObject(exec.outputData)
  return Array.isArray(obj.formChanges) ? (obj.formChanges as FormChangeEntry[]) : []
}

function formatNonChangeOutput(exec: WorkflowNodeExecution): string {
  const obj = parseOutputObject(exec.outputData)
  const rest = { ...obj }
  delete rest.formChanges
  if (Object.keys(rest).length === 0) return ''
  return JSON.stringify(rest, null, 2)
}

function formatChangeVal(val: any): string {
  if (val === undefined || val === null || val === '') return '（空）'
  if (Array.isArray(val)) return val.join('、')
  if (typeof val === 'boolean') return val ? '是' : '否'
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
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
    let rawData: Record<string, any> = {}
    try {
      rawData = JSON.parse(res.instance.formData || '{}')
    } catch {
      rawData = {}
    }
    Object.assign(editableFormData, buildInitialFormData(formSchema.value, rawData))
  } catch (err: any) {
    showApiError(err, '加载流程详情失败')
  } finally {
    loading.value = false
  }
}

async function handleApprove() {
  if (!activeTask.value) return
  if (hasEditableFields.value) {
    const valid = await formRendererRef.value?.validate()
    if (valid === false) {
      ElMessage.warning('请先修正当前节点可修改表单字段的校验错误')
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
    ElMessage.success(isStartNodeTask.value ? '已修改并重新提交流程' : '已同意并推进流程')
    visible.value = false
    emit('handled')
  } catch (err: any) {
    showApiError(err, isStartNodeTask.value ? '重新提交失败' : '审批提交失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="detail?.instance?.title || '流程实例详情'"
    size="820px"
  >
    <div v-loading="loading" class="detail-container">
      <template v-if="detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="流程名称">{{ detail.instance.flowName }} (v{{ detail.instance.version }})</el-descriptions-item>
          <el-descriptions-item label="当前状态">
            <el-tag :type="statusTagType(detail.instance.status)" size="small">
              {{ STATUS_LABEL[detail.instance.status] || detail.instance.status }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="发起人">{{ detail.instance.starterName }}</el-descriptions-item>
          <el-descriptions-item label="发起时间">{{ formatDateTime(detail.instance.startedAt) }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.instance.errorMessage" label="说明 / 原因" :span="2">
            <span style="color: #dc2626">{{ detail.instance.errorMessage }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-header">
          <span class="section-title">申请表单</span>
          <el-tag v-if="isPendingTask && isStartNodeTask" type="warning" size="small" effect="light">
            当前流程已被驳回，请修改申请表单后重新提交
          </el-tag>
          <el-tag v-else-if="hasEditableFields" type="primary" size="small" effect="light">
            当前审批节点包含可修改字段，提交审批时将同步保存并记录变更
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
        <el-empty v-else description="无表单字段" :image-size="48" />

        <div class="section-title">流程实时状态图</div>
        <WorkflowStatusGraph :graph-json="detail.graphJson" :executions="detail.executions" />

        <div class="section-title">
          {{ props.showExecutionJson ? '节点执行轨迹（含输出 JSON 与表单修改留痕）' : '节点执行轨迹' }}
        </div>
        <el-timeline>
          <el-timeline-item
            v-for="exec in detail.executions"
            :key="exec.id"
            :type="statusTagType(exec.status) as any"
            :timestamp="`${formatDateTime(exec.startedAt)} · 耗时 ${exec.durationMs}ms`"
          >
            <div class="exec-card">
              <div class="exec-card__header">
                <strong>{{ exec.nodeName }}</strong>
                <el-tag size="small" effect="plain">{{ exec.nodeType }}</el-tag>
                <el-tag :type="statusTagType(exec.status)" size="small">
                  {{ STATUS_LABEL[exec.status] || exec.status }}
                </el-tag>
              </div>

              <!-- 表单字段变更留痕（仅流程监控管理视图展示） -->
              <template v-if="props.showExecutionJson">
                <div
                  v-for="(entry, eIdx) in extractFormChanges(exec)"
                  :key="eIdx"
                  class="change-audit-box"
                >
                  <div class="change-audit-box__title">
                    表单修改留痕 · {{ entry.operatorName }}（{{ formatDateTime(entry.handledAt) }}）
                  </div>
                  <div v-for="(chg, cIdx) in entry.changes" :key="cIdx" class="change-audit-row">
                    <span class="change-field">{{ chg.label || chg.field }}：</span>
                    <span class="change-old">{{ formatChangeVal(chg.oldValue) }}</span>
                    <span class="change-arrow">→</span>
                    <span class="change-new">{{ formatChangeVal(chg.newValue) }}</span>
                  </div>
                </div>

                <pre v-if="formatNonChangeOutput(exec)" class="exec-json">{{ formatNonChangeOutput(exec) }}</pre>
              </template>
              <div v-if="exec.errorMessage" class="exec-error">{{ exec.errorMessage }}</div>
            </div>
          </el-timeline-item>
        </el-timeline>

        <template v-if="detail.tasks.length > 0">
          <div class="section-title">人工审批记录</div>
          <div v-for="task in detail.tasks" :key="task.id" class="task-row">
            <div class="task-row__main">
              <strong>{{ task.nodeName }}</strong>
              <span>审批人：{{ task.assigneeName }}</span>
              <el-tag :type="statusTagType(task.status)" size="small">
                {{ STATUS_LABEL[task.status] || task.status }}
              </el-tag>
            </div>
            <div v-if="task.comment" class="task-row__comment">意见：{{ task.comment }}</div>
          </div>
        </template>

        <template v-if="props.showExecutionJson && listenerLogs.length > 0">
          <div class="section-title">业务监听执行记录</div>
          <div v-for="item in listenerLogs" :key="item.id" class="listener-log-card">
            <div class="listener-log-card__top">
              <div class="listener-log-card__meta">
                <strong>{{ item.nodeName || item.nodeId }}</strong>
                <el-tag size="small" type="primary" effect="plain">
                  {{ LISTENER_EVENT_LABEL[item.eventType] || item.eventType }}
                </el-tag>
                <el-tag size="small" :type="item.status === 'SUCCESS' ? 'success' : 'danger'">
                  {{ item.status === 'SUCCESS' ? '成功' : '失败' }}
                </el-tag>
                <el-tag size="small" type="info" effect="plain">
                  {{ item.execMode === 'SYNC' ? '同步' : '异步' }} · {{ item.durationMs }}ms
                </el-tag>
                <span v-if="item.retryCount > 0" class="listener-retry-badge">已重试 {{ item.retryCount }} 次</span>
              </div>
              <el-button
                v-if="item.status === 'FAILED'"
                size="small"
                type="warning"
                link
                :icon="RefreshRight"
                :loading="retryingListenerId === item.id"
                @click="handleRetryListenerLog(item)"
              >
                重试
              </el-button>
            </div>
            <div class="listener-log-card__target">
              目标：
              <span v-if="item.targetType === 'INTEGRATION'">外部接口 [{{ item.endpointCode }}]</span>
              <span v-else>内部服务 [{{ item.targetService }} :: {{ item.handlerCode }}]</span>
              · {{ formatDateTime(item.createdAt) }}
            </div>
            <div v-if="item.errorMessage" class="exec-error">{{ item.errorMessage }}</div>
          </div>
        </template>

        <template v-if="isPendingTask">
          <div class="section-title">{{ isStartNodeTask ? '重新提交说明' : '审批意见' }}</div>
          <el-input
            v-model="comment"
            type="textarea"
            :rows="3"
            :placeholder="isStartNodeTask ? '请输入本次修改说明（选填）' : '请输入审批意见（驳回时必填）'"
          />
        </template>
      </template>
    </div>

    <template v-if="isPendingTask" #footer>
      <div class="drawer-footer-bar">
        <div class="drawer-footer-bar__left">
          <AuthPermission v-if="!isStartNodeTask" perm="wf:task:handle">
            <el-button :icon="Switch" @click="openActionDialog('TRANSFER')">转办</el-button>
            <el-button :icon="Plus" @click="openActionDialog('ADD_SIGN')">加签</el-button>
          </AuthPermission>
        </div>
        <div class="drawer-footer-bar__right">
          <AuthPermission perm="wf:task:handle">
            <el-button
              v-if="!isStartNodeTask && returnableNodes.length > 0"
              type="danger"
              :icon="Close"
              @click="openActionDialog('RETURN')"
            >
              驳回
            </el-button>
            <el-button type="primary" :icon="Check" :loading="submitting" @click="handleApprove">
              {{ isStartNodeTask ? '重新提交' : '同意' }}
            </el-button>
          </AuthPermission>
        </div>
      </div>
    </template>

    <CudxDialog
      v-model="actionDialogVisible"
      :title="actionMode === 'TRANSFER' ? '转办审批任务' : actionMode === 'ADD_SIGN' ? '任务加签' : '驳回至指定节点'"
      width="480px"
    >
      <el-form label-width="96px">
        <el-form-item v-if="actionMode === 'ADD_SIGN'" label="加签方式">
          <el-radio-group v-model="actionForm.addSignMode">
            <el-radio value="BEFORE">前加签（先由对方审，再回到我）</el-radio>
            <el-radio value="AFTER">后加签（我通过后再由对方审）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="actionMode === 'TRANSFER' || actionMode === 'ADD_SIGN'" label="目标人员">
          <BizUserSelector
            v-model="actionForm.userId"
            placeholder="请选择人员"
            @change="handleSelectUserChange"
          />
        </el-form-item>
        <el-form-item v-if="actionMode === 'RETURN'" label="驳回目标" required>
          <template v-if="isFixedRejectTarget">
            <div class="fixed-reject-target">
              <el-tag type="warning" effect="light">
                {{ returnableNodes[0] ? formatReturnNodeLabel(returnableNodes[0]) : '未配置目标节点' }}
              </el-tag>
              <span class="fixed-reject-hint">
                策略：{{ REJECT_STRATEGY_LABEL[activeNodeRejectConfig.strategy] }}
              </span>
            </div>
          </template>
          <template v-else>
            <el-select v-model="actionForm.targetNodeId" style="width: 100%" placeholder="选择要退回的节点">
              <el-option
                v-for="item in returnableNodes"
                :key="item.nodeId"
                :label="formatReturnNodeLabel(item)"
                :value="item.nodeId"
              />
            </el-select>
            <div
              v-if="activeNodeRejectConfig.selectableNodeIds.length > 0"
              class="fixed-reject-hint"
              style="margin-top: 4px"
            >
              已按节点配置限定可选驳回范围
            </div>
          </template>
        </el-form-item>
        <el-form-item :label="actionMode === 'RETURN' ? '驳回意见' : '说明意见'" :required="actionMode === 'RETURN'">
          <el-input
            v-model="actionForm.comment"
            type="textarea"
            :rows="3"
            :placeholder="actionMode === 'RETURN' ? '必填，请输入驳回原因' : '选填，填写操作原因'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="actionDialogVisible = false">取消</el-button>
        <el-button
          :type="actionMode === 'RETURN' ? 'danger' : 'primary'"
          :loading="actionSubmitting"
          @click="submitAdvancedAction"
        >
          {{ actionMode === 'RETURN' ? '确认驳回' : '确认提交' }}
        </el-button>
      </template>
    </CudxDialog>
  </CudxDrawer>
</template>

<style scoped>
.detail-container {
  display: flex;
  flex-direction: column;
  gap: 14px;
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
  color: #1e293b;
  margin-top: 6px;
}

.section-header .section-title {
  margin-top: 0;
}

.form-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 16px 16px 2px;
  background: #ffffff;
}

.exec-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  background: #f8fafc;
}

.exec-card__header {
  display: flex;
  align-items: center;
  gap: 8px;
}

.change-audit-box {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 6px;
  background: #fffbeb;
  border: 1px solid #fde68a;
}

.change-audit-box__title {
  font-size: 12px;
  font-weight: 600;
  color: #92400e;
  margin-bottom: 4px;
}

.change-audit-row {
  font-size: 12px;
  line-height: 1.6;
  color: #334155;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.change-field {
  font-weight: 600;
}

.change-old {
  color: #64748b;
  text-decoration: line-through;
}

.change-arrow {
  color: #94a3b8;
}

.change-new {
  color: #059669;
  font-weight: 600;
}

.exec-json {
  margin: 8px 0 0;
  padding: 8px 10px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 12px;
  overflow-x: auto;
  line-height: 1.5;
}

.exec-error {
  margin-top: 6px;
  color: #dc2626;
  font-size: 12.5px;
}

.task-row {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  background: #ffffff;
}

.task-row__main {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
}

.task-row__comment {
  margin-top: 6px;
  font-size: 12.5px;
  color: #475569;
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

.fixed-reject-target {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.fixed-reject-hint {
  font-size: 12px;
  color: #64748b;
}

.listener-log-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  background: #ffffff;
}

.listener-log-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.listener-log-card__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.listener-log-card__target {
  margin-top: 6px;
  font-size: 12px;
  color: #64748b;
}

.listener-retry-badge {
  font-size: 12px;
  color: #d97706;
}
</style>

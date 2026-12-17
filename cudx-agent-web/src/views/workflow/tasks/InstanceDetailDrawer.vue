<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Check, Close } from '@element-plus/icons-vue'
import {
  workflowApi,
  type FieldPermission,
  type WorkflowInstanceDetail,
  type WorkflowNodeExecution,
  type WorkflowTask
} from '../../../api/workflow'
import { showApiError } from '../../../utils/http'
import {
  buildInitialFormData,
  createEmptyFormSchema,
  flattenFormFields,
  parseFormSchema,
  type FormSchemaV2
} from '../../../utils/workflowForm'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import WorkflowFormRenderer from '../../../components/workflow/WorkflowFormRenderer.vue'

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

const isPendingTask = computed(() => Boolean(activeTask.value && activeTask.value.status === 'PENDING'))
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

async function handleDecision(action: 'APPROVE' | 'REJECT') {
  if (!activeTask.value) return
  if (action === 'APPROVE' && hasEditableFields.value) {
    const valid = await formRendererRef.value?.validate()
    if (valid === false) {
      ElMessage.warning('请先修正当前节点可修改表单字段的校验错误')
      return
    }
  }
  if (action === 'REJECT' && !comment.value.trim()) {
    return ElMessage.warning('驳回时请填写审批意见')
  }
  submitting.value = true
  try {
    await workflowApi.handleTask(activeTask.value.id, {
      action,
      comment: comment.value.trim(),
      formData: hasEditableFields.value ? { ...editableFormData } : undefined
    })
    ElMessage.success(action === 'APPROVE' ? '已同意并推进流程' : '已驳回该流程')
    visible.value = false
    emit('handled')
  } catch (err: any) {
    showApiError(err, '审批提交失败')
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
          <el-descriptions-item label="发起时间">{{ detail.instance.startedAt }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.instance.errorMessage" label="说明 / 原因" :span="2">
            <span style="color: #dc2626">{{ detail.instance.errorMessage }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-header">
          <span class="section-title">申请表单</span>
          <el-tag v-if="hasEditableFields" type="primary" size="small" effect="light">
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

        <div class="section-title">节点执行轨迹（含 AI 推理输出与表单修改留痕）</div>
        <el-timeline>
          <el-timeline-item
            v-for="exec in detail.executions"
            :key="exec.id"
            :type="statusTagType(exec.status) as any"
            :timestamp="`${exec.startedAt} · 耗时 ${exec.durationMs}ms`"
          >
            <div class="exec-card">
              <div class="exec-card__header">
                <strong>{{ exec.nodeName }}</strong>
                <el-tag size="small" effect="plain">{{ exec.nodeType }}</el-tag>
                <el-tag :type="statusTagType(exec.status)" size="small">
                  {{ STATUS_LABEL[exec.status] || exec.status }}
                </el-tag>
              </div>

              <!-- 表单字段变更留痕 -->
              <div
                v-for="(entry, eIdx) in extractFormChanges(exec)"
                :key="eIdx"
                class="change-audit-box"
              >
                <div class="change-audit-box__title">
                  表单修改留痕 · {{ entry.operatorName }}（{{ entry.handledAt }}）
                </div>
                <div v-for="(chg, cIdx) in entry.changes" :key="cIdx" class="change-audit-row">
                  <span class="change-field">{{ chg.label || chg.field }}：</span>
                  <span class="change-old">{{ formatChangeVal(chg.oldValue) }}</span>
                  <span class="change-arrow">→</span>
                  <span class="change-new">{{ formatChangeVal(chg.newValue) }}</span>
                </div>
              </div>

              <pre v-if="formatNonChangeOutput(exec)" class="exec-json">{{ formatNonChangeOutput(exec) }}</pre>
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

        <template v-if="isPendingTask">
          <div class="section-title">审批意见</div>
          <el-input v-model="comment" type="textarea" :rows="3" placeholder="请输入审批意见（驳回必填）" />
        </template>
      </template>
    </div>

    <template v-if="isPendingTask" #footer>
      <AuthPermission perm="wf:task:handle">
        <el-button type="danger" :icon="Close" :loading="submitting" @click="handleDecision('REJECT')">
          驳回
        </el-button>
        <el-button type="primary" :icon="Check" :loading="submitting" @click="handleDecision('APPROVE')">
          同意
        </el-button>
      </AuthPermission>
    </template>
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
</style>

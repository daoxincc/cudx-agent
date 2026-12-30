<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { CircleCheck, RefreshRight } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowListenerLog } from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import { useDict } from '@/composables/useDict'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxDialog from '@/components/CudxDialog.vue'

defineProps<{
  logs: WorkflowListenerLog[]
  retryingId: string | null
}>()

const emit = defineEmits<{
  retry: [logItem: WorkflowListenerLog]
  reconciled: [logItem: WorkflowListenerLog]
}>()

const { t } = useI18n()
const { getLabel: getDictLabel } = useDict('wf_listener_exec_mode')

const reconcileVisible = ref(false)
const reconciling = ref(false)
const activeReconcileLog = ref<WorkflowListenerLog | null>(null)
const reconcileForm = reactive<{
  outcome: 'SUCCESS' | 'FAILED'
  variablesJson: string
  remark: string
}>({
  outcome: 'SUCCESS',
  variablesJson: '',
  remark: ''
})

function getStatusTagType(status: WorkflowListenerLog['status']): 'success' | 'warning' | 'danger' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'IN_PROGRESS') return 'warning'
  return 'danger'
}

function getStatusLabel(status: WorkflowListenerLog['status']): string {
  if (status === 'SUCCESS') {
    // 成功
    return t('workflow.tasks.listener.success')
  }
  if (status === 'IN_PROGRESS') {
    // 待核实
    return t('workflow.tasks.listener.inProgress')
  }
  // 失败
  return t('workflow.tasks.listener.failed')
}

function openReconcileDialog(logItem: WorkflowListenerLog) {
  activeReconcileLog.value = logItem
  reconcileForm.outcome = 'SUCCESS'
  reconcileForm.variablesJson = ''
  reconcileForm.remark = ''
  reconcileVisible.value = true
}

async function handleSubmitReconcile() {
  if (!activeReconcileLog.value) return
  let parsedVariables: Record<string, unknown> | undefined
  if (reconcileForm.outcome === 'SUCCESS' && reconcileForm.variablesJson.trim()) {
    try {
      const parsed: unknown = JSON.parse(reconcileForm.variablesJson.trim())
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        // 回写变量必须为合法的 JSON 对象
        ElMessage.warning(t('workflow.tasks.listener.reconcileVariablesInvalidJson'))
        return
      }
      parsedVariables = parsed as Record<string, unknown>
    } catch {
      // 回写变量必须为合法的 JSON 对象
      ElMessage.warning(t('workflow.tasks.listener.reconcileVariablesInvalidJson'))
      return
    }
  }
  reconciling.value = true
  try {
    const updated = await workflowApi.reconcileListenerLog(activeReconcileLog.value.id, {
      outcome: reconcileForm.outcome,
      variables: parsedVariables,
      remark: reconcileForm.remark.trim() || undefined
    })
    // 人工核实结果已登记
    ElMessage.success(t('workflow.tasks.listener.reconcileDone'))
    reconcileVisible.value = false
    emit('reconciled', updated)
  } catch (err: unknown) {
    // 提交人工核实失败
    showApiError(err, t('workflow.tasks.listener.reconcileError'))
  } finally {
    reconciling.value = false
  }
}
</script>

<template>
  <div class="listener-log-list">
    <div v-for="item in logs" :key="item.id" class="listener-log-card">
      <div class="listener-log-card__top">
        <div class="listener-log-card__meta">
          <strong>{{ item.nodeName || item.nodeId }}</strong>
          <BizDictTag code="wf_listener_event" :value="item.eventType" effect="plain" />
          <el-tag size="small" :type="getStatusTagType(item.status)">
            {{ getStatusLabel(item.status) }}
          </el-tag>
          <el-tag size="small" type="info" effect="plain">
            {{ getDictLabel('wf_listener_exec_mode', item.execMode) }} · {{ item.durationMs }}ms
          </el-tag>
          <span v-if="item.retryCount > 0" class="listener-retry-badge">
            <!-- 已重试 {count} 次 -->
            {{ t('workflow.tasks.listener.retriedCount', { count: item.retryCount }) }}
          </span>
        </div>
        <div class="listener-log-card__actions">
          <el-button
            v-if="item.status === 'FAILED'"
            size="small"
            type="warning"
            link
            :icon="RefreshRight"
            :loading="retryingId === item.id"
            @click="emit('retry', item)"
          >
            <!-- 重试 -->
            {{ t('workflow.tasks.listener.retry') }}
          </el-button>
          <AuthPermission v-if="item.status === 'IN_PROGRESS'" code="workflow:action:reconcile">
            <el-button
              size="small"
              type="primary"
              link
              :icon="CircleCheck"
              @click="openReconcileDialog(item)"
            >
              <!-- 人工核实 -->
              {{ t('workflow.tasks.listener.reconcile') }}
            </el-button>
          </AuthPermission>
        </div>
      </div>
      <div class="listener-log-card__target">
        <!-- 目标： -->
        {{ t('workflow.tasks.listener.targetPrefix') }}
        <!-- 外部接口 [{code}] -->
        <span v-if="item.targetType === 'INTEGRATION'">{{ t('workflow.tasks.listener.externalEndpoint', { code: item.endpointCode }) }}</span>
        <!-- 内部服务 [{service} :: {handler}] -->
        <span v-else>{{ t('workflow.tasks.listener.internalService', { service: item.targetService, handler: item.handlerCode }) }}</span>
        · {{ formatDateTime(item.createdAt) }}
      </div>
      <div v-if="item.errorMessage" class="listener-log-card__error">{{ item.errorMessage }}</div>
    </div>

    <!-- 监听器结果人工核实对账 -->
    <CudxDialog
      v-model="reconcileVisible"
      :title="t('workflow.tasks.listener.reconcileTitle')"
      width="520px"
    >
      <el-form label-position="top" size="default">
        <!-- 核实结论 -->
        <el-form-item :label="t('workflow.tasks.listener.reconcileOutcome')" required>
          <el-radio-group v-model="reconcileForm.outcome" class="reconcile-radio-group">
            <!-- 外部已生效（登记为成功） -->
            <el-radio value="SUCCESS">{{ t('workflow.tasks.listener.reconcileSuccess') }}</el-radio>
            <!-- 外部未生效（登记为失败，允许重调） -->
            <el-radio value="FAILED">{{ t('workflow.tasks.listener.reconcileFailed') }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <!-- 回写变量（可选 JSON） -->
        <el-form-item v-if="reconcileForm.outcome === 'SUCCESS'" :label="t('workflow.tasks.listener.reconcileVariables')">
          <!-- 例如：{"receiptNo": "EXT-001"} -->
          <el-input
            v-model="reconcileForm.variablesJson"
            type="textarea"
            :rows="3"
            :placeholder="t('workflow.tasks.listener.reconcileVariablesPlaceholder')"
          />
        </el-form-item>
        <!-- 核实备注 -->
        <el-form-item :label="t('workflow.tasks.listener.reconcileRemark')">
          <!-- 请填写人工核实依据或外部单号说明 -->
          <el-input
            v-model="reconcileForm.remark"
            type="textarea"
            :rows="2"
            :placeholder="t('workflow.tasks.listener.reconcileRemarkPlaceholder')"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reconcileVisible = false">
          <!-- 取消 -->
          {{ t('common.cancel') }}
        </el-button>
        <el-button type="primary" :loading="reconciling" @click="handleSubmitReconcile">
          <!-- 确认核实 -->
          {{ t('workflow.tasks.listener.reconcileSubmit') }}
        </el-button>
      </template>
    </CudxDialog>
  </div>
</template>

<style scoped>
.listener-log-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.listener-log-card {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--cudx-bg-surface);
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

.listener-log-card__actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.listener-log-card__target {
  margin-top: 6px;
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.listener-retry-badge {
  font-size: 12px;
  color: #d97706;
}

.listener-log-card__error {
  margin-top: 6px;
  color: #dc2626;
  font-size: 12.5px;
}

.reconcile-radio-group {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}
</style>

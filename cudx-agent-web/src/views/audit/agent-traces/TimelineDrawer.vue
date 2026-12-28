<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { Monitor, View, WarningFilled } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { fetchSessionAuditTimeline, type AgentTraceAuditItem } from '@/api/audit'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'
import {
  formatCostCny,
  formatLatency,
  groupAuditStepsByTurn,
  type AuditTurnGroup
} from './auditTraceUtils'

const emit = defineEmits<{
  inspectStep: [step: AgentTraceAuditItem, peerSteps: AgentTraceAuditItem[]]
  openWaterfall: [runId?: string | null, traceId?: string | null]
}>()

const { t } = useI18n()

const visible = ref(false)
const loading = ref(false)
const sessionId = ref('')
const items = ref<AgentTraceAuditItem[]>([])

const turns = computed<AuditTurnGroup[]>(() => groupAuditStepsByTurn(items.value, 'asc'))

const sessionSummary = computed(() => {
  let totalTokens = 0
  let totalCost = 0
  let blockedCount = 0
  let failedCount = 0
  for (const item of items.value) {
    totalTokens += Number(item.totalTokens || 0)
    totalCost += Number(item.estimatedCost || 0)
    if (item.blocked) blockedCount += 1
    if (item.status === 'FAILED' || item.status === 'ERROR') failedCount += 1
  }
  return {
    turnCount: turns.value.length,
    stepCount: items.value.length,
    totalTokens,
    totalCost,
    blockedCount,
    failedCount
  }
})

async function open(targetSessionId?: string | null) {
  if (!targetSessionId) return
  sessionId.value = targetSessionId
  visible.value = true
  loading.value = true
  try {
    items.value = await fetchSessionAuditTimeline(targetSessionId)
  } catch (err: unknown) {
    // 加载会话全链路轨迹失败
    showApiError(err, t('ops.audit.agentTraces.timelineLoadFailed'))
  } finally {
    loading.value = false
  }
}

function handleInspect(turn: AuditTurnGroup, step: AgentTraceAuditItem) {
  emit('inspectStep', step, turn.steps)
}

function handleOpenWaterfall(turn: AuditTurnGroup) {
  visible.value = false
  emit('openWaterfall', turn.turnId, turn.traceId)
}

defineExpose({ open })
</script>

<template>
  <!-- 会话全链路审计轨迹 ({sessionId}) -->
  <CudxDrawer v-model="visible" :title="t('ops.audit.agentTraces.timelineTitle', { sessionId })" size="780px">
    <div v-loading="loading" class="timeline-shell">
      <!-- 会话合规摘要条 -->
      <div v-if="items.length > 0" class="session-summary-bar">
        <div class="sum-item">
          <!-- 对话轮次 / 步骤 -->
          <span class="sum-label">{{ t('ops.audit.agentTraces.sessionTurnsSteps') }}</span>
          <span class="sum-val">{{ sessionSummary.turnCount }} / {{ sessionSummary.stepCount }}</span>
        </div>
        <div class="sum-item">
          <!-- 累计 Token / 费用 -->
          <span class="sum-label">{{ t('ops.audit.agentTraces.colTokenAndCost') }}</span>
          <span class="sum-val">{{ sessionSummary.totalTokens.toLocaleString() }} · {{ formatCostCny(sessionSummary.totalCost) }}</span>
        </div>
        <div class="sum-item">
          <!-- 拦截 / 失败 -->
          <span class="sum-label">{{ t('ops.audit.agentTraces.sessionRiskCount') }}</span>
          <span class="sum-val" :class="{ 'is-danger': sessionSummary.blockedCount + sessionSummary.failedCount > 0 }">
            {{ sessionSummary.blockedCount }} / {{ sessionSummary.failedCount }}
          </span>
        </div>
      </div>

      <!-- 按轮次分组回放 -->
      <div v-if="turns.length > 0" class="turns-list">
        <div v-for="(turn, idx) in turns" :key="turn.turnKey" class="turn-card">
          <div class="turn-header">
            <div class="turn-header-left">
              <!-- 第 {index} 轮 -->
              <span class="turn-index">{{ t('ops.audit.agentTraces.turnIndexLabel', { index: idx + 1 }) }}</span>
              <span class="turn-time">{{ formatDateTime(turn.startedAt) }}</span>
              <BizDictTag code="audit_risk_level" :value="turn.highestRiskLevel" size="small" />
              <BizDictTag code="audit_trace_status" :value="turn.overallStatus" size="small" />
            </div>
            <div class="turn-header-right">
              <span class="turn-meta">
                {{ formatLatency(turn.totalLatencyMs) }}
                <template v-if="turn.totalTokens > 0">· {{ turn.totalTokens.toLocaleString() }} tok</template>
              </span>
              <el-button
                v-if="turn.turnId || turn.traceId"
                type="primary"
                link
                size="small"
                :icon="Monitor"
                @click="handleOpenWaterfall(turn)"
              >
                <!-- 瀑布 -->
                {{ t('ops.audit.agentTraces.waterfallBtn') }}
              </el-button>
            </div>
          </div>

          <div v-if="turn.inputSummary" class="turn-prompt">
            <!-- 问 -->
            <span class="prompt-tag">{{ t('ops.audit.agentTraces.badgeQuestion') }}</span>
            <span>{{ turn.inputSummary }}</span>
          </div>

          <el-timeline class="turn-timeline">
            <el-timeline-item
              v-for="step in turn.steps"
              :key="step.id"
              :timestamp="formatDateTime(step.createdAt)"
              :type="step.blocked || step.status === 'FAILED' ? 'danger' : step.stepType === 'LLM_CALL' ? 'primary' : 'success'"
              placement="top"
            >
              <div class="step-card">
                <div class="step-head">
                  <div class="step-head-left">
                    <BizDictTag code="audit_agent_event_type" :value="step.stepType" size="small" />
                    <span class="step-meta">{{ step.toolName || step.modelName || step.agentName || '-' }}</span>
                    <span v-if="step.latencyMs" class="step-meta">{{ formatLatency(step.latencyMs) }}</span>
                  </div>
                  <!-- 存证详情 -->
                  <el-button type="primary" link size="small" :icon="View" @click="handleInspect(turn, step)">
                    {{ t('ops.audit.agentTraces.evidenceBtn') }}
                  </el-button>
                </div>

                <div v-if="step.guardrailDetail || step.errorMessage" class="step-danger">
                  <el-icon><WarningFilled /></el-icon>
                  <span>{{ step.guardrailDetail || step.errorMessage }}</span>
                </div>
                <div v-if="step.outputSummary" class="step-text">
                  <!-- 输出： -->
                  <strong>{{ t('ops.audit.agentTraces.timelineOutputLabel') }}</strong>{{ step.outputSummary }}
                </div>
              </div>
            </el-timeline-item>
          </el-timeline>
        </div>
      </div>

      <!-- 暂无该会话的审计轨迹 -->
      <el-empty v-else :description="t('ops.audit.agentTraces.timelineEmpty')" />
    </div>

    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.timeline-shell {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.session-summary-bar {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
}

.sum-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.sum-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.sum-val {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  font-variant-numeric: tabular-nums;
}

.sum-val.is-danger {
  color: var(--el-color-danger);
}

.turns-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.turn-card {
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-bg-color);
}

.turn-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.turn-header-left,
.turn-header-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.turn-index {
  font-size: 13px;
  font-weight: 700;
  color: var(--el-color-primary);
}

.turn-time,
.turn-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.turn-prompt {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 8px 10px;
  margin-bottom: 12px;
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
  font-size: 13px;
  color: var(--el-text-color-primary);
  line-height: 1.5;
  word-break: break-word;
}

.prompt-tag {
  flex-shrink: 0;
  padding: 0 5px;
  height: 18px;
  line-height: 18px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 600;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.turn-timeline {
  padding-left: 6px;
}

.step-card {
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-blank);
}

.step-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}

.step-head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.step-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.step-danger {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--el-color-danger);
  font-size: 12px;
  margin-bottom: 4px;
}

.step-text {
  font-size: 12px;
  color: var(--el-text-color-regular);
  line-height: 1.5;
  word-break: break-word;
}
</style>

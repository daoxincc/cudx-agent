<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { Connection, Monitor, WarningFilled } from '@element-plus/icons-vue'
import type { AgentTraceAuditItem } from '@/api/audit'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import { formatDateTime } from '@/utils/date'
import { formatCostCny, formatLatency, type AuditTurnGroup } from './auditTraceUtils'

defineProps<{
  rows: AuditTurnGroup[]
}>()

const emit = defineEmits<{
  openDetail: [turn: AuditTurnGroup, step?: AgentTraceAuditItem]
  openTimeline: [sessionId: string]
  openWaterfall: [runId?: string | null, traceId?: string | null]
}>()

const { t } = useI18n()
</script>

<template>
  <el-table
    :data="rows"
    row-key="turnKey"
    height="100%"
    stripe
    class="audit-table"
  >
    <el-table-column type="expand" width="38">
      <template #default="{ row }">
        <div class="turn-expand-box">
          <div
            v-for="step in row.steps"
            :key="step.id"
            class="expand-step-row"
            @click="emit('openDetail', row, step)"
          >
            <span class="expand-step-time">{{ formatDateTime(step.createdAt) }}</span>
            <BizDictTag code="audit_agent_event_type" :value="step.stepType" size="small" />
            <span class="expand-step-actor">{{ step.toolName || step.modelName || step.agentName || '-' }}</span>
            <span class="expand-step-summary">
              {{ step.guardrailDetail || step.errorMessage || step.outputSummary || step.inputSummary || '-' }}
            </span>
            <span class="expand-step-metric">
              {{ step.totalTokens > 0 ? `${step.totalTokens} tok` : '' }}
              {{ step.latencyMs > 0 ? `· ${formatLatency(step.latencyMs)}` : '' }}
            </span>
            <BizDictTag code="audit_risk_level" :value="step.riskLevel" size="small" />
            <BizDictTag code="audit_trace_status" :value="step.blocked ? 'BLOCKED' : step.status" size="small" />
          </div>
        </div>
      </template>
    </el-table-column>

    <!-- 时间 / 操作人 -->
    <el-table-column :label="t('ops.audit.agentTraces.colTimeActor')" width="170">
      <template #default="{ row }">
        <div class="cell-primary">{{ formatDateTime(row.latestAt) }}</div>
        <div class="cell-sub">{{ row.actorName || '-' }} · {{ row.agentName || 'Agent' }}</div>
      </template>
    </el-table-column>

    <!-- 对话与审计摘要 -->
    <el-table-column :label="t('ops.audit.agentTraces.colConversationSummary')" min-width="300">
      <template #default="{ row }">
        <div class="summary-block">
          <div class="summary-input" :title="row.inputSummary">
            <!-- 问 -->
            <span class="summary-badge is-q">{{ t('ops.audit.agentTraces.badgeQuestion') }}</span>
            <span class="summary-text">{{ row.inputSummary || '-' }}</span>
          </div>
          <div v-if="row.hasBlocked && row.guardrailSummary" class="summary-alert">
            <el-icon><WarningFilled /></el-icon>
            <span>{{ row.guardrailSummary }}</span>
          </div>
          <div v-else-if="row.hasError && row.errorSummary" class="summary-alert">
            <el-icon><WarningFilled /></el-icon>
            <span>{{ row.errorSummary }}</span>
          </div>
          <div v-else-if="row.outputSummary" class="summary-output" :title="row.outputSummary">
            <!-- 答 -->
            <span class="summary-badge is-a">{{ t('ops.audit.agentTraces.badgeAnswer') }}</span>
            <span class="summary-text">{{ row.outputSummary }}</span>
          </div>
        </div>
      </template>
    </el-table-column>

    <!-- 模型与执行轨迹 -->
    <el-table-column :label="t('ops.audit.agentTraces.colModelAndSteps')" min-width="195">
      <template #default="{ row }">
        <div class="cell-primary text-ellipsis" :title="row.modelName || '-'">{{ row.modelName || '-' }}</div>
        <div class="step-chips">
          <!-- {count} 步 -->
          <el-tag size="small" type="info" effect="plain">
            {{ t('ops.audit.agentTraces.stepCountTag', { count: row.steps.length }) }}
          </el-tag>
          <el-tag v-if="row.toolCount > 0" size="small" type="warning" effect="plain">
            <!-- 工具 ×{count} -->
            {{ t('ops.audit.agentTraces.toolCountTag', { count: row.toolCount }) }}
          </el-tag>
          <el-tag v-if="row.hasApproval" size="small" type="primary" effect="plain">
            HITL
          </el-tag>
        </div>
      </template>
    </el-table-column>

    <!-- Token / 费用 / 耗时 -->
    <el-table-column :label="t('ops.audit.agentTraces.colCostLatency')" width="155">
      <template #default="{ row }">
        <div class="cell-primary">
          <span v-if="row.totalTokens > 0">{{ row.totalTokens.toLocaleString() }} · {{ formatCostCny(row.estimatedCost) }}</span>
          <span v-else>-</span>
        </div>
        <div class="cell-sub">{{ formatLatency(row.totalLatencyMs) }}</div>
      </template>
    </el-table-column>

    <!-- 合规结论 -->
    <el-table-column :label="t('ops.audit.agentTraces.colCompliance')" width="145">
      <template #default="{ row }">
        <div class="inline-tags">
          <BizDictTag code="audit_risk_level" :value="row.highestRiskLevel" size="small" />
          <BizDictTag code="audit_trace_status" :value="row.overallStatus" size="small" />
        </div>
      </template>
    </el-table-column>

    <!-- 操作 -->
    <el-table-column :label="t('common.actions')" width="215" fixed="right">
      <template #default="{ row }">
        <!-- 存证详情 -->
        <CudxLinkButton preset="view" @click="emit('openDetail', row)">
          {{ t('ops.audit.agentTraces.evidenceBtn') }}
        </CudxLinkButton>
        <CudxLinkButton
          v-if="row.sessionId"
          type="success"
          :icon="Connection"
          @click="emit('openTimeline', row.sessionId)"
        >
          <!-- 会话回放 -->
          {{ t('ops.audit.agentTraces.replayBtn') }}
        </CudxLinkButton>
        <CudxLinkButton
          v-if="row.turnId || row.traceId"
          type="info"
          :icon="Monitor"
          @click="emit('openWaterfall', row.turnId, row.traceId)"
        >
          <!-- 瀑布 -->
          {{ t('ops.audit.agentTraces.waterfallBtn') }}
        </CudxLinkButton>
      </template>
    </el-table-column>
  </el-table>
</template>

<style scoped>
.cell-primary {
  font-size: 13px;
  font-weight: 500;
  color: var(--el-text-color-primary);
  line-height: 1.4;
}

.cell-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.35;
}

.text-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.summary-block {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.summary-input,
.summary-output {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.summary-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  color: var(--el-text-color-primary);
}

.summary-output .summary-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.summary-badge {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0 5px;
  height: 18px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 600;
}

.summary-badge.is-q {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.summary-badge.is-a {
  background: var(--el-fill-color-dark);
  color: var(--el-text-color-regular);
}

.summary-alert {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--el-color-danger);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.step-chips {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
  flex-wrap: wrap;
}

.inline-tags {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.turn-expand-box {
  padding: 8px 16px 8px 46px;
  background: var(--el-fill-color-lighter);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.expand-step-row {
  display: grid;
  grid-template-columns: 145px 115px 150px minmax(0, 1fr) 130px auto auto;
  align-items: center;
  gap: 10px;
  padding: 7px 10px;
  border-radius: 6px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.expand-step-row:hover {
  border-color: var(--el-color-primary);
}

.expand-step-time {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  font-variant-numeric: tabular-nums;
}

.expand-step-actor {
  font-size: 12px;
  color: var(--el-text-color-regular);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.expand-step-summary {
  font-size: 12px;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.expand-step-metric {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  text-align: right;
  font-variant-numeric: tabular-nums;
}
</style>

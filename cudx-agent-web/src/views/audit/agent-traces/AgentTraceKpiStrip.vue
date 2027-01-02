<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { AuditDashboardStats } from '@/api/audit'
import { formatCostCny } from './auditTraceUtils'

defineProps<{
  stats: AuditDashboardStats | null
  loading: boolean
  currentTurnCount: number
}>()

const emit = defineEmits<{
  filterBlocked: []
}>()

const { t } = useI18n()
</script>

<template>
  <div v-loading="loading" class="kpi-strip">
    <div class="kpi-card">
      <!-- 累计审计事件 -->
      <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiTotalSteps') }}</div>
      <div class="kpi-value">{{ (stats?.totalAgentSteps ?? 0).toLocaleString() }}</div>
      <!-- 当前页聚合 {turns} 轮 -->
      <div class="kpi-sub">{{ t('ops.audit.agentTraces.kpiCurrentTurns', { turns: currentTurnCount }) }}</div>
    </div>

    <div
      class="kpi-card is-clickable"
      :class="{ 'is-danger': (stats?.highRiskOrBlockedCount ?? 0) > 0 }"
      @click="emit('filterBlocked')"
    >
      <!-- 高危 / 安全拦截 -->
      <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiRiskBlocked') }}</div>
      <div class="kpi-value">{{ (stats?.highRiskOrBlockedCount ?? 0).toLocaleString() }}</div>
      <!-- 点击快速筛选拦截记录 -->
      <div class="kpi-sub">{{ t('ops.audit.agentTraces.kpiRiskBlockedHint') }}</div>
    </div>

    <div class="kpi-card" :class="{ 'is-warn': (stats?.openAlertCount ?? 0) > 0 }">
      <!-- 待处置审计告警 -->
      <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiOpenAlerts') }}</div>
      <div class="kpi-value">{{ (stats?.openAlertCount ?? 0).toLocaleString() }}</div>
      <!-- 热数据保留 {days} 天 -->
      <div class="kpi-sub">{{ t('ops.audit.agentTraces.kpiRetention', { days: stats?.hotRetentionDays ?? 90 }) }}</div>
    </div>

    <div class="kpi-card">
      <!-- 累计 Token / 估算费用 -->
      <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiTokenCost') }}</div>
      <div class="kpi-value">{{ (stats?.totalTokens ?? 0).toLocaleString() }}</div>
      <div class="kpi-sub">{{ formatCostCny(stats?.totalEstimatedCost) }}</div>
    </div>
  </div>
</template>

<style scoped>
.kpi-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}

.kpi-card {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  transition: border-color 0.2s ease, transform 0.15s ease;
}

.kpi-card.is-clickable {
  cursor: pointer;
}

.kpi-card.is-clickable:hover {
  border-color: var(--el-color-primary-light-5);
  transform: translateY(-1px);
}

.kpi-card.is-danger .kpi-value {
  color: var(--el-color-danger);
}

.kpi-card.is-warn .kpi-value {
  color: var(--el-color-warning);
}

.kpi-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.kpi-value {
  margin-top: 4px;
  font-size: 20px;
  font-weight: 700;
  color: var(--el-text-color-primary);
  font-variant-numeric: tabular-nums;
}

.kpi-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

@media (max-width: 1100px) {
  .kpi-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

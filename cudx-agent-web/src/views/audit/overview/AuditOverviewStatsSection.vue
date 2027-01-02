<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { AuditDashboardStats, IntegrityVerifyResult } from '@/api/audit'
import BizDictTag from '@/components/BizDictTag.vue'
import { formatDateTime } from '@/utils/date'

interface DistributionEntry {
  key: string
  count: number
  percent: number
}

const RISK_DISPLAY_ORDER = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW']

const props = defineProps<{
  stats: AuditDashboardStats | null
  integrity: IntegrityVerifyResult | null
  loading: boolean
}>()

const emit = defineEmits<{
  drillDataChanges: []
  drillAgentTraces: [extraQuery?: Record<string, string>]
  drillLoginLogs: []
  focusOpenAlerts: []
}>()

const { t } = useI18n()

const riskDistributionList = computed<DistributionEntry[]>(() => {
  const dist = props.stats?.riskDistribution || {}
  const entries = Object.entries(dist)
    .filter(([, count]) => Number(count) > 0)
    .sort((a, b) => {
      const idxA = RISK_DISPLAY_ORDER.indexOf(a[0])
      const idxB = RISK_DISPLAY_ORDER.indexOf(b[0])
      const orderA = idxA === -1 ? 99 : idxA
      const orderB = idxB === -1 ? 99 : idxB
      return orderA - orderB
    })
  const total = entries.reduce((sum, [, count]) => sum + Number(count), 0)
  return entries.map(([key, count]) => ({
    key,
    count: Number(count),
    percent: total > 0 ? Math.round((Number(count) / total) * 100) : 0
  }))
})

const stepDistributionList = computed<DistributionEntry[]>(() => {
  const dist = props.stats?.stepTypeDistribution || {}
  const entries = Object.entries(dist)
    .filter(([, count]) => Number(count) > 0)
    .sort((a, b) => Number(b[1]) - Number(a[1]))
    .slice(0, 6)
  const total = entries.reduce((sum, [, count]) => sum + Number(count), 0)
  return entries.map(([key, count]) => ({
    key,
    count: Number(count),
    percent: total > 0 ? Math.round((Number(count) / total) * 100) : 0
  }))
})
</script>

<template>
  <!-- 四大审计域核心统计卡片（支持点击下钻） -->
  <div v-loading="loading" class="stat-grid">
    <div class="stat-card is-clickable" @click="emit('drillDataChanges')">
      <!-- 数据变更审计总量 -->
      <div class="stat-label">{{ t('ops.audit.overview.totalDataChanges') }}</div>
      <div class="stat-value">{{ (stats?.totalDataChanges ?? 0).toLocaleString() }}</div>
      <!-- 今日新增：{count} -->
      <div class="stat-sub">{{ t('ops.audit.overview.todayAdded', { count: stats?.todayDataChanges ?? 0 }) }}</div>
    </div>

    <div class="stat-card is-clickable" @click="emit('drillAgentTraces')">
      <!-- Agent 执行轨迹总步数 -->
      <div class="stat-label">{{ t('ops.audit.overview.totalAgentSteps') }}</div>
      <div class="stat-value">{{ (stats?.totalAgentSteps ?? 0).toLocaleString() }}</div>
      <!-- 累计 Token {tokens} · 估算费用 ¥{cost} -->
      <div class="stat-sub">
        {{
          t('ops.audit.overview.agentStepsSub', {
            tokens: (stats?.totalTokens ?? 0).toLocaleString(),
            cost: Number(stats?.totalEstimatedCost ?? 0).toFixed(4)
          })
        }}
      </div>
    </div>

    <div
      class="stat-card is-clickable"
      :class="{ 'warn-card': (stats?.todayFailedLogins ?? 0) > 0 }"
      @click="emit('drillLoginLogs')"
    >
      <!-- 登录安全审计总量 -->
      <div class="stat-label">{{ t('ops.audit.overview.totalLoginLogs') }}</div>
      <div class="stat-value">{{ (stats?.totalLoginLogs ?? 0).toLocaleString() }}</div>
      <!-- 今日登录 {today} · 失败 {failed} -->
      <div class="stat-sub">
        {{
          t('ops.audit.overview.todayLoginSub', {
            today: stats?.todayLoginLogs ?? 0,
            failed: stats?.todayFailedLogins ?? 0
          })
        }}
      </div>
    </div>

    <div
      class="stat-card is-clickable"
      :class="{ 'danger-card': (stats?.openAlertCount ?? 0) > 0 || (stats?.highRiskOrBlockedCount ?? 0) > 0 }"
      @click="emit('focusOpenAlerts')"
    >
      <!-- 高危动作 / 安全拦截 -->
      <div class="stat-label">{{ t('ops.audit.overview.highRiskOrBlocked') }}</div>
      <div class="stat-value">{{ (stats?.highRiskOrBlockedCount ?? 0).toLocaleString() }}</div>
      <!-- 待处置告警：{count} -->
      <div class="stat-sub">{{ t('ops.audit.overview.openAlerts', { count: stats?.openAlertCount ?? 0 }) }}</div>
    </div>
  </div>

  <!-- 风险与步骤分布紧凑概览（支持点击下钻） -->
  <div v-if="riskDistributionList.length > 0 || stepDistributionList.length > 0" class="dist-grid">
    <div class="dist-card">
      <!-- Agent 风险等级分布 -->
      <div class="dist-title">{{ t('ops.audit.overview.riskDistributionTitle') }}</div>
      <div v-if="riskDistributionList.length > 0" class="dist-list">
        <div
          v-for="item in riskDistributionList"
          :key="item.key"
          class="dist-row is-clickable"
          @click="emit('drillAgentTraces', { riskLevel: item.key })"
        >
          <div class="dist-tag-col">
            <BizDictTag code="audit_risk_level" :value="item.key" size="small" />
          </div>
          <div class="dist-bar-wrap">
            <div class="dist-bar-fill" :style="{ width: `${Math.max(item.percent, 4)}%` }" />
          </div>
          <div class="dist-num">{{ item.count.toLocaleString() }} ({{ item.percent }}%)</div>
        </div>
      </div>
      <!-- 暂无分布统计数据 -->
      <div v-else class="dist-empty">{{ t('ops.audit.overview.distributionEmpty') }}</div>
    </div>

    <div class="dist-card">
      <!-- Agent 执行步骤分布 -->
      <div class="dist-title">{{ t('ops.audit.overview.stepDistributionTitle') }}</div>
      <div v-if="stepDistributionList.length > 0" class="dist-list">
        <div
          v-for="item in stepDistributionList"
          :key="item.key"
          class="dist-row is-clickable"
          @click="emit('drillAgentTraces', { stepType: item.key })"
        >
          <div class="dist-tag-col">
            <BizDictTag code="audit_agent_event_type" :value="item.key" size="small" />
          </div>
          <div class="dist-bar-wrap">
            <div class="dist-bar-fill is-step" :style="{ width: `${Math.max(item.percent, 4)}%` }" />
          </div>
          <div class="dist-num">{{ item.count.toLocaleString() }} ({{ item.percent }}%)</div>
        </div>
      </div>
      <!-- 暂无分布统计数据 -->
      <div v-else class="dist-empty">{{ t('ops.audit.overview.distributionEmpty') }}</div>
    </div>
  </div>

  <!-- 哈希链校验结果横幅 -->
  <!-- 哈希链完整性校验通过（数据未被篡改） / 检测到审计哈希链异常！ -->
  <el-alert
    v-if="integrity"
    class="integrity-banner"
    :type="integrity.allIntact ? 'success' : 'error'"
    show-icon
    :closable="true"
    :title="integrity.allIntact ? t('ops.audit.overview.integrityPassedTitle') : t('ops.audit.overview.integrityFailedTitle')"
  >
    <template #default>
      <div class="integrity-detail">
        <!-- 数据变更链：已检 {count} 条 — {message} -->
        <span>{{ t('ops.audit.overview.dataChangeChain', { count: integrity.dataChangeChain.totalChecked, message: integrity.dataChangeChain.message }) }}</span>
        <!-- Agent 轨迹链：已检 {count} 条 — {message} -->
        <span>{{ t('ops.audit.overview.agentTraceChain', { count: integrity.agentTraceChain.totalChecked, message: integrity.agentTraceChain.message }) }}</span>
        <!-- 最近校验时间：{time} -->
        <span v-if="integrity.verifiedAt">{{ t('ops.audit.overview.integrityVerifiedAt', { time: formatDateTime(integrity.verifiedAt) }) }}</span>
      </div>
    </template>
  </el-alert>
</template>

<style scoped>
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}
.stat-card {
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  padding: 14px 16px;
  transition: border-color 0.2s ease, transform 0.15s ease;
}
.stat-card.is-clickable {
  cursor: pointer;
}
.stat-card.is-clickable:hover {
  border-color: var(--el-color-primary);
  transform: translateY(-1px);
}
.warn-card {
  border-color: var(--el-color-warning-light-5);
  background: var(--el-color-warning-light-9);
}
.danger-card {
  border-color: var(--cudx-danger-border);
  background: var(--cudx-danger-bg);
}
.stat-label {
  font-size: 12px;
  color: var(--cudx-text-muted);
}
.stat-value {
  font-size: 24px;
  font-weight: 700;
  color: var(--cudx-text-primary);
  margin: 4px 0;
}
.stat-sub {
  font-size: 12px;
  color: var(--cudx-text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.dist-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}
.dist-card {
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  padding: 10px 14px;
}
.dist-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--cudx-text-primary);
  margin-bottom: 8px;
}
.dist-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.dist-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 2px 4px;
  border-radius: 4px;
  transition: background-color 0.15s ease;
}
.dist-row.is-clickable {
  cursor: pointer;
}
.dist-row.is-clickable:hover {
  background: var(--el-fill-color-light);
}
.dist-tag-col {
  width: 112px;
  flex-shrink: 0;
}
.dist-bar-wrap {
  flex: 1;
  height: 6px;
  background: var(--el-fill-color-darker);
  border-radius: 3px;
  overflow: hidden;
}
.dist-bar-fill {
  height: 100%;
  background: var(--el-color-danger);
  border-radius: 3px;
}
.dist-bar-fill.is-step {
  background: var(--el-color-primary);
}
.dist-num {
  width: 96px;
  text-align: right;
  font-size: 12px;
  color: var(--cudx-text-muted);
  flex-shrink: 0;
}
.dist-empty {
  font-size: 12px;
  color: var(--cudx-text-placeholder);
  padding: 6px 0;
}
.integrity-banner {
  flex-shrink: 0;
}
.integrity-detail {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  font-size: 12px;
}
@media (max-width: 1200px) {
  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .dist-grid {
    grid-template-columns: 1fr;
  }
}
</style>

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { TraceMetricsOverview } from '@/api/agentTrace'

const { t } = useI18n()

const props = defineProps<{
  metrics: TraceMetricsOverview | null
  loading?: boolean
  rangeHours: number
}>()

const emit = defineEmits<{
  (e: 'change-range', hours: number): void
}>()

const rangeOptions = computed(() => [
  // 近 24 小时
  { label: t('trace.range24h'), value: 24 },
  // 近 72 小时
  { label: t('trace.range72h'), value: 72 },
  // 近 7 天
  { label: t('trace.range7d'), value: 168 },
  // 近 30 天
  { label: t('trace.range30d'), value: 720 }
])

const maxTrendRuns = computed(() => {
  const list = props.metrics?.trend ?? []
  const max = Math.max(...list.map((t) => t.totalRuns), 1)
  return max
})

function formatMs(val?: number | null): string {
  if (val == null || Number.isNaN(val)) return '-'
  if (val >= 1000) return `${(val / 1000).toFixed(2)}s`
  return `${Math.round(val)}ms`
}

function formatNumber(val?: number | null): string {
  return Number(val ?? 0).toLocaleString()
}

function formatCost(val?: number | null): string {
  return `¥${Number(val ?? 0).toFixed(4)}`
}

function barHeightPercent(value: number): string {
  const pct = Math.round((value / maxTrendRuns.value) * 100)
  return `${Math.max(value > 0 ? 8 : 2, pct)}%`
}
</script>

<template>
  <div v-loading="loading" class="metrics-panel">
    <div class="metrics-toolbar">
      <!-- 运行监控大盘 -->
      <span class="metrics-title">{{ t('trace.metricsTitle') }}</span>
      <el-radio-group
        :model-value="rangeHours"
        @update:model-value="(val: string | number | boolean | undefined) => emit('change-range', Number(val))"
      >
        <el-radio-button v-for="opt in rangeOptions" :key="opt.value" :value="opt.value">
          {{ opt.label }}
        </el-radio-button>
      </el-radio-group>
    </div>

    <div class="kpi-grid">
      <div class="kpi-card">
        <!-- 总运行次数 / 任务成功率 -->
        <div class="kpi-label">{{ t('trace.kpiTotalRuns') }}</div>
        <div class="kpi-value">
          {{ formatNumber(metrics?.totalRuns) }}
          <span class="kpi-badge success">{{ (metrics?.taskSuccessRate ?? 0).toFixed(1) }}%</span>
        </div>
        <div class="kpi-sub">
          <!-- 错误 {errors}（错误率 {rate}%）· HITL {hitl} -->
          {{ t('trace.kpiErrorSub', { errors: formatNumber(metrics?.errorRuns), rate: (metrics?.modelErrorRate ?? 0).toFixed(1), hitl: formatNumber(metrics?.hitlRuns) }) }}
        </div>
      </div>

      <div class="kpi-card">
        <!-- 首 Token 延迟（TTFT P50 / P95） -->
        <div class="kpi-label">{{ t('trace.kpiTtft') }}</div>
        <div class="kpi-value">
          {{ formatMs(metrics?.ttftP50Ms) }}
          <span class="kpi-divider">/</span>
          <span class="kpi-secondary">{{ formatMs(metrics?.ttftP95Ms) }}</span>
        </div>
        <div class="kpi-sub">
          <!-- P99 {p99} · 平均总耗时 {avg} -->
          {{ t('trace.kpiTtftSub', { p99: formatMs(metrics?.ttftP99Ms), avg: formatMs(metrics?.avgDurationMs) }) }}
        </div>
      </div>

      <div class="kpi-card">
        <!-- 工具成功率 / RAG 命中率 -->
        <div class="kpi-label">{{ t('trace.kpiToolRag') }}</div>
        <div class="kpi-value">
          {{ (metrics?.toolSuccessRate ?? 100).toFixed(1) }}%
          <span class="kpi-divider">/</span>
          <span class="kpi-secondary">{{ (metrics?.ragHitRate ?? 0).toFixed(1) }}%</span>
        </div>
        <div class="kpi-sub">
          <!-- 工具调用 {tools}（失败 {toolErrors}）· RAG {rags} 次 -->
          {{ t('trace.kpiToolRagSub', { tools: formatNumber(metrics?.totalToolCalls), toolErrors: formatNumber(metrics?.totalToolErrors), rags: formatNumber(metrics?.totalRagCalls) }) }}
        </div>
      </div>

      <div class="kpi-card">
        <!-- 累计 Token 与预估成本 -->
        <div class="kpi-label">{{ t('trace.kpiTokensCost') }}</div>
        <div class="kpi-value">
          {{ formatNumber(metrics?.totalTokens) }}
          <span class="kpi-badge cost">{{ formatCost(metrics?.totalCost) }}</span>
        </div>
        <div class="kpi-sub">
          <!-- 输入 {prompt} · 输出 {completion} · 缓存 {cached} -->
          {{ t('trace.kpiTokenSub', { prompt: formatNumber(metrics?.totalPromptTokens), completion: formatNumber(metrics?.totalCompletionTokens), cached: formatNumber(metrics?.totalCachedTokens) }) }}
        </div>
      </div>
    </div>

    <div v-if="metrics && metrics.trend.length > 0" class="trend-card">
      <div class="trend-header">
        <span class="trend-title">
          <!-- 调用量与错误趋势（按小时聚合） / 调用量与错误趋势（按天聚合） -->
          {{ metrics.bucketGranularity === 'hour' ? t('trace.trendTitleHour') : t('trace.trendTitleDay') }}
        </span>
        <div class="trend-legend">
          <!-- 成功 -->
          <span class="legend-item"><i class="dot ok" /> {{ t('trace.legendSuccess') }}</span>
          <!-- 错误 -->
          <span class="legend-item"><i class="dot err" /> {{ t('trace.legendError') }}</span>
        </div>
      </div>
      <div class="trend-bars">
        <!-- {bucket} | 总运行 {total}（成功 {ok} / 错误 {err}）| 平均 TTFT {ttft} | Token {tokens} | 费用 {cost} -->
        <el-tooltip
          v-for="pt in metrics.trend"
          :key="pt.bucketLabel"
          placement="top"
          :content="t('trace.trendTooltip', { bucket: pt.bucketLabel, total: pt.totalRuns, ok: pt.successRuns, err: pt.errorRuns, ttft: formatMs(pt.avgTtftMs), tokens: formatNumber(pt.totalTokens), cost: formatCost(pt.totalCost) })"
        >
          <div class="bar-col">
            <div class="bar-track">
              <div class="bar-stack" :style="{ height: barHeightPercent(pt.totalRuns) }">
                <div
                  v-if="pt.errorRuns > 0"
                  class="bar-err"
                  :style="{ height: `${Math.round((pt.errorRuns / Math.max(pt.totalRuns, 1)) * 100)}%` }"
                />
                <div class="bar-ok" />
              </div>
            </div>
            <span class="bar-label">{{ pt.bucketLabel.slice(-5) }}</span>
          </div>
        </el-tooltip>
      </div>
    </div>
  </div>
</template>

<style scoped>
.metrics-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-bottom: 12px;
  flex-shrink: 0;
}

.metrics-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.metrics-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.kpi-card {
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.kpi-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.kpi-value {
  font-size: 20px;
  font-weight: 700;
  color: var(--el-text-color-primary);
  display: flex;
  align-items: baseline;
  gap: 6px;
}

.kpi-divider {
  font-size: 14px;
  color: var(--el-text-color-placeholder);
  font-weight: 400;
}

.kpi-secondary {
  font-size: 16px;
  font-weight: 600;
  color: var(--el-color-primary);
}

.kpi-badge {
  font-size: 12px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 4px;
}

.kpi-badge.success {
  background: var(--el-color-success-light-9);
  color: var(--el-color-success);
}

.kpi-badge.cost {
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
}

.kpi-sub {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.trend-card {
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 10px 14px;
}

.trend-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.trend-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-regular);
}

.trend-legend {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 2px;
  display: inline-block;
}

.dot.ok {
  background: var(--el-color-primary);
}

.dot.err {
  background: var(--el-color-danger);
}

.trend-bars {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  height: 76px;
  overflow-x: auto;
}

.bar-col {
  flex: 1 1 20px;
  min-width: 24px;
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
}

.bar-track {
  flex: 1;
  width: 100%;
  max-width: 22px;
  display: flex;
  align-items: flex-end;
  background: var(--el-fill-color-lighter);
  border-radius: 3px;
  overflow: hidden;
}

.bar-stack {
  width: 100%;
  display: flex;
  flex-direction: column;
  border-radius: 3px 3px 0 0;
  overflow: hidden;
}

.bar-err {
  width: 100%;
  background: var(--el-color-danger);
}

.bar-ok {
  flex: 1;
  width: 100%;
  background: var(--el-color-primary);
}

.bar-label {
  font-size: 10px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

@media (max-width: 1200px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .kpi-grid {
    grid-template-columns: 1fr;
  }
}
</style>

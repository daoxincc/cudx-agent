<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { EChartsCoreOption } from 'echarts/core'
import type { TraceMetricsOverview } from '@/api/agentTrace'
import { useThemeStore } from '@/stores/theme'
import CudxChart from '@/components/CudxChart.vue'

const { t } = useI18n()
const themeStore = useThemeStore()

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

function escapeHtml(raw: string): string {
  return raw
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
}

const trendChartOption = computed<EChartsCoreOption>(() => {
  const list = props.metrics?.trend ?? []
  const isDark = themeStore.isDark

  // 配色严格对齐 docs/CUDX_VISUAL_GUIDELINES.md 亮暗双主题色板
  const successColor = isDark ? '#1a94ff' : '#015cd1'
  const errorColor = isDark ? '#fca5a5' : '#dc2626'
  const ttftColor = isDark ? '#fcd34d' : '#b45309'
  const axisTextColor = isDark ? '#8ea5c2' : '#485b75'
  const axisLineColor = isDark ? '#1f324d' : '#dce6f2'
  const splitLineColor = isDark ? '#16243a' : '#ebf1f8'
  const tooltipBg = isDark ? '#122139' : '#ffffff'
  const tooltipBorder = isDark ? '#1f324d' : '#dce6f2'
  const tooltipText = isDark ? '#f0f6fc' : '#0c1a2e'

  // 成功 / 错误 / 平均 TTFT
  const successLabel = t('trace.legendSuccess')
  const errorLabel = t('trace.legendError')
  const ttftLabel = '平均 TTFT (ms)'

  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: {
        type: 'shadow',
        shadowStyle: {
          color: isDark ? 'rgba(26, 148, 255, 0.08)' : 'rgba(1, 92, 209, 0.06)'
        }
      },
      backgroundColor: tooltipBg,
      borderColor: tooltipBorder,
      borderWidth: 1,
      textStyle: {
        color: tooltipText,
        fontSize: 12
      },
      formatter: (params: unknown) => {
        const items = Array.isArray(params) ? params : []
        const idx = typeof items[0]?.dataIndex === 'number' ? items[0].dataIndex : -1
        const pt = idx >= 0 ? list[idx] : undefined
        if (!pt) return ''
        return [
          `<div style="font-weight:600;margin-bottom:6px;">${escapeHtml(pt.bucketLabel)}</div>`,
          `<div>总运行：<strong>${formatNumber(pt.totalRuns)}</strong>（${escapeHtml(successLabel)} ${formatNumber(pt.successRuns)} / ${escapeHtml(errorLabel)} ${formatNumber(pt.errorRuns)}）</div>`,
          `<div>平均 TTFT：<strong>${escapeHtml(formatMs(pt.avgTtftMs))}</strong></div>`,
          `<div>Token：<strong>${formatNumber(pt.totalTokens)}</strong> · 费用：<strong>${escapeHtml(formatCost(pt.totalCost))}</strong></div>`
        ].join('')
      }
    },
    legend: {
      top: 0,
      right: 0,
      itemWidth: 10,
      itemHeight: 10,
      textStyle: {
        color: axisTextColor,
        fontSize: 12
      },
      data: [successLabel, errorLabel, ttftLabel]
    },
    grid: {
      top: 32,
      left: 10,
      right: 10,
      bottom: 4,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      data: list.map((pt) => pt.bucketLabel.slice(-5)),
      axisLine: { lineStyle: { color: axisLineColor } },
      axisTick: { show: false },
      axisLabel: {
        color: axisTextColor,
        fontSize: 11,
        margin: 8
      }
    },
    yAxis: [
      {
        type: 'value',
        minInterval: 1,
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: axisTextColor, fontSize: 11 },
        splitLine: { lineStyle: { color: splitLineColor, type: 'dashed' } }
      },
      {
        type: 'value',
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: {
          color: axisTextColor,
          fontSize: 11,
          formatter: (val: number) => (val >= 1000 ? `${(val / 1000).toFixed(1)}s` : `${val}ms`)
        },
        splitLine: { show: false }
      }
    ],
    series: [
      {
        name: successLabel,
        type: 'bar',
        stack: 'runs',
        barMaxWidth: 20,
        itemStyle: {
          color: successColor,
          borderRadius: [0, 0, 2, 2]
        },
        data: list.map((pt) => pt.successRuns)
      },
      {
        name: errorLabel,
        type: 'bar',
        stack: 'runs',
        barMaxWidth: 20,
        itemStyle: {
          color: errorColor,
          borderRadius: [3, 3, 0, 0]
        },
        data: list.map((pt) => pt.errorRuns)
      },
      {
        name: ttftLabel,
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        symbol: 'circle',
        symbolSize: 5,
        lineStyle: {
          color: ttftColor,
          width: 2
        },
        itemStyle: {
          color: ttftColor
        },
        data: list.map((pt) => Math.round(pt.avgTtftMs ?? 0))
      }
    ]
  }
})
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
      </div>
      <CudxChart :option="trendChartOption" height="196px" />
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
  border: 1px solid var(--el-border-color);
  border-radius: var(--cudx-radius-card, 10px);
  padding: 12px 16px;
}

.trend-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;
}

.trend-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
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

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { DataAnalysis } from '@element-plus/icons-vue'
import type { RagEvalRun } from '@/api/ragEval'
import { useDictStore } from '@/stores/dict'
import { formatDuration } from '@/utils/date'

const props = defineProps<{
  run: RagEvalRun
  activeErrorType: string
}>()

const emit = defineEmits<{
  selectBucket: [code: string]
}>()

const { t } = useI18n()
const dictStore = useDictStore()

const errorTypeDict = computed(() => dictStore.getItems('rag_eval_error_type'))
const summaryMetrics = computed(() => props.run.summaryMetrics || {})
const errorCounts = computed(() => summaryMetrics.value.errorCounts || {})

function fmtPct(v?: number | null): string {
  if (v === undefined || v === null) return '-'
  return `${(v * 100).toFixed(2)}%`
}
</script>

<template>
  <div class="metrics-grid">
    <div class="metric-card">
      <div class="metric-label">Recall@10</div>
      <div class="metric-value">{{ fmtPct(summaryMetrics.recallAt10) }}</div>
    </div>
    <div class="metric-card">
      <div class="metric-label">Hit@5</div>
      <div class="metric-value">{{ fmtPct(summaryMetrics.hitAt5) }}</div>
    </div>
    <div class="metric-card">
      <div class="metric-label">Hit@1</div>
      <div class="metric-value">{{ fmtPct(summaryMetrics.hitAt1) }}</div>
    </div>
    <div class="metric-card">
      <div class="metric-label">MRR@10 / NDCG@10</div>
      <div class="metric-value">
        {{ fmtPct(summaryMetrics.mrrAt10) }} / {{ fmtPct(summaryMetrics.ndcgAt10) }}
      </div>
    </div>
    <div class="metric-card">
      <!-- 域外拒答率 -->
      <div class="metric-label">{{ t('knowledge.eval.metricOodRejectRate') }}</div>
      <div class="metric-value">{{ fmtPct(summaryMetrics.oodRejectRate) }}</div>
    </div>
    <div class="metric-card">
      <!-- P50 / P95 延迟 -->
      <div class="metric-label">{{ t('knowledge.eval.metricLatency') }}</div>
      <div class="metric-value">
        {{ formatDuration(summaryMetrics.p50LatencyMs) }} / {{ formatDuration(summaryMetrics.p95LatencyMs) }}
      </div>
    </div>
  </div>

  <div class="bucket-bar">
    <!-- 按错因快速过滤： -->
    <span class="bucket-title"><el-icon><DataAnalysis /></el-icon> {{ t('knowledge.eval.filterByErrorBucket') }}</span>
    <el-tag
      class="bucket-chip"
      :effect="activeErrorType === '' ? 'dark' : 'plain'"
      @click="emit('selectBucket', '')"
    >
      <!-- 全部 ({count}) -->
      {{ t('knowledge.eval.allWithCount', { count: summaryMetrics.totalCount ?? run.completedCount }) }}
    </el-tag>
    <el-tag
      v-for="item in errorTypeDict"
      :key="item.value"
      class="bucket-chip"
      :type="(item.tagType as any) || 'info'"
      :effect="activeErrorType === item.value ? 'dark' : 'plain'"
      @click="emit('selectBucket', item.value)"
    >
      {{ item.label }} ({{ errorCounts[item.value] ?? 0 }})
    </el-tag>
  </div>
</template>

<style scoped>
.metrics-grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 10px;
  flex-shrink: 0;
}

.metric-card {
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-blank);
}

.metric-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.metric-value {
  margin-top: 4px;
  font-size: 16px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.bucket-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  flex-shrink: 0;
}

.bucket-title {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.bucket-chip {
  cursor: pointer;
  user-select: none;
}

@media (max-width: 1280px) {
  .metrics-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>

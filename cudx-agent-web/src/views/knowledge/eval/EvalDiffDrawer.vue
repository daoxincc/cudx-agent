<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { View } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { ragEvalApi, type EvalDiffResponse, type RagEvalRun } from '@/api/ragEval'
import { showApiError } from '@/utils/http'

defineOptions({
  name: 'EvalDiffDrawer'
})

const props = defineProps<{
  modelValue: boolean
  runs: RagEvalRun[]
  initialBaseRunId?: string
  initialTargetRunId?: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'inspect-result', resultId: string): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const baseRunId = ref('')
const targetRunId = ref('')
const loading = ref(false)
const diffData = ref<EvalDiffResponse | null>(null)
const changeFilter = ref<'ALL' | 'REGRESSED' | 'IMPROVED' | 'UNCHANGED'>('ALL')

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    baseRunId.value = props.initialBaseRunId || props.runs[1]?.id || props.runs[0]?.id || ''
    targetRunId.value = props.initialTargetRunId || props.runs[0]?.id || ''
    changeFilter.value = 'ALL'
    if (baseRunId.value && targetRunId.value && baseRunId.value !== targetRunId.value) {
      loadDiff()
    } else {
      diffData.value = null
    }
  }
)

const filteredItems = computed(() => {
  if (!diffData.value) return []
  if (changeFilter.value === 'ALL') return diffData.value.items
  return diffData.value.items.filter((item) => item.changeType === changeFilter.value)
})

async function loadDiff() {
  if (!baseRunId.value || !targetRunId.value) return
  loading.value = true
  try {
    diffData.value = await ragEvalApi.diffRuns(baseRunId.value, targetRunId.value)
  } catch (err) {
    showApiError(err, '加载实验对比失败')
  } finally {
    loading.value = false
  }
}

function fmtPct(v?: number | null): string {
  if (v === undefined || v === null) return '-'
  return `${(v * 100).toFixed(2)}%`
}

function fmtDelta(target?: number | null, base?: number | null): string {
  if (target === undefined || target === null || base === undefined || base === null) return '-'
  const delta = (target - base) * 100
  const sign = delta > 0 ? '+' : ''
  return `${sign}${delta.toFixed(2)}%`
}
</script>

<template>
  <CudxDrawer v-model="visible" title="实验 A/B 差异对比" size="78%">
    <div class="diff-shell">
      <div class="diff-selector">
        <div class="selector-item">
          <span class="selector-label">基准实验 (A)</span>
          <el-select v-model="baseRunId" filterable placeholder="选择基准实验" style="flex: 1">
            <el-option v-for="r in runs" :key="r.id" :label="r.runName" :value="r.id" />
          </el-select>
        </div>
        <div class="selector-item">
          <span class="selector-label">目标实验 (B)</span>
          <el-select v-model="targetRunId" filterable placeholder="选择目标实验" style="flex: 1">
            <el-option v-for="r in runs" :key="r.id" :label="r.runName" :value="r.id" />
          </el-select>
        </div>
        <el-button type="primary" :loading="loading" :disabled="!baseRunId || !targetRunId" @click="loadDiff">
          开始对比
        </el-button>
      </div>

      <div v-if="diffData" class="diff-summary">
        <div class="metric-box">
          <div class="metric-title">Recall@10</div>
          <div class="metric-val">
            {{ fmtPct(diffData.baseSummary.recallAt10) }} → {{ fmtPct(diffData.targetSummary.recallAt10) }}
          </div>
          <div class="metric-delta">{{ fmtDelta(diffData.targetSummary.recallAt10, diffData.baseSummary.recallAt10) }}</div>
        </div>
        <div class="metric-box">
          <div class="metric-title">Hit@1</div>
          <div class="metric-val">
            {{ fmtPct(diffData.baseSummary.hitAt1) }} → {{ fmtPct(diffData.targetSummary.hitAt1) }}
          </div>
          <div class="metric-delta">{{ fmtDelta(diffData.targetSummary.hitAt1, diffData.baseSummary.hitAt1) }}</div>
        </div>
        <div class="metric-box">
          <div class="metric-title">MRR@10</div>
          <div class="metric-val">
            {{ fmtPct(diffData.baseSummary.mrrAt10) }} → {{ fmtPct(diffData.targetSummary.mrrAt10) }}
          </div>
          <div class="metric-delta">{{ fmtDelta(diffData.targetSummary.mrrAt10, diffData.baseSummary.mrrAt10) }}</div>
        </div>
        <div class="metric-box">
          <div class="metric-title">Query 变化分布</div>
          <div class="metric-val">
            <span class="text-success">改进 {{ diffData.improvedCount }}</span> /
            <span class="text-danger">退化 {{ diffData.regressedCount }}</span> /
            <span class="text-info">持平 {{ diffData.unchangedCount }}</span>
          </div>
        </div>
      </div>

      <div v-if="diffData" class="diff-filter">
        <el-radio-group v-model="changeFilter">
          <el-radio-button value="ALL">全部 ({{ diffData.items.length }})</el-radio-button>
          <el-radio-button value="REGRESSED">退化 ({{ diffData.regressedCount }})</el-radio-button>
          <el-radio-button value="IMPROVED">改进 ({{ diffData.improvedCount }})</el-radio-button>
          <el-radio-button value="UNCHANGED">持平 ({{ diffData.unchangedCount }})</el-radio-button>
        </el-radio-group>
      </div>

      <div v-loading="loading" class="diff-table-wrap">
        <el-table v-if="diffData" :data="filteredItems" border height="100%" row-key="queryId">
          <el-table-column prop="queryText" label="评测问句" min-width="260" show-overflow-tooltip />
          <el-table-column label="变化" width="90" align="center">
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="row.changeType === 'IMPROVED' ? 'success' : row.changeType === 'REGRESSED' ? 'danger' : 'info'"
              >
                {{ row.changeType === 'IMPROVED' ? '改进' : row.changeType === 'REGRESSED' ? '退化' : '持平' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="基准归因 (A)" width="130" align="center">
            <template #default="{ row }">
              <BizDictTag code="rag_eval_error_type" :value="row.baseErrorType" />
            </template>
          </el-table-column>
          <el-table-column label="目标归因 (B)" width="130" align="center">
            <template #default="{ row }">
              <BizDictTag code="rag_eval_error_type" :value="row.targetErrorType" />
            </template>
          </el-table-column>
          <el-table-column label="Recall@10" width="150" align="center">
            <template #default="{ row }">
              {{ fmtPct(row.baseRecallAt10) }} → {{ fmtPct(row.targetRecallAt10) }}
            </template>
          </el-table-column>
          <el-table-column label="MRR@10" width="150" align="center">
            <template #default="{ row }">
              {{ fmtPct(row.baseMrrAt10) }} → {{ fmtPct(row.targetMrrAt10) }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="170" fixed="right" align="center">
            <template #default="{ row }">
              <el-button link size="small" type="primary" :icon="View" @click="emit('inspect-result', row.baseResultId)">
                看 A
              </el-button>
              <el-button link size="small" type="primary" :icon="View" @click="emit('inspect-result', row.targetResultId)">
                看 B
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-empty v-else description="请选择两个不同的实验批次进行对比" />
      </div>
    </div>
  </CudxDrawer>
</template>

<style scoped>
.diff-shell {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 14px;
  overflow: hidden;
}

.diff-selector {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.selector-item {
  flex: 1;
  min-width: 220px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.selector-label {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

.diff-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.metric-box {
  padding: 12px 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-blank);
}

.metric-title {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.metric-val {
  margin-top: 6px;
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.metric-delta {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-color-primary);
}

.diff-table-wrap {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.text-success {
  color: var(--el-color-success);
}

.text-danger {
  color: var(--el-color-danger);
}

.text-info {
  color: var(--el-text-color-secondary);
}
</style>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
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

const { t } = useI18n()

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
    // 加载实验对比失败
    showApiError(err, t('knowledge.eval.loadDiffFailed'))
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
  <!-- 实验 A/B 差异对比 -->
  <CudxDrawer v-model="visible" :title="t('knowledge.eval.diffDrawerTitle')" size="78%">
    <div class="diff-shell">
      <div class="diff-selector">
        <div class="selector-item">
          <!-- 基准实验 (A) -->
          <span class="selector-label">{{ t('knowledge.eval.baseRunLabel') }}</span>
          <!-- 选择基准实验 -->
          <el-select
            v-model="baseRunId"
            filterable
            :placeholder="t('knowledge.eval.selectBaseRunPlaceholder')"
            style="flex: 1"
          >
            <el-option v-for="r in runs" :key="r.id" :label="r.runName" :value="r.id" />
          </el-select>
        </div>
        <div class="selector-item">
          <!-- 目标实验 (B) -->
          <span class="selector-label">{{ t('knowledge.eval.targetRunLabel') }}</span>
          <!-- 选择目标实验 -->
          <el-select
            v-model="targetRunId"
            filterable
            :placeholder="t('knowledge.eval.selectTargetRunPlaceholder')"
            style="flex: 1"
          >
            <el-option v-for="r in runs" :key="r.id" :label="r.runName" :value="r.id" />
          </el-select>
        </div>
        <el-button type="primary" :loading="loading" :disabled="!baseRunId || !targetRunId" @click="loadDiff">
          <!-- 开始对比 -->
          {{ t('knowledge.eval.startDiffBtn') }}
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
          <!-- Query 变化分布 -->
          <div class="metric-title">{{ t('knowledge.eval.queryChangeDist') }}</div>
          <div class="metric-val">
            <!-- 改进 {count} -->
            <span class="text-success">{{ t('knowledge.eval.improvedWithCount', { count: diffData.improvedCount }) }}</span> /
            <!-- 退化 {count} -->
            <span class="text-danger">{{ t('knowledge.eval.regressedWithCount', { count: diffData.regressedCount }) }}</span> /
            <!-- 持平 {count} -->
            <span class="text-info">{{ t('knowledge.eval.unchangedWithCount', { count: diffData.unchangedCount }) }}</span>
          </div>
        </div>
      </div>

      <div v-if="diffData" class="diff-filter">
        <el-radio-group v-model="changeFilter">
          <!-- 全部 ({count}) -->
          <el-radio-button value="ALL">{{ t('knowledge.eval.filterAllCount', { count: diffData.items.length }) }}</el-radio-button>
          <!-- 退化 ({count}) -->
          <el-radio-button value="REGRESSED">{{ t('knowledge.eval.filterRegressedCount', { count: diffData.regressedCount }) }}</el-radio-button>
          <!-- 改进 ({count}) -->
          <el-radio-button value="IMPROVED">{{ t('knowledge.eval.filterImprovedCount', { count: diffData.improvedCount }) }}</el-radio-button>
          <!-- 持平 ({count}) -->
          <el-radio-button value="UNCHANGED">{{ t('knowledge.eval.filterUnchangedCount', { count: diffData.unchangedCount }) }}</el-radio-button>
        </el-radio-group>
      </div>

      <div v-loading="loading" class="diff-table-wrap">
        <el-table v-if="diffData" :data="filteredItems" border height="100%" row-key="queryId">
          <!-- 评测问句 -->
          <el-table-column prop="queryText" :label="t('knowledge.eval.colQueryText')" min-width="260" show-overflow-tooltip />
          <!-- 变化 -->
          <el-table-column :label="t('knowledge.eval.colChange')" width="90" align="center">
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="row.changeType === 'IMPROVED' ? 'success' : row.changeType === 'REGRESSED' ? 'danger' : 'info'"
              >
                <!-- 改进 / 退化 / 持平 -->
                {{
                  row.changeType === 'IMPROVED'
                    ? t('knowledge.eval.changeImproved')
                    : row.changeType === 'REGRESSED'
                      ? t('knowledge.eval.changeRegressed')
                      : t('knowledge.eval.changeUnchanged')
                }}
              </el-tag>
            </template>
          </el-table-column>
          <!-- 基准归因 (A) -->
          <el-table-column :label="t('knowledge.eval.colBaseError')" width="130" align="center">
            <template #default="{ row }">
              <BizDictTag code="rag_eval_error_type" :value="row.baseErrorType" />
            </template>
          </el-table-column>
          <!-- 目标归因 (B) -->
          <el-table-column :label="t('knowledge.eval.colTargetError')" width="130" align="center">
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
          <!-- 操作 -->
          <el-table-column :label="t('common.actions')" width="170" fixed="right" align="center">
            <template #default="{ row }">
              <el-button link size="small" type="primary" :icon="View" @click="emit('inspect-result', row.baseResultId)">
                <!-- 看 A -->
                {{ t('knowledge.eval.inspectABtn') }}
              </el-button>
              <el-button link size="small" type="primary" :icon="View" @click="emit('inspect-result', row.targetResultId)">
                <!-- 看 B -->
                {{ t('knowledge.eval.inspectBBtn') }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <!-- 请选择两个不同的实验批次进行对比 -->
        <el-empty v-else :description="t('knowledge.eval.emptyDiffPrompt')" />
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

<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useIntervalFn } from '@vueuse/core'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  DataAnalysis,
  Delete,
  Download,
  List,
  Plus,
  Refresh,
  Switch,
  Upload,
  VideoPause,
  VideoPlay,
  View
} from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import { kbApi, type KnowledgeBase } from '@/api/kb'
import {
  ragEvalApi,
  type RagEvalDataset,
  type RagEvalResultDetail,
  type RagEvalResultSummary,
  type RagEvalRun
} from '@/api/ragEval'
import { useDictStore } from '@/stores/dict'
import { formatDateTime, formatDuration } from '@/utils/date'
import { showApiError } from '@/utils/http'
import EvalDatasetDialog from './EvalDatasetDialog.vue'
import EvalDatasetDrawer from './EvalDatasetDrawer.vue'
import EvalRunDialog from './EvalRunDialog.vue'
import EvalResultDrawer from './EvalResultDrawer.vue'
import EvalDiffDrawer from './EvalDiffDrawer.vue'

defineOptions({
  name: 'KbEvalView'
})

const { t } = useI18n()
const dictStore = useDictStore()
const kbs = ref<KnowledgeBase[]>([])
const datasets = ref<RagEvalDataset[]>([])
const runs = ref<RagEvalRun[]>([])
const activeDatasetId = ref('')
const activeRunId = ref('')
const loadingRuns = ref(false)
const exporting = ref(false)

const resultTableRef = ref<CudxTableInstance<RagEvalResultSummary> | null>(null)
const resultQuery = reactive<{
  errorType: string
  reviewed?: boolean
  ood?: boolean
  keyword: string
}>({
  errorType: '',
  reviewed: undefined,
  ood: undefined,
  keyword: ''
})

// 弹窗与抽屉状态
const datasetDialogVisible = ref(false)
const datasetDialogMode = ref<'create' | 'import'>('create')
const datasetDrawerVisible = ref(false)
const datasetDrawerRef = ref<InstanceType<typeof EvalDatasetDrawer> | null>(null)
const runDialogVisible = ref(false)
const diffDrawerVisible = ref(false)
const resultDrawerVisible = ref(false)
const activeResultId = ref<string | null>(null)

const activeDataset = computed(() => datasets.value.find((d) => d.id === activeDatasetId.value) || null)
const activeRun = computed(() => runs.value.find((r) => r.id === activeRunId.value) || null)
const errorTypeDict = computed(() => dictStore.getItems('rag_eval_error_type'))

const summaryMetrics = computed(() => activeRun.value?.summaryMetrics || {})
const errorCounts = computed(() => summaryMetrics.value.errorCounts || {})

const runProgress = computed(() => {
  if (!activeRun.value || !activeRun.value.totalCount) return 0
  return Math.min(100, Math.round((activeRun.value.completedCount / activeRun.value.totalCount) * 100))
})

const isRunInProgress = computed(
  () => activeRun.value?.status === 'PENDING' || activeRun.value?.status === 'RUNNING'
)

const { pause: stopPolling, resume: startPolling } = useIntervalFn(
  async () => {
    if (!activeRunId.value) return
    try {
      const updated = await ragEvalApi.getRunDetail(activeRunId.value)
      const idx = runs.value.findIndex((r) => r.id === updated.id)
      if (idx >= 0) {
        runs.value[idx] = updated
      }
      if (updated.status !== 'PENDING' && updated.status !== 'RUNNING') {
        stopPolling()
        resultTableRef.value?.reload(true)
      }
    } catch {
      stopPolling()
    }
  },
  3000,
  { immediate: false }
)

watch(isRunInProgress, (running) => {
  if (running) {
    startPolling()
  } else {
    stopPolling()
  }
})

async function loadKbsAndDatasets(selectDatasetId?: string) {
  try {
    const [kbList, dsPage] = await Promise.all([
      kbApi.listKbs(),
      ragEvalApi.pageDatasets({ pageNum: 1, pageSize: 100 })
    ])
    kbs.value = kbList
    datasets.value = dsPage.records
    if (selectDatasetId && datasets.value.some((d) => d.id === selectDatasetId)) {
      activeDatasetId.value = selectDatasetId
    } else if (!datasets.value.some((d) => d.id === activeDatasetId.value)) {
      activeDatasetId.value = datasets.value[0]?.id || ''
    }
    await loadRuns()
  } catch (err) {
    showApiError(err, t('knowledge.eval.loadKbsDatasetsFailed'))
  }
}

async function loadRuns(selectRunId?: string) {
  if (!activeDatasetId.value) {
    runs.value = []
    activeRunId.value = ''
    return
  }
  loadingRuns.value = true
  try {
    const page = await ragEvalApi.pageRuns({ datasetId: activeDatasetId.value, pageNum: 1, pageSize: 50 })
    runs.value = page.records
    if (selectRunId && runs.value.some((r) => r.id === selectRunId)) {
      activeRunId.value = selectRunId
    } else if (!runs.value.some((r) => r.id === activeRunId.value)) {
      activeRunId.value = runs.value[0]?.id || ''
    }
    if (activeRunId.value) {
      resultTableRef.value?.reload(true)
    }
  } catch (err) {
    showApiError(err, t('knowledge.eval.loadRunsFailed'))
  } finally {
    loadingRuns.value = false
  }
}

function fetchResults(params: Record<string, unknown>) {
  if (!activeRunId.value) {
    return Promise.resolve({ records: [], total: 0, pageNum: 1, pageSize: 20 })
  }
  return ragEvalApi.pageResults(activeRunId.value, params)
}

function handleDatasetChange() {
  resultQuery.errorType = ''
  activeRunId.value = ''
  loadRuns()
}

function handleRunChange() {
  resultQuery.errorType = ''
  resultTableRef.value?.reload(true)
}

function selectErrorBucket(code: string) {
  resultQuery.errorType = resultQuery.errorType === code ? '' : code
  resultTableRef.value?.reload(true)
}

function openCreateDataset() {
  datasetDialogMode.value = 'create'
  datasetDialogVisible.value = true
}

function openImportQueries() {
  if (!activeDataset.value) {
    ElMessage.warning(t('knowledge.eval.selectDatasetFirst'))
    return
  }
  datasetDialogMode.value = 'import'
  datasetDialogVisible.value = true
}

async function handleDeleteDataset() {
  if (!activeDataset.value) return
  try {
    await ElMessageBox.confirm(
      t('knowledge.eval.deleteDatasetConfirm', { name: activeDataset.value.name }),
      t('knowledge.eval.deleteConfirmTitle'),
      { type: 'warning' }
    )
    await ragEvalApi.deleteDataset(activeDataset.value.id)
    ElMessage.success(t('knowledge.eval.datasetDeleted'))
    await loadKbsAndDatasets()
  } catch (err) {
    if (err !== 'cancel') showApiError(err, t('knowledge.eval.deleteDatasetFailed'))
  }
}

function openStartRun() {
  if (!activeDataset.value) {
    ElMessage.warning(t('knowledge.eval.selectDatasetFirst'))
    return
  }
  if (!activeDataset.value.queryCount) {
    ElMessage.warning(t('knowledge.eval.datasetEmptyWarning'))
    return
  }
  runDialogVisible.value = true
}

async function handleCancelRun() {
  if (!activeRun.value) return
  try {
    const updated = await ragEvalApi.cancelRun(activeRun.value.id)
    const idx = runs.value.findIndex((r) => r.id === updated.id)
    if (idx >= 0) runs.value[idx] = updated
    ElMessage.success(t('knowledge.eval.cancelRunRequested'))
  } catch (err) {
    showApiError(err, t('knowledge.eval.cancelRunFailed'))
  }
}

async function handleDeleteRun() {
  if (!activeRun.value) return
  try {
    await ElMessageBox.confirm(
      t('knowledge.eval.deleteRunConfirm', { name: activeRun.value.runName }),
      t('knowledge.eval.deleteConfirmTitle'),
      { type: 'warning' }
    )
    await ragEvalApi.deleteRun(activeRun.value.id)
    ElMessage.success(t('knowledge.eval.runDeleted'))
    await loadRuns()
  } catch (err) {
    if (err !== 'cancel') showApiError(err, t('knowledge.eval.deleteRunFailed'))
  }
}

async function handleExportJsonl() {
  if (!activeRun.value) return
  exporting.value = true
  try {
    const { blob } = await ragEvalApi.exportRunJsonl(activeRun.value.id)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `rag-eval-${activeRun.value.id}.jsonl`
    a.click()
    URL.revokeObjectURL(url)
  } catch (err) {
    showApiError(err, t('knowledge.eval.exportJsonlFailed'))
  } finally {
    exporting.value = false
  }
}

function openResultDetail(resultId: string) {
  activeResultId.value = resultId
  resultDrawerVisible.value = true
}

function handleReviewed(updated: RagEvalResultDetail) {
  if (activeRun.value && updated.runSummaryMetrics) {
    activeRun.value.summaryMetrics = updated.runSummaryMetrics
  }
  resultTableRef.value?.reload(false)
}

function fmtPct(v?: number | null): string {
  if (v === undefined || v === null) return '-'
  return `${(v * 100).toFixed(2)}%`
}

onMounted(() => {
  dictStore.ensureDict('rag_eval_run_status')
  dictStore.ensureDict('rag_eval_error_type')
  loadKbsAndDatasets()
})
</script>

<template>
  <CudxPage :title="t('pages.kb.evalTitle')" :subtitle="t('pages.kb.evalSubtitle')">
    <template #actions>
      <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
        <el-button :icon="Plus" @click="openCreateDataset">{{ t('knowledge.eval.createDatasetBtn') }}</el-button>
        <el-button :icon="Upload" :disabled="!activeDataset" @click="openImportQueries">
          {{ t('knowledge.eval.importQueryBtn') }}
        </el-button>
      </AuthPermission>
      <AuthPermission :perm="['kb:eval:run', 'kb:eval:manage', 'kb:manage']">
        <el-button type="primary" :icon="VideoPlay" :disabled="!activeDataset" @click="openStartRun">
          {{ t('knowledge.eval.startRunBtn') }}
        </el-button>
      </AuthPermission>
      <el-button :icon="Switch" :disabled="runs.length < 2" @click="diffDrawerVisible = true">
        {{ t('knowledge.eval.abDiffBtn') }}
      </el-button>
    </template>

    <!-- 评测集与实验切换栏 -->
    <div class="control-bar">
      <div class="selector-group">
        <span class="bar-label">{{ t('knowledge.eval.datasetLabel') }}</span>
        <el-select
          v-model="activeDatasetId"
          :placeholder="t('knowledge.eval.selectOrCreateDataset')"
          filterable
          style="width: 240px"
          @change="handleDatasetChange"
        >
          <el-option
            v-for="ds in datasets"
            :key="ds.id"
            :label="t('knowledge.eval.datasetOptionLabel', { name: ds.name, count: ds.queryCount })"
            :value="ds.id"
          />
        </el-select>
        <el-button v-if="activeDataset" :icon="List" @click="datasetDrawerVisible = true">
          {{ t('knowledge.eval.manageQueriesBtn') }}
        </el-button>
        <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
          <el-button v-if="activeDataset" link type="danger" :icon="Delete" @click="handleDeleteDataset">
            {{ t('common.delete') }}
          </el-button>
        </AuthPermission>
      </div>

      <div class="selector-group">
        <span class="bar-label">{{ t('knowledge.eval.runBatchLabel') }}</span>
        <el-select
          v-model="activeRunId"
          v-loading="loadingRuns"
          :placeholder="t('knowledge.eval.noRunsPlaceholder')"
          filterable
          style="width: 280px"
          @change="handleRunChange"
        >
          <el-option v-for="r in runs" :key="r.id" :label="`${r.runName} (${formatDateTime(r.createdAt)})`" :value="r.id" />
        </el-select>
        <BizDictTag v-if="activeRun" code="rag_eval_run_status" :value="activeRun.status" />
      </div>

      <div v-if="activeRun" class="run-actions">
        <el-progress
          v-if="isRunInProgress"
          :percentage="runProgress"
          :stroke-width="10"
          style="width: 140px"
        />
        <AuthPermission v-if="isRunInProgress" :perm="['kb:eval:run', 'kb:eval:manage', 'kb:manage']">
          <el-button :icon="VideoPause" type="warning" plain @click="handleCancelRun">{{ t('common.cancel') }}</el-button>
        </AuthPermission>
        <el-button :icon="Refresh" @click="loadRuns(activeRunId)">{{ t('common.refresh') }}</el-button>
        <el-button :icon="Download" :loading="exporting" @click="handleExportJsonl">
          {{ t('knowledge.eval.exportJsonlBtn') }}
        </el-button>
        <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
          <el-button link type="danger" :icon="Delete" @click="handleDeleteRun">
            {{ t('knowledge.eval.deleteRunBtn') }}
          </el-button>
        </AuthPermission>
      </div>
    </div>

    <!-- 汇总指标卡 + 错因分布筛选胶囊 -->
    <template v-if="activeRun">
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
          <div class="metric-label">{{ t('knowledge.eval.metricOodRejectRate') }}</div>
          <div class="metric-value">{{ fmtPct(summaryMetrics.oodRejectRate) }}</div>
        </div>
        <div class="metric-card">
          <div class="metric-label">{{ t('knowledge.eval.metricLatency') }}</div>
          <div class="metric-value">
            {{ formatDuration(summaryMetrics.p50LatencyMs) }} / {{ formatDuration(summaryMetrics.p95LatencyMs) }}
          </div>
        </div>
      </div>

      <div class="bucket-bar">
        <span class="bucket-title"><el-icon><DataAnalysis /></el-icon> {{ t('knowledge.eval.filterByErrorBucket') }}</span>
        <el-tag
          class="bucket-chip"
          :effect="resultQuery.errorType === '' ? 'dark' : 'plain'"
          @click="selectErrorBucket('')"
        >
          {{ t('knowledge.eval.allWithCount', { count: summaryMetrics.totalCount ?? activeRun.completedCount }) }}
        </el-tag>
        <el-tag
          v-for="item in errorTypeDict"
          :key="item.value"
          class="bucket-chip"
          :type="(item.tagType as any) || 'info'"
          :effect="resultQuery.errorType === item.value ? 'dark' : 'plain'"
          @click="selectErrorBucket(item.value)"
        >
          {{ item.label }} ({{ errorCounts[item.value] ?? 0 }})
        </el-tag>
      </div>
    </template>

    <!-- Query 明细表 -->
    <CudxTable
      v-if="activeRun"
      ref="resultTableRef"
      :request="fetchResults"
      :query="resultQuery"
      row-key="id"
      :default-page-size="20"
    >
      <template #search>
        <el-form-item :label="t('knowledge.eval.queryKeywordLabel')">
          <el-input
            v-model="resultQuery.keyword"
            :placeholder="t('knowledge.eval.searchQueryPlaceholder')"
            clearable
            style="width: 220px"
          />
        </el-form-item>
        <el-form-item :label="t('knowledge.eval.queryTypeLabel')">
          <el-select v-model="resultQuery.ood" :placeholder="t('common.all')" clearable style="width: 130px">
            <el-option :label="t('knowledge.eval.normalQueryOption')" :value="false" />
            <el-option :label="t('knowledge.eval.oodQueryOption')" :value="true" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('knowledge.eval.reviewStatusLabel')">
          <el-select v-model="resultQuery.reviewed" :placeholder="t('common.all')" clearable style="width: 130px">
            <el-option :label="t('knowledge.eval.reviewedOption')" :value="true" />
            <el-option :label="t('knowledge.eval.unreviewedOption')" :value="false" />
          </el-select>
        </el-form-item>
      </template>

      <el-table-column prop="queryText" :label="t('knowledge.eval.colQueryText')" min-width="280" show-overflow-tooltip />
      <el-table-column :label="t('knowledge.eval.colType')" width="96" align="center">
        <template #default="{ row }">
          <el-tag size="small" :type="row.ood ? 'warning' : 'info'">
            {{ row.ood ? t('knowledge.eval.oodShortTag') : t('knowledge.eval.normalShortTag') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('knowledge.eval.colErrorConclusion')" width="136" align="center">
        <template #default="{ row }">
          <BizDictTag code="rag_eval_error_type" :value="row.effectiveErrorType" />
        </template>
      </el-table-column>
      <el-table-column label="Hit@1" width="84" align="center">
        <template #default="{ row }">{{ row.ood ? '-' : fmtPct(row.hitAt1) }}</template>
      </el-table-column>
      <el-table-column label="Recall@10" width="102" align="center">
        <template #default="{ row }">{{ row.ood ? '-' : fmtPct(row.recallAt10) }}</template>
      </el-table-column>
      <el-table-column label="MRR@10" width="96" align="center">
        <template #default="{ row }">{{ row.ood ? '-' : fmtPct(row.mrrAt10) }}</template>
      </el-table-column>
      <el-table-column :label="t('knowledge.eval.colReview')" width="84" align="center">
        <template #default="{ row }">
          <el-tag size="small" :type="row.reviewed ? 'success' : 'info'">
            {{ row.reviewed ? t('knowledge.eval.reviewedOption') : t('knowledge.eval.pendingReviewTag') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('knowledge.eval.colLatency')" width="90" align="center">
        <template #default="{ row }">{{ formatDuration(row.latencyMs) }}</template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="120" fixed="right" align="center">
        <template #default="{ row }">
          <el-button link size="small" type="primary" :icon="View" @click="openResultDetail(row.id)">
            {{ t('knowledge.eval.inspectAttributionBtn') }}
          </el-button>
        </template>
      </el-table-column>
    </CudxTable>

    <div v-else class="empty-stage">
      <el-empty
        :description="
          datasets.length === 0
            ? t('knowledge.eval.emptyNoDatasets')
            : t('knowledge.eval.emptyNoRuns')
        "
      />
    </div>

    <EvalDatasetDialog
      v-model="datasetDialogVisible"
      :mode="datasetDialogMode"
      :kbs="kbs"
      :dataset="activeDataset"
      @saved="(id) => { loadKbsAndDatasets(id); datasetDrawerRef?.reload() }"
    />
    <EvalDatasetDrawer
      ref="datasetDrawerRef"
      v-model="datasetDrawerVisible"
      :dataset="activeDataset"
      @open-import="openImportQueries"
      @changed="loadKbsAndDatasets(activeDatasetId)"
    />
    <EvalRunDialog
      v-model="runDialogVisible"
      :dataset="activeDataset"
      :kbs="kbs"
      @started="(run) => loadRuns(run.id)"
    />
    <EvalResultDrawer
      v-model="resultDrawerVisible"
      :result-id="activeResultId"
      @reviewed="handleReviewed"
    />
    <EvalDiffDrawer
      v-model="diffDrawerVisible"
      :runs="runs"
      :initial-target-run-id="activeRunId"
      @inspect-result="openResultDetail"
    />
  </CudxPage>
</template>

<style scoped>
.control-bar {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
  flex-shrink: 0;
}

.selector-group {
  display: flex;
  align-items: center;
  gap: 8px;
}

.bar-label {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

.run-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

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

.empty-stage {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}

@media (max-width: 1280px) {
  .metrics-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>

<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useIntervalFn } from '@vueuse/core'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Switch, Upload, VideoPlay } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import { kbApi, type KnowledgeBase } from '@/api/kb'
import { isUserCancelError, logWarn } from '@/utils/errorLog'
import {
  ragEvalApi,
  type RagEvalDataset,
  type RagEvalResultDetail,
  type RagEvalResultSummary,
  type RagEvalRun
} from '@/api/ragEval'
import { useDict } from '@/composables/useDict'
import { formatDuration } from '@/utils/date'
import { showApiError } from '@/utils/http'
import EvalDatasetDialog from './EvalDatasetDialog.vue'
import EvalDatasetDrawer from './EvalDatasetDrawer.vue'
import EvalRunDialog from './EvalRunDialog.vue'
import EvalResultDrawer from './EvalResultDrawer.vue'
import EvalDiffDrawer from './EvalDiffDrawer.vue'
import EvalRunControlBar from './EvalRunControlBar.vue'
import EvalRunMetricsBar from './EvalRunMetricsBar.vue'

defineOptions({
  name: 'KbEvalView'
})

const { t } = useI18n()
useDict('rag_eval_run_status', 'rag_eval_error_type')

const kbs = ref<KnowledgeBase[]>([])
const datasets = ref<RagEvalDataset[]>([])
const runs = ref<RagEvalRun[]>([])
const activeDatasetId = shallowRef('')
const activeRunId = shallowRef('')
const loadingRuns = shallowRef(false)
const exporting = shallowRef(false)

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
const datasetDialogVisible = shallowRef(false)
const datasetDialogMode = shallowRef<'create' | 'import'>('create')
const datasetDrawerVisible = shallowRef(false)
const datasetDrawerRef = ref<InstanceType<typeof EvalDatasetDrawer> | null>(null)
const runDialogVisible = shallowRef(false)
const diffDrawerVisible = shallowRef(false)
const resultDrawerVisible = shallowRef(false)
const activeResultId = shallowRef<string | null>(null)

const activeDataset = computed(() => datasets.value.find((d) => d.id === activeDatasetId.value) || null)
const activeRun = computed(() => runs.value.find((r) => r.id === activeRunId.value) || null)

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
    } catch (err: unknown) {
      logWarn('RagEval', '轮询评测任务进度失败，已暂停自动轮询', err)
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
    // 加载知识库与评测集失败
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
    // 加载评测实验批次失败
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
    // 请先创建并选择评测集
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
      // 确认删除评测集「{name}」及其全部实验记录？此操作不可恢复。
      t('knowledge.eval.deleteDatasetConfirm', { name: activeDataset.value.name }),
      // 删除确认
      t('knowledge.eval.deleteConfirmTitle'),
      { type: 'warning' }
    )
    await ragEvalApi.deleteDataset(activeDataset.value.id)
    // 评测集已删除
    ElMessage.success(t('knowledge.eval.datasetDeleted'))
    await loadKbsAndDatasets()
  } catch (err) {
    // 删除评测集失败
    if (!isUserCancelError(err)) showApiError(err, t('knowledge.eval.deleteDatasetFailed'))
  }
}

function openStartRun() {
  if (!activeDataset.value) {
    // 请先创建并选择评测集
    ElMessage.warning(t('knowledge.eval.selectDatasetFirst'))
    return
  }
  if (!activeDataset.value.queryCount) {
    // 当前评测集暂无 Query，请先导入评测条目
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
    // 已请求取消评测实验
    ElMessage.success(t('knowledge.eval.cancelRunRequested'))
  } catch (err) {
    // 取消实验失败
    showApiError(err, t('knowledge.eval.cancelRunFailed'))
  }
}

async function handleDeleteRun() {
  if (!activeRun.value) return
  try {
    await ElMessageBox.confirm(
      // 确认删除实验「{name}」及其归因明细？
      t('knowledge.eval.deleteRunConfirm', { name: activeRun.value.runName }),
      // 删除确认
      t('knowledge.eval.deleteConfirmTitle'),
      { type: 'warning' }
    )
    await ragEvalApi.deleteRun(activeRun.value.id)
    // 评测实验已删除
    ElMessage.success(t('knowledge.eval.runDeleted'))
    await loadRuns()
  } catch (err) {
    // 删除评测实验失败
    if (!isUserCancelError(err)) showApiError(err, t('knowledge.eval.deleteRunFailed'))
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
    // 导出 JSONL 失败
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
  loadKbsAndDatasets()
})
</script>

<template>
  <!-- 检索评测与归因分析 / 管理评测数据集、运行批量检索实验并透视 Top-20 候选召回与排序归因 -->
  <CudxPage :title="t('pages.kb.evalTitle')" :subtitle="t('pages.kb.evalSubtitle')">
    <template #actions>
      <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
        <!-- 新建评测集 -->
        <el-button :icon="Plus" @click="openCreateDataset">{{ t('knowledge.eval.createDatasetBtn') }}</el-button>
        <el-button :icon="Upload" :disabled="!activeDataset" @click="openImportQueries">
          <!-- 导入 Query -->
          {{ t('knowledge.eval.importQueryBtn') }}
        </el-button>
      </AuthPermission>
      <AuthPermission :perm="['kb:eval:run', 'kb:eval:manage', 'kb:manage']">
        <el-button type="primary" :icon="VideoPlay" :disabled="!activeDataset" @click="openStartRun">
          <!-- 发起评测实验 -->
          {{ t('knowledge.eval.startRunBtn') }}
        </el-button>
      </AuthPermission>
      <el-button :icon="Switch" :disabled="runs.length < 2" @click="diffDrawerVisible = true">
        <!-- A/B 对比 -->
        {{ t('knowledge.eval.abDiffBtn') }}
      </el-button>
    </template>

    <!-- 评测集与实验切换栏 -->
    <EvalRunControlBar
      v-model:active-dataset-id="activeDatasetId"
      v-model:active-run-id="activeRunId"
      :datasets="datasets"
      :runs="runs"
      :active-dataset="activeDataset"
      :active-run="activeRun"
      :loading-runs="loadingRuns"
      :is-run-in-progress="isRunInProgress"
      :run-progress="runProgress"
      :exporting="exporting"
      @dataset-change="handleDatasetChange"
      @run-change="handleRunChange"
      @manage-queries="datasetDrawerVisible = true"
      @delete-dataset="handleDeleteDataset"
      @cancel-run="handleCancelRun"
      @refresh-run="loadRuns(activeRunId)"
      @export-jsonl="handleExportJsonl"
      @delete-run="handleDeleteRun"
    />

    <!-- 汇总指标卡 + 错因分布筛选胶囊 -->
    <EvalRunMetricsBar
      v-if="activeRun"
      :run="activeRun"
      :active-error-type="resultQuery.errorType"
      @select-bucket="selectErrorBucket"
    />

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
        <!-- 问句关键词 -->
        <el-form-item :label="t('knowledge.eval.queryKeywordLabel')">
          <!-- 搜索评测问句 -->
          <el-input
            v-model="resultQuery.keyword"
            :placeholder="t('knowledge.eval.searchQueryPlaceholder')"
            clearable
            style="width: 220px"
          />
        </el-form-item>
        <!-- 题目类型 -->
        <el-form-item :label="t('knowledge.eval.queryTypeLabel')">
          <!-- 全部 -->
          <el-select v-model="resultQuery.ood" :placeholder="t('common.all')" clearable style="width: 130px">
            <!-- 常规检索题 -->
            <el-option :label="t('knowledge.eval.normalQueryOption')" :value="false" />
            <!-- 域外拒答题 -->
            <el-option :label="t('knowledge.eval.oodQueryOption')" :value="true" />
          </el-select>
        </el-form-item>
        <!-- 复核状态 -->
        <el-form-item :label="t('knowledge.eval.reviewStatusLabel')">
          <!-- 全部 -->
          <el-select v-model="resultQuery.reviewed" :placeholder="t('common.all')" clearable style="width: 130px">
            <!-- 已复核 -->
            <el-option :label="t('knowledge.eval.reviewedOption')" :value="true" />
            <!-- 未复核 -->
            <el-option :label="t('knowledge.eval.unreviewedOption')" :value="false" />
          </el-select>
        </el-form-item>
      </template>

      <!-- 评测问句 -->
      <el-table-column prop="queryText" :label="t('knowledge.eval.colQueryText')" min-width="280" show-overflow-tooltip />
      <!-- 类型 -->
      <el-table-column :label="t('knowledge.eval.colType')" width="96" align="center">
        <template #default="{ row }">
          <el-tag size="small" :type="row.ood ? 'warning' : 'info'">
            <!-- 域外题 / 常规题 -->
            {{ row.ood ? t('knowledge.eval.oodShortTag') : t('knowledge.eval.normalShortTag') }}
          </el-tag>
        </template>
      </el-table-column>
      <!-- 归因结论 -->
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
      <!-- 复核 -->
      <el-table-column :label="t('knowledge.eval.colReview')" width="84" align="center">
        <template #default="{ row }">
          <el-tag size="small" :type="row.reviewed ? 'success' : 'info'">
            <!-- 已复核 / 待复核 -->
            {{ row.reviewed ? t('knowledge.eval.reviewedOption') : t('knowledge.eval.pendingReviewTag') }}
          </el-tag>
        </template>
      </el-table-column>
      <!-- 耗时 -->
      <el-table-column :label="t('knowledge.eval.colLatency')" width="90" align="center">
        <template #default="{ row }">{{ formatDuration(row.latencyMs) }}</template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="120" fixed="right" align="center">
        <template #default="{ row }">
          <CudxLinkButton preset="view" @click="openResultDetail(row.id)">
            <!-- 归因透视 -->
            {{ t('knowledge.eval.inspectAttributionBtn') }}
          </CudxLinkButton>
        </template>
      </el-table-column>
    </CudxTable>

    <div v-else class="empty-stage">
      <!-- 暂无评测集，点击右上角「新建评测集」并导入 Query 即可开始错误分析 / 当前评测集尚未运行实验，点击「发起评测实验」即可采集 Top-20 全链路打分 -->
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
.empty-stage {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>

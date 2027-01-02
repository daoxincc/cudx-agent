<script setup lang="ts">
import { onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { DataAnalysis, Refresh, Search } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'
import MetricsPanel from './MetricsPanel.vue'
import TraceDetailDrawer from './TraceDetailDrawer.vue'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'
import {
  fetchTraceMetrics,
  pageTraceRuns,
  type TraceMetricsOverview,
  type TraceRunQueryParams,
  type TraceRunSummary
} from '@/api/agentTrace'

defineOptions({ name: 'AgentTracesView' })

useDict('agent_trace_source_scene', 'agent_trace_status')
const { t } = useI18n()
const route = useRoute()
const tableRef = ref<{ reload: (resetPage?: boolean) => void } | null>(null)
const detailDrawerRef = ref<InstanceType<typeof TraceDetailDrawer> | null>(null)

const showMetrics = ref(true)
const metricsLoading = ref(false)
const metricsRangeHours = ref(24)
const metrics = ref<TraceMetricsOverview | null>(null)
const timeRange = ref<[string, string] | null>(null)

const query = reactive<TraceRunQueryParams>({
  agentCode: '',
  modelName: '',
  userKeyword: '',
  status: '',
  sourceScene: '',
  minDurationMs: undefined,
  hasError: false,
  hasHitl: false,
  keyword:
    typeof route.query.runId === 'string'
      ? route.query.runId
      : typeof route.query.traceId === 'string'
        ? route.query.traceId
        : ''
})

function syncRouteTraceTarget() {
  const runId = typeof route.query.runId === 'string' ? route.query.runId.trim() : ''
  const traceId = typeof route.query.traceId === 'string' ? route.query.traceId.trim() : ''
  const nextKw = runId || traceId
  if (nextKw && query.keyword !== nextKw) {
    query.keyword = nextKw
    tableRef.value?.reload(true)
  }
  if (runId) {
    detailDrawerRef.value?.open(runId)
  }
}

watch(
  () => [route.query.runId, route.query.traceId],
  () => {
    syncRouteTraceTarget()
  }
)

async function loadMetrics() {
  metricsLoading.value = true
  try {
    metrics.value = await fetchTraceMetrics({
      hours: metricsRangeHours.value,
      agentCode: query.agentCode || undefined
    })
  } catch (err) {
    // 加载运行监控指标失败
    showApiError(err, t('trace.loadMetricsFailed'))
  } finally {
    metricsLoading.value = false
  }
}

async function fetchRuns(params: Record<string, unknown>) {
  const req: TraceRunQueryParams = {
    pageNum: Number(params.pageNum ?? 1),
    pageSize: Number(params.pageSize ?? 20),
    agentCode: query.agentCode || undefined,
    modelName: query.modelName || undefined,
    userKeyword: query.userKeyword || undefined,
    status: query.status || undefined,
    sourceScene: query.sourceScene || undefined,
    minDurationMs: query.minDurationMs || undefined,
    hasError: query.hasError ? true : undefined,
    hasHitl: query.hasHitl ? true : undefined,
    keyword: query.keyword || undefined,
    startTime: timeRange.value?.[0] || undefined,
    endTime: timeRange.value?.[1] || undefined
  }
  return pageTraceRuns(req)
}

function handleSearch() {
  tableRef.value?.reload(true)
  loadMetrics()
}

function handleReset() {
  query.agentCode = ''
  query.modelName = ''
  query.userKeyword = ''
  query.status = ''
  query.sourceScene = ''
  query.minDurationMs = undefined
  query.hasError = false
  query.hasHitl = false
  query.keyword = ''
  timeRange.value = null
  tableRef.value?.reload(true)
  loadMetrics()
}

function handleRangeChange(hours: number) {
  metricsRangeHours.value = hours
  loadMetrics()
}

function openDetail(row: TraceRunSummary) {
  detailDrawerRef.value?.open(row.runId)
}

function formatMs(val?: number | null): string {
  if (val == null) return '-'
  return val >= 1000 ? `${(val / 1000).toFixed(2)}s` : `${val}ms`
}

onMounted(() => {
  loadMetrics()
  syncRouteTraceTarget()
})
</script>

<template>
  <!-- Agent 链路可观测（Trace Explorer） -->
  <CudxPage :title="t('trace.title')">
    <template #subtitle>
      <!-- 以 Run 为根的层级化 Span 瀑布追踪 · TTFT / 成功率 / 工具与检索监控大盘 · 异常链路一键转 Eval 用例 -->
      {{ t('trace.subtitle') }}
    </template>
    <template #actions>
      <el-button
        :type="showMetrics ? 'primary' : 'default'"
        plain
        :icon="DataAnalysis"
        @click="showMetrics = !showMetrics"
      >
        <!-- 收起监控大盘 / 展开监控大盘 -->
        {{ showMetrics ? t('trace.collapseMetrics') : t('trace.expandMetrics') }}
      </el-button>
      <!-- 刷新 -->
      <el-button :icon="Refresh" @click="handleSearch">{{ t('common.refresh') }}</el-button>
    </template>

    <MetricsPanel
      v-if="showMetrics"
      :metrics="metrics"
      :loading="metricsLoading"
      :range-hours="metricsRangeHours"
      @change-range="handleRangeChange"
    />

    <div class="filter-bar">
      <!-- 搜索 Run ID / 输入输出摘要 -->
      <el-input
        v-model="query.keyword"
        :placeholder="t('trace.keywordPlaceholder')"
        clearable
        style="width: 190px"
        @keyup.enter="handleSearch"
      />
      <!-- Agent 编码 -->
      <el-input
        v-model="query.agentCode"
        :placeholder="t('trace.agentCodePlaceholder')"
        clearable
        style="width: 125px"
        @keyup.enter="handleSearch"
      />
      <!-- 模型名称 -->
      <el-input
        v-model="query.modelName"
        :placeholder="t('trace.modelNamePlaceholder')"
        clearable
        style="width: 125px"
        @keyup.enter="handleSearch"
      />
      <!-- 用户 -->
      <el-input
        v-model="query.userKeyword"
        :placeholder="t('trace.userPlaceholder')"
        clearable
        style="width: 100px"
        @keyup.enter="handleSearch"
      />
      <!-- 状态 -->
      <BizDictSelect
        v-model="query.status"
        code="agent_trace_status"
        :placeholder="t('trace.statusPlaceholder')"
        clearable
        style="width: 105px"
      />
      <!-- 来源场景 -->
      <BizDictSelect
        v-model="query.sourceScene"
        code="agent_trace_source_scene"
        :placeholder="t('trace.scenePlaceholder')"
        clearable
        style="width: 115px"
      />
      <!-- 最小耗时(ms) -->
      <el-input-number
        v-model="query.minDurationMs"
        :min="0"
        :step="500"
        controls-position="right"
        :placeholder="t('trace.minDurationPlaceholder')"
        style="width: 125px"
      />
      <!-- 开始时间 / 结束时间 -->
      <el-date-picker
        v-model="timeRange"
        type="datetimerange"
        value-format="YYYY-MM-DDTHH:mm:ssZ"
        range-separator="~"
        :start-placeholder="t('trace.startTimePlaceholder')"
        :end-placeholder="t('trace.endTimePlaceholder')"
        style="width: 300px"
      />
      <!-- 仅含错误 -->
      <el-checkbox v-model="query.hasError">{{ t('trace.onlyError') }}</el-checkbox>
      <!-- 含 HITL -->
      <el-checkbox v-model="query.hasHitl">{{ t('trace.onlyHitl') }}</el-checkbox>
      <!-- 查询 -->
      <el-button type="primary" :icon="Search" @click="handleSearch">{{ t('common.search') }}</el-button>
      <!-- 重置 -->
      <el-button @click="handleReset">{{ t('common.reset') }}</el-button>
    </div>

    <div class="table-wrap">
      <CudxTable ref="tableRef" :request="fetchRuns" row-key="runId">
        <el-table-column label="Run ID" width="200">
          <template #default="{ row }">
            <CudxCopyText
              :text="row.runId"
              label="Run ID"
              code-badge
              mono
              ellipsis
              max-width="135px"
            />
          </template>
        </el-table-column>
        <!-- 状态 -->
        <el-table-column :label="t('trace.colStatus')" width="96" align="center">
          <template #default="{ row }">
            <BizDictTag code="agent_trace_status" :value="row.status" />
          </template>
        </el-table-column>
        <!-- 场景 -->
        <el-table-column :label="t('trace.colScene')" width="106" align="center">
          <template #default="{ row }">
            <BizDictTag code="agent_trace_source_scene" :value="row.sourceScene" />
          </template>
        </el-table-column>
        <!-- Agent / 模型 -->
        <el-table-column :label="t('trace.colAgentModel')" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="cell-primary">{{ row.agentCode || '-' }}</div>
            <div class="cell-sub">{{ row.modelName || '-' }} {{ row.agentVersion || '' }}</div>
          </template>
        </el-table-column>
        <!-- 输入摘要 -->
        <el-table-column :label="t('trace.colInputPreview')" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.inputPreview || '-' }}</span>
          </template>
        </el-table-column>
        <!-- TTFT / 总耗时 -->
        <el-table-column :label="t('trace.colTtftDuration')" width="140" align="right">
          <template #default="{ row }">
            <div>{{ formatMs(row.ttftMs) }}</div>
            <div class="cell-sub">{{ formatMs(row.totalDurationMs) }}</div>
          </template>
        </el-table-column>
        <!-- Span / 工具 / RAG -->
        <el-table-column :label="t('trace.colSpanToolRag')" width="145" align="center">
          <template #default="{ row }">
            <span>{{ row.spanCount }} / {{ row.toolCallCount }} / {{ row.ragCallCount }}</span>
            <el-tag v-if="row.hasHitl" size="small" type="danger" style="margin-left: 4px">HITL</el-tag>
          </template>
        </el-table-column>
        <!-- Token / 费用 -->
        <el-table-column :label="t('trace.colTokenCost')" width="130" align="right">
          <template #default="{ row }">
            <div>{{ Number(row.totalTokens || 0).toLocaleString() }}</div>
            <div class="cell-sub">¥{{ Number(row.estimatedCost || 0).toFixed(4) }}</div>
          </template>
        </el-table-column>
        <!-- 触发用户 -->
        <el-table-column prop="username" :label="t('trace.colUser')" width="110" show-overflow-tooltip />
        <!-- 开始时间 -->
        <el-table-column :label="t('trace.colStartedAt')" width="165">
          <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
        </el-table-column>
        <!-- 操作 -->
        <el-table-column :label="t('common.actions')" width="110" fixed="right" align="center">
          <template #default="{ row }">
            <CudxLinkButton preset="view" @click="openDetail(row)">
              <!-- 瀑布分析 -->
              {{ t('trace.waterfallAction') }}
            </CudxLinkButton>
          </template>
        </el-table-column>
      </CudxTable>
    </div>

    <TraceDetailDrawer ref="detailDrawerRef" />
  </CudxPage>
</template>

<style scoped>
.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  flex-shrink: 0;
}

.table-wrap {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.cell-primary {
  font-weight: 500;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cell-sub {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>

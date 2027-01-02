<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Download, Filter, Refresh, Search } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import DetailDrawer from './DetailDrawer.vue'
import TimelineDrawer from './TimelineDrawer.vue'
import AgentTraceKpiStrip from './AgentTraceKpiStrip.vue'
import AgentTraceTurnTable from './AgentTraceTurnTable.vue'
import AgentTraceStepTable from './AgentTraceStepTable.vue'
import { logWarn } from '@/utils/errorLog'
import {
  exportAgentTracesFile,
  fetchAgentTraceAudits,
  fetchAuditDashboard,
  type AgentTraceAuditItem,
  type AuditDashboardStats
} from '@/api/audit'
import { showApiError } from '@/utils/http'
import { useDict } from '@/composables/useDict'
import {
  groupAuditStepsByTurn,
  matchesQuickFilter,
  matchesTurnQuickFilter,
  type AuditTurnGroup,
  type AuditViewMode,
  type QuickFilterKey
} from './auditTraceUtils'

defineOptions({ name: 'AuditAgentTracesView' })

const { t } = useI18n()
useDict('audit_agent_event_type', 'audit_risk_level', 'audit_trace_status')
const route = useRoute()
const router = useRouter()

const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)
const timelineDrawerRef = ref<InstanceType<typeof TimelineDrawer> | null>(null)

const viewMode = shallowRef<AuditViewMode>('turn')
const quickFilter = shallowRef<QuickFilterKey>('ALL')
const showAdvancedFilter = shallowRef(false)
const loading = shallowRef(false)
const statsLoading = shallowRef(false)
const exporting = shallowRef(false)

const stats = ref<AuditDashboardStats | null>(null)
const rawRecords = ref<AgentTraceAuditItem[]>([])
const totalRecords = shallowRef(0)
const pageNum = shallowRef(1)
const pageSize = shallowRef(40)

const query = reactive({
  sessionId: '',
  traceId: typeof route.query.traceId === 'string' ? route.query.traceId : '',
  stepType: typeof route.query.stepType === 'string' ? route.query.stepType : '',
  riskLevel: typeof route.query.riskLevel === 'string' ? route.query.riskLevel : '',
  modelName: '',
  actorName: '',
  blocked: typeof route.query.blocked === 'string' ? route.query.blocked : ''
})

const quickFilterOptions = computed<Array<{ key: QuickFilterKey; label: string }>>(() => [
  // 全部
  { key: 'ALL', label: t('ops.audit.agentTraces.qfAll') },
  // 安全拦截
  { key: 'BLOCKED', label: t('ops.audit.agentTraces.qfBlocked') },
  // 高危风险
  { key: 'HIGH_RISK', label: t('ops.audit.agentTraces.qfHighRisk') },
  // 含工具调用
  { key: 'TOOL', label: t('ops.audit.agentTraces.qfTool') },
  // 含人工审批
  { key: 'APPROVAL', label: t('ops.audit.agentTraces.qfApproval') },
  // 执行失败
  { key: 'FAILED', label: t('ops.audit.agentTraces.qfFailed') }
])

const turnRows = computed<AuditTurnGroup[]>(() => {
  const grouped = groupAuditStepsByTurn(rawRecords.value, 'desc')
  return grouped.filter((item) => matchesTurnQuickFilter(item, quickFilter.value))
})

const stepRows = computed<AgentTraceAuditItem[]>(() =>
  rawRecords.value.filter((item) => matchesQuickFilter(item, quickFilter.value))
)

function buildApiParams(): Record<string, unknown> {
  const params: Record<string, unknown> = {
    pageNum: pageNum.value,
    pageSize: pageSize.value,
    sessionId: query.sessionId || undefined,
    traceId: query.traceId || undefined,
    stepType: query.stepType || undefined,
    riskLevel: query.riskLevel || undefined,
    modelName: query.modelName || undefined,
    actorName: query.actorName || undefined,
    blocked: query.blocked || undefined
  }
  if (quickFilter.value === 'BLOCKED') {
    params.blocked = 'true'
  } else if (quickFilter.value === 'TOOL' && !params.stepType && viewMode.value === 'step') {
    params.stepType = 'TOOL_CALL'
  } else if (quickFilter.value === 'APPROVAL' && !params.stepType && viewMode.value === 'step') {
    params.stepType = 'HITL_APPROVAL'
  }
  return params
}

async function loadStats() {
  statsLoading.value = true
  try {
    stats.value = await fetchAuditDashboard()
  } catch (err: unknown) {
    logWarn('AgentAuditTraces', '加载审计概览统计失败，已降级不阻断主列表', err)
  } finally {
    statsLoading.value = false
  }
}

async function loadData(resetPage = false) {
  if (resetPage) {
    pageNum.value = 1
  }
  loading.value = true
  try {
    const res = await fetchAgentTraceAudits(buildApiParams())
    rawRecords.value = res.records || []
    totalRecords.value = res.total || 0
  } catch (err: unknown) {
    // 加载 Agent 审计轨迹失败
    showApiError(err, t('ops.audit.agentTraces.loadFailed'))
  } finally {
    loading.value = false
  }
}

function handleRefresh() {
  loadData(false)
  loadStats()
}

function handleQuickFilter(key: QuickFilterKey) {
  quickFilter.value = key
  loadData(true)
}

function handleResetFilters() {
  query.sessionId = ''
  query.traceId = ''
  query.stepType = ''
  query.riskLevel = ''
  query.modelName = ''
  query.actorName = ''
  query.blocked = ''
  quickFilter.value = 'ALL'
  loadData(true)
}

function handlePageChange(nextPage: number) {
  pageNum.value = nextPage
  loadData(false)
}

function handleSizeChange(nextSize: number) {
  pageSize.value = nextSize
  pageNum.value = 1
  loadData(false)
}

function openTurnDetail(turn: AuditTurnGroup, step?: AgentTraceAuditItem) {
  detailDrawerRef.value?.open(step || turn.primaryStep, turn.steps)
}

function openStepDetail(row: AgentTraceAuditItem) {
  const peerSteps = row.turnId
    ? rawRecords.value
        .filter((r) => r.turnId === row.turnId)
        .sort((a, b) => new Date(a.createdAt).getTime() - new Date(b.createdAt).getTime())
    : [row]
  detailDrawerRef.value?.open(row, peerSteps)
}

function openTimeline(sessionId?: string | null) {
  if (!sessionId) return
  timelineDrawerRef.value?.open(sessionId)
}

function jumpToTraceExplorer(runId?: string | null, traceId?: string | null) {
  const targetQuery: Record<string, string> = {}
  if (runId) targetQuery.runId = runId
  if (traceId) targetQuery.traceId = traceId
  router.push({ path: '/ai/traces', query: targetQuery })
}

async function onExport(format: 'xlsx' | 'json') {
  exporting.value = true
  try {
    await exportAgentTracesFile(format, buildApiParams())
    // 已导出带合规水印的 {format} 文件
    ElMessage.success(t('ops.audit.exportSuccess', { format: format.toUpperCase() }))
  } catch (err: unknown) {
    // 导出失败
    showApiError(err, t('ops.audit.exportFailed'))
  } finally {
    exporting.value = false
  }
}

watch(
  () => [route.query.traceId, route.query.riskLevel, route.query.stepType, route.query.blocked] as const,
  ([valTrace, valRisk, valStep, valBlocked]) => {
    const nextTid = typeof valTrace === 'string' ? valTrace : ''
    const nextRisk = typeof valRisk === 'string' ? valRisk : ''
    const nextStep = typeof valStep === 'string' ? valStep : ''
    const nextBlocked = typeof valBlocked === 'string' ? valBlocked : ''
    if (
      nextTid !== query.traceId ||
      nextRisk !== query.riskLevel ||
      nextStep !== query.stepType ||
      nextBlocked !== query.blocked
    ) {
      query.traceId = nextTid
      query.riskLevel = nextRisk
      query.stepType = nextStep
      query.blocked = nextBlocked
      loadData(true)
    }
  }
)

watch(viewMode, (mode) => {
  pageSize.value = mode === 'turn' ? 40 : 20
  loadData(true)
})

onMounted(() => {
  loadStats()
  loadData(true)
})
</script>

<template>
  <!-- Agent 审计轨迹 / 面向合规审计与风险追责，按对话轮次聚合推理、工具、护栏拦截、人工审批与防篡改存证 -->
  <CudxPage :title="t('pages.audit.agentTracesTitle')" :subtitle="t('ops.audit.agentTraces.subtitle')">
    <template #actions>
      <AuthPermission perm="audit:export">
        <!-- 导出 -->
        <el-button :icon="Download" :loading="exporting" @click="onExport('xlsx')">{{ t('common.export') }} Excel</el-button>
        <!-- 导出 -->
        <el-button :icon="Download" :loading="exporting" @click="onExport('json')">{{ t('common.export') }} JSON</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="loading" @click="handleRefresh">{{ t('common.refresh') }}</el-button>
    </template>

    <div class="audit-trace-shell">
      <!-- 1. 顶部合规概览条 -->
      <AgentTraceKpiStrip
        :stats="stats"
        :loading="statsLoading"
        :current-turn-count="turnRows.length"
        @filter-blocked="handleQuickFilter('BLOCKED')"
      />

      <!-- 2. 视角切换 + 快捷风险筛选胶囊 + 高级筛选开关 -->
      <div class="toolbar-bar">
        <div class="toolbar-left">
          <el-radio-group v-model="viewMode" size="small">
            <!-- 按轮次聚合 -->
            <el-radio-button value="turn">{{ t('ops.audit.agentTraces.viewByTurn') }}</el-radio-button>
            <!-- 事件明细流 -->
            <el-radio-button value="step">{{ t('ops.audit.agentTraces.viewByStep') }}</el-radio-button>
          </el-radio-group>

          <div class="quick-pills">
            <button
              v-for="item in quickFilterOptions"
              :key="item.key"
              type="button"
              class="quick-pill"
              :class="{ active: quickFilter === item.key, danger: item.key === 'BLOCKED' || item.key === 'HIGH_RISK' }"
              @click="handleQuickFilter(item.key)"
            >
              {{ item.label }}
            </button>
          </div>
        </div>

        <div class="toolbar-right">
          <!-- TraceId 精准检索 -->
          <el-input
            v-model="query.traceId"
            :placeholder="t('ops.audit.traceIdPlaceholder')"
            clearable
            size="small"
            style="width: 190px"
            @keyup.enter="loadData(true)"
            @clear="loadData(true)"
          />
          <el-button
            size="small"
            :type="showAdvancedFilter ? 'primary' : 'default'"
            plain
            :icon="Filter"
            @click="showAdvancedFilter = !showAdvancedFilter"
          >
            <!-- 高级筛选 -->
            {{ t('ops.audit.agentTraces.advancedFilter') }}
          </el-button>
        </div>
      </div>

      <!-- 可折叠高级筛选栏 -->
      <div v-if="showAdvancedFilter" class="advanced-filter-bar">
        <el-input
          v-model="query.sessionId"
          placeholder="Session ID"
          clearable
          size="small"
          style="width: 190px"
          @keyup.enter="loadData(true)"
          @clear="loadData(true)"
        />
        <!-- 操作人 -->
        <el-input
          v-model="query.actorName"
          :placeholder="t('ops.audit.agentTraces.colActor')"
          clearable
          size="small"
          style="width: 130px"
          @keyup.enter="loadData(true)"
          @clear="loadData(true)"
        />
        <!-- 模型名称 -->
        <el-input
          v-model="query.modelName"
          :placeholder="t('ops.audit.agentTraces.modelName')"
          clearable
          size="small"
          style="width: 160px"
          @keyup.enter="loadData(true)"
          @clear="loadData(true)"
        />
        <!-- 步骤类型 -->
        <BizDictSelect
          v-model="query.stepType"
          code="audit_agent_event_type"
          :placeholder="t('ops.audit.agentTraces.stepType')"
          size="small"
          style="width: 150px"
          @change="loadData(true)"
        />
        <!-- 风险等级 -->
        <BizDictSelect
          v-model="query.riskLevel"
          code="audit_risk_level"
          :placeholder="t('ops.audit.agentTraces.riskLevel')"
          size="small"
          style="width: 120px"
          @change="loadData(true)"
        />
        <!-- 查询 -->
        <el-button type="primary" size="small" :icon="Search" @click="loadData(true)">{{ t('common.search') }}</el-button>
        <!-- 重置 -->
        <el-button size="small" @click="handleResetFilters">{{ t('common.reset') }}</el-button>
      </div>

      <!-- 3. 主表格区域（双视角） -->
      <div v-loading="loading" class="table-container">
        <AgentTraceTurnTable
          v-if="viewMode === 'turn'"
          :rows="turnRows"
          @open-detail="openTurnDetail"
          @open-timeline="openTimeline"
          @open-waterfall="jumpToTraceExplorer"
        />
        <AgentTraceStepTable
          v-else
          :rows="stepRows"
          @open-detail="openStepDetail"
          @open-timeline="openTimeline"
          @open-waterfall="jumpToTraceExplorer"
        />
      </div>

      <!-- 4. 底部分页条 -->
      <div class="pager-bar">
        <span class="pager-hint">
          <!-- 共 {total} 条审计事件（当前页聚合 {turns} 个对话轮次） -->
          {{ t('ops.audit.agentTraces.pagerHint', { total: totalRecords, turns: turnRows.length }) }}
        </span>
        <el-pagination
          :current-page="pageNum"
          :page-size="pageSize"
          :page-sizes="[20, 40, 80, 100]"
          :total="totalRecords"
          layout="sizes, prev, pager, next"
          background
          small
          @current-change="handlePageChange"
          @size-change="handleSizeChange"
        />
      </div>
    </div>

    <DetailDrawer
      ref="detailDrawerRef"
      @open-waterfall="jumpToTraceExplorer"
    />
    <TimelineDrawer
      ref="timelineDrawerRef"
      @inspect-step="(step, peerSteps) => detailDrawerRef?.open(step, peerSteps)"
      @open-waterfall="jumpToTraceExplorer"
    />
  </CudxPage>
</template>

<style scoped>
.audit-trace-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: 100%;
  min-height: 0;
  overflow: hidden;
}

.toolbar-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  flex-shrink: 0;
}

.toolbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.quick-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.quick-pill {
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--el-border-color);
  background: var(--el-bg-color);
  color: var(--el-text-color-regular);
  font-size: 12px;
  line-height: 1.4;
  cursor: pointer;
  transition: all 0.15s ease;
}

.quick-pill:hover {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
}

.quick-pill.active {
  background: var(--el-color-primary-light-9);
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
  font-weight: 600;
}

.quick-pill.danger.active {
  background: var(--el-color-danger-light-9);
  border-color: var(--el-color-danger);
  color: var(--el-color-danger);
}

.advanced-filter-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
  flex-shrink: 0;
}

.table-container {
  flex: 1;
  min-height: 0;
  border-radius: 10px;
  overflow: hidden;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-bg-color);
}

.pager-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
  padding-top: 2px;
}

.pager-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>

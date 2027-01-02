<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import {
  Connection,
  Download,
  Filter,
  Monitor,
  Refresh,
  Search,
  View,
  WarningFilled
} from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import DetailDrawer from './DetailDrawer.vue'
import TimelineDrawer from './TimelineDrawer.vue'
import { logWarn } from '@/utils/errorLog'
import {
  exportAgentTracesFile,
  fetchAgentTraceAudits,
  fetchAuditDashboard,
  type AgentTraceAuditItem,
  type AuditDashboardStats
} from '@/api/audit'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'
import {
  formatCostCny,
  formatLatency,
  groupAuditStepsByTurn,
  matchesQuickFilter,
  matchesTurnQuickFilter,
  type AuditTurnGroup,
  type AuditViewMode,
  type QuickFilterKey
} from './auditTraceUtils'

defineOptions({ name: 'AuditAgentTracesView' })

const { t } = useI18n()
const route = useRoute()
const router = useRouter()

const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)
const timelineDrawerRef = ref<InstanceType<typeof TimelineDrawer> | null>(null)

const viewMode = ref<AuditViewMode>('turn')
const quickFilter = ref<QuickFilterKey>('ALL')
const showAdvancedFilter = ref(false)
const loading = ref(false)
const statsLoading = ref(false)
const exporting = ref(false)

const stats = ref<AuditDashboardStats | null>(null)
const rawRecords = ref<AgentTraceAuditItem[]>([])
const totalRecords = ref(0)
const pageNum = ref(1)
const pageSize = ref(40)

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
      <div v-loading="statsLoading" class="kpi-strip">
        <div class="kpi-card">
          <!-- 累计审计事件 -->
          <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiTotalSteps') }}</div>
          <div class="kpi-value">{{ (stats?.totalAgentSteps ?? 0).toLocaleString() }}</div>
          <!-- 当前页聚合 {turns} 轮 -->
          <div class="kpi-sub">{{ t('ops.audit.agentTraces.kpiCurrentTurns', { turns: turnRows.length }) }}</div>
        </div>
        <div
          class="kpi-card is-clickable"
          :class="{ 'is-danger': (stats?.highRiskOrBlockedCount ?? 0) > 0 }"
          @click="handleQuickFilter('BLOCKED')"
        >
          <!-- 高危 / 安全拦截 -->
          <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiRiskBlocked') }}</div>
          <div class="kpi-value">{{ (stats?.highRiskOrBlockedCount ?? 0).toLocaleString() }}</div>
          <!-- 点击快速筛选拦截记录 -->
          <div class="kpi-sub">{{ t('ops.audit.agentTraces.kpiRiskBlockedHint') }}</div>
        </div>
        <div class="kpi-card" :class="{ 'is-warn': (stats?.openAlertCount ?? 0) > 0 }">
          <!-- 待处置审计告警 -->
          <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiOpenAlerts') }}</div>
          <div class="kpi-value">{{ (stats?.openAlertCount ?? 0).toLocaleString() }}</div>
          <!-- 热数据保留 {days} 天 -->
          <div class="kpi-sub">{{ t('ops.audit.agentTraces.kpiRetention', { days: stats?.hotRetentionDays ?? 90 }) }}</div>
        </div>
        <div class="kpi-card">
          <!-- 累计 Token / 估算费用 -->
          <div class="kpi-label">{{ t('ops.audit.agentTraces.kpiTokenCost') }}</div>
          <div class="kpi-value">{{ (stats?.totalTokens ?? 0).toLocaleString() }}</div>
          <div class="kpi-sub">{{ formatCostCny(stats?.totalEstimatedCost) }}</div>
        </div>
      </div>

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
        <!-- 视角 A：按轮次聚合视图 -->
        <el-table
          v-if="viewMode === 'turn'"
          :data="turnRows"
          row-key="turnKey"
          height="100%"
          stripe
          class="audit-table"
        >
          <el-table-column type="expand" width="38">
            <template #default="{ row }">
              <div class="turn-expand-box">
                <div
                  v-for="step in row.steps"
                  :key="step.id"
                  class="expand-step-row"
                  @click="openTurnDetail(row, step)"
                >
                  <span class="expand-step-time">{{ formatDateTime(step.createdAt) }}</span>
                  <BizDictTag code="audit_agent_event_type" :value="step.stepType" size="small" />
                  <span class="expand-step-actor">{{ step.toolName || step.modelName || step.agentName || '-' }}</span>
                  <span class="expand-step-summary">
                    {{ step.guardrailDetail || step.errorMessage || step.outputSummary || step.inputSummary || '-' }}
                  </span>
                  <span class="expand-step-metric">
                    {{ step.totalTokens > 0 ? `${step.totalTokens} tok` : '' }}
                    {{ step.latencyMs > 0 ? `· ${formatLatency(step.latencyMs)}` : '' }}
                  </span>
                  <BizDictTag code="audit_risk_level" :value="step.riskLevel" size="small" />
                  <BizDictTag code="audit_trace_status" :value="step.blocked ? 'BLOCKED' : step.status" size="small" />
                </div>
              </div>
            </template>
          </el-table-column>

          <!-- 时间 / 操作人 -->
          <el-table-column :label="t('ops.audit.agentTraces.colTimeActor')" width="170">
            <template #default="{ row }">
              <div class="cell-primary">{{ formatDateTime(row.latestAt) }}</div>
              <div class="cell-sub">{{ row.actorName || '-' }} · {{ row.agentName || 'Agent' }}</div>
            </template>
          </el-table-column>

          <!-- 对话与审计摘要 -->
          <el-table-column :label="t('ops.audit.agentTraces.colConversationSummary')" min-width="300">
            <template #default="{ row }">
              <div class="summary-block">
                <div class="summary-input" :title="row.inputSummary">
                  <!-- 问 -->
                  <span class="summary-badge is-q">{{ t('ops.audit.agentTraces.badgeQuestion') }}</span>
                  <span class="summary-text">{{ row.inputSummary || '-' }}</span>
                </div>
                <div v-if="row.hasBlocked && row.guardrailSummary" class="summary-alert">
                  <el-icon><WarningFilled /></el-icon>
                  <span>{{ row.guardrailSummary }}</span>
                </div>
                <div v-else-if="row.hasError && row.errorSummary" class="summary-alert">
                  <el-icon><WarningFilled /></el-icon>
                  <span>{{ row.errorSummary }}</span>
                </div>
                <div v-else-if="row.outputSummary" class="summary-output" :title="row.outputSummary">
                  <!-- 答 -->
                  <span class="summary-badge is-a">{{ t('ops.audit.agentTraces.badgeAnswer') }}</span>
                  <span class="summary-text">{{ row.outputSummary }}</span>
                </div>
              </div>
            </template>
          </el-table-column>

          <!-- 模型与执行轨迹 -->
          <el-table-column :label="t('ops.audit.agentTraces.colModelAndSteps')" min-width="195">
            <template #default="{ row }">
              <div class="cell-primary text-ellipsis" :title="row.modelName || '-'">{{ row.modelName || '-' }}</div>
              <div class="step-chips">
                <!-- {count} 步 -->
                <el-tag size="small" type="info" effect="plain">
                  {{ t('ops.audit.agentTraces.stepCountTag', { count: row.steps.length }) }}
                </el-tag>
                <el-tag v-if="row.toolCount > 0" size="small" type="warning" effect="plain">
                  <!-- 工具 ×{count} -->
                  {{ t('ops.audit.agentTraces.toolCountTag', { count: row.toolCount }) }}
                </el-tag>
                <el-tag v-if="row.hasApproval" size="small" type="primary" effect="plain">
                  HITL
                </el-tag>
              </div>
            </template>
          </el-table-column>

          <!-- Token / 费用 / 耗时 -->
          <el-table-column :label="t('ops.audit.agentTraces.colCostLatency')" width="155">
            <template #default="{ row }">
              <div class="cell-primary">
                <span v-if="row.totalTokens > 0">{{ row.totalTokens.toLocaleString() }} · {{ formatCostCny(row.estimatedCost) }}</span>
                <span v-else>-</span>
              </div>
              <div class="cell-sub">{{ formatLatency(row.totalLatencyMs) }}</div>
            </template>
          </el-table-column>

          <!-- 合规结论 -->
          <el-table-column :label="t('ops.audit.agentTraces.colCompliance')" width="145">
            <template #default="{ row }">
              <div class="inline-tags">
                <BizDictTag code="audit_risk_level" :value="row.highestRiskLevel" size="small" />
                <BizDictTag code="audit_trace_status" :value="row.overallStatus" size="small" />
              </div>
            </template>
          </el-table-column>

          <!-- 操作 -->
          <el-table-column :label="t('common.actions')" width="215" fixed="right">
            <template #default="{ row }">
              <!-- 存证详情 -->
              <el-button type="primary" link size="small" :icon="View" @click="openTurnDetail(row)">
                {{ t('ops.audit.agentTraces.evidenceBtn') }}
              </el-button>
              <el-button
                v-if="row.sessionId"
                type="success"
                link
                size="small"
                :icon="Connection"
                @click="openTimeline(row.sessionId)"
              >
                <!-- 会话回放 -->
                {{ t('ops.audit.agentTraces.replayBtn') }}
              </el-button>
              <el-button
                v-if="row.turnId || row.traceId"
                type="info"
                link
                size="small"
                :icon="Monitor"
                @click="jumpToTraceExplorer(row.turnId, row.traceId)"
              >
                <!-- 瀑布 -->
                {{ t('ops.audit.agentTraces.waterfallBtn') }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <!-- 视角 B：事件明细流视图 -->
        <el-table
          v-else
          :data="stepRows"
          row-key="id"
          height="100%"
          stripe
          class="audit-table"
        >
          <!-- 记录时间 -->
          <el-table-column prop="createdAt" :label="t('ops.audit.agentTraces.colCreatedAt')" width="165">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <!-- 步骤类型 -->
          <el-table-column prop="stepType" :label="t('ops.audit.agentTraces.stepType')" width="130">
            <template #default="{ row }">
              <BizDictTag code="audit_agent_event_type" :value="row.stepType" size="small" />
            </template>
          </el-table-column>
          <!-- 操作人 -->
          <el-table-column prop="actorName" :label="t('ops.audit.agentTraces.colActor')" width="96" show-overflow-tooltip />
          <!-- 内容摘要 -->
          <el-table-column :label="t('ops.audit.agentTraces.colContentSummary')" min-width="240" show-overflow-tooltip>
            <template #default="{ row }">
              <span v-if="row.guardrailDetail" class="danger-text">{{ row.guardrailDetail }}</span>
              <span v-else-if="row.errorMessage" class="danger-text">{{ row.errorMessage }}</span>
              <span v-else>{{ row.outputSummary || row.inputSummary || '-' }}</span>
            </template>
          </el-table-column>
          <!-- 模型 / 工具 -->
          <el-table-column :label="t('ops.audit.agentTraces.colModelOrTool')" min-width="145" show-overflow-tooltip>
            <template #default="{ row }">{{ row.toolName || row.modelName || '-' }}</template>
          </el-table-column>
          <!-- Token / 费用 -->
          <el-table-column :label="t('ops.audit.agentTraces.colTokenAndCost')" width="145">
            <template #default="{ row }">
              <span v-if="row.totalTokens > 0">
                {{ row.totalTokens.toLocaleString() }} · {{ formatCostCny(row.estimatedCost) }}
              </span>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <!-- 耗时 -->
          <el-table-column prop="latencyMs" :label="t('ops.audit.agentTraces.colLatency')" width="88">
            <template #default="{ row }">{{ formatLatency(row.latencyMs) }}</template>
          </el-table-column>
          <!-- 风险 / 状态 -->
          <el-table-column :label="t('ops.audit.agentTraces.riskAndStatus')" width="145">
            <template #default="{ row }">
              <div class="inline-tags">
                <BizDictTag code="audit_risk_level" :value="row.riskLevel" size="small" />
                <BizDictTag code="audit_trace_status" :value="row.blocked ? 'BLOCKED' : row.status" size="small" />
              </div>
            </template>
          </el-table-column>
          <el-table-column label="TraceId" width="165">
            <template #default="{ row }">
              <CudxCopyText v-if="row.traceId" :text="row.traceId" label="TraceId" code-badge mono ellipsis max-width="115px" />
              <span v-else>-</span>
            </template>
          </el-table-column>
          <!-- 操作 -->
          <el-table-column :label="t('common.actions')" width="205" fixed="right">
            <template #default="{ row }">
              <!-- 存证详情 -->
              <el-button type="primary" link size="small" :icon="View" @click="openStepDetail(row)">
                {{ t('ops.audit.agentTraces.evidenceBtn') }}
              </el-button>
              <el-button
                v-if="row.sessionId"
                type="success"
                link
                size="small"
                :icon="Connection"
                @click="openTimeline(row.sessionId)"
              >
                <!-- 回放 -->
                {{ t('ops.audit.agentTraces.replayBtn') }}
              </el-button>
              <el-button
                v-if="row.turnId || row.traceId"
                type="info"
                link
                size="small"
                :icon="Monitor"
                @click="jumpToTraceExplorer(row.turnId, row.traceId)"
              >
                <!-- 瀑布 -->
                {{ t('ops.audit.agentTraces.waterfallBtn') }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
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

.kpi-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}

.kpi-card {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  transition: border-color 0.2s ease, transform 0.15s ease;
}

.kpi-card.is-clickable {
  cursor: pointer;
}

.kpi-card.is-clickable:hover {
  border-color: var(--el-color-primary-light-5);
  transform: translateY(-1px);
}

.kpi-card.is-danger .kpi-value {
  color: var(--el-color-danger);
}

.kpi-card.is-warn .kpi-value {
  color: var(--el-color-warning);
}

.kpi-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.kpi-value {
  margin-top: 4px;
  font-size: 20px;
  font-weight: 700;
  color: var(--el-text-color-primary);
  font-variant-numeric: tabular-nums;
}

.kpi-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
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

.cell-primary {
  font-size: 13px;
  font-weight: 500;
  color: var(--el-text-color-primary);
  line-height: 1.4;
}

.cell-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.35;
}

.text-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.summary-block {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.summary-input,
.summary-output {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.summary-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  color: var(--el-text-color-primary);
}

.summary-output .summary-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.summary-badge {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0 5px;
  height: 18px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 600;
}

.summary-badge.is-q {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.summary-badge.is-a {
  background: var(--el-fill-color-dark);
  color: var(--el-text-color-regular);
}

.summary-alert {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--el-color-danger);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.step-chips {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
  flex-wrap: wrap;
}

.inline-tags {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.danger-text {
  color: var(--el-color-danger);
}

.turn-expand-box {
  padding: 8px 16px 8px 46px;
  background: var(--el-fill-color-lighter);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.expand-step-row {
  display: grid;
  grid-template-columns: 145px 115px 150px minmax(0, 1fr) 130px auto auto;
  align-items: center;
  gap: 10px;
  padding: 7px 10px;
  border-radius: 6px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.expand-step-row:hover {
  border-color: var(--el-color-primary);
}

.expand-step-time {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  font-variant-numeric: tabular-nums;
}

.expand-step-actor {
  font-size: 12px;
  color: var(--el-text-color-regular);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.expand-step-summary {
  font-size: 12px;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.expand-step-metric {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  text-align: right;
  font-variant-numeric: tabular-nums;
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

@media (max-width: 1100px) {
  .kpi-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

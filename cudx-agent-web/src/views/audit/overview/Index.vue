<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  CircleCheck,
  FolderOpened,
  Refresh,
  Setting,
  Warning
} from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AlertHandleDialog from './AlertHandleDialog.vue'
import AuditPolicyDialog from './AuditPolicyDialog.vue'
import {
  downloadAuditArchiveFile,
  fetchAuditAlerts,
  fetchAuditArchives,
  fetchAuditDashboard,
  fetchLatestAuditIntegrity,
  runAuditArchive,
  verifyAuditIntegrity,
  type AuditAlertItem,
  type AuditArchiveLogItem,
  type AuditDashboardStats,
  type IntegrityVerifyResult
} from '@/api/audit'
import { formatDateTime } from '@/utils/date'
import { isUserCancelError, logWarn } from '@/utils/errorLog'
import { showApiError } from '@/utils/http'
import { useDict } from '@/composables/useDict'

defineOptions({ name: 'AuditOverviewView' })

interface DistributionEntry {
  key: string
  count: number
  percent: number
}

const RISK_DISPLAY_ORDER = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW']

const { t } = useI18n()
useDict(
  'audit_risk_level',
  'audit_agent_event_type',
  'audit_alert_status',
  'audit_alert_type',
  'audit_archive_category',
  'audit_archive_status'
)
const router = useRouter()

const alertTableRef = ref<CudxTableInstance<AuditAlertItem> | null>(null)
const alertHandleDialogRef = ref<InstanceType<typeof AlertHandleDialog> | null>(null)
const auditPolicyDialogRef = ref<InstanceType<typeof AuditPolicyDialog> | null>(null)

const loading = ref(false)
const verifying = ref(false)
const archiving = ref(false)
const downloadingId = ref<string | null>(null)

const stats = ref<AuditDashboardStats | null>(null)
const integrity = ref<IntegrityVerifyResult | null>(null)
const archives = ref<AuditArchiveLogItem[]>([])
const activeTab = ref<'alerts' | 'archives'>('alerts')

const alertQuery = reactive({
  status: '',
  alertType: ''
})

const riskDistributionList = computed<DistributionEntry[]>(() => {
  const dist = stats.value?.riskDistribution || {}
  const entries = Object.entries(dist)
    .filter(([, count]) => Number(count) > 0)
    .sort((a, b) => {
      const idxA = RISK_DISPLAY_ORDER.indexOf(a[0])
      const idxB = RISK_DISPLAY_ORDER.indexOf(b[0])
      const orderA = idxA === -1 ? 99 : idxA
      const orderB = idxB === -1 ? 99 : idxB
      return orderA - orderB
    })
  const total = entries.reduce((sum, [, count]) => sum + Number(count), 0)
  return entries.map(([key, count]) => ({
    key,
    count: Number(count),
    percent: total > 0 ? Math.round((Number(count) / total) * 100) : 0
  }))
})

const stepDistributionList = computed<DistributionEntry[]>(() => {
  const dist = stats.value?.stepTypeDistribution || {}
  const entries = Object.entries(dist)
    .filter(([, count]) => Number(count) > 0)
    .sort((a, b) => Number(b[1]) - Number(a[1]))
    .slice(0, 6)
  const total = entries.reduce((sum, [, count]) => sum + Number(count), 0)
  return entries.map(([key, count]) => ({
    key,
    count: Number(count),
    percent: total > 0 ? Math.round((Number(count) / total) * 100) : 0
  }))
})

async function loadAlerts(params: Record<string, unknown>) {
  return fetchAuditAlerts(params)
}

async function loadOverview() {
  loading.value = true
  try {
    const [dashboardStats, archiveList] = await Promise.all([
      fetchAuditDashboard(),
      fetchAuditArchives()
    ])
    stats.value = dashboardStats
    archives.value = archiveList || []
  } catch (err: unknown) {
    // 加载审计概览失败
    showApiError(err, t('ops.audit.overview.loadFailed'))
  } finally {
    loading.value = false
  }
}

async function loadLatestIntegrity() {
  try {
    const latest = await fetchLatestAuditIntegrity()
    if (latest) {
      integrity.value = latest
    }
  } catch (err: unknown) {
    logWarn('AuditOverview', '拉取最近一次防篡改校验快照失败，已降级忽略', err)
  }
}

async function refreshAll() {
  await Promise.all([
    loadOverview(),
    alertTableRef.value?.reload()
  ])
}

async function onVerifyIntegrity() {
  verifying.value = true
  try {
    integrity.value = await verifyAuditIntegrity()
    if (integrity.value.allIntact) {
      // 防篡改 SHA-256 哈希链校验通过，审计记录完整无篡改
      ElMessage.success(t('ops.audit.overview.verifySuccess'))
    } else {
      // 警告：检测到审计哈希链异常，请立即核查！
      ElMessage.error(t('ops.audit.overview.verifyTampered'))
    }
  } catch (err: unknown) {
    // 哈希链校验失败
    showApiError(err, t('ops.audit.overview.verifyFailed'))
  } finally {
    verifying.value = false
  }
}

async function onRunArchive() {
  const retentionDays = stats.value?.hotRetentionDays ?? 90
  try {
    // 将把超过 {days} 天热保留期的未归档审计记录转存为只读冷归档文件，是否立即执行？ / 确认执行冷热归档
    await ElMessageBox.confirm(
      t('ops.audit.overview.archiveConfirmMessage', { days: retentionDays }),
      t('ops.audit.overview.archiveConfirmTitle'),
      {
        type: 'warning',
        // 确认 / 取消
        confirmButtonText: t('common.confirm'),
        cancelButtonText: t('common.cancel')
      }
    )
  } catch (err: unknown) {
    if (isUserCancelError(err)) {
      return
    }
    logWarn('AuditOverview', '打开归档确认对话框异常', err)
    return
  }

  archiving.value = true
  try {
    await runAuditArchive(retentionDays)
    // 冷热分离归档任务已执行完成
    ElMessage.success(t('ops.audit.overview.archiveSuccess'))
    archives.value = await fetchAuditArchives()
  } catch (err: unknown) {
    // 触发归档失败
    showApiError(err, t('ops.audit.overview.archiveFailed'))
  } finally {
    archiving.value = false
  }
}

async function onDownloadArchive(row: AuditArchiveLogItem) {
  downloadingId.value = row.id
  try {
    const filename = extractArchiveFilename(row.archivePath)
    await downloadAuditArchiveFile(row.id, filename !== '-' ? filename : undefined)
    // 冷归档文件已开始下载
    ElMessage.success(t('ops.audit.overview.downloadArchiveSuccess'))
  } catch (err: unknown) {
    // 下载冷归档文件失败
    showApiError(err, t('ops.audit.overview.downloadArchiveFailed'))
  } finally {
    downloadingId.value = null
  }
}

function extractArchiveFilename(path?: string | null): string {
  if (!path || path.trim() === '' || path.trim() === '-') {
    return '-'
  }
  const normalized = path.replace(/\\/g, '/')
  const segments = normalized.split('/')
  return segments[segments.length - 1] || '-'
}

function jumpToAlertSource(row: AuditAlertItem) {
  if (!row.traceId || row.traceId === 'N/A') return
  if (row.alertType === 'LOGIN_BRUTE_FORCE') {
    router.push({ path: '/audit/login-logs', query: { traceId: row.traceId } })
    return
  }
  router.push({ path: '/audit/agent-traces', query: { traceId: row.traceId } })
}

function drillToDataChanges() {
  router.push({ path: '/audit/data-changes' })
}

function drillToAgentTraces(extraQuery?: Record<string, string>) {
  router.push({ path: '/audit/agent-traces', query: extraQuery })
}

function drillToLoginLogs() {
  const hasFailed = (stats.value?.todayFailedLogins ?? 0) > 0
  router.push({
    path: '/audit/login-logs',
    query: hasFailed ? { status: 'FAILED' } : undefined
  })
}

function focusOpenAlerts() {
  activeTab.value = 'alerts'
  alertQuery.status = 'OPEN'
  alertQuery.alertType = ''
  alertTableRef.value?.search()
}

onMounted(() => {
  loadOverview()
  loadLatestIntegrity()
})
</script>

<template>
  <!-- 审计概览与治理看板 -->
  <CudxPage :title="t('pages.audit.overviewTitle')">
    <template #subtitle>
      <!-- Append-Only 不可篡改审计 · 实时异常告警 · 冷热分离归档（热数据保留 {days} 天） -->
      {{ t('ops.audit.overview.subtitle', { days: stats?.hotRetentionDays ?? 90 }) }}
    </template>
    <template #actions>
      <AuthPermission perm="audit:policy:edit">
        <el-button plain :icon="Setting" @click="auditPolicyDialogRef?.open()">
          <!-- 告警与保留策略 -->
          {{ t('ops.audit.policy.openBtn') }}
        </el-button>
      </AuthPermission>
      <AuthPermission perm="audit:integrity:verify">
        <el-button type="primary" plain :icon="CircleCheck" :loading="verifying" @click="onVerifyIntegrity">
          <!-- 防篡改哈希链校验 -->
          {{ t('ops.audit.overview.verifyIntegrity') }}
        </el-button>
      </AuthPermission>
      <AuthPermission perm="audit:archive:run">
        <el-button type="warning" plain :icon="FolderOpened" :loading="archiving" @click="onRunArchive">
          <!-- 执行冷热归档 -->
          {{ t('ops.audit.overview.runArchive') }}
        </el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="loading" @click="refreshAll">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- 四大审计域核心统计卡片（支持点击下钻） -->
    <div v-loading="loading" class="stat-grid">
      <div class="stat-card is-clickable" @click="drillToDataChanges">
        <!-- 数据变更审计总量 -->
        <div class="stat-label">{{ t('ops.audit.overview.totalDataChanges') }}</div>
        <div class="stat-value">{{ (stats?.totalDataChanges ?? 0).toLocaleString() }}</div>
        <!-- 今日新增：{count} -->
        <div class="stat-sub">{{ t('ops.audit.overview.todayAdded', { count: stats?.todayDataChanges ?? 0 }) }}</div>
      </div>

      <div class="stat-card is-clickable" @click="drillToAgentTraces()">
        <!-- Agent 执行轨迹总步数 -->
        <div class="stat-label">{{ t('ops.audit.overview.totalAgentSteps') }}</div>
        <div class="stat-value">{{ (stats?.totalAgentSteps ?? 0).toLocaleString() }}</div>
        <!-- 累计 Token {tokens} · 估算费用 ¥{cost} -->
        <div class="stat-sub">
          {{
            t('ops.audit.overview.agentStepsSub', {
              tokens: (stats?.totalTokens ?? 0).toLocaleString(),
              cost: Number(stats?.totalEstimatedCost ?? 0).toFixed(4)
            })
          }}
        </div>
      </div>

      <div
        class="stat-card is-clickable"
        :class="{ 'warn-card': (stats?.todayFailedLogins ?? 0) > 0 }"
        @click="drillToLoginLogs"
      >
        <!-- 登录安全审计总量 -->
        <div class="stat-label">{{ t('ops.audit.overview.totalLoginLogs') }}</div>
        <div class="stat-value">{{ (stats?.totalLoginLogs ?? 0).toLocaleString() }}</div>
        <!-- 今日登录 {today} · 失败 {failed} -->
        <div class="stat-sub">
          {{
            t('ops.audit.overview.todayLoginSub', {
              today: stats?.todayLoginLogs ?? 0,
              failed: stats?.todayFailedLogins ?? 0
            })
          }}
        </div>
      </div>

      <div
        class="stat-card is-clickable"
        :class="{ 'danger-card': (stats?.openAlertCount ?? 0) > 0 || (stats?.highRiskOrBlockedCount ?? 0) > 0 }"
        @click="focusOpenAlerts"
      >
        <!-- 高危动作 / 安全拦截 -->
        <div class="stat-label">{{ t('ops.audit.overview.highRiskOrBlocked') }}</div>
        <div class="stat-value">{{ (stats?.highRiskOrBlockedCount ?? 0).toLocaleString() }}</div>
        <!-- 待处置告警：{count} -->
        <div class="stat-sub">{{ t('ops.audit.overview.openAlerts', { count: stats?.openAlertCount ?? 0 }) }}</div>
      </div>
    </div>

    <!-- 风险与步骤分布紧凑概览（支持点击下钻） -->
    <div v-if="riskDistributionList.length > 0 || stepDistributionList.length > 0" class="dist-grid">
      <div class="dist-card">
        <!-- Agent 风险等级分布 -->
        <div class="dist-title">{{ t('ops.audit.overview.riskDistributionTitle') }}</div>
        <div v-if="riskDistributionList.length > 0" class="dist-list">
          <div
            v-for="item in riskDistributionList"
            :key="item.key"
            class="dist-row is-clickable"
            @click="drillToAgentTraces({ riskLevel: item.key })"
          >
            <div class="dist-tag-col">
              <BizDictTag code="audit_risk_level" :value="item.key" size="small" />
            </div>
            <div class="dist-bar-wrap">
              <div class="dist-bar-fill" :style="{ width: `${Math.max(item.percent, 4)}%` }" />
            </div>
            <div class="dist-num">{{ item.count.toLocaleString() }} ({{ item.percent }}%)</div>
          </div>
        </div>
        <!-- 暂无分布统计数据 -->
        <div v-else class="dist-empty">{{ t('ops.audit.overview.distributionEmpty') }}</div>
      </div>

      <div class="dist-card">
        <!-- Agent 执行步骤分布 -->
        <div class="dist-title">{{ t('ops.audit.overview.stepDistributionTitle') }}</div>
        <div v-if="stepDistributionList.length > 0" class="dist-list">
          <div
            v-for="item in stepDistributionList"
            :key="item.key"
            class="dist-row is-clickable"
            @click="drillToAgentTraces({ stepType: item.key })"
          >
            <div class="dist-tag-col">
              <BizDictTag code="audit_agent_event_type" :value="item.key" size="small" />
            </div>
            <div class="dist-bar-wrap">
              <div class="dist-bar-fill is-step" :style="{ width: `${Math.max(item.percent, 4)}%` }" />
            </div>
            <div class="dist-num">{{ item.count.toLocaleString() }} ({{ item.percent }}%)</div>
          </div>
        </div>
        <!-- 暂无分布统计数据 -->
        <div v-else class="dist-empty">{{ t('ops.audit.overview.distributionEmpty') }}</div>
      </div>
    </div>

    <!-- 哈希链校验结果横幅 -->
    <!-- 哈希链完整性校验通过（数据未被篡改） / 检测到审计哈希链异常！ -->
    <el-alert
      v-if="integrity"
      class="integrity-banner"
      :type="integrity.allIntact ? 'success' : 'error'"
      show-icon
      :closable="true"
      :title="integrity.allIntact ? t('ops.audit.overview.integrityPassedTitle') : t('ops.audit.overview.integrityFailedTitle')"
    >
      <template #default>
        <div class="integrity-detail">
          <!-- 数据变更链：已检 {count} 条 — {message} -->
          <span>{{ t('ops.audit.overview.dataChangeChain', { count: integrity.dataChangeChain.totalChecked, message: integrity.dataChangeChain.message }) }}</span>
          <!-- Agent 轨迹链：已检 {count} 条 — {message} -->
          <span>{{ t('ops.audit.overview.agentTraceChain', { count: integrity.agentTraceChain.totalChecked, message: integrity.agentTraceChain.message }) }}</span>
          <!-- 最近校验时间：{time} -->
          <span v-if="integrity.verifiedAt">{{ t('ops.audit.overview.integrityVerifiedAt', { time: formatDateTime(integrity.verifiedAt) }) }}</span>
        </div>
      </template>
    </el-alert>

    <!-- 告警与归档 Tabs -->
    <div class="table-section">
      <el-tabs v-model="activeTab" class="audit-tabs">
        <el-tab-pane name="alerts">
          <template #label>
            <!-- 实时异常告警 -->
            <span class="tab-label">
              <el-icon><Warning /></el-icon>
              <span>{{ t('ops.audit.overview.tabAlerts') }}</span>
              <el-tag
                v-if="(stats?.openAlertCount ?? 0) > 0"
                type="danger"
                size="small"
                round
                effect="dark"
              >
                {{ stats?.openAlertCount }}
              </el-tag>
            </span>
          </template>
          <!-- i18n(error-message): 加载实时异常告警失败 -->
          <CudxTable
            ref="alertTableRef"
            :request="loadAlerts"
            :query="alertQuery"
            stripe
            row-key="id"
            :error-message="t('ops.audit.overview.loadAlertsFailed')"
          >
            <template #search="{ search }">
              <!-- 处置状态 -->
              <BizDictSelect
                v-model="alertQuery.status"
                code="audit_alert_status"
                :placeholder="t('ops.audit.overview.filterAlertStatus')"
                style="width: 140px"
                @change="search"
              />
              <!-- 告警类型 -->
              <BizDictSelect
                v-model="alertQuery.alertType"
                code="audit_alert_type"
                :placeholder="t('ops.audit.overview.filterAlertType')"
                style="width: 180px"
                @change="search"
              />
            </template>

            <!-- 触发时间 -->
            <el-table-column prop="createdAt" :label="t('ops.audit.overview.colTriggerTime')" width="170">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <!-- 级别 -->
            <el-table-column prop="severity" :label="t('ops.audit.overview.colSeverity')" width="95">
              <template #default="{ row }">
                <BizDictTag code="audit_risk_level" :value="row.severity" />
              </template>
            </el-table-column>
            <!-- 告警类型 -->
            <el-table-column prop="alertType" :label="t('ops.audit.overview.colAlertType')" width="150">
              <template #default="{ row }">
                <BizDictTag code="audit_alert_type" :value="row.alertType" />
              </template>
            </el-table-column>
            <!-- 标题 -->
            <el-table-column prop="title" :label="t('ops.audit.overview.colTitle')" min-width="180" show-overflow-tooltip />
            <!-- 详情 -->
            <el-table-column prop="detail" :label="t('ops.audit.overview.colDetail')" min-width="260" show-overflow-tooltip />
            <!-- 关联 TraceId -->
            <el-table-column prop="traceId" :label="t('ops.audit.overview.colRelatedTraceId')" width="180" show-overflow-tooltip>
              <template #default="{ row }">
                <el-link
                  v-if="row.traceId && row.traceId !== 'N/A'"
                  type="primary"
                  @click="jumpToAlertSource(row)"
                >
                  {{ row.traceId }}
                </el-link>
                <span v-else>-</span>
              </template>
            </el-table-column>
            <!-- 状态 -->
            <el-table-column prop="status" :label="t('common.status')" width="110">
              <template #default="{ row }">
                <BizDictTag code="audit_alert_status" :value="row.status" />
              </template>
            </el-table-column>
            <!-- 操作 -->
            <el-table-column :label="t('common.actions')" width="120" fixed="right">
              <template #default="{ row }">
                <AuthPermission perm="audit:alert:handle">
                  <CudxLinkButton
                    v-if="row.status === 'OPEN' || row.status === 'ACKNOWLEDGED'"
                    preset="edit"
                    @click="alertHandleDialogRef?.open(row)"
                  >
                    <!-- 处置 -->
                    {{ t('ops.audit.overview.handleAction') }}
                  </CudxLinkButton>
                  <span v-else class="muted-text">{{ row.handledBy || '-' }}</span>
                </AuthPermission>
              </template>
            </el-table-column>
          </CudxTable>
        </el-tab-pane>

        <!-- 冷热分离归档记录 -->
        <el-tab-pane name="archives" :label="t('ops.audit.overview.tabArchives')">
          <CudxTable
            :data="archives"
            :loading="loading"
            :pagination="false"
            :show-search-actions="false"
            stripe
            row-key="id"
          >
            <!-- 执行时间 -->
            <el-table-column prop="createdAt" :label="t('ops.audit.overview.colExecTime')" width="170">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <!-- 审计类型 -->
            <el-table-column prop="auditType" :label="t('ops.audit.overview.colAuditType')" width="150">
              <template #default="{ row }">
                <BizDictTag code="audit_archive_category" :value="row.auditType" />
              </template>
            </el-table-column>
            <!-- 截止时间 -->
            <el-table-column prop="cutoffTime" :label="t('ops.audit.overview.colCutoffTime')" width="170">
              <template #default="{ row }">{{ formatDateTime(row.cutoffTime) }}</template>
            </el-table-column>
            <!-- 归档条数 -->
            <el-table-column prop="recordCount" :label="t('ops.audit.overview.colRecordCount')" width="100" />
            <!-- 归档文件 -->
            <el-table-column prop="archivePath" :label="t('ops.audit.overview.colArchiveFile')" min-width="240" show-overflow-tooltip>
              <template #default="{ row }">
                <span>{{ extractArchiveFilename(row.archivePath) }}</span>
              </template>
            </el-table-column>
            <!-- 文件 SHA-256 摘要 -->
            <el-table-column prop="fileSha256" :label="t('ops.audit.overview.colFileSha256')" min-width="200" show-overflow-tooltip>
              <template #default="{ row }">
                <CudxCopyText v-if="row.fileSha256 && row.fileSha256 !== '-'" :text="row.fileSha256" />
                <span v-else>-</span>
              </template>
            </el-table-column>
            <!-- 触发人 -->
            <el-table-column prop="triggeredBy" :label="t('ops.audit.overview.colTriggeredBy')" width="120" show-overflow-tooltip />
            <!-- 状态 -->
            <el-table-column prop="status" :label="t('common.status')" width="100">
              <template #default="{ row }">
                <BizDictTag code="audit_archive_status" :value="row.status" />
              </template>
            </el-table-column>
            <!-- 操作 -->
            <el-table-column :label="t('common.actions')" width="110" fixed="right">
              <template #default="{ row }">
                <AuthPermission perm="audit:export">
                  <CudxLinkButton
                    v-if="row.status === 'SUCCESS'"
                    preset="download"
                    :loading="downloadingId === row.id"
                    @click="onDownloadArchive(row)"
                  >
                    <!-- 下载 -->
                    {{ t('ops.audit.overview.downloadArchive') }}
                  </CudxLinkButton>
                  <span v-else class="muted-text">-</span>
                </AuthPermission>
              </template>
            </el-table-column>
          </CudxTable>
        </el-tab-pane>
      </el-tabs>
    </div>

    <AlertHandleDialog ref="alertHandleDialogRef" @submitted="refreshAll" />
    <AuditPolicyDialog ref="auditPolicyDialogRef" @saved="loadOverview" />
  </CudxPage>
</template>

<style scoped>
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}
.stat-card {
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  padding: 14px 16px;
  transition: border-color 0.2s ease, transform 0.15s ease;
}
.stat-card.is-clickable {
  cursor: pointer;
}
.stat-card.is-clickable:hover {
  border-color: var(--el-color-primary);
  transform: translateY(-1px);
}
.warn-card {
  border-color: var(--el-color-warning-light-5);
  background: var(--el-color-warning-light-9);
}
.danger-card {
  border-color: var(--cudx-danger-border);
  background: var(--cudx-danger-bg);
}
.stat-label {
  font-size: 12px;
  color: var(--cudx-text-muted);
}
.stat-value {
  font-size: 24px;
  font-weight: 700;
  color: var(--cudx-text-primary);
  margin: 4px 0;
}
.stat-sub {
  font-size: 12px;
  color: var(--cudx-text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.dist-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}
.dist-card {
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  padding: 10px 14px;
}
.dist-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--cudx-text-primary);
  margin-bottom: 8px;
}
.dist-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.dist-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 2px 4px;
  border-radius: 4px;
  transition: background-color 0.15s ease;
}
.dist-row.is-clickable {
  cursor: pointer;
}
.dist-row.is-clickable:hover {
  background: var(--el-fill-color-light);
}
.dist-tag-col {
  width: 112px;
  flex-shrink: 0;
}
.dist-bar-wrap {
  flex: 1;
  height: 6px;
  background: var(--el-fill-color-darker);
  border-radius: 3px;
  overflow: hidden;
}
.dist-bar-fill {
  height: 100%;
  background: var(--el-color-danger);
  border-radius: 3px;
}
.dist-bar-fill.is-step {
  background: var(--el-color-primary);
}
.dist-num {
  width: 96px;
  text-align: right;
  font-size: 12px;
  color: var(--cudx-text-muted);
  flex-shrink: 0;
}
.dist-empty {
  font-size: 12px;
  color: var(--cudx-text-placeholder);
  padding: 6px 0;
}
.integrity-banner {
  flex-shrink: 0;
}
.integrity-detail {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  font-size: 12px;
}
.table-section {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.audit-tabs {
  display: flex;
  flex-direction: column;
  height: 100%;
}
.audit-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
}
.audit-tabs :deep(.el-tab-pane) {
  height: 100%;
}
.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.muted-text {
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
@media (max-width: 1200px) {
  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .dist-grid {
    grid-template-columns: 1fr;
  }
}
</style>

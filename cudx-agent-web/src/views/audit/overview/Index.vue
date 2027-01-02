<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CircleCheck, FolderOpened, Refresh, Setting, Warning } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AlertHandleDialog from './AlertHandleDialog.vue'
import AuditPolicyDialog from './AuditPolicyDialog.vue'
import AuditOverviewStatsSection from './AuditOverviewStatsSection.vue'
import AuditArchiveListTab from './AuditArchiveListTab.vue'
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

const loading = shallowRef(false)
const verifying = shallowRef(false)
const archiving = shallowRef(false)
const downloadingId = shallowRef<string | null>(null)

const stats = ref<AuditDashboardStats | null>(null)
const integrity = ref<IntegrityVerifyResult | null>(null)
const archives = ref<AuditArchiveLogItem[]>([])
const activeTab = shallowRef<'alerts' | 'archives'>('alerts')

const alertQuery = reactive({
  status: '',
  alertType: ''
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
  await Promise.all([loadOverview(), alertTableRef.value?.reload()])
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

function extractArchiveFilename(path?: string | null): string {
  if (!path || path.trim() === '' || path.trim() === '-') {
    return '-'
  }
  const normalized = path.replace(/\\/g, '/')
  const segments = normalized.split('/')
  return segments[segments.length - 1] || '-'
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

    <AuditOverviewStatsSection
      :stats="stats"
      :integrity="integrity"
      :loading="loading"
      @drill-data-changes="drillToDataChanges"
      @drill-agent-traces="drillToAgentTraces"
      @drill-login-logs="drillToLoginLogs"
      @focus-open-alerts="focusOpenAlerts"
    />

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
          <AuditArchiveListTab
            :archives="archives"
            :loading="loading"
            :downloading-id="downloadingId"
            @download="onDownloadArchive"
          />
        </el-tab-pane>
      </el-tabs>
    </div>

    <AlertHandleDialog ref="alertHandleDialogRef" @submitted="refreshAll" />
    <AuditPolicyDialog ref="auditPolicyDialogRef" @saved="loadOverview" />
  </CudxPage>
</template>

<style scoped>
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
</style>

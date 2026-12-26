<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { formatDateTime } from '@/utils/date'
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { CircleCheck, Edit, FolderOpened, Refresh, Warning } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AlertHandleDialog from './AlertHandleDialog.vue'
import {
  fetchAuditAlerts,
  fetchAuditArchives,
  fetchAuditDashboard,
  runAuditArchive,
  verifyAuditIntegrity,
  type AuditAlertItem,
  type AuditArchiveLogItem,
  type AuditDashboardStats,
  type IntegrityVerifyResult
} from '@/api/audit'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'AuditOverviewView' })

const router = useRouter()
const alertHandleDialogRef = ref<InstanceType<typeof AlertHandleDialog> | null>(null)
const loading = ref(false)
const verifying = ref(false)
const archiving = ref(false)
const stats = ref<AuditDashboardStats | null>(null)
const integrity = ref<IntegrityVerifyResult | null>(null)
const alerts = ref<AuditAlertItem[]>([])
const archives = ref<AuditArchiveLogItem[]>([])
const activeTab = ref<'alerts' | 'archives'>('alerts')

async function loadAll() {
  loading.value = true
  try {
    const [s, a, ar] = await Promise.all([
      fetchAuditDashboard(),
      fetchAuditAlerts({ pageNum: 1, pageSize: 50 }),
      fetchAuditArchives()
    ])
    stats.value = s
    alerts.value = a.records || []
    archives.value = ar || []
  } catch (e: any) {
    showApiError(e, t('ops.audit.overview.loadFailed'))
  } finally {
    loading.value = false
  }
}

async function onVerifyIntegrity() {
  verifying.value = true
  try {
    integrity.value = await verifyAuditIntegrity()
    if (integrity.value.allIntact) {
      ElMessage.success(t('ops.audit.overview.verifySuccess'))
    } else {
      ElMessage.error(t('ops.audit.overview.verifyTampered'))
    }
  } catch (e: any) {
    showApiError(e, t('ops.audit.overview.verifyFailed'))
  } finally {
    verifying.value = false
  }
}

async function onRunArchive() {
  archiving.value = true
  try {
    await runAuditArchive(stats.value?.hotRetentionDays)
    ElMessage.success(t('ops.audit.overview.archiveSuccess'))
    archives.value = await fetchAuditArchives()
  } catch (e: any) {
    showApiError(e, t('ops.audit.overview.archiveFailed'))
  } finally {
    archiving.value = false
  }
}

function jumpToTrace(traceId?: string | null) {
  if (!traceId || traceId === 'N/A') return
  router.push({ path: '/audit/agent-traces', query: { traceId } })
}

const { t } = useI18n()
onMounted(loadAll)
</script>

<template>
  <CudxPage :title="t('pages.audit.overviewTitle')">
    <template #subtitle>
      {{ t('ops.audit.overview.subtitle', { days: stats?.hotRetentionDays ?? 90 }) }}
    </template>
    <template #actions>
      <AuthPermission perm="audit:integrity:verify">
        <el-button type="primary" plain :icon="CircleCheck" :loading="verifying" @click="onVerifyIntegrity">
          {{ t('ops.audit.overview.verifyIntegrity') }}
        </el-button>
      </AuthPermission>
      <AuthPermission perm="audit:archive:run">
        <el-button type="warning" plain :icon="FolderOpened" :loading="archiving" @click="onRunArchive">
          {{ t('ops.audit.overview.runArchive') }}
        </el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="loading" @click="loadAll">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- 统计卡片 -->
    <div class="stat-grid">
      <div class="stat-card">
        <div class="stat-label">{{ t('ops.audit.overview.totalDataChanges') }}</div>
        <div class="stat-value">{{ stats?.totalDataChanges ?? 0 }}</div>
        <div class="stat-sub">{{ t('ops.audit.overview.todayAdded', { count: stats?.todayDataChanges ?? 0 }) }}</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">{{ t('ops.audit.overview.totalAgentSteps') }}</div>
        <div class="stat-value">{{ stats?.totalAgentSteps ?? 0 }}</div>
        <div class="stat-sub">{{ t('ops.audit.overview.agentStepsSub') }}</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">{{ t('ops.audit.overview.totalTokens') }}</div>
        <div class="stat-value">{{ (stats?.totalTokens ?? 0).toLocaleString() }}</div>
        <div class="stat-sub">{{ t('ops.audit.overview.estimatedCost', { cost: Number(stats?.totalEstimatedCost ?? 0).toFixed(4) }) }}</div>
      </div>
      <div class="stat-card danger-card">
        <div class="stat-label">{{ t('ops.audit.overview.highRiskOrBlocked') }}</div>
        <div class="stat-value">{{ stats?.highRiskOrBlockedCount ?? 0 }}</div>
        <div class="stat-sub">{{ t('ops.audit.overview.openAlerts', { count: stats?.openAlertCount ?? 0 }) }}</div>
      </div>
    </div>

    <!-- 哈希链校验结果横幅 -->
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
          <span>{{ t('ops.audit.overview.dataChangeChain', { count: integrity.dataChangeChain.totalChecked, message: integrity.dataChangeChain.message }) }}</span>
          <span>{{ t('ops.audit.overview.agentTraceChain', { count: integrity.agentTraceChain.totalChecked, message: integrity.agentTraceChain.message }) }}</span>
        </div>
      </template>
    </el-alert>

    <!-- 告警与归档 Tabs -->
    <div class="table-section">
      <el-tabs v-model="activeTab" class="audit-tabs">
        <el-tab-pane name="alerts">
          <template #label>
            <span class="tab-label"><el-icon><Warning /></el-icon> {{ t('ops.audit.overview.tabAlerts', { count: alerts.length }) }}</span>
          </template>
          <CudxTable
            :data="alerts"
            :loading="loading"
            :pagination="false"
            :show-search-actions="false"
            stripe
            row-key="id"
          >
            <el-table-column prop="createdAt" :label="t('ops.audit.overview.colTriggerTime')" width="170">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="severity" :label="t('ops.audit.overview.colSeverity')" width="95">
              <template #default="{ row }">
                <BizDictTag code="audit_risk_level" :value="row.severity" />
              </template>
            </el-table-column>
            <el-table-column prop="alertType" :label="t('ops.audit.overview.colAlertType')" width="180" />
            <el-table-column prop="title" :label="t('ops.audit.overview.colTitle')" min-width="180" show-overflow-tooltip />
            <el-table-column prop="detail" :label="t('ops.audit.overview.colDetail')" min-width="260" show-overflow-tooltip />
            <el-table-column prop="traceId" :label="t('ops.audit.overview.colRelatedTraceId')" width="180" show-overflow-tooltip>
              <template #default="{ row }">
                <el-link
                  v-if="row.traceId && row.traceId !== 'N/A'"
                  type="primary"
                  @click="jumpToTrace(row.traceId)"
                >
                  {{ row.traceId }}
                </el-link>
                <span v-else>-</span>
              </template>
            </el-table-column>
            <el-table-column prop="status" :label="t('common.status')" width="110">
              <template #default="{ row }">
                <BizDictTag code="audit_alert_status" :value="row.status" />
              </template>
            </el-table-column>
            <el-table-column :label="t('common.actions')" width="120" fixed="right">
              <template #default="{ row }">
                <AuthPermission perm="audit:alert:handle">
                  <el-button
                    v-if="row.status === 'OPEN' || row.status === 'ACKNOWLEDGED'"
                    type="primary"
                    link
                    size="small"
                    :icon="Edit"
                    @click="alertHandleDialogRef?.open(row)"
                  >
                    {{ t('ops.audit.overview.handleAction') }}
                  </el-button>
                  <span v-else class="muted-text">{{ row.handledBy || '-' }}</span>
                </AuthPermission>
              </template>
            </el-table-column>
          </CudxTable>
        </el-tab-pane>

        <el-tab-pane name="archives" :label="t('ops.audit.overview.tabArchives')">
          <CudxTable
            :data="archives"
            :loading="loading"
            :pagination="false"
            :show-search-actions="false"
            stripe
            row-key="id"
          >
            <el-table-column prop="createdAt" :label="t('ops.audit.overview.colExecTime')" width="170">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="auditType" :label="t('ops.audit.overview.colAuditType')" width="140" />
            <el-table-column prop="cutoffTime" :label="t('ops.audit.overview.colCutoffTime')" width="170">
              <template #default="{ row }">{{ formatDateTime(row.cutoffTime) }}</template>
            </el-table-column>
            <el-table-column prop="recordCount" :label="t('ops.audit.overview.colRecordCount')" width="100" />
            <el-table-column prop="archivePath" :label="t('ops.audit.overview.colArchivePath')" min-width="240" show-overflow-tooltip />
            <el-table-column prop="fileSha256" :label="t('ops.audit.overview.colFileSha256')" min-width="200" show-overflow-tooltip />
            <el-table-column prop="triggeredBy" :label="t('ops.audit.overview.colTriggeredBy')" width="120" show-overflow-tooltip />
            <el-table-column prop="status" :label="t('common.status')" width="100">
              <template #default="{ row }">
                <BizDictTag code="audit_archive_status" :value="row.status" />
              </template>
            </el-table-column>
          </CudxTable>
        </el-tab-pane>
      </el-tabs>
    </div>

    <AlertHandleDialog ref="alertHandleDialogRef" @submitted="loadAll" />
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
}
.integrity-banner {
  flex-shrink: 0;
}
.integrity-detail {
  display: flex;
  gap: 24px;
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
  gap: 4px;
}
.muted-text {
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
</style>

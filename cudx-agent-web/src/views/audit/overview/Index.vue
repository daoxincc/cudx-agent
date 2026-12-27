<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { formatDateTime } from '@/utils/date'
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { CircleCheck, Edit, FolderOpened, Refresh, Setting, Warning } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AlertHandleDialog from './AlertHandleDialog.vue'
import AuditPolicyDialog from './AuditPolicyDialog.vue'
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
const auditPolicyDialogRef = ref<InstanceType<typeof AuditPolicyDialog> | null>(null)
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
    // 加载审计概览失败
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
      // 防篡改 SHA-256 哈希链校验通过，审计记录完整无篡改
      ElMessage.success(t('ops.audit.overview.verifySuccess'))
    } else {
      // 警告：检测到审计哈希链异常，请立即核查！
      ElMessage.error(t('ops.audit.overview.verifyTampered'))
    }
  } catch (e: any) {
    // 哈希链校验失败
    showApiError(e, t('ops.audit.overview.verifyFailed'))
  } finally {
    verifying.value = false
  }
}

async function onRunArchive() {
  archiving.value = true
  try {
    await runAuditArchive(stats.value?.hotRetentionDays)
    // 冷热分离归档任务已执行完成
    ElMessage.success(t('ops.audit.overview.archiveSuccess'))
    archives.value = await fetchAuditArchives()
  } catch (e: any) {
    // 触发归档失败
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
  <!-- 审计概览与治理看板 -->
  <CudxPage :title="t('pages.audit.overviewTitle')">
    <template #subtitle>
      <!-- Append-Only 不可篡改审计 · 实时异常告警 · 冷热分离归档（热数据保留 {days} 天） -->
      {{ t('ops.audit.overview.subtitle', { days: stats?.hotRetentionDays ?? 90 }) }}
    </template>
    <template #actions>
      <AuthPermission perm="audit:alert:handle">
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
      <el-button :icon="Refresh" :loading="loading" @click="loadAll">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- 统计卡片 -->
    <div class="stat-grid">
      <div class="stat-card">
        <!-- 数据变更审计总量 -->
        <div class="stat-label">{{ t('ops.audit.overview.totalDataChanges') }}</div>
        <div class="stat-value">{{ stats?.totalDataChanges ?? 0 }}</div>
        <!-- 今日新增：{count} -->
        <div class="stat-sub">{{ t('ops.audit.overview.todayAdded', { count: stats?.todayDataChanges ?? 0 }) }}</div>
      </div>
      <div class="stat-card">
        <!-- Agent 执行轨迹总步数 -->
        <div class="stat-label">{{ t('ops.audit.overview.totalAgentSteps') }}</div>
        <div class="stat-value">{{ stats?.totalAgentSteps ?? 0 }}</div>
        <!-- 覆盖推理 / 工具 / 护栏 -->
        <div class="stat-sub">{{ t('ops.audit.overview.agentStepsSub') }}</div>
      </div>
      <div class="stat-card">
        <!-- 累计 Token 消耗 -->
        <div class="stat-label">{{ t('ops.audit.overview.totalTokens') }}</div>
        <div class="stat-value">{{ (stats?.totalTokens ?? 0).toLocaleString() }}</div>
        <!-- 估算费用：${cost} -->
        <div class="stat-sub">{{ t('ops.audit.overview.estimatedCost', { cost: Number(stats?.totalEstimatedCost ?? 0).toFixed(4) }) }}</div>
      </div>
      <div class="stat-card danger-card">
        <!-- 高危动作 / 安全拦截 -->
        <div class="stat-label">{{ t('ops.audit.overview.highRiskOrBlocked') }}</div>
        <div class="stat-value">{{ stats?.highRiskOrBlockedCount ?? 0 }}</div>
        <!-- 未处置告警：{count} -->
        <div class="stat-sub">{{ t('ops.audit.overview.openAlerts', { count: stats?.openAlertCount ?? 0 }) }}</div>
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
        </div>
      </template>
    </el-alert>

    <!-- 告警与归档 Tabs -->
    <div class="table-section">
      <el-tabs v-model="activeTab" class="audit-tabs">
        <el-tab-pane name="alerts">
          <template #label>
            <!-- 实时异常告警 ({count}) -->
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
            <el-table-column prop="alertType" :label="t('ops.audit.overview.colAlertType')" width="180" />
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
                  @click="jumpToTrace(row.traceId)"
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
                  <el-button
                    v-if="row.status === 'OPEN' || row.status === 'ACKNOWLEDGED'"
                    type="primary"
                    link
                    size="small"
                    :icon="Edit"
                    @click="alertHandleDialogRef?.open(row)"
                  >
                    <!-- 处置 -->
                    {{ t('ops.audit.overview.handleAction') }}
                  </el-button>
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
            <el-table-column prop="auditType" :label="t('ops.audit.overview.colAuditType')" width="140" />
            <!-- 截止时间 -->
            <el-table-column prop="cutoffTime" :label="t('ops.audit.overview.colCutoffTime')" width="170">
              <template #default="{ row }">{{ formatDateTime(row.cutoffTime) }}</template>
            </el-table-column>
            <!-- 归档条数 -->
            <el-table-column prop="recordCount" :label="t('ops.audit.overview.colRecordCount')" width="100" />
            <!-- 冷存储路径 -->
            <el-table-column prop="archivePath" :label="t('ops.audit.overview.colArchivePath')" min-width="240" show-overflow-tooltip />
            <!-- 文件 SHA-256 摘要 -->
            <el-table-column prop="fileSha256" :label="t('ops.audit.overview.colFileSha256')" min-width="200" show-overflow-tooltip />
            <!-- 触发人 -->
            <el-table-column prop="triggeredBy" :label="t('ops.audit.overview.colTriggeredBy')" width="120" show-overflow-tooltip />
            <!-- 状态 -->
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
    <AuditPolicyDialog ref="auditPolicyDialogRef" @saved="loadAll" />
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

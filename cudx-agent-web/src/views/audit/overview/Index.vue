<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { CircleCheck, Refresh, Warning, FolderOpened } from '@element-plus/icons-vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxDialog from '../../../components/CudxDialog.vue'
import {
  fetchAuditAlerts,
  fetchAuditArchives,
  fetchAuditDashboard,
  handleAuditAlert,
  runAuditArchive,
  verifyAuditIntegrity,
  type AuditAlertItem,
  type AuditArchiveLogItem,
  type AuditDashboardStats,
  type IntegrityVerifyResult
} from '../../../api/audit'
import { showApiError } from '../../../api/http'

defineOptions({ name: 'AuditOverviewView' })

const router = useRouter()
const loading = ref(false)
const verifying = ref(false)
const archiving = ref(false)
const stats = ref<AuditDashboardStats | null>(null)
const integrity = ref<IntegrityVerifyResult | null>(null)
const alerts = ref<AuditAlertItem[]>([])
const archives = ref<AuditArchiveLogItem[]>([])
const activeTab = ref<'alerts' | 'archives'>('alerts')

const handleDialogVisible = ref(false)
const currentAlert = ref<AuditAlertItem | null>(null)
const handleForm = ref({ status: 'ACKNOWLEDGED', comment: '' })
const handling = ref(false)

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
    showApiError(e, '加载审计概览失败')
  } finally {
    loading.value = false
  }
}

async function onVerifyIntegrity() {
  verifying.value = true
  try {
    integrity.value = await verifyAuditIntegrity()
    if (integrity.value.allIntact) {
      ElMessage.success('防篡改 SHA-256 哈希链校验通过，审计记录完整无篡改')
    } else {
      ElMessage.error('警告：检测到审计哈希链异常，请立即核查！')
    }
  } catch (e: any) {
    showApiError(e, '哈希链校验失败')
  } finally {
    verifying.value = false
  }
}

async function onRunArchive() {
  archiving.value = true
  try {
    await runAuditArchive(stats.value?.hotRetentionDays)
    ElMessage.success('冷热分离归档任务已执行完成')
    archives.value = await fetchAuditArchives()
  } catch (e: any) {
    showApiError(e, '触发归档失败')
  } finally {
    archiving.value = false
  }
}

function openHandleDialog(row: AuditAlertItem) {
  currentAlert.value = row
  handleForm.value = { status: 'RESOLVED', comment: '' }
  handleDialogVisible.value = true
}

async function submitHandleAlert() {
  if (!currentAlert.value) return
  handling.value = true
  try {
    await handleAuditAlert(currentAlert.value.id, handleForm.value)
    ElMessage.success('告警状态已更新')
    handleDialogVisible.value = false
    await loadAll()
  } catch (e: any) {
    showApiError(e, '处置告警失败')
  } finally {
    handling.value = false
  }
}

function jumpToTrace(traceId?: string | null) {
  if (!traceId || traceId === 'N/A') return
  router.push({ path: '/audit/agent-traces', query: { traceId } })
}

function severityTagType(severity: string) {
  if (severity === 'CRITICAL') return 'danger'
  if (severity === 'HIGH') return 'warning'
  return 'info'
}

function statusTagType(status: string) {
  if (status === 'OPEN') return 'danger'
  if (status === 'ACKNOWLEDGED') return 'warning'
  if (status === 'RESOLVED') return 'success'
  return 'info'
}

function formatTime(val?: string | null) {
  if (!val) return '-'
  return val.replace('T', ' ').slice(0, 19)
}

onMounted(loadAll)
</script>

<template>
  <div class="audit-overview-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">审计概览与治理看板</h2>
        <p class="page-subtitle">Append-Only 不可篡改审计 · 实时异常告警 · 冷热分离归档（热数据保留 {{ stats?.hotRetentionDays ?? 90 }} 天）</p>
      </div>
      <div class="header-actions">
        <AuthPermission code="audit:integrity:verify">
          <el-button type="primary" plain :icon="CircleCheck" :loading="verifying" @click="onVerifyIntegrity">
            防篡改哈希链校验
          </el-button>
        </AuthPermission>
        <AuthPermission code="audit:archive:run">
          <el-button type="warning" plain :icon="FolderOpened" :loading="archiving" @click="onRunArchive">
            执行冷热归档
          </el-button>
        </AuthPermission>
        <el-button :icon="Refresh" :loading="loading" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <!-- 统计卡片 -->
    <div class="stat-grid">
      <div class="stat-card">
        <div class="stat-label">数据变更审计总量</div>
        <div class="stat-value">{{ stats?.totalDataChanges ?? 0 }}</div>
        <div class="stat-sub">今日新增：{{ stats?.todayDataChanges ?? 0 }}</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">Agent 执行轨迹总步数</div>
        <div class="stat-value">{{ stats?.totalAgentSteps ?? 0 }}</div>
        <div class="stat-sub">覆盖推理 / 工具 / 护栏</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">累计 Token 消耗</div>
        <div class="stat-value">{{ (stats?.totalTokens ?? 0).toLocaleString() }}</div>
        <div class="stat-sub">估算费用：${{ Number(stats?.totalEstimatedCost ?? 0).toFixed(4) }}</div>
      </div>
      <div class="stat-card danger-card">
        <div class="stat-label">高危动作 / 安全拦截</div>
        <div class="stat-value">{{ stats?.highRiskOrBlockedCount ?? 0 }}</div>
        <div class="stat-sub">未处置告警：{{ stats?.openAlertCount ?? 0 }}</div>
      </div>
    </div>

    <!-- 哈希链校验结果横幅 -->
    <el-alert
      v-if="integrity"
      class="integrity-banner"
      :type="integrity.allIntact ? 'success' : 'error'"
      show-icon
      :closable="true"
      :title="integrity.allIntact ? '哈希链完整性校验通过（数据未被篡改）' : '检测到审计哈希链异常！'"
    >
      <template #default>
        <div class="integrity-detail">
          <span>数据变更链：已检 {{ integrity.dataChangeChain.totalChecked }} 条 — {{ integrity.dataChangeChain.message }}</span>
          <span>Agent 轨迹链：已检 {{ integrity.agentTraceChain.totalChecked }} 条 — {{ integrity.agentTraceChain.message }}</span>
        </div>
      </template>
    </el-alert>

    <!-- 告警与归档 Tabs -->
    <div class="table-section">
      <el-tabs v-model="activeTab" class="audit-tabs">
        <el-tab-pane name="alerts">
          <template #label>
            <span class="tab-label"><el-icon><Warning /></el-icon> 实时异常告警 ({{ alerts.length }})</span>
          </template>
          <el-table :data="alerts" border stripe height="100%" v-loading="loading">
            <el-table-column prop="createdAt" label="触发时间" width="170">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="severity" label="级别" width="95">
              <template #default="{ row }">
                <el-tag :type="severityTagType(row.severity)" size="small">{{ row.severity }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="alertType" label="告警类型" width="180" />
            <el-table-column prop="title" label="标题" min-width="180" show-overflow-tooltip />
            <el-table-column prop="detail" label="详情" min-width="260" show-overflow-tooltip />
            <el-table-column prop="traceId" label="关联 TraceId" width="180" show-overflow-tooltip>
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
            <el-table-column prop="status" label="状态" width="110">
              <template #default="{ row }">
                <el-tag :type="statusTagType(row.status)" size="small">{{ row.status }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="110" fixed="right">
              <template #default="{ row }">
                <AuthPermission code="audit:alert:handle">
                  <el-button
                    v-if="row.status === 'OPEN' || row.status === 'ACKNOWLEDGED'"
                    type="primary"
                    link
                    size="small"
                    @click="openHandleDialog(row)"
                  >
                    处置
                  </el-button>
                  <span v-else class="muted-text">{{ row.handledBy || '-' }}</span>
                </AuthPermission>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane name="archives" label="冷热分离归档记录">
          <el-table :data="archives" border stripe height="100%" v-loading="loading">
            <el-table-column prop="createdAt" label="执行时间" width="170">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="auditType" label="审计类型" width="140" />
            <el-table-column prop="cutoffTime" label="截止时间" width="170">
              <template #default="{ row }">{{ formatTime(row.cutoffTime) }}</template>
            </el-table-column>
            <el-table-column prop="recordCount" label="归档条数" width="100" />
            <el-table-column prop="archivePath" label="冷存储路径" min-width="240" show-overflow-tooltip />
            <el-table-column prop="fileSha256" label="文件 SHA-256 摘要" min-width="200" show-overflow-tooltip />
            <el-table-column prop="triggeredBy" label="触发人" width="120" />
            <el-table-column prop="status" label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="row.status === 'SUCCESS' ? 'success' : row.status === 'FAILED' ? 'danger' : 'info'" size="small">
                  {{ row.status }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </div>

    <CudxDialog v-model="handleDialogVisible" title="处置审计告警" width="460px" destroy-on-close>
      <el-form :model="handleForm" label-width="88px">
        <el-form-item label="处置状态">
          <el-select v-model="handleForm.status" style="width: 100%">
            <el-option label="已确认 (ACKNOWLEDGED)" value="ACKNOWLEDGED" />
            <el-option label="已解决 (RESOLVED)" value="RESOLVED" />
            <el-option label="已忽略 (IGNORED)" value="IGNORED" />
          </el-select>
        </el-form-item>
        <el-form-item label="处置说明">
          <el-input v-model="handleForm.comment" type="textarea" :rows="3" placeholder="请输入核查结论或处置意见" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="handleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="handling" @click="submitHandleAlert">确认提交</el-button>
      </template>
    </CudxDialog>
  </div>
</template>

<style scoped>
.audit-overview-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  overflow: hidden;
  gap: 12px;
  padding: 16px;
  box-sizing: border-box;
}
.page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}
.page-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: #1f2937;
}
.page-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  color: #6b7280;
}
.header-actions {
  display: flex;
  gap: 8px;
}
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  flex-shrink: 0;
}
.stat-card {
  background: #fff;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 14px 16px;
}
.danger-card {
  border-color: #fecaca;
  background: #fef2f2;
}
.stat-label {
  font-size: 12px;
  color: #6b7280;
}
.stat-value {
  font-size: 24px;
  font-weight: 700;
  color: #111827;
  margin: 4px 0;
}
.stat-sub {
  font-size: 12px;
  color: #6b7280;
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
  background: #fff;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 12px;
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
  color: #9ca3af;
  font-size: 12px;
}
</style>

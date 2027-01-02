<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Download, Refresh, Search, Setting } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'
import DetailDrawer from './DetailDrawer.vue'
import SessionPolicyDialog from './SessionPolicyDialog.vue'
import {
  exportLoginLogsFile,
  fetchLoginLogAudits,
  type LoginLogAuditItem
} from '@/api/audit'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'AuditLoginLogsView' })

useDict('audit_login_event_type', 'audit_login_method', 'audit_login_status')
const route = useRoute()
const tableRef = ref<CudxTableInstance<LoginLogAuditItem> | null>(null)
const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)
const sessionPolicyDialogRef = ref<InstanceType<typeof SessionPolicyDialog> | null>(null)
const exporting = ref(false)
const timeRange = ref<[string, string] | null>(null)

const query = reactive({
  keyword: '',
  eventType: '',
  loginMethod: '',
  status: typeof route.query.status === 'string' ? route.query.status : '',
  traceId: typeof route.query.traceId === 'string' ? route.query.traceId : ''
})

watch(
  () => [route.query.status, route.query.traceId] as const,
  ([nextStatus, nextTraceId]) => {
    const statusVal = typeof nextStatus === 'string' ? nextStatus : ''
    const traceVal = typeof nextTraceId === 'string' ? nextTraceId : ''
    if (statusVal !== query.status || traceVal !== query.traceId) {
      query.status = statusVal
      query.traceId = traceVal
      tableRef.value?.search()
    }
  }
)

function buildParams(extra: Record<string, unknown> = {}) {
  const params: Record<string, unknown> = { ...query, ...extra }
  if (timeRange.value && timeRange.value.length === 2) {
    params.startTime = timeRange.value[0]
    params.endTime = timeRange.value[1]
  }
  return params
}

async function loadLoginLogs(params: Record<string, unknown>) {
  return fetchLoginLogAudits(buildParams(params))
}

function handleReset() {
  timeRange.value = null
}

async function onExport(format: 'xlsx' | 'json') {
  exporting.value = true
  try {
    await exportLoginLogsFile(format, buildParams())
    // 已导出带合规水印的 {format} 文件
    ElMessage.success(t('ops.audit.exportSuccess', { format: format.toUpperCase() }))
  } catch (err: unknown) {
    // 导出登录日志失败
    showApiError(err, t('ops.audit.loginLogs.exportFailed'))
  } finally {
    exporting.value = false
  }
}
const { t } = useI18n()
</script>

<template>
  <!-- 登录日志 / 记录用户登录成功/失败、主动登出与组织切换轨迹，支持防暴力破解异常告警与带水印合规导出 -->
  <CudxPage
    :title="t('pages.audit.loginLogsTitle')"
    :subtitle="t('ops.audit.loginLogs.subtitle')"
  >
    <template #actions>
      <AuthPermission perm="sys:user:edit">
        <!-- 会话有效期策略 -->
        <el-button plain :icon="Setting" @click="sessionPolicyDialogRef?.open()">{{ t('ops.audit.sessionPolicy.openBtn') }}</el-button>
      </AuthPermission>
      <AuthPermission perm="audit:login:export">
        <!-- 导出 -->
        <el-button :icon="Download" :loading="exporting" @click="onExport('xlsx')">{{ t('common.export') }} Excel</el-button>
        <!-- 导出 -->
        <el-button :icon="Download" :loading="exporting" @click="onExport('json')">{{ t('common.export') }} JSON</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载登录日志失败 -->
    <CudxTable
      ref="tableRef"
      :request="loadLoginLogs"
      :query="query"
      row-key="id"
      :error-message="t('ops.audit.loginLogs.loadFailed')"
      @reset="handleReset"
    >
      <template #search="{ search }">
        <!-- 搜索用户名 / 客户端 IP -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('ops.audit.loginLogs.keywordPlaceholder')"
          clearable
          :prefix-icon="Search"
          style="width: 210px"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 事件类型 -->
        <BizDictSelect
          v-model="query.eventType"
          code="audit_login_event_type"
          :placeholder="t('ops.audit.loginLogs.eventType')"
          style="width: 130px"
          @change="search"
        />
        <!-- 登录状态 -->
        <BizDictSelect
          v-model="query.status"
          code="audit_login_status"
          :placeholder="t('ops.audit.loginLogs.loginStatus')"
          style="width: 120px"
          @change="search"
        />
        <!-- 认证方式 -->
        <BizDictSelect
          v-model="query.loginMethod"
          code="audit_login_method"
          :placeholder="t('ops.audit.loginLogs.loginMethod')"
          style="width: 130px"
          @change="search"
        />
        <!-- 至 / 开始时间 / 结束时间 -->
        <el-date-picker
          v-model="timeRange"
          type="datetimerange"
          :range-separator="t('ops.audit.loginLogs.rangeSeparator')"
          :start-placeholder="t('ops.audit.loginLogs.startTime')"
          :end-placeholder="t('ops.audit.loginLogs.endTime')"
          value-format="YYYY-MM-DDTHH:mm:ssZ"
          style="width: 340px"
          @change="search"
        />
      </template>

      <!-- 时间 -->
      <el-table-column :label="t('ops.audit.loginLogs.colTime')" width="168">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>

      <!-- 用户名 -->
      <el-table-column prop="username" :label="t('auth.username')" min-width="120" show-overflow-tooltip />

      <!-- 事件类型 -->
      <el-table-column :label="t('ops.audit.loginLogs.eventType')" width="110" align="center">
        <template #default="{ row }">
          <BizDictTag code="audit_login_event_type" :value="row.eventType" />
        </template>
      </el-table-column>

      <!-- 认证方式 -->
      <el-table-column :label="t('ops.audit.loginLogs.loginMethod')" width="115" align="center">
        <template #default="{ row }">
          <BizDictTag code="audit_login_method" :value="row.loginMethod" />
        </template>
      </el-table-column>

      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="audit_login_status" :value="row.status" />
        </template>
      </el-table-column>

      <!-- 客户端 IP -->
      <el-table-column :label="t('ops.audit.loginLogs.colClientIp')" width="145" show-overflow-tooltip>
        <template #default="{ row }">
          <code class="mono">{{ row.clientIp || '-' }}</code>
        </template>
      </el-table-column>

      <!-- 终端环境 -->
      <el-table-column :label="t('ops.audit.loginLogs.colDevice')" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">
          <!-- 未知 -->
          {{ row.os || t('ops.audit.unknown') }} / {{ row.browser || t('ops.audit.unknown') }}
        </template>
      </el-table-column>

      <!-- 失败原因 -->
      <el-table-column :label="t('ops.audit.loginLogs.colFailureReason')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.failureReason" class="failure-text">{{ row.failureReason }}</span>
          <span v-else class="muted">-</span>
        </template>
      </el-table-column>

      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="95" fixed="right" align="center">
        <template #default="{ row }">
          <CudxLinkButton preset="view" @click="detailDrawerRef?.open(row)">
            <!-- 详情 -->
            {{ t('ops.audit.detail') }}
          </CudxLinkButton>
        </template>
      </el-table-column>
    </CudxTable>

    <DetailDrawer ref="detailDrawerRef" />
    <SessionPolicyDialog ref="sessionPolicyDialogRef" />
  </CudxPage>
</template>

<style scoped>
.mono {
  font-family: var(--cudx-font-mono);
  font-size: 12px;
}

.failure-text {
  color: var(--el-color-danger);
}

.muted {
  color: var(--cudx-text-placeholder);
}
</style>

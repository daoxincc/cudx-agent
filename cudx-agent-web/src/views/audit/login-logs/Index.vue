<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Download, Refresh, Search, View } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import DetailDrawer from './DetailDrawer.vue'
import {
  exportLoginLogsFile,
  fetchLoginLogAudits,
  type LoginLogAuditItem
} from '@/api/audit'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'AuditLoginLogsView' })

const tableRef = ref<CudxTableInstance<LoginLogAuditItem> | null>(null)
const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)
const exporting = ref(false)
const timeRange = ref<[string, string] | null>(null)

const query = reactive({
  keyword: '',
  eventType: '',
  loginMethod: '',
  status: ''
})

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
    ElMessage.success(`已导出带合规水印的 ${format.toUpperCase()} 文件`)
  } catch (err: unknown) {
    showApiError(err, '导出登录日志失败')
  } finally {
    exporting.value = false
  }
}
const { t } = useI18n()
</script>

<template>
  <CudxPage
    :title="t('pages.audit.loginLogsTitle')"
    subtitle="记录用户登录成功/失败、主动登出与组织切换轨迹，支持防暴力破解异常告警与带水印合规导出"
  >
    <template #actions>
      <AuthPermission perm="audit:login:export">
        <el-button :icon="Download" :loading="exporting" @click="onExport('xlsx')">{{ t('common.export') }} Excel</el-button>
        <el-button :icon="Download" :loading="exporting" @click="onExport('json')">{{ t('common.export') }} JSON</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadLoginLogs"
      :query="query"
      row-key="id"
      error-message="加载登录日志失败"
      @reset="handleReset"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          placeholder="搜索用户名 / 客户端 IP"
          clearable
          :prefix-icon="Search"
          style="width: 210px"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.eventType"
          code="audit_login_event_type"
          placeholder="事件类型"
          style="width: 130px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.status"
          code="audit_login_status"
          placeholder="登录状态"
          style="width: 120px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.loginMethod"
          code="audit_login_method"
          placeholder="认证方式"
          style="width: 130px"
          @change="search"
        />
        <el-date-picker
          v-model="timeRange"
          type="datetimerange"
          range-separator="至"
          start-placeholder="开始时间"
          end-placeholder="结束时间"
          value-format="YYYY-MM-DDTHH:mm:ssZ"
          style="width: 340px"
          @change="search"
        />
      </template>

      <el-table-column label="时间" width="168">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>

      <el-table-column prop="username" label="用户名" min-width="120" show-overflow-tooltip />

      <el-table-column label="事件类型" width="110" align="center">
        <template #default="{ row }">
          <BizDictTag code="audit_login_event_type" :value="row.eventType" />
        </template>
      </el-table-column>

      <el-table-column label="认证方式" width="115" align="center">
        <template #default="{ row }">
          <BizDictTag code="audit_login_method" :value="row.loginMethod" />
        </template>
      </el-table-column>

      <el-table-column label="状态" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="audit_login_status" :value="row.status" />
        </template>
      </el-table-column>

      <el-table-column label="客户端 IP" width="145" show-overflow-tooltip>
        <template #default="{ row }">
          <code class="mono">{{ row.clientIp || '-' }}</code>
        </template>
      </el-table-column>

      <el-table-column label="终端环境" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">
          {{ row.os || '未知' }} / {{ row.browser || '未知' }}
        </template>
      </el-table-column>

      <el-table-column label="失败原因" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.failureReason" class="failure-text">{{ row.failureReason }}</span>
          <span v-else class="muted">-</span>
        </template>
      </el-table-column>

      <el-table-column label="操作" width="95" fixed="right" align="center">
        <template #default="{ row }">
          <el-button
            type="primary"
            link
            size="small"
            :icon="View"
            @click="detailDrawerRef?.open(row)"
          >
            详情
          </el-button>
        </template>
      </el-table-column>
    </CudxTable>

    <DetailDrawer ref="detailDrawerRef" />
  </CudxPage>
</template>

<style scoped>
.mono {
  font-family: 'Cascadia Code', 'Fira Code', Consolas, monospace;
  font-size: 12px;
}

.failure-text {
  color: var(--el-color-danger);
}

.muted {
  color: #94a3b8;
}
</style>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh, RefreshRight, View } from '@element-plus/icons-vue'
import { integrationApi, type IntegrationInvokeLog } from '../../../api/integration'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'

const tableRef = ref<InstanceType<typeof CudxTable<IntegrationInvokeLog>> | null>(null)
const detailVisible = ref(false)
const activeLog = ref<IntegrationInvokeLog | null>(null)
const retryingId = ref<string | null>(null)

const query = reactive({
  keyword: '',
  protocol: '',
  callerModule: '',
  success: '' as boolean | ''
})

const PROTOCOL_LABEL: Record<string, string> = {
  REST: 'REST',
  SOAP_1_1: 'SOAP 1.1',
  SOAP_1_2: 'SOAP 1.2'
}

const CALLER_LABEL: Record<string, string> = {
  DEBUG: '在线调试',
  WORKFLOW: '工作流',
  JOB: '定时任务',
  AGENT: '智能体',
  RETRY: '手动重放',
  INTERNAL: '内部调用'
}

async function fetchLogs(params: { pageNum: number; pageSize: number }) {
  return integrationApi.pageLogs({
    keyword: query.keyword,
    protocol: query.protocol,
    callerModule: query.callerModule,
    success: query.success,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

function openDetail(row: IntegrationInvokeLog) {
  activeLog.value = row
  detailVisible.value = true
}

function formatJsonBlock(raw?: string): string {
  if (!raw) return '（空）'
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}

async function handleRetry(row: IntegrationInvokeLog) {
  try {
    await ElMessageBox.confirm(
      `确定使用原始参数重新调用接口「${row.endpointName || row.endpointCode}」吗？`,
      '重放调用',
      {
        type: 'warning',
        confirmButtonText: '确定重放',
        cancelButtonText: '取消'
      }
    )
    retryingId.value = row.id
    const res = await integrationApi.retryLog(row.id)
    if (res.success) {
      ElMessage.success(`重放成功（HTTP ${res.statusCode}，耗时 ${res.durationMs}ms）`)
    } else {
      ElMessage.warning(`重放返回失败：${res.errorMessage || `HTTP ${res.statusCode}`}`)
    }
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '重放调用失败')
    }
  } finally {
    retryingId.value = null
  }
}
</script>

<template>
  <CudxPage
    title="接口调用日志"
    subtitle="集中审计外部 REST / SOAP 接口的出站请求报文（自动脱敏）、响应耗时与异常重放"
  >
    <template #actions>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="fetchLogs"
      :query="query"
      error-message="加载外部接口调用日志失败"
    >
      <template #search>
        <el-input
          v-model="query.keyword"
          placeholder="搜索系统编码 / 接口编码 / URL"
          clearable
          style="width: 240px"
        />
        <el-select v-model="query.protocol" placeholder="全部协议" clearable style="width: 130px">
          <el-option label="REST" value="REST" />
          <el-option label="SOAP 1.1" value="SOAP_1_1" />
          <el-option label="SOAP 1.2" value="SOAP_1_2" />
        </el-select>
        <el-select v-model="query.callerModule" placeholder="调用来源" clearable style="width: 130px">
          <el-option label="在线调试" value="DEBUG" />
          <el-option label="工作流" value="WORKFLOW" />
          <el-option label="定时任务" value="JOB" />
          <el-option label="手动重放" value="RETRY" />
          <el-option label="内部调用" value="INTERNAL" />
        </el-select>
        <el-select v-model="query.success" placeholder="执行状态" clearable style="width: 120px">
          <el-option label="成功" :value="true" />
          <el-option label="失败" :value="false" />
        </el-select>
      </template>

      <el-table-column prop="systemCode" label="外部系统" width="130" show-overflow-tooltip />
      <el-table-column label="接口名称 / 编码" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="ep-cell">
            <strong>{{ row.endpointName || row.endpointCode }}</strong>
            <span class="ep-code">{{ row.endpointCode }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="协议" width="96" align="center">
        <template #default="{ row }">
          <el-tag size="small" :type="row.protocol === 'REST' ? 'primary' : 'warning'" effect="plain">
            {{ PROTOCOL_LABEL[row.protocol] || row.protocol }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="96" align="center">
        <template #default="{ row }">
          <el-tag size="small" type="info" effect="plain">
            {{ CALLER_LABEL[row.callerModule] || row.callerModule }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110" align="center">
        <template #default="{ row }">
          <el-tag size="small" :type="row.success ? 'success' : 'danger'">
            {{ row.success ? `成功 (${row.statusCode})` : `失败 (${row.statusCode || 'ERR'})` }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="耗时" width="90" align="right">
        <template #default="{ row }">{{ row.durationMs }} ms</template>
      </el-table-column>
      <el-table-column label="调用时间" width="175">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" link :icon="View" @click="openDetail(row)">
            报文详情
          </el-button>
          <AuthPermission perm="integration:log:retry">
            <el-button
              size="small"
              type="warning"
              link
              :icon="RefreshRight"
              :loading="retryingId === row.id"
              @click="handleRetry(row)"
            >
              重放
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <CudxDrawer v-model="detailVisible" title="外部接口调用报文详情" size="760px">
      <div v-if="activeLog" class="log-detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="外部系统">{{ activeLog.systemCode }}</el-descriptions-item>
          <el-descriptions-item label="接口编码">{{ activeLog.endpointCode }}</el-descriptions-item>
          <el-descriptions-item label="协议 / 方法">
            {{ PROTOCOL_LABEL[activeLog.protocol] || activeLog.protocol }} · {{ activeLog.httpMethod }}
          </el-descriptions-item>
          <el-descriptions-item label="状态 / 耗时">
            <el-tag size="small" :type="activeLog.success ? 'success' : 'danger'">
              {{ activeLog.success ? '成功' : '失败' }} (HTTP {{ activeLog.statusCode }})
            </el-tag>
            <span style="margin-left: 8px">{{ activeLog.durationMs }} ms</span>
          </el-descriptions-item>
          <el-descriptions-item label="请求地址" :span="2">
            <span class="mono-inline">{{ activeLog.requestUrl }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="调用来源">
            {{ CALLER_LABEL[activeLog.callerModule] || activeLog.callerModule }}
            <span v-if="activeLog.callerRefId">（{{ activeLog.callerRefId }}）</span>
          </el-descriptions-item>
          <el-descriptions-item label="调用时间">
            {{ formatDateTime(activeLog.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="activeLog.errorMessage" label="错误信息" :span="2">
            <span style="color: #dc2626">{{ activeLog.errorMessage }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="code-section">
          <div class="code-title">请求头（敏感凭证已自动脱敏）</div>
          <pre class="code-box">{{ formatJsonBlock(activeLog.requestHeaders) }}</pre>
        </div>

        <div class="code-section">
          <div class="code-title">调用参数</div>
          <pre class="code-box">{{ formatJsonBlock(activeLog.requestParams) }}</pre>
        </div>

        <div class="code-section">
          <div class="code-title">实际请求体</div>
          <pre class="code-box">{{ formatJsonBlock(activeLog.requestBody) }}</pre>
        </div>

        <div class="code-section">
          <div class="code-title">提取后的结构化结果</div>
          <pre class="code-box">{{ formatJsonBlock(activeLog.extractedData) }}</pre>
        </div>

        <div class="code-section">
          <div class="code-title">原始响应报文</div>
          <pre class="code-box">{{ formatJsonBlock(activeLog.responseBody) }}</pre>
        </div>
      </div>
    </CudxDrawer>
  </CudxPage>
</template>

<style scoped>
.ep-cell {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}

.ep-code {
  font-size: 12px;
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.log-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.code-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.code-title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.code-box {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  font-size: 12px;
  line-height: 1.5;
  color: #334155;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 240px;
  overflow: auto;
}

.mono-inline {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}
</style>

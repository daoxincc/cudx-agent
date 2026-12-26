<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh, RefreshRight, View } from '@element-plus/icons-vue'
import { integrationApi, type IntegrationInvokeLog } from '@/api/integration'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'

const tableRef = ref<CudxTableInstance<IntegrationInvokeLog> | null>(null)
const detailVisible = ref(false)
const activeLog = ref<IntegrationInvokeLog | null>(null)
const retryingId = ref<string | null>(null)

const query = reactive({
  keyword: '',
  protocol: '',
  callerModule: '',
  success: '' as boolean | ''
})

const { getLabel: getDictLabel } = useDict('integration_protocol', 'integration_trigger_source')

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

async function handleRetry(row: IntegrationInvokeLog) {
  try {
    await ElMessageBox.confirm(
      // 确定使用原始参数重新调用接口「{name}」吗？
      t('system.integrationLogs.retryConfirm', { name: row.endpointName || row.endpointCode }),
      // 重放调用
      t('system.integrationLogs.retryTitle'),
      {
        type: 'warning',
        // 确定重放
        confirmButtonText: t('system.integrationLogs.confirmRetry'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    retryingId.value = row.id
    const res = await integrationApi.retryLog(row.id)
    if (res.success) {
      ElMessage.success(
        // 重放成功（HTTP {statusCode}，耗时 {durationMs}ms）
        t('system.integrationLogs.retrySuccess', { statusCode: res.statusCode, durationMs: res.durationMs })
      )
    } else {
      ElMessage.warning(
        // 重放返回失败：{error}
        t('system.integrationLogs.retryReturnFailed', { error: res.errorMessage || `HTTP ${res.statusCode}` })
      )
    }
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 重放调用失败
      showApiError(err, t('system.integrationLogs.retryFailed'))
    }
  } finally {
    retryingId.value = null
  }
}
const { t } = useI18n()
</script>

<template>
  <!-- 接口调用日志 / 纳管企业外部 REST / SOAP 业务系统接口，一键转为 Agent 工具或工作流节点 -->
  <CudxPage :title="t('system.integration.logsTitle')" :subtitle="t('system.integration.subtitle')">
    <template #actions>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- 加载外部接口调用日志失败 -->
    <CudxTable
      ref="tableRef"
      :request="fetchLogs"
      :query="query"
      :error-message="t('system.integrationLogs.loadFailed')"
    >
      <template #search>
        <!-- 搜索系统编码 / 接口编码 / URL -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('system.integrationLogs.searchPlaceholder')"
          clearable
          style="width: 240px"
        />
        <!-- 全部协议 -->
        <BizDictSelect
          v-model="query.protocol"
          code="integration_protocol"
          :placeholder="t('system.integrationLogs.allProtocols')"
          style="width: 140px"
        />
        <!-- 调用来源 -->
        <BizDictSelect
          v-model="query.callerModule"
          code="integration_trigger_source"
          :placeholder="t('system.integrationLogs.callerModule')"
          style="width: 130px"
        />
        <!-- 执行状态 -->
        <el-select v-model="query.success" :placeholder="t('system.integrationLogs.execStatus')" clearable style="width: 120px">
          <!-- 成功 -->
          <el-option :label="t('system.integrationLogs.statusSuccess')" :value="true" />
          <!-- 失败 -->
          <el-option :label="t('system.integrationLogs.statusFailure')" :value="false" />
        </el-select>
      </template>

      <!-- 外部系统 -->
      <el-table-column prop="systemCode" :label="t('system.integrationLogs.externalSystem')" width="130" show-overflow-tooltip />
      <!-- 接口名称 / 编码 -->
      <el-table-column :label="t('system.integrationLogs.endpointNameCode')" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="ep-cell">
            <strong>{{ row.endpointName || row.endpointCode }}</strong>
            <span class="ep-code">{{ row.endpointCode }}</span>
          </div>
        </template>
      </el-table-column>
      <!-- 协议 -->
      <el-table-column :label="t('system.integrationLogs.protocol')" width="115" align="center">
        <template #default="{ row }">
          <BizDictTag code="integration_protocol" :value="row.protocol" effect="plain" />
        </template>
      </el-table-column>
      <!-- 来源 -->
      <el-table-column :label="t('system.integrationLogs.source')" width="100" align="center">
        <template #default="{ row }">
          <BizDictTag code="integration_trigger_source" :value="row.callerModule" effect="plain" />
        </template>
      </el-table-column>
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="110" align="center">
        <template #default="{ row }">
          <el-tag size="small" :type="row.success ? 'success' : 'danger'">
            <!-- 成功 / 失败 -->
            {{
              row.success
                ? `${t('system.integrationLogs.statusSuccess')} (${row.statusCode})`
                : `${t('system.integrationLogs.statusFailure')} (${row.statusCode || 'ERR'})`
            }}
          </el-tag>
        </template>
      </el-table-column>
      <!-- 耗时 -->
      <el-table-column :label="t('system.integrationLogs.duration')" width="90" align="right">
        <template #default="{ row }">{{ row.durationMs }} ms</template>
      </el-table-column>
      <!-- 调用时间 -->
      <el-table-column :label="t('system.integrationLogs.invokedAt')" width="175">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="150" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" link :icon="View" @click="openDetail(row)">
            <!-- 报文详情 -->
            {{ t('system.integrationLogs.viewDetail') }}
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
              <!-- 重放 -->
              {{ t('system.integrationLogs.retry') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <!-- 外部接口调用报文详情 -->
    <CudxDrawer v-model="detailVisible" :title="t('system.integrationLogs.detailDrawerTitle')" size="880px">
      <div v-if="activeLog" class="log-detail">
        <el-descriptions :column="2" border size="small">
          <!-- 外部系统 -->
          <el-descriptions-item :label="t('system.integrationLogs.externalSystem')">{{ activeLog.systemCode }}</el-descriptions-item>
          <!-- 接口编码 -->
          <el-descriptions-item :label="t('system.integration.endpointCode')">{{ activeLog.endpointCode }}</el-descriptions-item>
          <!-- 协议 / 方法 -->
          <el-descriptions-item :label="t('system.integrationLogs.protocolMethod')">
            {{ getDictLabel('integration_protocol', activeLog.protocol, activeLog.protocol) }} · {{ activeLog.httpMethod }}
          </el-descriptions-item>
          <!-- 状态 / 耗时 -->
          <el-descriptions-item :label="t('system.integrationLogs.statusDuration')">
            <el-tag size="small" :type="activeLog.success ? 'success' : 'danger'">
              <!-- 成功 / 失败 -->
              {{ activeLog.success ? t('system.integrationLogs.statusSuccess') : t('system.integrationLogs.statusFailure') }} (HTTP {{ activeLog.statusCode }})
            </el-tag>
            <span style="margin-left: 8px">{{ activeLog.durationMs }} ms</span>
          </el-descriptions-item>
          <!-- 请求地址 -->
          <el-descriptions-item :label="t('system.integrationLogs.requestUrl')" :span="2">
            <span class="mono-inline">{{ activeLog.requestUrl }}</span>
          </el-descriptions-item>
          <!-- 调用来源 -->
          <el-descriptions-item :label="t('system.integrationLogs.callerModule')">
            {{ getDictLabel('integration_trigger_source', activeLog.callerModule, activeLog.callerModule) }}
            <span v-if="activeLog.callerRefId"> ({{ activeLog.callerRefId }})</span>
          </el-descriptions-item>
          <!-- 调用时间 -->
          <el-descriptions-item :label="t('system.integrationLogs.invokedAt')">
            {{ formatDateTime(activeLog.createdAt) }}
          </el-descriptions-item>
          <!-- 错误信息 -->
          <el-descriptions-item v-if="activeLog.errorMessage" :label="t('system.integrationLogs.errorMessage')" :span="2">
            <span style="color: #dc2626">{{ activeLog.errorMessage }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <!-- 请求头（敏感凭证已自动脱敏） / 请求头 -->
        <CudxCodeBlock
          :title="t('system.integrationLogs.requestHeadersTitle')"
          :copy-label="t('system.integrationLogs.requestHeadersCopyLabel')"
          :content="activeLog.requestHeaders"
          format-json
        />

        <!-- 调用参数 -->
        <CudxCodeBlock
          :title="t('system.integrationLogs.requestParamsTitle')"
          :content="activeLog.requestParams"
          format-json
        />

        <!-- 实际请求体 -->
        <CudxCodeBlock
          :title="t('system.integrationLogs.requestBodyTitle')"
          :content="activeLog.requestBody"
          format-json
        />

        <!-- 提取后的结构化结果 -->
        <CudxCodeBlock
          :title="t('system.integrationLogs.extractedDataTitle')"
          :content="activeLog.extractedData"
          format-json
        />

        <!-- 原始响应报文 -->
        <CudxCodeBlock
          :title="t('system.integrationLogs.rawResponseTitle')"
          :content="activeLog.responseBody"
          format-json
        />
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
  color: var(--cudx-text-muted);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.log-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.mono-inline {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}
</style>

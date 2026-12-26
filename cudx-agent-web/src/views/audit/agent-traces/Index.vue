<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { formatDateTime } from '@/utils/date'
import { reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Connection, Download, Refresh, View } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import DetailDrawer from './DetailDrawer.vue'
import TimelineDrawer from './TimelineDrawer.vue'
import {
  exportAgentTracesFile,
  fetchAgentTraceAudits,
  type AgentTraceAuditItem
} from '@/api/audit'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'AuditAgentTracesView' })

const route = useRoute()
const tableRef = ref<CudxTableInstance<AgentTraceAuditItem> | null>(null)
const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)
const timelineDrawerRef = ref<InstanceType<typeof TimelineDrawer> | null>(null)
const exporting = ref(false)

const query = reactive({
  sessionId: '',
  traceId: typeof route.query.traceId === 'string' ? route.query.traceId : '',
  stepType: '',
  riskLevel: '',
  modelName: '',
  blocked: ''
})

watch(
  () => route.query.traceId,
  (val) => {
    const nextTid = typeof val === 'string' ? val : ''
    if (nextTid !== query.traceId) {
      query.traceId = nextTid
      tableRef.value?.search()
    }
  }
)

async function loadAgentTraces(params: Record<string, unknown>) {
  return fetchAgentTraceAudits(params)
}

async function onExport(format: 'xlsx' | 'json') {
  exporting.value = true
  try {
    await exportAgentTracesFile(format, { ...query })
    ElMessage.success(t('ops.audit.exportSuccess', { format: format.toUpperCase() }))
  } catch (e: any) {
    showApiError(e, t('ops.audit.exportFailed'))
  } finally {
    exporting.value = false
  }
}

const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('pages.audit.agentTracesTitle')" :subtitle="t('ops.audit.agentTraces.subtitle')">
    <template #actions>
      <AuthPermission perm="audit:export">
        <el-button :icon="Download" :loading="exporting" @click="onExport('xlsx')">{{ t('common.export') }} Excel</el-button>
        <el-button :icon="Download" :loading="exporting" @click="onExport('json')">{{ t('common.export') }} JSON</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadAgentTraces"
      :query="query"
      row-key="id"
      :error-message="t('ops.audit.agentTraces.loadFailed')"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.sessionId"
          placeholder="Session ID"
          clearable
          style="width: 170px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-input
          v-model="query.traceId"
          :placeholder="t('ops.audit.traceIdPlaceholder')"
          clearable
          style="width: 190px"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.stepType"
          code="audit_agent_event_type"
          :placeholder="t('ops.audit.agentTraces.stepType')"
          style="width: 155px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.riskLevel"
          code="audit_risk_level"
          :placeholder="t('ops.audit.agentTraces.riskLevel')"
          style="width: 115px"
          @change="search"
        />
        <el-select v-model="query.blocked" :placeholder="t('ops.audit.agentTraces.blockedFilter')" clearable style="width: 110px" @change="search">
          <el-option :label="t('ops.audit.agentTraces.blockedTrue')" value="true" />
          <el-option :label="t('ops.audit.agentTraces.blockedFalse')" value="false" />
        </el-select>
        <el-input
          v-model="query.modelName"
          :placeholder="t('ops.audit.agentTraces.modelName')"
          clearable
          style="width: 135px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <el-table-column prop="createdAt" :label="t('ops.audit.agentTraces.colCreatedAt')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column prop="stepType" :label="t('ops.audit.agentTraces.stepType')" width="135">
        <template #default="{ row }">
          <BizDictTag code="audit_agent_event_type" :value="row.stepType" />
        </template>
      </el-table-column>
      <el-table-column prop="actorName" :label="t('ops.audit.agentTraces.colActor')" width="105" />
      <el-table-column :label="t('ops.audit.agentTraces.colModelOrTool')" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.toolName || row.modelName || '-' }}</template>
      </el-table-column>
      <el-table-column :label="t('ops.audit.agentTraces.colTokenAndCost')" width="145">
        <template #default="{ row }">
          <span v-if="row.totalTokens > 0">
            {{ row.totalTokens }} / ${{ Number(row.estimatedCost || 0).toFixed(4) }}
          </span>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="latencyMs" :label="t('ops.audit.agentTraces.colLatency')" width="85">
        <template #default="{ row }">{{ row.latencyMs ? `${row.latencyMs}ms` : '-' }}</template>
      </el-table-column>
      <el-table-column prop="riskLevel" :label="t('ops.audit.agentTraces.colRisk')" width="90">
        <template #default="{ row }">
          <BizDictTag code="audit_risk_level" :value="row.riskLevel" />
        </template>
      </el-table-column>
      <el-table-column prop="status" :label="t('common.status')" width="95">
        <template #default="{ row }">
          <BizDictTag code="audit_trace_status" :value="row.blocked ? 'BLOCKED' : row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="traceId" label="TraceId" width="165" show-overflow-tooltip />
      <el-table-column :label="t('common.actions')" width="155" fixed="right">
        <template #default="{ row }">
          <el-button type="primary" link size="small" :icon="View" @click="detailDrawerRef?.open(row)">{{ t('ops.audit.detail') }}</el-button>
          <el-button
            v-if="row.sessionId"
            type="success"
            link
            size="small"
            :icon="Connection"
            @click="timelineDrawerRef?.open(row.sessionId)"
          >
            {{ t('ops.audit.agentTraces.timelineBtn') }}
          </el-button>
        </template>
      </el-table-column>
    </CudxTable>

    <DetailDrawer ref="detailDrawerRef" />
    <TimelineDrawer ref="timelineDrawerRef" />
  </CudxPage>
</template>

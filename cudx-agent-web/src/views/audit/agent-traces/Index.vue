<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Connection, Download, Refresh, View } from '@element-plus/icons-vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import DetailDrawer from './DetailDrawer.vue'
import TimelineDrawer from './TimelineDrawer.vue'
import {
  exportAgentTracesFile,
  fetchAgentTraceAudits,
  type AgentTraceAuditItem
} from '../../../api/audit'
import { showApiError } from '../../../utils/http'

defineOptions({ name: 'AuditAgentTracesView' })

const route = useRoute()
const tableRef = ref<InstanceType<typeof CudxTable<AgentTraceAuditItem>> | null>(null)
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

async function onExport(format: 'csv' | 'json') {
  exporting.value = true
  try {
    await exportAgentTracesFile(format, { ...query })
    ElMessage.success(`已导出带合规水印的 ${format.toUpperCase()} 文件`)
  } catch (e: any) {
    showApiError(e, '导出失败')
  } finally {
    exporting.value = false
  }
}

function riskTagType(level: string) {
  if (level === 'CRITICAL' || level === 'HIGH') return 'danger'
  if (level === 'MEDIUM') return 'warning'
  return 'info'
}

function stepTagType(stepType: string) {
  if (stepType === 'GUARDRAIL') return 'danger'
  if (stepType === 'HITL_APPROVAL') return 'warning'
  if (stepType === 'TOOL_CALL' || stepType === 'MCP_CALL') return 'success'
  if (stepType === 'LLM_CALL') return 'primary'
  return 'info'
}

function formatTime(val?: string | null) {
  if (!val) return '-'
  return val.replace('T', ' ').slice(0, 19)
}
</script>

<template>
  <CudxPage title="Agent 审计轨迹" subtitle="按会话、轮次与步骤追踪推理过程、工具/MCP 调用、Token 成本、风险分级与安全护栏拦截">
    <template #actions>
      <AuthPermission perm="audit:export">
        <el-button :icon="Download" :loading="exporting" @click="onExport('csv')">导出 CSV</el-button>
        <el-button :icon="Download" :loading="exporting" @click="onExport('json')">导出 JSON</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadAgentTraces"
      :query="query"
      row-key="id"
      error-message="加载 Agent 审计轨迹失败"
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
          placeholder="TraceId 精准检索"
          clearable
          style="width: 190px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-select v-model="query.stepType" placeholder="步骤类型" clearable style="width: 155px" @change="search">
          <el-option label="用户输入 (USER_INPUT)" value="USER_INPUT" />
          <el-option label="模型调用 (LLM_CALL)" value="LLM_CALL" />
          <el-option label="工具调用 (TOOL_CALL)" value="TOOL_CALL" />
          <el-option label="MCP 调用 (MCP_CALL)" value="MCP_CALL" />
          <el-option label="人工审批 (HITL)" value="HITL_APPROVAL" />
          <el-option label="多Agent协作 (HANDOFF)" value="HANDOFF" />
          <el-option label="安全护栏 (GUARDRAIL)" value="GUARDRAIL" />
        </el-select>
        <el-select v-model="query.riskLevel" placeholder="风险等级" clearable style="width: 115px" @change="search">
          <el-option label="LOW" value="LOW" />
          <el-option label="MEDIUM" value="MEDIUM" />
          <el-option label="HIGH" value="HIGH" />
          <el-option label="CRITICAL" value="CRITICAL" />
        </el-select>
        <el-select v-model="query.blocked" placeholder="安全拦截" clearable style="width: 110px" @change="search">
          <el-option label="已拦截" value="true" />
          <el-option label="未拦截" value="false" />
        </el-select>
        <el-input
          v-model="query.modelName"
          placeholder="模型名称"
          clearable
          style="width: 135px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <el-table-column prop="createdAt" label="记录时间" width="165">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column prop="stepType" label="步骤类型" width="135">
        <template #default="{ row }">
          <el-tag :type="stepTagType(row.stepType)" size="small">{{ row.stepType }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="actorName" label="操作人" width="105" />
      <el-table-column label="模型 / 工具" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.toolName || row.modelName || '-' }}</template>
      </el-table-column>
      <el-table-column label="Token / 费用" width="145">
        <template #default="{ row }">
          <span v-if="row.totalTokens > 0">
            {{ row.totalTokens }} / ${{ Number(row.estimatedCost || 0).toFixed(4) }}
          </span>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="latencyMs" label="耗时" width="85">
        <template #default="{ row }">{{ row.latencyMs ? `${row.latencyMs}ms` : '-' }}</template>
      </el-table-column>
      <el-table-column prop="riskLevel" label="风险" width="90">
        <template #default="{ row }">
          <el-tag :type="riskTagType(row.riskLevel)" size="small">{{ row.riskLevel }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="95">
        <template #default="{ row }">
          <el-tag :type="row.blocked || row.status === 'FAILED' ? 'danger' : 'success'" size="small">
            {{ row.blocked ? 'BLOCKED' : row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="traceId" label="TraceId" width="165" show-overflow-tooltip />
      <el-table-column label="操作" width="155" fixed="right">
        <template #default="{ row }">
          <el-button type="primary" link size="small" :icon="View" @click="detailDrawerRef?.open(row)">详情</el-button>
          <el-button
            v-if="row.sessionId"
            type="success"
            link
            size="small"
            :icon="Connection"
            @click="timelineDrawerRef?.open(row.sessionId)"
          >
            全链路
          </el-button>
        </template>
      </el-table-column>
    </CudxTable>

    <DetailDrawer ref="detailDrawerRef" />
    <TimelineDrawer ref="timelineDrawerRef" />
  </CudxPage>
</template>

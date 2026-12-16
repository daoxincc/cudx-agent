<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Download, Connection, View } from '@element-plus/icons-vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import {
  exportAgentTracesFile,
  fetchAgentTraceAudits,
  fetchSessionAuditTimeline,
  type AgentTraceAuditItem
} from '../../../api/audit'
import { showApiError } from '../../../utils/http'

defineOptions({ name: 'AuditAgentTracesView' })

const route = useRoute()
const tableRef = ref<InstanceType<typeof CudxTable> | null>(null)
const exporting = ref(false)
const detailVisible = ref(false)
const currentRow = ref<AgentTraceAuditItem | null>(null)

const timelineVisible = ref(false)
const timelineLoading = ref(false)
const timelineSessionId = ref('')
const timelineItems = ref<AgentTraceAuditItem[]>([])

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

function openDetail(row: AgentTraceAuditItem) {
  currentRow.value = row
  detailVisible.value = true
}

async function openTimeline(sessionId?: string | null) {
  if (!sessionId) return
  timelineSessionId.value = sessionId
  timelineVisible.value = true
  timelineLoading.value = true
  try {
    timelineItems.value = await fetchSessionAuditTimeline(sessionId)
  } catch (e: any) {
    showApiError(e, '加载会话全链路轨迹失败')
  } finally {
    timelineLoading.value = false
  }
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
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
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

      <el-table-column prop="seqNo" label="#" width="65" />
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
          <el-button type="primary" link size="small" :icon="View" @click="openDetail(row)">详情</el-button>
          <el-button
            v-if="row.sessionId"
            type="success"
            link
            size="small"
            :icon="Connection"
            @click="openTimeline(row.sessionId)"
          >
            全链路
          </el-button>
        </template>
      </el-table-column>
    </CudxTable>

    <!-- 单步审计详情抽屉 -->
    <CudxDrawer v-model="detailVisible" title="Agent 审计步骤详情" size="720px">
      <template v-if="currentRow">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="Session ID">{{ currentRow.sessionId || '-' }}</el-descriptions-item>
          <el-descriptions-item label="Turn / Step">{{ currentRow.turnId || '-' }} / {{ currentRow.stepId || '-' }}</el-descriptions-item>
          <el-descriptions-item label="步骤类型">{{ currentRow.stepType }}</el-descriptions-item>
          <el-descriptions-item label="风险 / 状态">{{ currentRow.riskLevel }} / {{ currentRow.blocked ? 'BLOCKED' : currentRow.status }}</el-descriptions-item>
          <el-descriptions-item label="模型 / Prompt">{{ currentRow.modelName || '-' }} ({{ currentRow.promptVersion || 'default' }})</el-descriptions-item>
          <el-descriptions-item label="Token (入/出/总)">{{ currentRow.inputTokens }} / {{ currentRow.outputTokens }} / {{ currentRow.totalTokens }}</el-descriptions-item>
          <el-descriptions-item label="工具名称">{{ currentRow.toolName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="TraceId">{{ currentRow.traceId || '-' }}</el-descriptions-item>
          <el-descriptions-item v-if="currentRow.guardrailType" label="安全护栏" :span="2">
            [{{ currentRow.guardrailType }}] {{ currentRow.guardrailDetail }}
          </el-descriptions-item>
          <el-descriptions-item v-if="currentRow.sourceAgent || currentRow.targetAgent" label="多Agent流转" :span="2">
            {{ currentRow.sourceAgent }} → {{ currentRow.targetAgent }} ({{ currentRow.handoffStatus }}) {{ currentRow.handoffSummary }}
          </el-descriptions-item>
          <el-descriptions-item v-if="currentRow.approvalStatus" label="HITL 审批" :span="2">
            {{ currentRow.approvalStatus }} / 审批人：{{ currentRow.approverName || '-' }} / 意见：{{ currentRow.approvalComment || '-' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="currentRow.errorMessage" label="错误信息" :span="2">
            <span style="color: #dc2626">{{ currentRow.errorMessage }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="输入摘要" :span="2">{{ currentRow.inputSummary || '-' }}</el-descriptions-item>
          <el-descriptions-item label="输出摘要" :span="2">{{ currentRow.outputSummary || '-' }}</el-descriptions-item>
          <el-descriptions-item v-if="currentRow.toolArgs" label="工具入参" :span="2">
            <pre class="json-box">{{ JSON.stringify(currentRow.toolArgs, null, 2) }}</pre>
          </el-descriptions-item>
          <el-descriptions-item label="SHA-256 哈希" :span="2">
            <code class="hash-code">{{ currentRow.recordHash }}</code>
          </el-descriptions-item>
        </el-descriptions>
      </template>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </CudxDrawer>

    <!-- 会话全链路时间轴抽屉 -->
    <CudxDrawer v-model="timelineVisible" :title="`会话全链路审计轨迹 (${timelineSessionId})`" size="580px">
      <div v-loading="timelineLoading" class="timeline-wrap">
        <el-timeline v-if="timelineItems.length > 0">
          <el-timeline-item
            v-for="item in timelineItems"
            :key="item.id"
            :timestamp="formatTime(item.createdAt)"
            :type="item.blocked || item.status === 'FAILED' ? 'danger' : item.stepType === 'LLM_CALL' ? 'primary' : 'success'"
            placement="top"
          >
            <el-card shadow="never" class="timeline-card">
              <div class="tl-head">
                <el-tag :type="stepTagType(item.stepType)" size="small">{{ item.stepType }}</el-tag>
                <span class="tl-meta">{{ item.toolName || item.modelName || item.agentName }}</span>
                <span v-if="item.latencyMs" class="tl-meta">{{ item.latencyMs }}ms</span>
              </div>
              <div v-if="item.guardrailDetail" class="tl-danger">{{ item.guardrailDetail }}</div>
              <div v-if="item.inputSummary" class="tl-text"><strong>输入：</strong>{{ item.inputSummary }}</div>
              <div v-if="item.outputSummary" class="tl-text"><strong>输出：</strong>{{ item.outputSummary }}</div>
            </el-card>
          </el-timeline-item>
        </el-timeline>
        <el-empty v-else description="暂无该会话的审计轨迹" />
      </div>
      <template #footer>
        <el-button @click="timelineVisible = false">关闭</el-button>
      </template>
    </CudxDrawer>
  </CudxPage>
</template>

<style scoped>
.json-box {
  margin: 0;
  padding: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  font-size: 12px;
  max-height: 180px;
  overflow: auto;
}
.hash-code {
  font-size: 11px;
  color: #4b5563;
  word-break: break-all;
}
.timeline-wrap {
  padding: 4px 8px;
}
.timeline-card :deep(.el-card__body) {
  padding: 10px 12px;
}
.tl-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}
.tl-meta {
  font-size: 12px;
  color: #6b7280;
}
.tl-danger {
  color: #dc2626;
  font-size: 12px;
  margin-bottom: 4px;
}
.tl-text {
  font-size: 12px;
  color: #374151;
  line-height: 1.5;
  word-break: break-word;
}
</style>

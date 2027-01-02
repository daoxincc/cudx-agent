<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { Connection, Monitor } from '@element-plus/icons-vue'
import type { AgentTraceAuditItem } from '@/api/audit'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import { formatDateTime } from '@/utils/date'
import { formatCostCny, formatLatency } from './auditTraceUtils'

defineProps<{
  rows: AgentTraceAuditItem[]
}>()

const emit = defineEmits<{
  openDetail: [row: AgentTraceAuditItem]
  openTimeline: [sessionId: string]
  openWaterfall: [runId?: string | null, traceId?: string | null]
}>()

const { t } = useI18n()
</script>

<template>
  <el-table
    :data="rows"
    row-key="id"
    height="100%"
    stripe
    class="audit-table"
  >
    <!-- 记录时间 -->
    <el-table-column prop="createdAt" :label="t('ops.audit.agentTraces.colCreatedAt')" width="165">
      <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
    </el-table-column>
    <!-- 步骤类型 -->
    <el-table-column prop="stepType" :label="t('ops.audit.agentTraces.stepType')" width="130">
      <template #default="{ row }">
        <BizDictTag code="audit_agent_event_type" :value="row.stepType" size="small" />
      </template>
    </el-table-column>
    <!-- 操作人 -->
    <el-table-column prop="actorName" :label="t('ops.audit.agentTraces.colActor')" width="96" show-overflow-tooltip />
    <!-- 内容摘要 -->
    <el-table-column :label="t('ops.audit.agentTraces.colContentSummary')" min-width="240" show-overflow-tooltip>
      <template #default="{ row }">
        <span v-if="row.guardrailDetail" class="danger-text">{{ row.guardrailDetail }}</span>
        <span v-else-if="row.errorMessage" class="danger-text">{{ row.errorMessage }}</span>
        <span v-else>{{ row.outputSummary || row.inputSummary || '-' }}</span>
      </template>
    </el-table-column>
    <!-- 模型 / 工具 -->
    <el-table-column :label="t('ops.audit.agentTraces.colModelOrTool')" min-width="145" show-overflow-tooltip>
      <template #default="{ row }">{{ row.toolName || row.modelName || '-' }}</template>
    </el-table-column>
    <!-- Token / 费用 -->
    <el-table-column :label="t('ops.audit.agentTraces.colTokenAndCost')" width="145">
      <template #default="{ row }">
        <span v-if="row.totalTokens > 0">
          {{ row.totalTokens.toLocaleString() }} · {{ formatCostCny(row.estimatedCost) }}
        </span>
        <span v-else>-</span>
      </template>
    </el-table-column>
    <!-- 耗时 -->
    <el-table-column prop="latencyMs" :label="t('ops.audit.agentTraces.colLatency')" width="88">
      <template #default="{ row }">{{ formatLatency(row.latencyMs) }}</template>
    </el-table-column>
    <!-- 风险 / 状态 -->
    <el-table-column :label="t('ops.audit.agentTraces.riskAndStatus')" width="145">
      <template #default="{ row }">
        <div class="inline-tags">
          <BizDictTag code="audit_risk_level" :value="row.riskLevel" size="small" />
          <BizDictTag code="audit_trace_status" :value="row.blocked ? 'BLOCKED' : row.status" size="small" />
        </div>
      </template>
    </el-table-column>
    <el-table-column label="TraceId" width="165">
      <template #default="{ row }">
        <CudxCopyText v-if="row.traceId" :text="row.traceId" label="TraceId" code-badge mono ellipsis max-width="115px" />
        <span v-else>-</span>
      </template>
    </el-table-column>
    <!-- 操作 -->
    <el-table-column :label="t('common.actions')" width="205" fixed="right">
      <template #default="{ row }">
        <!-- 存证详情 -->
        <CudxLinkButton preset="view" @click="emit('openDetail', row)">
          {{ t('ops.audit.agentTraces.evidenceBtn') }}
        </CudxLinkButton>
        <CudxLinkButton
          v-if="row.sessionId"
          type="success"
          :icon="Connection"
          @click="emit('openTimeline', row.sessionId)"
        >
          <!-- 回放 -->
          {{ t('ops.audit.agentTraces.replayBtn') }}
        </CudxLinkButton>
        <CudxLinkButton
          v-if="row.turnId || row.traceId"
          type="info"
          :icon="Monitor"
          @click="emit('openWaterfall', row.turnId, row.traceId)"
        >
          <!-- 瀑布 -->
          {{ t('ops.audit.agentTraces.waterfallBtn') }}
        </CudxLinkButton>
      </template>
    </el-table-column>
  </el-table>
</template>

<style scoped>
.inline-tags {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.danger-text {
  color: var(--el-color-danger);
}
</style>

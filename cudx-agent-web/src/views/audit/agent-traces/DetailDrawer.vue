<script setup lang="ts">
import { ref } from 'vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import type { AgentTraceAuditItem } from '@/api/audit'

const visible = ref(false)
const currentRow = ref<AgentTraceAuditItem | null>(null)

function open(row: AgentTraceAuditItem) {
  currentRow.value = row
  visible.value = true
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" title="Agent 审计步骤详情" size="860px">
    <template v-if="currentRow">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="Session ID">{{ currentRow.sessionId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="Turn / Step">{{ currentRow.turnId || '-' }} / {{ currentRow.stepId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="步骤类型">
          <BizDictTag code="audit_agent_event_type" :value="currentRow.stepType" />
        </el-descriptions-item>
        <el-descriptions-item label="风险 / 状态">
          <span class="inline-tags">
            <BizDictTag code="audit_risk_level" :value="currentRow.riskLevel" />
            <BizDictTag code="audit_trace_status" :value="currentRow.blocked ? 'BLOCKED' : currentRow.status" />
          </span>
        </el-descriptions-item>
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
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.inline-tags {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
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
</style>

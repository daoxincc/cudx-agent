<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import type { AgentTraceAuditItem } from '@/api/audit'

const { t } = useI18n()

const visible = ref(false)
const currentRow = ref<AgentTraceAuditItem | null>(null)

function open(row: AgentTraceAuditItem) {
  currentRow.value = row
  visible.value = true
}

defineExpose({ open })
</script>

<template>
  <!-- Agent 审计步骤详情 -->
  <CudxDrawer v-model="visible" :title="t('ops.audit.agentTraces.detailTitle')" size="860px">
    <template v-if="currentRow">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="Session ID">{{ currentRow.sessionId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="Turn / Step">{{ currentRow.turnId || '-' }} / {{ currentRow.stepId || '-' }}</el-descriptions-item>
        <!-- 步骤类型 -->
        <el-descriptions-item :label="t('ops.audit.agentTraces.stepType')">
          <BizDictTag code="audit_agent_event_type" :value="currentRow.stepType" />
        </el-descriptions-item>
        <!-- 风险 / 状态 -->
        <el-descriptions-item :label="t('ops.audit.agentTraces.riskAndStatus')">
          <span class="inline-tags">
            <BizDictTag code="audit_risk_level" :value="currentRow.riskLevel" />
            <BizDictTag code="audit_trace_status" :value="currentRow.blocked ? 'BLOCKED' : currentRow.status" />
          </span>
        </el-descriptions-item>
        <!-- 模型 / Prompt -->
        <el-descriptions-item :label="t('ops.audit.agentTraces.modelAndPrompt')">{{ currentRow.modelName || '-' }} ({{ currentRow.promptVersion || 'default' }})</el-descriptions-item>
        <!-- Token (入/出/总) -->
        <el-descriptions-item :label="t('ops.audit.agentTraces.tokenBreakdown')">{{ currentRow.inputTokens }} / {{ currentRow.outputTokens }} / {{ currentRow.totalTokens }}</el-descriptions-item>
        <!-- 工具名称 -->
        <el-descriptions-item :label="t('ops.audit.agentTraces.toolName')">{{ currentRow.toolName || '-' }}</el-descriptions-item>
        <el-descriptions-item label="TraceId">
          <CudxCopyText :text="currentRow.traceId" label="TraceId" />
        </el-descriptions-item>
        <!-- 安全护栏 -->
        <el-descriptions-item v-if="currentRow.guardrailType" :label="t('ops.audit.agentTraces.guardrail')" :span="2">
          [{{ currentRow.guardrailType }}] {{ currentRow.guardrailDetail }}
        </el-descriptions-item>
        <!-- 多 Agent 流转 -->
        <el-descriptions-item v-if="currentRow.sourceAgent || currentRow.targetAgent" :label="t('ops.audit.agentTraces.handoff')" :span="2">
          {{ currentRow.sourceAgent }} → {{ currentRow.targetAgent }} ({{ currentRow.handoffStatus }}) {{ currentRow.handoffSummary }}
        </el-descriptions-item>
        <!-- HITL 审批 -->
        <el-descriptions-item v-if="currentRow.approvalStatus" :label="t('ops.audit.agentTraces.hitlApproval')" :span="2">
          <!-- 审批人 / 意见 -->
          {{ currentRow.approvalStatus }} / {{ t('ops.audit.agentTraces.approver') }}: {{ currentRow.approverName || '-' }} / {{ t('ops.audit.agentTraces.approvalComment') }}: {{ currentRow.approvalComment || '-' }}
        </el-descriptions-item>
        <!-- 错误信息 -->
        <el-descriptions-item v-if="currentRow.errorMessage" :label="t('ops.audit.agentTraces.errorMessage')" :span="2">
          <span style="color: #dc2626">{{ currentRow.errorMessage }}</span>
        </el-descriptions-item>
        <!-- 输入摘要 -->
        <el-descriptions-item :label="t('ops.audit.agentTraces.inputSummary')" :span="2">{{ currentRow.inputSummary || '-' }}</el-descriptions-item>
        <!-- 输出摘要 -->
        <el-descriptions-item :label="t('ops.audit.agentTraces.outputSummary')" :span="2">{{ currentRow.outputSummary || '-' }}</el-descriptions-item>
        <!-- 工具入参 -->
        <el-descriptions-item v-if="currentRow.toolArgs" :label="t('ops.audit.agentTraces.toolArgs')" :span="2">
          <!-- 工具入参 -->
          <CudxCodeBlock :content="currentRow.toolArgs" format-json :copy-label="t('ops.audit.agentTraces.toolArgs')" max-height="180px" />
        </el-descriptions-item>
        <!-- SHA-256 哈希 -->
        <el-descriptions-item :label="t('ops.audit.sha256Hash')" :span="2">
          <!-- SHA-256 哈希 -->
          <CudxCopyText :text="currentRow.recordHash" :label="t('ops.audit.sha256Hash')" />
        </el-descriptions-item>
      </el-descriptions>
    </template>
    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.inline-tags {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
</style>

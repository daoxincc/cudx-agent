<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { Lock, Monitor, WarningFilled } from '@element-plus/icons-vue'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import type { AgentTraceAuditItem } from '@/api/audit'
import { formatDateTime } from '@/utils/date'
import { formatCostCny, formatLatency } from './auditTraceUtils'

const emit = defineEmits<{
  openWaterfall: [runId?: string | null, traceId?: string | null]
}>()

const { t } = useI18n()

const visible = ref(false)
const currentRow = ref<AgentTraceAuditItem | null>(null)
const peerSteps = ref<AgentTraceAuditItem[]>([])

const isAbnormal = computed(() => {
  const row = currentRow.value
  if (!row) return false
  return Boolean(row.blocked || row.status === 'FAILED' || row.status === 'ERROR' || row.errorMessage)
})

function open(row: AgentTraceAuditItem, turnSteps?: AgentTraceAuditItem[]) {
  currentRow.value = row
  peerSteps.value = turnSteps && turnSteps.length > 0 ? turnSteps : [row]
  visible.value = true
}

function selectStep(step: AgentTraceAuditItem) {
  currentRow.value = step
}

function handleOpenWaterfall() {
  if (!currentRow.value) return
  visible.value = false
  emit('openWaterfall', currentRow.value.turnId, currentRow.value.traceId)
}

defineExpose({ open })
</script>

<template>
  <!-- Agent 审计存证详情 -->
  <CudxDrawer v-model="visible" :title="t('ops.audit.agentTraces.detailTitle')" size="860px">
    <div v-if="currentRow" class="detail-shell">
      <!-- 同轮步骤快速切换条 -->
      <div v-if="peerSteps.length > 1" class="step-switcher">
        <!-- 本轮步骤切换 -->
        <span class="switcher-label">{{ t('ops.audit.agentTraces.turnStepSwitcher') }}</span>
        <div class="switcher-pills">
          <button
            v-for="(step, idx) in peerSteps"
            :key="step.id"
            type="button"
            class="step-pill"
            :class="{ active: step.id === currentRow.id, danger: step.blocked || step.status === 'FAILED' }"
            @click="selectStep(step)"
          >
            <span class="pill-index">{{ idx + 1 }}</span>
            <BizDictTag code="audit_agent_event_type" :value="step.stepType" size="small" />
          </button>
        </div>
      </div>

      <!-- 1. 顶部合规结论 Banner -->
      <div class="verdict-banner" :class="{ 'is-danger': isAbnormal }">
        <div class="verdict-main">
          <div class="verdict-tags">
            <BizDictTag code="audit_agent_event_type" :value="currentRow.stepType" />
            <BizDictTag code="audit_risk_level" :value="currentRow.riskLevel" />
            <BizDictTag code="audit_trace_status" :value="currentRow.blocked ? 'BLOCKED' : currentRow.status" />
            <el-tag v-if="currentRow.archived" size="small" type="info" effect="plain">
              <!-- 已归档 -->
              {{ t('ops.audit.loginLogs.archived') }}
            </el-tag>
          </div>
          <div class="verdict-metrics">
            <span>{{ formatDateTime(currentRow.createdAt) }}</span>
            <span>·</span>
            <span>{{ currentRow.actorName || '-' }}</span>
            <span>·</span>
            <span>{{ formatLatency(currentRow.latencyMs) }}</span>
            <template v-if="currentRow.totalTokens > 0">
              <span>·</span>
              <span>{{ currentRow.totalTokens.toLocaleString() }} tok ({{ formatCostCny(currentRow.estimatedCost) }})</span>
            </template>
          </div>
        </div>
        <el-button
          v-if="currentRow.turnId || currentRow.traceId"
          type="primary"
          plain
          size="small"
          :icon="Monitor"
          @click="handleOpenWaterfall"
        >
          <!-- 查看运行瀑布 -->
          {{ t('ops.audit.agentTraces.openWaterfallBtn') }}
        </el-button>
      </div>

      <!-- 护栏拦截或执行异常高亮提示 -->
      <el-alert
        v-if="currentRow.guardrailType || currentRow.guardrailDetail"
        type="error"
        show-icon
        :closable="false"
        :title="`[${currentRow.guardrailType || 'GUARDRAIL'}] ${currentRow.guardrailDetail || ''}`"
      />
      <el-alert
        v-if="currentRow.errorMessage"
        type="error"
        show-icon
        :closable="false"
        :title="currentRow.errorMessage"
      />

      <!-- 2. 对话与执行内容区 -->
      <div class="section-card">
        <!-- 输入与输出内容 -->
        <div class="section-title">{{ t('ops.audit.agentTraces.sectionContent') }}</div>
        <div class="io-grid">
          <div class="io-box">
            <!-- 输入摘要 -->
            <div class="io-label">{{ t('ops.audit.agentTraces.inputSummary') }}</div>
            <div class="io-body">{{ currentRow.inputSummary || '-' }}</div>
          </div>
          <div class="io-box">
            <!-- 输出摘要 -->
            <div class="io-label">{{ t('ops.audit.agentTraces.outputSummary') }}</div>
            <div class="io-body">{{ currentRow.outputSummary || '-' }}</div>
          </div>
        </div>
      </div>

      <!-- 3. 模型、工具与审批详情区 -->
      <div class="section-card">
        <!-- 模型、工具与治理上下文 -->
        <div class="section-title">{{ t('ops.audit.agentTraces.sectionExecution') }}</div>
        <el-descriptions :column="2" border size="small">
          <!-- 模型 / Prompt -->
          <el-descriptions-item :label="t('ops.audit.agentTraces.modelAndPrompt')">
            {{ currentRow.modelName || '-' }} ({{ currentRow.promptVersion || 'default' }})
          </el-descriptions-item>
          <!-- Token (入/出/总) -->
          <el-descriptions-item :label="t('ops.audit.agentTraces.tokenBreakdown')">
            {{ currentRow.inputTokens }} / {{ currentRow.outputTokens }} / {{ currentRow.totalTokens }}
          </el-descriptions-item>
          <!-- 工具名称 -->
          <el-descriptions-item :label="t('ops.audit.agentTraces.toolName')">
            {{ currentRow.toolName || '-' }}
          </el-descriptions-item>
          <!-- 估算费用 -->
          <el-descriptions-item :label="t('ops.audit.agentTraces.estimatedCostLabel')">
            {{ formatCostCny(currentRow.estimatedCost) }}
          </el-descriptions-item>
          <!-- 多 Agent 流转 -->
          <el-descriptions-item v-if="currentRow.sourceAgent || currentRow.targetAgent" :label="t('ops.audit.agentTraces.handoff')" :span="2">
            {{ currentRow.sourceAgent }} → {{ currentRow.targetAgent }} ({{ currentRow.handoffStatus }}) {{ currentRow.handoffSummary }}
          </el-descriptions-item>
          <!-- HITL 审批 -->
          <el-descriptions-item v-if="currentRow.approvalStatus" :label="t('ops.audit.agentTraces.hitlApproval')" :span="2">
            <span class="hitl-inline">
              <el-icon><WarningFilled /></el-icon>
              <!-- 审批人 / 意见 -->
              {{ currentRow.approvalStatus }} · {{ t('ops.audit.agentTraces.approver') }}: {{ currentRow.approverName || '-' }} · {{ t('ops.audit.agentTraces.approvalComment') }}: {{ currentRow.approvalComment || '-' }}
            </span>
          </el-descriptions-item>
        </el-descriptions>

        <div v-if="currentRow.toolArgs" class="code-wrap">
          <!-- 工具入参 -->
          <CudxCodeBlock
            :title="t('ops.audit.agentTraces.toolArgs')"
            :content="currentRow.toolArgs"
            format-json
            :copy-label="t('ops.audit.agentTraces.toolArgs')"
            max-height="200px"
          />
        </div>
        <div v-if="currentRow.toolResult" class="code-wrap">
          <!-- 工具返回 -->
          <CudxCodeBlock
            :title="t('ops.audit.agentTraces.toolResult')"
            :content="currentRow.toolResult"
            format-json
            :copy-label="t('ops.audit.agentTraces.toolResult')"
            max-height="200px"
          />
        </div>
      </div>

      <!-- 4. 防篡改哈希链存证区 -->
      <div class="section-card">
        <div class="section-title with-icon">
          <el-icon><Lock /></el-icon>
          <!-- 防篡改存证与链路标识 -->
          <span>{{ t('ops.audit.agentTraces.sectionEvidence') }}</span>
        </div>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="Session ID">
            <CudxCopyText v-if="currentRow.sessionId" :text="currentRow.sessionId" label="Session ID" code-badge mono />
            <span v-else>-</span>
          </el-descriptions-item>
          <el-descriptions-item label="Turn ID (Run ID)">
            <CudxCopyText v-if="currentRow.turnId" :text="currentRow.turnId" label="Turn ID" code-badge mono />
            <span v-else>-</span>
          </el-descriptions-item>
          <el-descriptions-item label="TraceId">
            <CudxCopyText v-if="currentRow.traceId" :text="currentRow.traceId" label="TraceId" code-badge mono />
            <span v-else>-</span>
          </el-descriptions-item>
          <!-- 链序号 / Step ID -->
          <el-descriptions-item :label="t('ops.audit.agentTraces.seqAndStep')">
            #{{ currentRow.seqNo }} / {{ currentRow.stepId || '-' }}
          </el-descriptions-item>
          <!-- 前置哈希 (prevHash) -->
          <el-descriptions-item :label="t('ops.audit.agentTraces.prevHash')" :span="2">
            <CudxCopyText v-if="currentRow.prevHash" :text="currentRow.prevHash" label="prevHash" mono />
            <span v-else>GENESIS</span>
          </el-descriptions-item>
          <!-- SHA-256 哈希 -->
          <el-descriptions-item :label="t('ops.audit.sha256Hash')" :span="2">
            <!-- SHA-256 哈希 -->
            <CudxCopyText :text="currentRow.recordHash" :label="t('ops.audit.sha256Hash')" mono />
          </el-descriptions-item>
        </el-descriptions>
      </div>
    </div>

    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.detail-shell {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.step-switcher {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 12px;
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
  flex-wrap: wrap;
}

.switcher-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-secondary);
}

.switcher-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.step-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 8px;
  border-radius: 6px;
  border: 1px solid var(--el-border-color);
  background: var(--el-bg-color);
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.step-pill.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.step-pill.danger {
  border-color: var(--el-color-danger-light-5);
}

.pill-index {
  font-size: 11px;
  font-weight: 700;
  color: var(--el-text-color-secondary);
}

.verdict-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
}

.verdict-banner.is-danger {
  background: var(--el-color-danger-light-9);
  border-color: var(--el-color-danger-light-5);
}

.verdict-main {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.verdict-tags {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.verdict-metrics {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  flex-wrap: wrap;
}

.section-card {
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-bg-color);
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 10px;
}

.section-title.with-icon {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.io-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.io-box {
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
}

.io-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-secondary);
  margin-bottom: 6px;
}

.io-body {
  font-size: 13px;
  color: var(--el-text-color-primary);
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 220px;
  overflow-y: auto;
}

.code-wrap {
  margin-top: 10px;
}

.hitl-inline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--el-color-warning-dark-2);
}

@media (max-width: 720px) {
  .io-grid {
    grid-template-columns: 1fr;
  }
}
</style>

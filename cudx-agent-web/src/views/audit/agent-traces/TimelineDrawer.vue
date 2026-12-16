<script setup lang="ts">
import { ref } from 'vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import { fetchSessionAuditTimeline, type AgentTraceAuditItem } from '../../../api/audit'
import { showApiError } from '../../../utils/http'

const visible = ref(false)
const loading = ref(false)
const sessionId = ref('')
const items = ref<AgentTraceAuditItem[]>([])

async function open(targetSessionId?: string | null) {
  if (!targetSessionId) return
  sessionId.value = targetSessionId
  visible.value = true
  loading.value = true
  try {
    items.value = await fetchSessionAuditTimeline(targetSessionId)
  } catch (e: any) {
    showApiError(e, '加载会话全链路轨迹失败')
  } finally {
    loading.value = false
  }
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

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" :title="`会话全链路审计轨迹 (${sessionId})`" size="580px">
    <div v-loading="loading" class="timeline-wrap">
      <el-timeline v-if="items.length > 0">
        <el-timeline-item
          v-for="item in items"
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
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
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

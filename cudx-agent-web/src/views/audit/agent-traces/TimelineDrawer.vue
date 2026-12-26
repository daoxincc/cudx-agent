<script setup lang="ts">
import { formatDateTime } from '@/utils/date'
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { fetchSessionAuditTimeline, type AgentTraceAuditItem } from '@/api/audit'
import { showApiError } from '@/utils/http'

const { t } = useI18n()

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
    // 加载会话全链路轨迹失败
    showApiError(e, t('ops.audit.agentTraces.timelineLoadFailed'))
  } finally {
    loading.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 会话全链路审计轨迹 ({sessionId}) -->
  <CudxDrawer v-model="visible" :title="t('ops.audit.agentTraces.timelineTitle', { sessionId })" size="720px">
    <div v-loading="loading" class="timeline-wrap">
      <el-timeline v-if="items.length > 0">
        <el-timeline-item
          v-for="item in items"
          :key="item.id"
          :timestamp="formatDateTime(item.createdAt)"
          :type="item.blocked || item.status === 'FAILED' ? 'danger' : item.stepType === 'LLM_CALL' ? 'primary' : 'success'"
          placement="top"
        >
          <el-card shadow="never" class="timeline-card">
            <div class="tl-head">
              <BizDictTag code="audit_agent_event_type" :value="item.stepType" />
              <span class="tl-meta">{{ item.toolName || item.modelName || item.agentName }}</span>
              <span v-if="item.latencyMs" class="tl-meta">{{ item.latencyMs }}ms</span>
            </div>
            <div v-if="item.guardrailDetail" class="tl-danger">{{ item.guardrailDetail }}</div>
            <!-- 输入： -->
            <div v-if="item.inputSummary" class="tl-text"><strong>{{ t('ops.audit.agentTraces.timelineInputLabel') }}</strong>{{ item.inputSummary }}</div>
            <!-- 输出： -->
            <div v-if="item.outputSummary" class="tl-text"><strong>{{ t('ops.audit.agentTraces.timelineOutputLabel') }}</strong>{{ item.outputSummary }}</div>
          </el-card>
        </el-timeline-item>
      </el-timeline>
      <!-- 暂无该会话的审计轨迹 -->
      <el-empty v-else :description="t('ops.audit.agentTraces.timelineEmpty')" />
    </div>
    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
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
  color: var(--cudx-text-muted);
}
.tl-danger {
  color: #dc2626;
  font-size: 12px;
  margin-bottom: 4px;
}
.tl-text {
  font-size: 12px;
  color: var(--cudx-text-regular);
  line-height: 1.5;
  word-break: break-word;
}
</style>

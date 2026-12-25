<script setup lang="ts">
import { RefreshRight } from '@element-plus/icons-vue'
import type { WorkflowListenerLog } from '@/api/workflow'
import { formatDateTime } from '@/utils/date'
import { useDict } from '@/composables/useDict'
import BizDictTag from '@/components/BizDictTag.vue'

defineProps<{
  logs: WorkflowListenerLog[]
  retryingId: string | null
}>()

const emit = defineEmits<{
  retry: [logItem: WorkflowListenerLog]
}>()

const { getLabel: getDictLabel } = useDict('wf_listener_exec_mode')
</script>

<template>
  <div class="listener-log-list">
    <div v-for="item in logs" :key="item.id" class="listener-log-card">
      <div class="listener-log-card__top">
        <div class="listener-log-card__meta">
          <strong>{{ item.nodeName || item.nodeId }}</strong>
          <BizDictTag code="wf_listener_event" :value="item.eventType" effect="plain" />
          <el-tag size="small" :type="item.status === 'SUCCESS' ? 'success' : 'danger'">
            {{ item.status === 'SUCCESS' ? '成功' : '失败' }}
          </el-tag>
          <el-tag size="small" type="info" effect="plain">
            {{ getDictLabel('wf_listener_exec_mode', item.execMode) }} · {{ item.durationMs }}ms
          </el-tag>
          <span v-if="item.retryCount > 0" class="listener-retry-badge">
            已重试 {{ item.retryCount }} 次
          </span>
        </div>
        <el-button
          v-if="item.status === 'FAILED'"
          size="small"
          type="warning"
          link
          :icon="RefreshRight"
          :loading="retryingId === item.id"
          @click="emit('retry', item)"
        >
          重试
        </el-button>
      </div>
      <div class="listener-log-card__target">
        目标：
        <span v-if="item.targetType === 'INTEGRATION'">外部接口 [{{ item.endpointCode }}]</span>
        <span v-else>内部服务 [{{ item.targetService }} :: {{ item.handlerCode }}]</span>
        · {{ formatDateTime(item.createdAt) }}
      </div>
      <div v-if="item.errorMessage" class="listener-log-card__error">{{ item.errorMessage }}</div>
    </div>
  </div>
</template>

<style scoped>
.listener-log-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.listener-log-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  background: #ffffff;
}

.listener-log-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.listener-log-card__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.listener-log-card__target {
  margin-top: 6px;
  font-size: 12px;
  color: #64748b;
}

.listener-retry-badge {
  font-size: 12px;
  color: #d97706;
}

.listener-log-card__error {
  margin-top: 6px;
  color: #dc2626;
  font-size: 12.5px;
}
</style>

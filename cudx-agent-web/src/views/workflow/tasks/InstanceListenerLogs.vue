<script setup lang="ts">
import { useI18n } from 'vue-i18n'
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

const { t } = useI18n()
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
            <!-- 成功 / 失败 -->
            {{ item.status === 'SUCCESS' ? t('workflow.tasks.listener.success') : t('workflow.tasks.listener.failed') }}
          </el-tag>
          <el-tag size="small" type="info" effect="plain">
            {{ getDictLabel('wf_listener_exec_mode', item.execMode) }} · {{ item.durationMs }}ms
          </el-tag>
          <span v-if="item.retryCount > 0" class="listener-retry-badge">
            <!-- 已重试 {count} 次 -->
            {{ t('workflow.tasks.listener.retriedCount', { count: item.retryCount }) }}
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
          <!-- 重试 -->
          {{ t('workflow.tasks.listener.retry') }}
        </el-button>
      </div>
      <div class="listener-log-card__target">
        <!-- 目标： -->
        {{ t('workflow.tasks.listener.targetPrefix') }}
        <!-- 外部接口 [{code}] -->
        <span v-if="item.targetType === 'INTEGRATION'">{{ t('workflow.tasks.listener.externalEndpoint', { code: item.endpointCode }) }}</span>
        <!-- 内部服务 [{service} :: {handler}] -->
        <span v-else>{{ t('workflow.tasks.listener.internalService', { service: item.targetService, handler: item.handlerCode }) }}</span>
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
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--cudx-bg-surface);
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
  color: var(--cudx-text-muted);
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

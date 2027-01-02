<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { WorkflowTask } from '@/api/workflow'
import { formatDateTime } from '@/utils/date'
import { getWorkflowStatusLabel, getWorkflowStatusTagType } from '@/utils/workflowStatus'

defineProps<{
  tasks: WorkflowTask[]
}>()

const { t } = useI18n()
</script>

<template>
  <template v-if="tasks.length > 0">
    <!-- 人工审批记录 -->
    <div class="section-title">{{ t('workflow.tasks.detail.approvalRecordsTitle') }}</div>
    <div v-for="task in tasks" :key="task.id" class="task-row">
      <div class="task-row__main">
        <strong>{{ task.nodeName }}</strong>
        <!-- 审批人：{name} -->
        <span>{{ t('workflow.tasks.detail.approver', { name: task.assigneeName }) }}</span>
        <el-tag :type="getWorkflowStatusTagType(task.status)" size="small">
          {{ getWorkflowStatusLabel(task.status) }}
        </el-tag>
        <span v-if="task.handledAt" class="task-row__time">
          <!-- 处理时间：{time} -->
          {{ t('workflow.tasks.detail.handledAt', { time: formatDateTime(task.handledAt) }) }}
        </span>
      </div>
      <!-- 意见：{comment} -->
      <div v-if="task.comment" class="task-row__comment">
        {{ t('workflow.tasks.detail.commentPrefix', { comment: task.comment }) }}
      </div>
    </div>
  </template>
</template>

<style scoped>
.section-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cudx-text-heading);
  margin-top: 6px;
}

.task-row {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--cudx-bg-surface);
}

.task-row__main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 13px;
}

.task-row__time {
  margin-left: auto;
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.task-row__comment {
  margin-top: 6px;
  font-size: 12.5px;
  color: var(--cudx-text-secondary);
}
</style>

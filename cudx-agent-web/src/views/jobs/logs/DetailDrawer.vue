<script setup lang="ts">
import { formatDateTime } from '@/utils/date'
import { ref } from 'vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import type { JobLogItem } from '@/api/job'

const visible = ref(false)
const currentLog = ref<JobLogItem | null>(null)

function open(row: JobLogItem) {
  currentLog.value = row
  visible.value = true
}

function handleStatusType(status: string) {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED' || status === 'TIMEOUT') return 'danger'
  if (status === 'RUNNING') return 'warning'
  return 'info'
}

function triggerStatusType(status: string) {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  return 'warning'
}


defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" title="执行日志详情" size="780px">
    <template v-if="currentLog">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="任务名称">{{ currentLog.jobName }}</el-descriptions-item>
        <el-descriptions-item label="任务编码">{{ currentLog.jobCode }}</el-descriptions-item>
        <el-descriptions-item label="触发方式">{{ currentLog.triggerType }}</el-descriptions-item>
        <el-descriptions-item label="分片 / 重试">
          {{ currentLog.shardIndex + 1 }}/{{ currentLog.shardTotal }}（重试第 {{ currentLog.retryAttempt }} 次）
        </el-descriptions-item>
        <el-descriptions-item label="调度状态">
          <el-tag :type="triggerStatusType(currentLog.triggerStatus)" size="small">
            {{ currentLog.triggerStatus }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="执行状态">
          <el-tag :type="handleStatusType(currentLog.handleStatus)" size="small">
            {{ currentLog.handleStatus }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="执行节点" :span="2">
          <code>{{ currentLog.executorAddress || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="处理器" :span="2">
          <code>{{ currentLog.handlerName || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="TraceId" :span="2">
          <code>{{ currentLog.traceId || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="触发时间">{{ formatDateTime(currentLog.triggerTime) }}</el-descriptions-item>
        <el-descriptions-item label="耗时">
          {{ currentLog.durationMs !== null && currentLog.durationMs !== undefined ? `${currentLog.durationMs} ms` : '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="开始时间">{{ formatDateTime(currentLog.handleStartTime) }}</el-descriptions-item>
        <el-descriptions-item label="结束时间">{{ formatDateTime(currentLog.handleEndTime) }}</el-descriptions-item>
      </el-descriptions>

      <div class="log-section">
        <div class="section-title">执行参数</div>
        <pre class="log-pre">{{ currentLog.jobParam || '(无)' }}</pre>
      </div>

      <div class="log-section">
        <div class="section-title">调度信息</div>
        <pre class="log-pre">{{ currentLog.triggerMsg || '(无)' }}</pre>
      </div>

      <div class="log-section">
        <div class="section-title">执行输出 / 异常日志</div>
        <pre class="log-pre">{{ currentLog.handleMsg || '(暂无执行输出)' }}</pre>
      </div>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.log-section {
  margin-top: 16px;
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 6px;
  color: var(--el-text-color-primary);
}

.log-pre {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  background: var(--el-fill-color-light);
  font-family: monospace;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 260px;
  overflow-y: auto;
}
</style>

<script setup lang="ts">
import { formatDateTime } from '@/utils/date'
import { ref } from 'vue'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import type { JobLogItem } from '@/api/job'

const visible = ref(false)
const currentLog = ref<JobLogItem | null>(null)

function open(row: JobLogItem) {
  currentLog.value = row
  visible.value = true
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" title="执行日志详情" size="780px">
    <template v-if="currentLog">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="任务名称">{{ currentLog.jobName }}</el-descriptions-item>
        <el-descriptions-item label="任务编码">{{ currentLog.jobCode }}</el-descriptions-item>
        <el-descriptions-item label="触发方式">
          <BizDictTag code="job_trigger_type" :value="currentLog.triggerType" effect="plain" />
        </el-descriptions-item>
        <el-descriptions-item label="分片 / 重试">
          {{ currentLog.shardIndex + 1 }}/{{ currentLog.shardTotal }}（重试第 {{ currentLog.retryAttempt }} 次）
        </el-descriptions-item>
        <el-descriptions-item label="调度状态">
          <BizDictTag code="job_trigger_status" :value="currentLog.triggerStatus" />
        </el-descriptions-item>
        <el-descriptions-item label="执行状态">
          <BizDictTag code="job_exec_status" :value="currentLog.handleStatus" />
        </el-descriptions-item>
        <el-descriptions-item label="执行节点" :span="2">
          <code>{{ currentLog.executorAddress || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="处理器" :span="2">
          <code>{{ currentLog.handlerName || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="TraceId" :span="2">
          <CudxCopyText :text="currentLog.traceId" label="TraceId" />
        </el-descriptions-item>
        <el-descriptions-item label="触发时间">{{ formatDateTime(currentLog.triggerTime) }}</el-descriptions-item>
        <el-descriptions-item label="耗时">
          {{ currentLog.durationMs !== null && currentLog.durationMs !== undefined ? `${currentLog.durationMs} ms` : '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="开始时间">{{ formatDateTime(currentLog.handleStartTime) }}</el-descriptions-item>
        <el-descriptions-item label="结束时间">{{ formatDateTime(currentLog.handleEndTime) }}</el-descriptions-item>
      </el-descriptions>

      <div class="log-section">
        <CudxCodeBlock title="执行参数" :content="currentLog.jobParam" empty-text="(无)" max-height="260px" />
      </div>

      <div class="log-section">
        <CudxCodeBlock title="调度信息" :content="currentLog.triggerMsg" empty-text="(无)" max-height="260px" />
      </div>

      <div class="log-section">
        <CudxCodeBlock title="执行输出 / 异常日志" :content="currentLog.handleMsg" empty-text="(暂无执行输出)" max-height="260px" />
      </div>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.log-section {
  margin-top: 16px;
}
</style>

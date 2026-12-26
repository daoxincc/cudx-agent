<script setup lang="ts">
import { formatDateTime } from '@/utils/date'
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import type { JobLogItem } from '@/api/job'

const { t } = useI18n()

const visible = ref(false)
const currentLog = ref<JobLogItem | null>(null)

function open(row: JobLogItem) {
  currentLog.value = row
  visible.value = true
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" :title="t('ops.jobs.logs.detailTitle')" size="780px">
    <template v-if="currentLog">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item :label="t('ops.jobs.form.jobName')">{{ currentLog.jobName }}</el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.form.jobCode')">{{ currentLog.jobCode }}</el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.triggerMethod')">
          <BizDictTag code="job_trigger_type" :value="currentLog.triggerType" effect="plain" />
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.shardAndRetry')">
          {{ currentLog.shardIndex + 1 }}/{{ currentLog.shardTotal }} ({{ t('ops.jobs.logs.retryAttempt', { count: currentLog.retryAttempt }) }})
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.triggerStatus')">
          <BizDictTag code="job_trigger_status" :value="currentLog.triggerStatus" />
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.execStatus')">
          <BizDictTag code="job_exec_status" :value="currentLog.handleStatus" />
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.colExecutorAddress')" :span="2">
          <code>{{ currentLog.executorAddress || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.handler')" :span="2">
          <code>{{ currentLog.handlerName || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="TraceId" :span="2">
          <CudxCopyText :text="currentLog.traceId" label="TraceId" />
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.colTriggerTime')">{{ formatDateTime(currentLog.triggerTime) }}</el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.colDuration')">
          {{ currentLog.durationMs !== null && currentLog.durationMs !== undefined ? `${currentLog.durationMs} ms` : '-' }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.startTime')">{{ formatDateTime(currentLog.handleStartTime) }}</el-descriptions-item>
        <el-descriptions-item :label="t('ops.jobs.logs.endTime')">{{ formatDateTime(currentLog.handleEndTime) }}</el-descriptions-item>
      </el-descriptions>

      <div class="log-section">
        <CudxCodeBlock :title="t('ops.jobs.form.jobParam')" :content="currentLog.jobParam" :empty-text="t('ops.jobs.logs.emptyNone')" max-height="260px" />
      </div>

      <div class="log-section">
        <CudxCodeBlock :title="t('ops.jobs.logs.triggerMsg')" :content="currentLog.triggerMsg" :empty-text="t('ops.jobs.logs.emptyNone')" max-height="260px" />
      </div>

      <div class="log-section">
        <CudxCodeBlock :title="t('ops.jobs.logs.handleMsg')" :content="currentLog.handleMsg" :empty-text="t('ops.jobs.logs.emptyOutput')" max-height="260px" />
      </div>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.log-section {
  margin-top: 16px;
}
</style>

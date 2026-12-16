<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import CudxDialog from '../../../components/CudxDialog.vue'
import { jobApi, type JobInfoItem } from '../../../api/job'
import { showApiError } from '../../../utils/http'

const emit = defineEmits<{
  (e: 'triggered'): void
}>()

const visible = ref(false)
const target = ref<JobInfoItem | null>(null)
const param = ref('')
const triggering = ref(false)

function open(row: JobInfoItem) {
  target.value = row
  param.value = row.jobParam || ''
  visible.value = true
}

async function confirmTrigger() {
  if (!target.value) return
  triggering.value = true
  try {
    const logId = await jobApi.triggerJob(target.value.id, param.value)
    ElMessage.success(`已触发执行（日志 ID: ${String(logId).slice(0, 8)}...）`)
    visible.value = false
    emit('triggered')
  } catch (e: any) {
    showApiError(e, '手动触发失败')
  } finally {
    triggering.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" title="手动触发执行" width="480px">
    <div style="margin-bottom: 12px; color: var(--el-text-color-secondary)">
      目标任务：<strong>{{ target?.jobName }}</strong>（{{ target?.jobCode }}）
    </div>
    <el-input
      v-model="param"
      type="textarea"
      :rows="4"
      placeholder="可选：临时覆盖本次执行参数（留空则使用任务默认参数）"
    />
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="triggering" @click="confirmTrigger">立即执行</el-button>
    </template>
  </CudxDialog>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import { jobApi, type JobInfoItem } from '@/api/job'
import { showApiError } from '@/utils/http'

const { t } = useI18n()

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
    ElMessage.success(t('ops.jobs.trigger.success', { logId: String(logId).slice(0, 8) }))
    visible.value = false
    emit('triggered')
  } catch (e: any) {
    showApiError(e, t('ops.jobs.trigger.failed'))
  } finally {
    triggering.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="t('ops.jobs.trigger.title')" width="480px">
    <div style="margin-bottom: 12px; color: var(--el-text-color-secondary)">
      {{ t('ops.jobs.trigger.targetJob') }}<strong>{{ target?.jobName }}</strong> ({{ target?.jobCode }})
    </div>
    <el-input
      v-model="param"
      type="textarea"
      :rows="4"
      :placeholder="t('ops.jobs.trigger.paramPlaceholder')"
    />
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="triggering" @click="confirmTrigger">{{ t('ops.jobs.trigger.runNow') }}</el-button>
    </template>
  </CudxDialog>
</template>

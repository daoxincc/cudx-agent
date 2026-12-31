<script setup lang="ts">
import { ref } from 'vue'
import { useJobDialogSession } from '../useJobDialogSession'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import { jobApi, type JobInfoItem } from '@/api/job'
import { showApiError } from '@/utils/http'
import { canUseJobHandler } from './handlerAccess'

const { t } = useI18n()

const emit = defineEmits<{
  (e: 'triggered'): void
}>()

const { visible, submitting, openSession, submit } = useJobDialogSession()
const target = ref<JobInfoItem | null>(null)
const param = ref('')

function open(row: JobInfoItem) {
  target.value = row
  param.value = row.jobParam || ''
  openSession()
}

function confirmTrigger() {
  return submit(async current => {
    if (!target.value || !canUseJobHandler(target.value.handlerName)) return
    const id = target.value.id
    try {
      const logId = await jobApi.triggerJob(id, param.value)
      if (!current() || target.value?.id !== id) return
      // 已触发执行（日志 ID: {logId}...）
      ElMessage.success(t('ops.jobs.trigger.success', { logId: String(logId).slice(0, 8) }))
      visible.value = false
      emit('triggered')
    } catch (e) {
      if (!current()) return
      // 手动触发失败
      showApiError(e, t('ops.jobs.trigger.failed'))
    }
  })
}

defineExpose({ open })
</script>

<template>
  <!-- 手动触发执行 -->
  <CudxDialog v-model="visible" :title="t('ops.jobs.trigger.title')" width="480px">
    <div style="margin-bottom: 12px; color: var(--el-text-color-secondary)">
      <!-- 目标任务： -->
      {{ t('ops.jobs.trigger.targetJob') }}<strong>{{ target?.jobName }}</strong> ({{ target?.jobCode }})
    </div>
    <!-- 可选：临时覆盖本次执行参数（留空则使用任务默认参数） -->
    <el-input
      v-model="param"
      type="textarea"
      :rows="4"
      :placeholder="t('ops.jobs.trigger.paramPlaceholder')"
    />
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 立即执行 -->
      <el-button type="primary" :disabled="!target || !canUseJobHandler(target.handlerName)" :loading="submitting" @click="confirmTrigger">{{ t('ops.jobs.trigger.runNow') }}</el-button>
    </template>
  </CudxDialog>
</template>

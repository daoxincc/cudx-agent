<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import { jobApi } from '@/api/job'
import { showApiError } from '@/utils/http'

const { t } = useI18n()

const emit = defineEmits<{
  (e: 'cleaned'): void
}>()

const visible = ref(false)
const retentionDays = ref(30)
const cleaning = ref(false)

function open() {
  retentionDays.value = 30
  visible.value = true
}

async function confirmClean() {
  cleaning.value = true
  try {
    const deleted = await jobApi.cleanLogs(retentionDays.value)
    // 清理完成，共删除 {count} 条历史执行日志
    ElMessage.success(t('ops.jobs.logs.cleanSuccess', { count: deleted }))
    visible.value = false
    emit('cleaned')
  } catch (e: any) {
    // 清理执行日志失败
    showApiError(e, t('ops.jobs.logs.cleanFailed'))
  } finally {
    cleaning.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 清理历史执行日志 -->
  <CudxDialog v-model="visible" :title="t('ops.jobs.logs.cleanTitle')" width="420px">
    <el-form label-width="100px">
      <!-- 保留天数 -->
      <el-form-item :label="t('ops.jobs.logs.retentionDays')">
        <el-input-number v-model="retentionDays" :min="1" :max="3650" style="width: 100%" />
      </el-form-item>
    </el-form>
    <div style="font-size: 12px; color: var(--el-text-color-secondary)">
      <!-- 将永久删除 {days} 天之前的任务执行日志记录，请谨慎操作。 -->
      {{ t('ops.jobs.logs.cleanWarning', { days: retentionDays }) }}
    </div>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 确认清理 -->
      <el-button type="danger" :loading="cleaning" @click="confirmClean">{{ t('ops.jobs.logs.confirmClean') }}</el-button>
    </template>
  </CudxDialog>
</template>

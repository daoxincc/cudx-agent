<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import { jobApi } from '@/api/job'
import { showApiError } from '@/utils/http'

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
    ElMessage.success(`清理完成，共删除 ${deleted} 条历史执行日志`)
    visible.value = false
    emit('cleaned')
  } catch (e: any) {
    showApiError(e, '清理执行日志失败')
  } finally {
    cleaning.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" title="清理历史执行日志" width="420px">
    <el-form label-width="100px">
      <el-form-item label="保留天数">
        <el-input-number v-model="retentionDays" :min="1" :max="3650" style="width: 100%" />
      </el-form-item>
    </el-form>
    <div style="font-size: 12px; color: var(--el-text-color-secondary)">
      将永久删除 {{ retentionDays }} 天之前的任务执行日志记录，请谨慎操作。
    </div>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="danger" :loading="cleaning" @click="confirmClean">确认清理</el-button>
    </template>
  </CudxDialog>
</template>

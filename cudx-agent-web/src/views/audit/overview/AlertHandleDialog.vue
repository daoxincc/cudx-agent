<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import CudxDialog from '../../../components/CudxDialog.vue'
import { handleAuditAlert, type AuditAlertItem } from '../../../api/audit'
import { showApiError } from '../../../utils/http'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const currentAlert = ref<AuditAlertItem | null>(null)
const handling = ref(false)

const form = reactive({
  status: 'RESOLVED',
  comment: ''
})

function open(row: AuditAlertItem) {
  currentAlert.value = row
  form.status = 'RESOLVED'
  form.comment = ''
  visible.value = true
}

async function handleSubmit() {
  if (!currentAlert.value) return
  handling.value = true
  try {
    await handleAuditAlert(currentAlert.value.id, { ...form })
    ElMessage.success('告警状态已更新')
    visible.value = false
    emit('submitted')
  } catch (e: any) {
    showApiError(e, '处置告警失败')
  } finally {
    handling.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" title="处置审计告警" width="460px" destroy-on-close>
    <el-form :model="form" label-width="88px">
      <el-form-item label="处置状态">
        <el-select v-model="form.status" style="width: 100%">
          <el-option label="已确认 (ACKNOWLEDGED)" value="ACKNOWLEDGED" />
          <el-option label="已解决 (RESOLVED)" value="RESOLVED" />
          <el-option label="已忽略 (IGNORED)" value="IGNORED" />
        </el-select>
      </el-form-item>
      <el-form-item label="处置说明">
        <el-input v-model="form.comment" type="textarea" :rows="3" placeholder="请输入核查结论或处置意见" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="handling" @click="handleSubmit">确认提交</el-button>
    </template>
  </CudxDialog>
</template>

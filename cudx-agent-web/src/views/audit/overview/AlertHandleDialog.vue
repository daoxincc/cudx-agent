<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import { handleAuditAlert, type AuditAlertItem } from '@/api/audit'
import { showApiError } from '@/utils/http'

const { t } = useI18n()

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
    // 告警状态已更新
    ElMessage.success(t('ops.audit.overview.alertUpdated'))
    visible.value = false
    emit('submitted')
  } catch (e: any) {
    // 处置告警失败
    showApiError(e, t('ops.audit.overview.alertUpdateFailed'))
  } finally {
    handling.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 处置审计告警 -->
  <CudxDialog v-model="visible" :title="t('ops.audit.overview.alertDialogTitle')" width="460px" destroy-on-close>
    <el-form :model="form" label-width="100px">
      <!-- 处置状态 -->
      <el-form-item :label="t('ops.audit.overview.handleStatus')">
        <BizDictSelect v-model="form.status" code="audit_alert_handle_status" :clearable="false" />
      </el-form-item>
      <!-- 处置说明 -->
      <el-form-item :label="t('ops.audit.overview.handleComment')">
        <!-- 请输入核查结论或处置意见 -->
        <el-input v-model="form.comment" type="textarea" :rows="3" :placeholder="t('ops.audit.overview.handleCommentPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 确认提交 -->
      <el-button type="primary" :loading="handling" @click="handleSubmit">{{ t('ops.audit.overview.confirmSubmit') }}</el-button>
    </template>
  </CudxDialog>
</template>

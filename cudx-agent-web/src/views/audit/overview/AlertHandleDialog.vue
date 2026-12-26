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
    ElMessage.success(t('ops.audit.overview.alertUpdated'))
    visible.value = false
    emit('submitted')
  } catch (e: any) {
    showApiError(e, t('ops.audit.overview.alertUpdateFailed'))
  } finally {
    handling.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="t('ops.audit.overview.alertDialogTitle')" width="460px" destroy-on-close>
    <el-form :model="form" label-width="100px">
      <el-form-item :label="t('ops.audit.overview.handleStatus')">
        <BizDictSelect v-model="form.status" code="audit_alert_handle_status" :clearable="false" />
      </el-form-item>
      <el-form-item :label="t('ops.audit.overview.handleComment')">
        <el-input v-model="form.comment" type="textarea" :rows="3" :placeholder="t('ops.audit.overview.handleCommentPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="handling" @click="handleSubmit">{{ t('ops.audit.overview.confirmSubmit') }}</el-button>
    </template>
  </CudxDialog>
</template>

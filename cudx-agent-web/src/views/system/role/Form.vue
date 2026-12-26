<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { systemApi } from '@/api/system'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()
const visible = ref(false)
const submitting = ref(false)
const form = reactive({
  roleCode: '',
  roleName: '',
  description: ''
})

function openCreate() {
  form.roleCode = ''
  form.roleName = ''
  form.description = ''
  visible.value = true
}

async function handleSubmit() {
  if (!form.roleCode.trim() || !form.roleName.trim()) {
    return ElMessage.warning(t('system.role.codeNameRequired'))
  }
  submitting.value = true
  try {
    await systemApi.createRole({
      roleCode: form.roleCode.trim(),
      roleName: form.roleName.trim(),
      description: form.description.trim()
    })
    visible.value = false
    ElMessage.success(t('system.role.createSuccess'))
    emit('submitted')
  } catch (err: any) {
    showApiError(err, t('system.role.createFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate })
</script>

<template>
  <CudxDialog v-model="visible" :title="t('system.role.create')" width="460px">
    <el-form :model="form" label-width="100px">
      <el-form-item :label="t('system.role.roleCode')" required>
        <el-input v-model="form.roleCode" :placeholder="t('system.role.roleCodePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('system.role.roleName')" required>
        <el-input v-model="form.roleName" :placeholder="t('system.role.roleNamePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('system.role.roleDescription')">
        <el-input v-model="form.description" type="textarea" :rows="3" :placeholder="t('system.role.roleDescPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('system.role.createSubmit') }}</el-button>
    </template>
  </CudxDialog>
</template>

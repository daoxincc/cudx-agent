<script setup lang="ts">
import { reactive, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { promptApi } from '@/api/prompt'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

const emit = defineEmits<{
  created: [id: string]
}>()

const { t } = useI18n()
const visible = shallowRef(false)
const submitting = shallowRef(false)
const form = reactive({
  code: '',
  name: '',
  category: 'GENERAL',
  description: ''
})

function open() {
  form.code = ''
  form.name = ''
  form.category = 'GENERAL'
  form.description = ''
  visible.value = true
}

async function submit() {
  if (!form.code.trim() || !form.name.trim()) {
    ElMessage.warning(t('agent.prompts.codeNameRequired'))
    return
  }
  submitting.value = true
  try {
    const res = await promptApi.createTemplate({ ...form })
    visible.value = false
    ElMessage.success(t('agent.prompts.createdSuccess'))
    emit('created', res.id)
  } catch (err: unknown) {
    showApiError(err, t('agent.prompts.createFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="t('agent.prompts.createDialogTitle')" width="480px">
    <el-form :model="form" label-width="104px">
      <el-form-item :label="t('agent.prompts.templateCode')" required>
        <el-input v-model="form.code" :placeholder="t('agent.prompts.templateCodePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('agent.prompts.templateName')" required>
        <el-input v-model="form.name" :placeholder="t('agent.prompts.templateNamePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('agent.prompts.category')">
        <BizDictSelect v-model="form.category" code="ai_prompt_category" :clearable="false" />
      </el-form-item>
      <el-form-item :label="t('agent.prompts.description')">
        <el-input v-model="form.description" type="textarea" :rows="2" :placeholder="t('agent.prompts.descriptionPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">{{ t('common.confirm') }}</el-button>
    </template>
  </CudxDialog>
</template>

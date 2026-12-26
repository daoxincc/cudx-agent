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
    // 请填写模板编码和名称
    ElMessage.warning(t('agent.prompts.codeNameRequired'))
    return
  }
  submitting.value = true
  try {
    const res = await promptApi.createTemplate({ ...form })
    visible.value = false
    // Prompt 模板已创建
    ElMessage.success(t('agent.prompts.createdSuccess'))
    emit('created', res.id)
  } catch (err: unknown) {
    // 创建模板失败
    showApiError(err, t('agent.prompts.createFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 新建 Prompt 模板 -->
  <CudxDialog v-model="visible" :title="t('agent.prompts.createDialogTitle')" width="480px">
    <el-form :model="form" label-width="104px">
      <!-- 模板编码 -->
      <el-form-item :label="t('agent.prompts.templateCode')" required>
        <!-- 如 customer-support-v1 -->
        <el-input v-model="form.code" :placeholder="t('agent.prompts.templateCodePlaceholder')" />
      </el-form-item>
      <!-- 模板名称 -->
      <el-form-item :label="t('agent.prompts.templateName')" required>
        <!-- 如 客服工单分析专家 -->
        <el-input v-model="form.name" :placeholder="t('agent.prompts.templateNamePlaceholder')" />
      </el-form-item>
      <!-- 分类 -->
      <el-form-item :label="t('agent.prompts.category')">
        <BizDictSelect v-model="form.category" code="ai_prompt_category" :clearable="false" />
      </el-form-item>
      <!-- 描述 -->
      <el-form-item :label="t('agent.prompts.description')">
        <!-- 可选描述 -->
        <el-input v-model="form.description" type="textarea" :rows="2" :placeholder="t('agent.prompts.descriptionPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 确认 -->
      <el-button type="primary" :loading="submitting" @click="submit">{{ t('common.confirm') }}</el-button>
    </template>
  </CudxDialog>
</template>

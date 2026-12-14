<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { modelApi } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const submitting = ref(false)
const form = reactive({
  name: '',
  providerType: 'OPENAI_COMPATIBLE',
  baseUrl: 'https://api.openai.com',
  apiKey: ''
})

function openCreate() {
  form.name = ''
  form.providerType = 'OPENAI_COMPATIBLE'
  form.baseUrl = 'https://api.openai.com'
  form.apiKey = ''
  visible.value = true
}

async function handleSubmit() {
  if (!form.name.trim() || !form.baseUrl.trim()) {
    return ElMessage.warning('请填写名称和 Base URL')
  }
  submitting.value = true
  try {
    await modelApi.createProvider({ ...form })
    visible.value = false
    ElMessage.success('模型供应商已添加')
    emit('submitted')
  } catch (err: any) {
    showApiError(err, '添加供应商失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate })
</script>

<template>
  <CudxDialog v-model="visible" title="新增模型供应商" width="480px">
    <el-form :model="form" label-width="92px">
      <el-form-item label="名称" required>
        <el-input v-model="form.name" placeholder="如 DeepSeek / Local Ollama" />
      </el-form-item>
      <el-form-item label="类型" required>
        <el-select v-model="form.providerType" style="width: 100%">
          <el-option label="OpenAI 兼容" value="OPENAI_COMPATIBLE" />
          <el-option label="本地 Ollama" value="OLLAMA" />
        </el-select>
      </el-form-item>
      <el-form-item label="Base URL" required>
        <el-input v-model="form.baseUrl" placeholder="https://api.openai.com" />
      </el-form-item>
      <el-form-item label="API Key">
        <el-input v-model="form.apiKey" type="password" show-password placeholder="本地 Ollama 可留空" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">确定</el-button>
    </template>
  </CudxDialog>
</template>

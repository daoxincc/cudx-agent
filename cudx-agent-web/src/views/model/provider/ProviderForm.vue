<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { modelApi, type ModelProvider } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const submitting = ref(false)
const editingId = ref<string | null>(null)

const form = reactive({
  name: '',
  providerType: 'OPENAI_COMPATIBLE',
  baseUrl: 'https://api.openai.com',
  healthCheckPath: '',
  apiKey: '',
  timeoutMs: 30000,
  maxRetries: 2
})

const dialogTitle = computed(() => (editingId.value ? '编辑模型供应商' : '新增模型供应商'))

const baseUrlPlaceholder = computed(() => {
  if (form.providerType === 'OLLAMA') return 'http://127.0.0.1:11434'
  if (form.providerType === 'TEI') return 'http://127.0.0.1:8082'
  return 'https://api.openai.com'
})

const healthCheckPlaceholder = computed(() => {
  if (form.providerType === 'OLLAMA') return '留空默认探测 /api/tags'
  if (form.providerType === 'TEI') return '留空默认探测 /health'
  return '留空默认探测 /v1/models（可填如 /health）'
})

function handleProviderTypeChange(val: string) {
  if (editingId.value) return
  const defaults = new Set(['https://api.openai.com', 'http://127.0.0.1:11434', 'http://127.0.0.1:8082', ''])
  if (defaults.has(form.baseUrl.trim())) {
    if (val === 'OLLAMA') form.baseUrl = 'http://127.0.0.1:11434'
    else if (val === 'TEI') form.baseUrl = 'http://127.0.0.1:8082'
    else form.baseUrl = 'https://api.openai.com'
  }
}

function openCreate() {
  editingId.value = null
  form.name = ''
  form.providerType = 'OPENAI_COMPATIBLE'
  form.baseUrl = 'https://api.openai.com'
  form.healthCheckPath = ''
  form.apiKey = ''
  form.timeoutMs = 30000
  form.maxRetries = 2
  visible.value = true
}

function openEdit(row: ModelProvider) {
  editingId.value = row.id
  form.name = row.name
  form.providerType = row.provider_type
  form.baseUrl = row.base_url
  form.healthCheckPath = row.health_check_path || ''
  form.apiKey = ''
  form.timeoutMs = row.timeout_ms || 30000
  form.maxRetries = row.max_retries ?? 2
  visible.value = true
}

async function handleSubmit() {
  if (!form.name.trim() || !form.baseUrl.trim()) {
    return ElMessage.warning('请填写名称和 Base URL')
  }
  submitting.value = true
  try {
    if (editingId.value) {
      await modelApi.updateProvider(editingId.value, { ...form })
      ElMessage.success('模型供应商已更新')
    } else {
      await modelApi.createProvider({ ...form })
      ElMessage.success('模型供应商已添加')
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    showApiError(err, editingId.value ? '更新供应商失败' : '添加供应商失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="520px">
    <el-form :model="form" label-width="108px">
      <el-form-item label="名称" required>
        <el-input v-model="form.name" placeholder="如 DeepSeek / 本地模型集群" />
      </el-form-item>
      <el-form-item label="协议类型" required>
        <el-select v-model="form.providerType" style="width: 100%" @change="handleProviderTypeChange">
          <el-option label="OpenAI 兼容" value="OPENAI_COMPATIBLE" />
          <el-option label="Ollama 协议" value="OLLAMA" />
          <el-option label="TEI 协议（向量/精排）" value="TEI" />
        </el-select>
      </el-form-item>
      <el-form-item label="Base URL" required>
        <el-input v-model="form.baseUrl" :placeholder="baseUrlPlaceholder" />
      </el-form-item>
      <el-form-item label="探活路径">
        <el-input v-model="form.healthCheckPath" clearable :placeholder="healthCheckPlaceholder" />
      </el-form-item>
      <el-form-item label="API Key">
        <el-input
          v-model="form.apiKey"
          type="password"
          show-password
          :placeholder="editingId ? '留空表示保持原有密钥不变' : '本地服务可留空'"
        />
      </el-form-item>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="超时(ms)">
            <el-input-number v-model="form.timeoutMs" :min="1000" :max="600000" :step="1000" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="最大重试">
            <el-input-number v-model="form.maxRetries" :min="0" :max="10" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">确定</el-button>
    </template>
  </CudxDialog>
</template>

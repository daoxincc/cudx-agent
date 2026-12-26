<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { modelApi, type ModelProvider } from '@/api/model'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()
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

// 编辑模型供应商 / 新增模型供应商
const dialogTitle = computed(() => (editingId.value ? t('agent.model.editProviderTitle') : t('agent.model.createProviderTitle')))

const baseUrlPlaceholder = computed(() => {
  if (form.providerType === 'OLLAMA') return 'http://127.0.0.1:11434'
  if (form.providerType === 'TEI') return 'http://127.0.0.1:8082'
  return 'https://api.openai.com'
})

const healthCheckPlaceholder = computed(() => {
  // 留空默认探测 /api/tags
  if (form.providerType === 'OLLAMA') return t('agent.model.healthCheckOllamaPlaceholder')
  // 留空默认探测 /health
  if (form.providerType === 'TEI') return t('agent.model.healthCheckTeiPlaceholder')
  // 留空默认探测 /v1/models（可填如 /health）
  return t('agent.model.healthCheckDefaultPlaceholder')
})

function handleProviderTypeChange(val: string | string[]) {
  if (editingId.value || typeof val !== 'string') return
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
    // 请填写名称和 Base URL
    return ElMessage.warning(t('agent.model.nameAndBaseUrlRequired'))
  }
  submitting.value = true
  try {
    if (editingId.value) {
      await modelApi.updateProvider(editingId.value, { ...form })
      // 模型供应商已更新
      ElMessage.success(t('agent.model.providerUpdated'))
    } else {
      await modelApi.createProvider({ ...form })
      // 模型供应商已添加
      ElMessage.success(t('agent.model.providerCreated'))
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    // 更新供应商失败 / 添加供应商失败
    showApiError(err, editingId.value ? t('agent.model.updateProviderFailed') : t('agent.model.createProviderFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="520px">
    <el-form :model="form" label-width="120px">
      <!-- 名称 -->
      <el-form-item :label="t('agent.model.colName')" required>
        <!-- 如 DeepSeek / 本地模型集群 -->
        <el-input v-model="form.name" :placeholder="t('agent.model.providerNamePlaceholder')" />
      </el-form-item>
      <!-- 协议类型 -->
      <el-form-item :label="t('agent.model.colProtocolType')" required>
        <BizDictSelect
          v-model="form.providerType"
          code="ai_provider_type"
          :clearable="false"
          @change="handleProviderTypeChange"
        />
      </el-form-item>
      <el-form-item label="Base URL" required>
        <el-input v-model="form.baseUrl" :placeholder="baseUrlPlaceholder" />
      </el-form-item>
      <!-- 探活路径 -->
      <el-form-item :label="t('agent.model.healthCheckPath')">
        <el-input v-model="form.healthCheckPath" clearable :placeholder="healthCheckPlaceholder" />
      </el-form-item>
      <el-form-item label="API Key">
        <!-- 留空表示保持原有密钥不变 / 本地服务可留空 -->
        <el-input
          v-model="form.apiKey"
          type="password"
          show-password
          :placeholder="editingId ? t('agent.model.apiKeyKeepPlaceholder') : t('agent.model.apiKeyLocalPlaceholder')"
        />
      </el-form-item>
      <el-row :gutter="12">
        <el-col :span="12">
          <!-- 超时(ms) -->
          <el-form-item :label="t('agent.model.timeoutMs')">
            <el-input-number v-model="form.timeoutMs" :min="1000" :max="600000" :step="1000" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 最大重试 -->
          <el-form-item :label="t('agent.model.maxRetries')">
            <el-input-number v-model="form.maxRetries" :min="0" :max="10" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 确认 -->
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.confirm') }}</el-button>
    </template>
  </CudxDialog>
</template>

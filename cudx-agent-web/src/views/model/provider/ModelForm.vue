<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { modelApi, type ModelDefinition, type ModelProvider } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const props = defineProps<{
  providers: ModelProvider[]
}>()

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const submitting = ref(false)
const editingId = ref<string | null>(null)

const form = reactive({
  providerId: '',
  modelName: '',
  displayName: '',
  modelType: 'CHAT',
  supportsToolCalling: true,
  supportsThinking: false,
  contextWindow: 32768,
  inputPricePer1k: 0,
  outputPricePer1k: 0,
  cachedPricePer1k: 0,
  currency: 'CNY',
  rateLimitRpm: 0,
  rateLimitTpm: 0,
  isDefault: false
})

const dialogTitle = computed(() => (editingId.value ? '编辑模型配置' : '添加模型配置'))

function openCreate() {
  editingId.value = null
  form.providerId = props.providers[0]?.id || ''
  form.modelName = ''
  form.displayName = ''
  form.modelType = 'CHAT'
  form.supportsToolCalling = true
  form.supportsThinking = false
  form.contextWindow = 32768
  form.inputPricePer1k = 0
  form.outputPricePer1k = 0
  form.cachedPricePer1k = 0
  form.currency = 'CNY'
  form.rateLimitRpm = 0
  form.rateLimitTpm = 0
  form.isDefault = false
  visible.value = true
}

function openEdit(row: ModelDefinition) {
  editingId.value = row.id
  form.providerId = row.provider_id
  form.modelName = row.model_name
  form.displayName = row.display_name
  form.modelType = row.model_type || 'CHAT'
  form.supportsToolCalling = Boolean(row.supports_tool_calling)
  form.supportsThinking = Boolean(row.supports_thinking)
  form.contextWindow = row.context_window || 32768
  form.inputPricePer1k = Number(row.input_price_per_1k || 0)
  form.outputPricePer1k = Number(row.output_price_per_1k || 0)
  form.cachedPricePer1k = Number(row.cached_price_per_1k || 0)
  form.currency = row.currency || 'CNY'
  form.rateLimitRpm = row.rate_limit_rpm || 0
  form.rateLimitTpm = row.rate_limit_tpm || 0
  form.isDefault = Boolean(row.is_default)
  visible.value = true
}

async function handleSubmit() {
  if (!form.providerId || !form.modelName.trim()) {
    return ElMessage.warning('请选择供应商并填写 Model ID')
  }
  submitting.value = true
  try {
    if (editingId.value) {
      await modelApi.updateModel(editingId.value, { ...form })
      ElMessage.success('模型配置已更新')
    } else {
      await modelApi.createModel({ ...form })
      ElMessage.success('模型配置已添加')
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    showApiError(err, editingId.value ? '更新模型失败' : '添加模型失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="600px">
    <el-form :model="form" label-width="112px">
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="供应商" required>
            <el-select v-model="form.providerId" style="width: 100%">
              <el-option v-for="p in props.providers" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="用途类型" required>
            <el-select v-model="form.modelType" style="width: 100%">
              <el-option label="对话模型 (CHAT)" value="CHAT" />
              <el-option label="向量模型 (EMBEDDING)" value="EMBEDDING" />
              <el-option label="精排模型 (RERANK)" value="RERANK" />
            </el-select>
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="Model ID" required>
            <el-input v-model="form.modelName" placeholder="如 gpt-4o / qwen2.5:7b" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="显示名称">
            <el-input v-model="form.displayName" placeholder="前端展示名称" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="上下文窗口">
            <el-input-number v-model="form.contextWindow" :min="1024" :max="2000000" :step="4096" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="计费币种">
            <el-select v-model="form.currency" style="width: 100%">
              <el-option label="人民币 (CNY)" value="CNY" />
              <el-option label="美元 (USD)" value="USD" />
            </el-select>
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="8">
          <el-form-item label="输入单价/1K">
            <el-input-number v-model="form.inputPricePer1k" :min="0" :precision="6" :step="0.001" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item label="输出单价/1K">
            <el-input-number v-model="form.outputPricePer1k" :min="0" :precision="6" :step="0.001" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item label="缓存单价/1K">
            <el-input-number v-model="form.cachedPricePer1k" :min="0" :precision="6" :step="0.001" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="RPM 限流">
            <el-input-number v-model="form.rateLimitRpm" :min="0" :step="10" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="TPM 限流">
            <el-input-number v-model="form.rateLimitTpm" :min="0" :step="1000" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item label="能力与默认">
        <el-checkbox v-model="form.supportsToolCalling">支持工具调用</el-checkbox>
        <el-checkbox v-model="form.supportsThinking">支持深度思考</el-checkbox>
        <el-checkbox v-model="form.isDefault">设为同用途默认模型</el-checkbox>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">确定</el-button>
    </template>
  </CudxDialog>
</template>

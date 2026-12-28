<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { modelApi, type ModelDefinition, type ModelProvider } from '@/api/model'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

const props = defineProps<{
  providers: ModelProvider[]
}>()

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()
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
  maxOutputTokens: undefined as number | undefined,
  inputPricePer1k: 0,
  outputPricePer1k: 0,
  cachedPricePer1k: 0,
  currency: 'CNY',
  rateLimitRpm: 0,
  rateLimitTpm: 0,
  isDefault: false
})

// 编辑模型配置 / 添加模型配置
const dialogTitle = computed(() => (editingId.value ? t('agent.model.editModelTitle') : t('agent.model.createModelTitle')))

function openCreate() {
  editingId.value = null
  form.providerId = props.providers[0]?.id || ''
  form.modelName = ''
  form.displayName = ''
  form.modelType = 'CHAT'
  form.supportsToolCalling = true
  form.supportsThinking = false
  form.contextWindow = 32768
  form.maxOutputTokens = undefined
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
  form.maxOutputTokens = row.max_output_tokens && row.max_output_tokens > 0 ? row.max_output_tokens : undefined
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
    // 请选择供应商并填写 Model ID
    return ElMessage.warning(t('agent.model.providerAndModelRequired'))
  }
  submitting.value = true
  try {
    const payload = {
      ...form,
      maxOutputTokens: form.maxOutputTokens && form.maxOutputTokens > 0 ? form.maxOutputTokens : null
    }
    if (editingId.value) {
      await modelApi.updateModel(editingId.value, payload)
      // 模型配置已更新
      ElMessage.success(t('agent.model.modelUpdated'))
    } else {
      await modelApi.createModel(payload)
      // 模型配置已添加
      ElMessage.success(t('agent.model.modelCreated'))
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    // 更新模型失败 / 添加模型失败
    showApiError(err, editingId.value ? t('agent.model.updateModelFailed') : t('agent.model.createModelFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="660px">
    <el-form :model="form" label-width="116px">
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- 供应商 -->
          <el-form-item :label="t('agent.model.colProvider')" required>
            <el-select v-model="form.providerId" style="width: 100%">
              <el-option v-for="p in props.providers" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 用途类型 -->
          <el-form-item :label="t('agent.model.purposeType')" required>
            <BizDictSelect v-model="form.modelType" code="ai_model_type" :clearable="false" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="Model ID" required>
            <!-- 如 gpt-4o / qwen2.5:7b -->
            <el-input v-model="form.modelName" :placeholder="t('agent.model.modelIdPlaceholder')" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 显示名称 -->
          <el-form-item :label="t('agent.model.colDisplayName')">
            <!-- 前端展示名称 -->
            <el-input v-model="form.displayName" :placeholder="t('agent.model.displayNamePlaceholder')" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- 上下文窗口 -->
          <el-form-item :label="t('agent.model.contextWindow')">
            <el-input-number
              v-model="form.contextWindow"
              :min="1024"
              :max="2000000"
              :step="4096"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 最大输出 Token / 留空跟随默认（如 16384） -->
          <el-form-item :label="t('agent.model.maxOutputTokens')">
            <el-input-number
              v-model="form.maxOutputTokens"
              :min="256"
              :max="500000"
              :step="1024"
              :value-on-clear="null"
              :placeholder="t('agent.model.maxOutputTokensPlaceholder')"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- 计费币种 -->
          <el-form-item :label="t('agent.model.currency')">
            <BizDictSelect v-model="form.currency" code="ai_currency" :clearable="false" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 输入单价/1K -->
          <el-form-item :label="t('agent.model.inputPricePer1k')">
            <el-input-number
              v-model="form.inputPricePer1k"
              :min="0"
              :precision="6"
              :step="0.001"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- RPM 限流 -->
          <el-form-item :label="t('agent.model.rpmLimit')">
            <el-input-number
                v-model="form.rateLimitRpm"
                :min="0"
                :step="10"
                controls-position="right"
                style="width: 100%"
            />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 输出单价/1K -->
          <el-form-item :label="t('agent.model.outputPricePer1k')">
            <el-input-number
                v-model="form.outputPricePer1k"
                :min="0"
                :precision="6"
                :step="0.001"
                controls-position="right"
                style="width: 100%"
            />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- TPM 限流 -->
          <el-form-item :label="t('agent.model.tpmLimit')">
            <el-input-number
              v-model="form.rateLimitTpm"
              :min="0"
              :step="1000"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 缓存单价/1K -->
          <el-form-item :label="t('agent.model.cachedPricePer1k')">
            <el-input-number
                v-model="form.cachedPricePer1k"
                :min="0"
                :precision="6"
                :step="0.001"
                controls-position="right"
                style="width: 100%"
            />
          </el-form-item>
        </el-col>
      </el-row>
      <!-- 能力与默认 -->
      <el-form-item :label="t('agent.model.capabilitiesAndDefault')">
        <!-- 支持工具调用 -->
        <el-checkbox v-model="form.supportsToolCalling">{{ t('agent.model.supportsToolCalling') }}</el-checkbox>
        <!-- 支持深度思考 -->
        <el-checkbox v-model="form.supportsThinking">{{ t('agent.model.supportsThinking') }}</el-checkbox>
        <!-- 设为同用途默认模型 -->
        <el-checkbox v-model="form.isDefault">{{ t('agent.model.setAsDefaultForType') }}</el-checkbox>
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 确认 -->
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.confirm') }}</el-button>
    </template>
  </CudxDialog>
</template>

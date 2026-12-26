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
  inputPricePer1k: 0,
  outputPricePer1k: 0,
  cachedPricePer1k: 0,
  currency: 'CNY',
  rateLimitRpm: 0,
  rateLimitTpm: 0,
  isDefault: false
})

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
    return ElMessage.warning(t('agent.model.providerAndModelRequired'))
  }
  submitting.value = true
  try {
    if (editingId.value) {
      await modelApi.updateModel(editingId.value, { ...form })
      ElMessage.success(t('agent.model.modelUpdated'))
    } else {
      await modelApi.createModel({ ...form })
      ElMessage.success(t('agent.model.modelCreated'))
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    showApiError(err, editingId.value ? t('agent.model.updateModelFailed') : t('agent.model.createModelFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="600px">
    <el-form :model="form" label-width="120px">
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item :label="t('agent.model.colProvider')" required>
            <el-select v-model="form.providerId" style="width: 100%">
              <el-option v-for="p in props.providers" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="t('agent.model.purposeType')" required>
            <BizDictSelect v-model="form.modelType" code="ai_model_type" :clearable="false" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="Model ID" required>
            <el-input v-model="form.modelName" :placeholder="t('agent.model.modelIdPlaceholder')" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="t('agent.model.colDisplayName')">
            <el-input v-model="form.displayName" :placeholder="t('agent.model.displayNamePlaceholder')" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item :label="t('agent.model.contextWindow')">
            <el-input-number v-model="form.contextWindow" :min="1024" :max="2000000" :step="4096" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="t('agent.model.currency')">
            <BizDictSelect v-model="form.currency" code="ai_currency" :clearable="false" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="8">
          <el-form-item :label="t('agent.model.inputPricePer1k')">
            <el-input-number v-model="form.inputPricePer1k" :min="0" :precision="6" :step="0.001" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item :label="t('agent.model.outputPricePer1k')">
            <el-input-number v-model="form.outputPricePer1k" :min="0" :precision="6" :step="0.001" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item :label="t('agent.model.cachedPricePer1k')">
            <el-input-number v-model="form.cachedPricePer1k" :min="0" :precision="6" :step="0.001" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item :label="t('agent.model.rpmLimit')">
            <el-input-number v-model="form.rateLimitRpm" :min="0" :step="10" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="t('agent.model.tpmLimit')">
            <el-input-number v-model="form.rateLimitTpm" :min="0" :step="1000" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item :label="t('agent.model.capabilitiesAndDefault')">
        <el-checkbox v-model="form.supportsToolCalling">{{ t('agent.model.supportsToolCalling') }}</el-checkbox>
        <el-checkbox v-model="form.supportsThinking">{{ t('agent.model.supportsThinking') }}</el-checkbox>
        <el-checkbox v-model="form.isDefault">{{ t('agent.model.setAsDefaultForType') }}</el-checkbox>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.confirm') }}</el-button>
    </template>
  </CudxDialog>
</template>

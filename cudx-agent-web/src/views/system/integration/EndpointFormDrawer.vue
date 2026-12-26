<script setup lang="ts">
import { computed, reactive, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import {
  integrationApi,
  type IntegrationEndpoint,
  type IntegrationProtocol,
  type IntegrationSystem
} from '@/api/integration'
import { showApiError } from '@/utils/http'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

defineProps<{
  systems: IntegrationSystem[]
}>()

const emit = defineEmits<{
  saved: []
}>()

const { t } = useI18n()
const visible = shallowRef(false)
const submitting = shallowRef(false)
const editingId = shallowRef<string | null>(null)

const form = reactive({
  systemId: '',
  endpointCode: '',
  endpointName: '',
  protocol: 'REST' as IntegrationProtocol,
  httpMethod: 'POST',
  path: '',
  soapAction: '',
  contentType: '',
  headersTemplate: '{}',
  queryTemplate: '{}',
  bodyTemplate: '',
  successRule: '{}',
  extractRules: '{}',
  timeoutMs: 0,
  description: '',
  status: 'ENABLED' as 'ENABLED' | 'DISABLED'
})

const isSoapProtocol = computed(
  () => form.protocol === 'SOAP_1_1' || form.protocol === 'SOAP_1_2'
)

function buildDefaultSoapEnvelope(protocol: IntegrationProtocol): string {
  const ns =
    protocol === 'SOAP_1_2'
      ? 'http://www.w3.org/2003/05/soap-envelope'
      : 'http://schemas.xmlsoap.org/soap/envelope/'
  return `<soapenv:Envelope xmlns:soapenv="${ns}" xmlns:biz="http://example.com/service">
  <soapenv:Header/>
  <soapenv:Body>
    <biz:syncOrderStatus>
      <biz:bizKey>{{bizKey}}</biz:bizKey>
    </biz:syncOrderStatus>
  </soapenv:Body>
</soapenv:Envelope>`
}

function fillSoapTemplate() {
  form.bodyTemplate = buildDefaultSoapEnvelope(form.protocol)
}

function openCreate(defaultSystem: IntegrationSystem) {
  editingId.value = null
  Object.assign(form, {
    systemId: defaultSystem.id,
    endpointCode: '',
    endpointName: '',
    protocol: defaultSystem.defaultProtocol || 'REST',
    httpMethod: 'POST',
    path: '',
    soapAction: '',
    contentType: '',
    headersTemplate: '{}',
    queryTemplate: '{}',
    bodyTemplate:
      defaultSystem.defaultProtocol === 'REST'
        ? '{\n  "bizKey": "{{bizKey}}"\n}'
        : buildDefaultSoapEnvelope(defaultSystem.defaultProtocol || 'SOAP_1_1'),
    successRule: '{}',
    extractRules: '{}',
    timeoutMs: 0,
    description: '',
    status: 'ENABLED'
  })
  visible.value = true
}

function openEdit(ep: IntegrationEndpoint) {
  editingId.value = ep.id
  Object.assign(form, {
    systemId: ep.systemId,
    endpointCode: ep.endpointCode,
    endpointName: ep.endpointName,
    protocol: ep.protocol || 'REST',
    httpMethod: ep.httpMethod || 'POST',
    path: ep.path || '',
    soapAction: ep.soapAction || '',
    contentType: ep.contentType || '',
    headersTemplate: ep.headersTemplate || '{}',
    queryTemplate: ep.queryTemplate || '{}',
    bodyTemplate: ep.bodyTemplate || '',
    successRule: ep.successRule || '{}',
    extractRules: ep.extractRules || '{}',
    timeoutMs: ep.timeoutMs || 0,
    description: ep.description || '',
    status: ep.status || 'ENABLED'
  })
  visible.value = true
}

async function submit() {
  if (!form.systemId || !form.endpointCode.trim() || !form.endpointName.trim()) {
    ElMessage.warning(t('system.integration.endpointRequiredWarning'))
    return
  }
  submitting.value = true
  try {
    const payload = { ...form }
    if (editingId.value) {
      await integrationApi.updateEndpoint(editingId.value, payload)
      ElMessage.success(t('system.integration.endpointUpdated'))
    } else {
      await integrationApi.createEndpoint(payload)
      ElMessage.success(t('system.integration.endpointCreated'))
    }
    visible.value = false
    emit('saved')
  } catch (err: unknown) {
    showApiError(err, t('system.integration.saveEndpointFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="editingId ? t('system.integration.editEndpointTitle') : t('system.integration.createEndpointTitle')"
    size="820px"
  >
    <el-form label-width="150px">
      <el-form-item :label="t('system.integration.belongExternalSystem')" required>
        <el-select v-model="form.systemId" style="width: 100%" :placeholder="t('system.integration.selectSystemPlaceholder')">
          <el-option
            v-for="sys in systems"
            :key="sys.id"
            :label="`${sys.systemName} (${sys.systemCode})`"
            :value="sys.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('system.integration.endpointCode')" required>
        <el-input v-model="form.endpointCode" :placeholder="t('system.integration.endpointCodePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('system.integration.endpointName')" required>
        <el-input v-model="form.endpointName" :placeholder="t('system.integration.endpointNamePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('system.integration.protocol')" required>
        <BizDictSelect v-model="form.protocol" code="integration_protocol" :clearable="false" />
      </el-form-item>

      <el-form-item v-if="!isSoapProtocol" :label="t('system.integration.httpMethod')">
        <BizDictSelect
          v-model="form.httpMethod"
          code="integration_http_method"
          :clearable="false"
        />
      </el-form-item>

      <el-form-item :label="t('system.integration.relativePath')">
        <el-input
          v-model="form.path"
          :placeholder="
            isSoapProtocol
              ? t('system.integration.pathPlaceholderSoap', { variable: '{{var}}' })
              : t('system.integration.pathPlaceholderRest', { example: '/api/orders/{{bizKey}}/approve' })
          "
        />
      </el-form-item>

      <el-form-item v-if="isSoapProtocol" label="SOAPAction">
        <el-input v-model="form.soapAction" :placeholder="t('system.integration.soapActionPlaceholder')" />
      </el-form-item>

      <el-form-item label="Content-Type">
        <el-input
          v-model="form.contentType"
          :placeholder="
            isSoapProtocol
              ? t('system.integration.contentTypePlaceholderSoap')
              : t('system.integration.contentTypePlaceholderRest')
          "
        />
      </el-form-item>

      <el-form-item :label="t('system.integration.headersTemplate')">
        <el-input v-model="form.headersTemplate" type="textarea" :rows="2" placeholder='{"X-Source": "cudx"}' />
      </el-form-item>

      <el-form-item v-if="!isSoapProtocol" :label="t('system.integration.queryTemplate')">
        <el-input v-model="form.queryTemplate" type="textarea" :rows="2" placeholder='{"bizKey": "{{bizKey}}"}' />
      </el-form-item>

      <el-form-item :label="isSoapProtocol ? t('system.integration.soapBodyTemplate') : t('system.integration.bodyTemplate')">
        <div class="template-field">
          <div v-if="isSoapProtocol" class="template-field__toolbar">
            <el-button plain @click="fillSoapTemplate">{{ t('system.integration.generateSoapTemplate') }}</el-button>
          </div>
          <el-input
            v-model="form.bodyTemplate"
            type="textarea"
            :rows="7"
            :placeholder="
              isSoapProtocol
                ? t('system.integration.bodyPlaceholderSoap', { variable: '{{param}}' })
                : t('system.integration.bodyPlaceholderRest', { variable: '{{param}}' })
            "
          />
        </div>
      </el-form-item>

      <el-form-item v-if="!isSoapProtocol" :label="t('system.integration.successRule')">
        <el-input
          v-model="form.successRule"
          :placeholder="t('system.integration.successRulePlaceholder', { example: '{&quot;path&quot;:&quot;code&quot;,&quot;equals&quot;:&quot;0&quot;}' })"
        />
      </el-form-item>

      <el-form-item :label="isSoapProtocol ? t('system.integration.extractRulesSoap') : t('system.integration.extractRulesRest')">
        <el-input
          v-model="form.extractRules"
          type="textarea"
          :rows="2"
          :placeholder="
            isSoapProtocol
              ? t('system.integration.extractPlaceholderSoap', { example: '{&quot;orderNo&quot;:&quot;//return/orderNo&quot;}' })
              : t('system.integration.extractPlaceholderRest', { example: '{&quot;orderNo&quot;:&quot;data.orderNo&quot;}' })
          "
        />
      </el-form-item>

      <el-form-item :label="t('system.integration.timeoutMs')">
        <el-input-number v-model="form.timeoutMs" :min="0" :max="120000" :step="1000" style="width: 200px" />
        <span class="field-hint">{{ t('system.integration.timeoutHint') }}</span>
      </el-form-item>

      <el-form-item :label="t('common.status')">
        <BizDictRadio v-model="form.status" code="integration_status" />
      </el-form-item>
      <el-form-item :label="t('system.integration.description')">
        <el-input v-model="form.description" type="textarea" :rows="2" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">{{ t('system.integration.saveEndpoint') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.template-field {
  width: 100%;
}

.template-field__toolbar {
  margin-bottom: 6px;
}

.field-hint {
  margin-left: 10px;
  font-size: 12px;
  color: var(--cudx-text-muted);
}
</style>

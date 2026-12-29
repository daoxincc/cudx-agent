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
  status: 'ENABLED' as 'ENABLED' | 'DISABLED',
  controlledWriteAction: false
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
    status: 'ENABLED',
    controlledWriteAction: false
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
    status: ep.status || 'ENABLED',
    controlledWriteAction: Boolean(ep.controlledWriteAction)
  })
  visible.value = true
}

async function submit() {
  if (!form.systemId || !form.endpointCode.trim() || !form.endpointName.trim()) {
    // 请填写所属系统、接口编码和接口名称
    ElMessage.warning(t('system.integration.endpointRequiredWarning'))
    return
  }
  submitting.value = true
  try {
    const payload = { ...form }
    if (editingId.value) {
      await integrationApi.updateEndpoint(editingId.value, payload)
      // 外部接口已更新
      ElMessage.success(t('system.integration.endpointUpdated'))
    } else {
      await integrationApi.createEndpoint(payload)
      // 外部接口已创建
      ElMessage.success(t('system.integration.endpointCreated'))
    }
    visible.value = false
    emit('saved')
  } catch (err: unknown) {
    // 保存外部接口失败
    showApiError(err, t('system.integration.saveEndpointFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 编辑外部接口定义 / 新建外部接口定义 -->
  <CudxDrawer
    v-model="visible"
    :title="editingId ? t('system.integration.editEndpointTitle') : t('system.integration.createEndpointTitle')"
    size="820px"
  >
    <el-form label-width="150px">
      <!-- 所属外部系统 -->
      <el-form-item :label="t('system.integration.belongExternalSystem')" required>
        <!-- 请选择外部系统 -->
        <el-select v-model="form.systemId" style="width: 100%" :placeholder="t('system.integration.selectSystemPlaceholder')">
          <el-option
            v-for="sys in systems"
            :key="sys.id"
            :label="`${sys.systemName} (${sys.systemCode})`"
            :value="sys.id"
          />
        </el-select>
      </el-form-item>
      <!-- 接口编码 -->
      <el-form-item :label="t('system.integration.endpointCode')" required>
        <!-- 全局唯一编码，如 erp.order.approve -->
        <el-input v-model="form.endpointCode" :placeholder="t('system.integration.endpointCodePlaceholder')" />
      </el-form-item>
      <!-- 接口名称 -->
      <el-form-item :label="t('system.integration.endpointName')" required>
        <!-- 如 同步订单审批结果 -->
        <el-input v-model="form.endpointName" :placeholder="t('system.integration.endpointNamePlaceholder')" />
      </el-form-item>
      <!-- 通信协议 -->
      <el-form-item :label="t('system.integration.protocol')" required>
        <BizDictSelect v-model="form.protocol" code="integration_protocol" :clearable="false" />
      </el-form-item>

      <!-- HTTP 方法 -->
      <el-form-item v-if="!isSoapProtocol" :label="t('system.integration.httpMethod')">
        <BizDictSelect
          v-model="form.httpMethod"
          code="integration_http_method"
          :clearable="false"
        />
      </el-form-item>

      <!-- 相对路径 -->
      <el-form-item :label="t('system.integration.relativePath')">
        <!-- 如 /services/OrderService（支持 {variable}） / 如 {example} -->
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
        <!-- 如 http://example.com/service/syncOrderStatus（可留空） -->
        <el-input v-model="form.soapAction" :placeholder="t('system.integration.soapActionPlaceholder')" />
      </el-form-item>

      <el-form-item label="Content-Type">
        <!-- 留空按 SOAP 1.1/1.2 自动设置 / 留空默认 application/json -->
        <el-input
          v-model="form.contentType"
          :placeholder="
            isSoapProtocol
              ? t('system.integration.contentTypePlaceholderSoap')
              : t('system.integration.contentTypePlaceholderRest')
          "
        />
      </el-form-item>

      <!-- 请求头模板 JSON -->
      <el-form-item :label="t('system.integration.headersTemplate')">
        <el-input v-model="form.headersTemplate" type="textarea" :rows="2" placeholder='{"X-Source": "cudx"}' />
      </el-form-item>

      <!-- Query 模板 JSON -->
      <el-form-item v-if="!isSoapProtocol" :label="t('system.integration.queryTemplate')">
        <el-input v-model="form.queryTemplate" type="textarea" :rows="2" placeholder='{"bizKey": "{{bizKey}}"}' />
      </el-form-item>

      <!-- SOAP XML 模板 / 请求体模板 -->
      <el-form-item :label="isSoapProtocol ? t('system.integration.soapBodyTemplate') : t('system.integration.bodyTemplate')">
        <div class="template-field">
          <div v-if="isSoapProtocol" class="template-field__toolbar">
            <!-- 生成标准 SOAP 信封模板 -->
            <el-button plain @click="fillSoapTemplate">{{ t('system.integration.generateSoapTemplate') }}</el-button>
          </div>
          <!-- 填写 SOAP XML 信封，支持 {variable} 自动 XML 转义插值 / 填写 JSON 请求体模板，支持 {variable} 插值 -->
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

      <!-- 成功判定规则 -->
      <el-form-item v-if="!isSoapProtocol" :label="t('system.integration.successRule')">
        <!-- 选填，如 {example}，留空按 HTTP 2xx 判定 -->
        <el-input
          v-model="form.successRule"
          :placeholder="t('system.integration.successRulePlaceholder', { example: '{&quot;path&quot;:&quot;code&quot;,&quot;equals&quot;:&quot;0&quot;}' })"
        />
      </el-form-item>

      <!-- XPath 提取规则 / 字段提取规则 -->
      <el-form-item :label="isSoapProtocol ? t('system.integration.extractRulesSoap') : t('system.integration.extractRulesRest')">
        <!-- 选填 JSON，如 {example}，留空自动转 Map / 选填 JSON，如 {example}，留空返回整个 JSON 对象 -->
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

      <!-- 接口超时(ms) -->
      <el-form-item :label="t('system.integration.timeoutMs')">
        <el-input-number v-model="form.timeoutMs" :min="0" :max="120000" :step="1000" style="width: 200px" />
        <!-- 0 表示继承所属系统超时 -->
        <span class="field-hint">{{ t('system.integration.timeoutHint') }}</span>
      </el-form-item>

      <!-- 状态 -->
      <el-form-item :label="t('common.status')">
        <BizDictRadio v-model="form.status" code="integration_status" />
      </el-form-item>
      <!-- 受控写动作保护 -->
      <el-form-item :label="t('system.integration.controlledWriteAction')">
        <el-switch v-model="form.controlledWriteAction" />
        <!-- 开启后禁止调试、重放与普通内部调用直连，仅允许经受控审批动作凭据执行 -->
        <span class="field-hint">{{ t('system.integration.controlledWriteActionHint') }}</span>
      </el-form-item>
      <!-- 说明描述 -->
      <el-form-item :label="t('system.integration.description')">
        <el-input v-model="form.description" type="textarea" :rows="2" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 保存接口 -->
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

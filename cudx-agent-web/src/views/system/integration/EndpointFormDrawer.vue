<script setup lang="ts">
import { computed, reactive, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import {
  integrationApi,
  type IntegrationEndpoint,
  type IntegrationProtocol,
  type IntegrationSystem
} from '../../../api/integration'
import { showApiError } from '../../../utils/http'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'

defineProps<{
  systems: IntegrationSystem[]
}>()

const emit = defineEmits<{
  saved: []
}>()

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
    ElMessage.warning('请填写所属系统、接口编码和接口名称')
    return
  }
  submitting.value = true
  try {
    const payload = { ...form }
    if (editingId.value) {
      await integrationApi.updateEndpoint(editingId.value, payload)
      ElMessage.success('外部接口已更新')
    } else {
      await integrationApi.createEndpoint(payload)
      ElMessage.success('外部接口已创建')
    }
    visible.value = false
    emit('saved')
  } catch (err: unknown) {
    showApiError(err, '保存外部接口失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="editingId ? '编辑外部接口定义' : '新建外部接口定义'"
    size="720px"
  >
    <el-form label-width="116px" size="small">
      <el-form-item label="所属外部系统" required>
        <el-select v-model="form.systemId" style="width: 100%" placeholder="请选择外部系统">
          <el-option
            v-for="sys in systems"
            :key="sys.id"
            :label="`${sys.systemName}（${sys.systemCode}）`"
            :value="sys.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="接口编码" required>
        <el-input v-model="form.endpointCode" placeholder="全局唯一编码，如 erp.order.approve" />
      </el-form-item>
      <el-form-item label="接口名称" required>
        <el-input v-model="form.endpointName" placeholder="如 同步订单审批结果" />
      </el-form-item>
      <el-form-item label="通信协议" required>
        <BizDictSelect v-model="form.protocol" code="integration_protocol" :clearable="false" />
      </el-form-item>

      <el-form-item v-if="!isSoapProtocol" label="HTTP 方法">
        <BizDictSelect
          v-model="form.httpMethod"
          code="integration_http_method"
          :clearable="false"
          style="width: 160px"
        />
      </el-form-item>

      <el-form-item label="相对路径">
        <el-input
          v-model="form.path"
          :placeholder="isSoapProtocol ? '如 /services/OrderService（支持 {{变量}}）' : '如 /api/orders/{{bizKey}}/approve'"
        />
      </el-form-item>

      <el-form-item v-if="isSoapProtocol" label="SOAPAction">
        <el-input v-model="form.soapAction" placeholder="如 http://example.com/service/syncOrderStatus（可留空）" />
      </el-form-item>

      <el-form-item label="Content-Type">
        <el-input
          v-model="form.contentType"
          :placeholder="isSoapProtocol ? '留空按 SOAP 1.1/1.2 自动设置' : '留空默认 application/json'"
        />
      </el-form-item>

      <el-form-item label="请求头模板 JSON">
        <el-input v-model="form.headersTemplate" type="textarea" :rows="2" placeholder='{"X-Source": "cudx"}' />
      </el-form-item>

      <el-form-item v-if="!isSoapProtocol" label="Query 模板 JSON">
        <el-input v-model="form.queryTemplate" type="textarea" :rows="2" placeholder='{"bizKey": "{{bizKey}}"}' />
      </el-form-item>

      <el-form-item :label="isSoapProtocol ? 'SOAP XML 模板' : '请求体模板'">
        <div class="template-field">
          <div v-if="isSoapProtocol" class="template-field__toolbar">
            <el-button size="small" plain @click="fillSoapTemplate">生成标准 SOAP 信封模板</el-button>
          </div>
          <el-input
            v-model="form.bodyTemplate"
            type="textarea"
            :rows="7"
            :placeholder="isSoapProtocol ? '填写 SOAP XML 信封，支持 {{参数名}} 自动 XML 转义插值' : '填写 JSON 请求体模板，支持 {{参数名}} 插值'"
          />
        </div>
      </el-form-item>

      <el-form-item v-if="!isSoapProtocol" label="成功判定规则">
        <el-input
          v-model="form.successRule"
          placeholder='选填，如 {"path":"code","equals":"0"}，留空按 HTTP 2xx 判定'
        />
      </el-form-item>

      <el-form-item :label="isSoapProtocol ? 'XPath 提取规则' : '字段提取规则'">
        <el-input
          v-model="form.extractRules"
          type="textarea"
          :rows="2"
          :placeholder="isSoapProtocol ? '选填 JSON，如 {&quot;orderNo&quot;:&quot;//return/orderNo&quot;}，留空自动转 Map' : '选填 JSON，如 {&quot;orderNo&quot;:&quot;data.orderNo&quot;}，留空返回整个 JSON 对象'"
        />
      </el-form-item>

      <el-form-item label="接口超时(ms)">
        <el-input-number v-model="form.timeoutMs" :min="0" :max="120000" :step="1000" />
        <span class="field-hint">0 表示继承所属系统超时</span>
      </el-form-item>

      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio value="ENABLED">启用</el-radio>
          <el-radio value="DISABLED">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="说明描述">
        <el-input v-model="form.description" type="textarea" :rows="2" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">保存接口</el-button>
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
  color: #64748b;
}
</style>

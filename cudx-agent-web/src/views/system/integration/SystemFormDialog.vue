<script setup lang="ts">
import { reactive, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import {
  integrationApi,
  type IntegrationAuthType,
  type IntegrationProtocol,
  type IntegrationSystem
} from '../../../api/integration'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'

const emit = defineEmits<{
  saved: [createdSystemId?: string]
}>()

const visible = shallowRef(false)
const submitting = shallowRef(false)
const editingId = shallowRef<string | null>(null)

const form = reactive({
  systemCode: '',
  systemName: '',
  baseUrl: '',
  defaultProtocol: 'REST' as IntegrationProtocol,
  authType: 'NONE' as IntegrationAuthType,
  timeoutMs: 15000,
  description: '',
  status: 'ENABLED' as 'ENABLED' | 'DISABLED',
  keyName: 'X-API-Key',
  apiKey: '',
  location: 'HEADER' as 'HEADER' | 'QUERY',
  token: '',
  prefix: 'Bearer',
  username: '',
  password: '',
  tokenUrl: '',
  clientId: '',
  clientSecret: '',
  scope: ''
})

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    systemCode: '',
    systemName: '',
    baseUrl: '',
    defaultProtocol: 'REST',
    authType: 'NONE',
    timeoutMs: 15000,
    description: '',
    status: 'ENABLED',
    keyName: 'X-API-Key',
    apiKey: '',
    location: 'HEADER',
    token: '',
    prefix: 'Bearer',
    username: '',
    password: '',
    tokenUrl: '',
    clientId: '',
    clientSecret: '',
    scope: ''
  })
  visible.value = true
}

function openEdit(sys: IntegrationSystem) {
  editingId.value = sys.id
  const cfg = sys.authConfig || {}
  Object.assign(form, {
    systemCode: sys.systemCode,
    systemName: sys.systemName,
    baseUrl: sys.baseUrl,
    defaultProtocol: sys.defaultProtocol || 'REST',
    authType: sys.authType || 'NONE',
    timeoutMs: sys.timeoutMs || 15000,
    description: sys.description || '',
    status: sys.status || 'ENABLED',
    keyName: cfg.keyName || 'X-API-Key',
    apiKey: cfg.apiKey || '',
    location: cfg.location || 'HEADER',
    token: cfg.token || '',
    prefix: cfg.prefix ?? 'Bearer',
    username: cfg.username || '',
    password: cfg.password || '',
    tokenUrl: cfg.tokenUrl || '',
    clientId: cfg.clientId || '',
    clientSecret: cfg.clientSecret || '',
    scope: cfg.scope || ''
  })
  visible.value = true
}

function buildAuthConfigPayload(): Record<string, unknown> {
  if (form.authType === 'API_KEY') {
    return {
      keyName: form.keyName.trim() || 'X-API-Key',
      apiKey: form.apiKey,
      location: form.location
    }
  }
  if (form.authType === 'BEARER') {
    return { token: form.token, prefix: form.prefix }
  }
  if (form.authType === 'BASIC') {
    return { username: form.username.trim(), password: form.password }
  }
  if (form.authType === 'OAUTH2_CLIENT') {
    return {
      tokenUrl: form.tokenUrl.trim(),
      clientId: form.clientId.trim(),
      clientSecret: form.clientSecret,
      scope: form.scope.trim()
    }
  }
  return {}
}

async function submit() {
  if (!form.systemCode.trim() || !form.systemName.trim() || !form.baseUrl.trim()) {
    ElMessage.warning('请填写系统编码、名称和基础地址')
    return
  }
  submitting.value = true
  try {
    const payload = {
      systemCode: form.systemCode.trim(),
      systemName: form.systemName.trim(),
      baseUrl: form.baseUrl.trim(),
      defaultProtocol: form.defaultProtocol,
      authType: form.authType,
      authConfig: buildAuthConfigPayload(),
      timeoutMs: form.timeoutMs,
      description: form.description.trim(),
      status: form.status
    }
    let createdId: string | undefined
    if (editingId.value) {
      await integrationApi.updateSystem(editingId.value, payload)
      ElMessage.success('外部系统已更新')
    } else {
      const created = await integrationApi.createSystem(payload)
      createdId = created.id
      ElMessage.success('外部系统已创建')
    }
    visible.value = false
    emit('saved', createdId)
  } catch (err: unknown) {
    showApiError(err, '保存外部系统失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="editingId ? '编辑外部系统连接器' : '新建外部系统连接器'"
    width="600px"
  >
    <el-form label-width="108px" size="small">
      <el-form-item label="系统编码" required>
        <el-input v-model="form.systemCode" placeholder="如 erp-sap、oa-weaver" />
      </el-form-item>
      <el-form-item label="系统名称" required>
        <el-input v-model="form.systemName" placeholder="如 企业 ERP 系统" />
      </el-form-item>
      <el-form-item label="基础地址" required>
        <el-input v-model="form.baseUrl" placeholder="https://api.example.com" />
      </el-form-item>
      <el-form-item label="默认协议">
        <BizDictSelect v-model="form.defaultProtocol" code="integration_protocol" :clearable="false" />
      </el-form-item>
      <el-form-item label="鉴权方式">
        <BizDictSelect v-model="form.authType" code="integration_auth_type" :clearable="false" />
      </el-form-item>

      <template v-if="form.authType === 'API_KEY'">
        <el-form-item label="传递位置">
          <el-radio-group v-model="form.location">
            <el-radio value="HEADER">请求头（Header）</el-radio>
            <el-radio value="QUERY">查询参数（Query）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="参数名称">
          <el-input v-model="form.keyName" placeholder="如 X-API-Key" />
        </el-form-item>
        <el-form-item label="密钥值">
          <el-input
            v-model="form.apiKey"
            type="password"
            show-password
            placeholder="编辑时保持 ****** 则不修改原密钥"
          />
        </el-form-item>
      </template>

      <template v-else-if="form.authType === 'BEARER'">
        <el-form-item label="令牌前缀">
          <el-input v-model="form.prefix" placeholder="默认 Bearer" />
        </el-form-item>
        <el-form-item label="Token 值">
          <el-input
            v-model="form.token"
            type="password"
            show-password
            placeholder="编辑时保持 ****** 则不修改原令牌"
          />
        </el-form-item>
      </template>

      <template v-else-if="form.authType === 'BASIC'">
        <el-form-item label="用户名">
          <el-input v-model="form.username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="编辑时保持 ****** 则不修改原密码"
          />
        </el-form-item>
      </template>

      <template v-else-if="form.authType === 'OAUTH2_CLIENT'">
        <el-form-item label="Token 地址" required>
          <el-input v-model="form.tokenUrl" placeholder="https://auth.example.com/oauth2/token" />
        </el-form-item>
        <el-form-item label="Client ID" required>
          <el-input v-model="form.clientId" />
        </el-form-item>
        <el-form-item label="Client Secret" required>
          <el-input
            v-model="form.clientSecret"
            type="password"
            show-password
            placeholder="编辑时保持 ****** 则不修改原密钥"
          />
        </el-form-item>
        <el-form-item label="Scope（选填）">
          <el-input v-model="form.scope" placeholder="如 read write" />
        </el-form-item>
      </template>

      <el-form-item label="默认超时(ms)">
        <el-input-number v-model="form.timeoutMs" :min="1000" :max="120000" :step="1000" />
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
      <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
    </template>
  </CudxDialog>
</template>

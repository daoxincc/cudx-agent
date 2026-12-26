<script setup lang="ts">
import { reactive, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import {
  integrationApi,
  type IntegrationAuthType,
  type IntegrationProtocol,
  type IntegrationSystem
} from '@/api/integration'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

const emit = defineEmits<{
  saved: [createdSystemId?: string]
}>()

const { t } = useI18n()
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
    // 请填写系统编码、名称和基础地址
    ElMessage.warning(t('system.integration.systemRequiredWarning'))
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
      // 外部系统已更新
      ElMessage.success(t('system.integration.systemUpdated'))
    } else {
      const created = await integrationApi.createSystem(payload)
      createdId = created.id
      // 外部系统已创建
      ElMessage.success(t('system.integration.systemCreated'))
    }
    visible.value = false
    emit('saved', createdId)
  } catch (err: unknown) {
    // 保存外部系统失败
    showApiError(err, t('system.integration.saveSystemFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 编辑外部系统连接器 / 新建外部系统连接器 -->
  <CudxDialog
    v-model="visible"
    :title="editingId ? t('system.integration.editSystemTitle') : t('system.integration.createSystemTitle')"
    width="600px"
  >
    <el-form label-width="150px">
      <!-- 系统编码 -->
      <el-form-item :label="t('system.integration.systemCode')" required>
        <!-- 如 erp-sap、oa-weaver -->
        <el-input v-model="form.systemCode" :placeholder="t('system.integration.systemCodePlaceholder')" />
      </el-form-item>
      <!-- 系统名称 -->
      <el-form-item :label="t('system.integration.systemName')" required>
        <!-- 如 企业 ERP 系统 -->
        <el-input v-model="form.systemName" :placeholder="t('system.integration.systemNamePlaceholder')" />
      </el-form-item>
      <!-- 基础地址 -->
      <el-form-item :label="t('system.integration.baseUrl')" required>
        <el-input v-model="form.baseUrl" placeholder="https://api.example.com" />
      </el-form-item>
      <!-- 默认协议 -->
      <el-form-item :label="t('system.integration.defaultProtocol')">
        <BizDictSelect v-model="form.defaultProtocol" code="integration_protocol" :clearable="false" />
      </el-form-item>
      <!-- 鉴权方式 -->
      <el-form-item :label="t('system.integration.authType')">
        <BizDictSelect v-model="form.authType" code="integration_auth_type" :clearable="false" />
      </el-form-item>

      <template v-if="form.authType === 'API_KEY'">
        <!-- 传递位置 -->
        <el-form-item :label="t('system.integration.apiKeyLocation')">
          <el-radio-group v-model="form.location">
            <!-- 请求头（Header） -->
            <el-radio value="HEADER">{{ t('system.integration.locationHeader') }}</el-radio>
            <!-- 查询参数（Query） -->
            <el-radio value="QUERY">{{ t('system.integration.locationQuery') }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <!-- 参数名称 -->
        <el-form-item :label="t('system.integration.paramName')">
          <!-- 如 X-API-Key -->
          <el-input v-model="form.keyName" :placeholder="t('system.integration.paramNamePlaceholder')" />
        </el-form-item>
        <!-- 密钥值 -->
        <el-form-item :label="t('system.integration.secretValue')">
          <!-- 编辑时保持 ****** 则不修改原密钥 -->
          <el-input
            v-model="form.apiKey"
            type="password"
            show-password
            :placeholder="t('system.integration.keepSecretPlaceholder')"
          />
        </el-form-item>
      </template>

      <template v-else-if="form.authType === 'BEARER'">
        <!-- 令牌前缀 -->
        <el-form-item :label="t('system.integration.tokenPrefix')">
          <!-- 默认 Bearer -->
          <el-input v-model="form.prefix" :placeholder="t('system.integration.tokenPrefixPlaceholder')" />
        </el-form-item>
        <!-- Token 值 -->
        <el-form-item :label="t('system.integration.tokenValue')">
          <!-- 编辑时保持 ****** 则不修改原令牌 -->
          <el-input
            v-model="form.token"
            type="password"
            show-password
            :placeholder="t('system.integration.keepTokenPlaceholder')"
          />
        </el-form-item>
      </template>

      <template v-else-if="form.authType === 'BASIC'">
        <!-- 用户名 -->
        <el-form-item :label="t('system.integration.basicUsername')">
          <el-input v-model="form.username" />
        </el-form-item>
        <!-- 密码 -->
        <el-form-item :label="t('system.integration.basicPassword')">
          <!-- 编辑时保持 ****** 则不修改原密码 -->
          <el-input
            v-model="form.password"
            type="password"
            show-password
            :placeholder="t('system.integration.keepPasswordPlaceholder')"
          />
        </el-form-item>
      </template>

      <template v-else-if="form.authType === 'OAUTH2_CLIENT'">
        <!-- Token 地址 -->
        <el-form-item :label="t('system.integration.tokenUrl')" required>
          <el-input v-model="form.tokenUrl" placeholder="https://auth.example.com/oauth2/token" />
        </el-form-item>
        <el-form-item label="Client ID" required>
          <el-input v-model="form.clientId" />
        </el-form-item>
        <el-form-item label="Client Secret" required>
          <!-- 编辑时保持 ****** 则不修改原密钥 -->
          <el-input
            v-model="form.clientSecret"
            type="password"
            show-password
            :placeholder="t('system.integration.keepSecretPlaceholder')"
          />
        </el-form-item>
        <!-- Scope（选填） -->
        <el-form-item :label="t('system.integration.scopeOptional')">
          <!-- 如 read write -->
          <el-input v-model="form.scope" :placeholder="t('system.integration.scopePlaceholder')" />
        </el-form-item>
      </template>

      <!-- 默认超时(ms) -->
      <el-form-item :label="t('system.integration.defaultTimeoutMs')">
        <el-input-number v-model="form.timeoutMs" :min="1000" :max="120000" :step="1000" style="width: 100%" />
      </el-form-item>
      <!-- 状态 -->
      <el-form-item :label="t('common.status')">
        <BizDictRadio v-model="form.status" code="integration_status" />
      </el-form-item>
      <!-- 说明描述 -->
      <el-form-item :label="t('system.integration.description')">
        <el-input v-model="form.description" type="textarea" :rows="2" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 保存 -->
      <el-button type="primary" :loading="submitting" @click="submit">{{ t('common.save') }}</el-button>
    </template>
  </CudxDialog>
</template>

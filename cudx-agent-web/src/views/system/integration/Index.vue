<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Connection,
  Delete,
  Edit,
  Plus,
  Refresh,
  Search,
  VideoPlay
} from '@element-plus/icons-vue'
import {
  integrationApi,
  type IntegrationAuthType,
  type IntegrationEndpoint,
  type IntegrationInvokeResponse,
  type IntegrationProtocol,
  type IntegrationSystem
} from '../../../api/integration'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import CudxDialog from '../../../components/CudxDialog.vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'

const systems = ref<IntegrationSystem[]>([])
const systemsLoading = ref(false)
const systemKeyword = ref('')
const selectedSystemId = ref<string>('')
const testingSystemId = ref<string | null>(null)

const endpointTableRef = ref<InstanceType<typeof CudxTable<IntegrationEndpoint>> | null>(null)
const endpointQuery = reactive({
  keyword: '',
  protocol: ''
})

// 外部系统弹窗状态
const systemDialogVisible = ref(false)
const systemSubmitting = ref(false)
const editingSystemId = ref<string | null>(null)
const systemForm = reactive({
  systemCode: '',
  systemName: '',
  baseUrl: '',
  defaultProtocol: 'REST' as IntegrationProtocol,
  authType: 'NONE' as IntegrationAuthType,
  timeoutMs: 15000,
  description: '',
  status: 'ENABLED' as 'ENABLED' | 'DISABLED',
  // 5 种鉴权配置字段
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

// 外部接口抽屉状态
const endpointDrawerVisible = ref(false)
const endpointSubmitting = ref(false)
const editingEndpointId = ref<string | null>(null)
const endpointForm = reactive({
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

// 在线调试抽屉状态
const debugDrawerVisible = ref(false)
const debugRunning = ref(false)
const debuggingEndpoint = ref<IntegrationEndpoint | null>(null)
const debugParamsJson = ref('{\n  "bizKey": "ORDER-20260001"\n}')
const debugHeadersJson = ref('{}')
const debugResult = ref<IntegrationInvokeResponse | null>(null)

const AUTH_LABEL: Record<IntegrationAuthType, string> = {
  NONE: '无鉴权',
  API_KEY: 'API Key',
  BEARER: 'Bearer',
  BASIC: 'Basic',
  OAUTH2_CLIENT: 'OAuth2'
}

const PROTOCOL_LABEL: Record<IntegrationProtocol, string> = {
  REST: 'REST',
  SOAP_1_1: 'SOAP 1.1 (Axis/CXF)',
  SOAP_1_2: 'SOAP 1.2 (CXF/.NET)'
}

const filteredSystems = computed(() => {
  const kw = systemKeyword.value.trim().toLowerCase()
  if (!kw) return systems.value
  return systems.value.filter(
    (s) =>
      s.systemName.toLowerCase().includes(kw) ||
      s.systemCode.toLowerCase().includes(kw) ||
      s.baseUrl.toLowerCase().includes(kw)
  )
})

const activeSystem = computed(
  () => systems.value.find((s) => s.id === selectedSystemId.value) || null
)

const isSoapProtocol = computed(
  () => endpointForm.protocol === 'SOAP_1_1' || endpointForm.protocol === 'SOAP_1_2'
)

async function loadSystems() {
  systemsLoading.value = true
  try {
    systems.value = await integrationApi.listSystems()
    if (selectedSystemId.value && !systems.value.some((s) => s.id === selectedSystemId.value)) {
      selectedSystemId.value = ''
    }
  } catch (err: any) {
    showApiError(err, '加载外部系统列表失败')
  } finally {
    systemsLoading.value = false
  }
}

async function fetchEndpoints(params: { pageNum: number; pageSize: number }) {
  return integrationApi.pageEndpoints({
    systemId: selectedSystemId.value || undefined,
    keyword: endpointQuery.keyword,
    protocol: endpointQuery.protocol,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

function selectSystem(systemId: string) {
  selectedSystemId.value = systemId
  endpointTableRef.value?.reload(true)
}

function openCreateSystem() {
  editingSystemId.value = null
  Object.assign(systemForm, {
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
  systemDialogVisible.value = true
}

function openEditSystem(sys: IntegrationSystem) {
  editingSystemId.value = sys.id
  const cfg = sys.authConfig || {}
  Object.assign(systemForm, {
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
  systemDialogVisible.value = true
}

function buildAuthConfigPayload(): Record<string, any> {
  if (systemForm.authType === 'API_KEY') {
    return {
      keyName: systemForm.keyName.trim() || 'X-API-Key',
      apiKey: systemForm.apiKey,
      location: systemForm.location
    }
  }
  if (systemForm.authType === 'BEARER') {
    return { token: systemForm.token, prefix: systemForm.prefix }
  }
  if (systemForm.authType === 'BASIC') {
    return { username: systemForm.username.trim(), password: systemForm.password }
  }
  if (systemForm.authType === 'OAUTH2_CLIENT') {
    return {
      tokenUrl: systemForm.tokenUrl.trim(),
      clientId: systemForm.clientId.trim(),
      clientSecret: systemForm.clientSecret,
      scope: systemForm.scope.trim()
    }
  }
  return {}
}

async function submitSystem() {
  if (!systemForm.systemCode.trim() || !systemForm.systemName.trim() || !systemForm.baseUrl.trim()) {
    return ElMessage.warning('请填写系统编码、名称和基础地址')
  }
  systemSubmitting.value = true
  try {
    const payload = {
      systemCode: systemForm.systemCode.trim(),
      systemName: systemForm.systemName.trim(),
      baseUrl: systemForm.baseUrl.trim(),
      defaultProtocol: systemForm.defaultProtocol,
      authType: systemForm.authType,
      authConfig: buildAuthConfigPayload(),
      timeoutMs: systemForm.timeoutMs,
      description: systemForm.description.trim(),
      status: systemForm.status
    }
    if (editingSystemId.value) {
      await integrationApi.updateSystem(editingSystemId.value, payload)
      ElMessage.success('外部系统已更新')
    } else {
      const created = await integrationApi.createSystem(payload)
      selectedSystemId.value = created.id
      ElMessage.success('外部系统已创建')
    }
    systemDialogVisible.value = false
    await loadSystems()
    await endpointTableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, '保存外部系统失败')
  } finally {
    systemSubmitting.value = false
  }
}

async function handleDeleteSystem(sys: IntegrationSystem) {
  try {
    await ElMessageBox.confirm(`确定删除外部系统「${sys.systemName}」吗？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确定删除',
      cancelButtonText: '取消'
    })
    await integrationApi.deleteSystem(sys.id)
    ElMessage.success('外部系统已删除')
    if (selectedSystemId.value === sys.id) {
      selectedSystemId.value = ''
    }
    await loadSystems()
    await endpointTableRef.value?.reload(true)
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除外部系统失败')
    }
  }
}

async function handleTestSystem(sys: IntegrationSystem) {
  testingSystemId.value = sys.id
  try {
    const res = await integrationApi.testSystem(sys.id)
    if (res.success) {
      ElMessage.success(`${res.message}（${res.durationMs}ms）`)
    } else {
      ElMessage.error(res.message)
    }
  } catch (err: any) {
    showApiError(err, '连接测试失败')
  } finally {
    testingSystemId.value = null
  }
}

function openCreateEndpoint() {
  if (systems.value.length === 0) {
    return ElMessage.warning('请先在左侧创建一个外部系统连接器')
  }
  editingEndpointId.value = null
  const targetSys = activeSystem.value || systems.value[0]
  Object.assign(endpointForm, {
    systemId: targetSys.id,
    endpointCode: '',
    endpointName: '',
    protocol: targetSys.defaultProtocol || 'REST',
    httpMethod: 'POST',
    path: '',
    soapAction: '',
    contentType: '',
    headersTemplate: '{}',
    queryTemplate: '{}',
    bodyTemplate:
      targetSys.defaultProtocol === 'REST'
        ? '{\n  "bizKey": "{{bizKey}}"\n}'
        : buildDefaultSoapEnvelope(targetSys.defaultProtocol || 'SOAP_1_1'),
    successRule: '{}',
    extractRules: '{}',
    timeoutMs: 0,
    description: '',
    status: 'ENABLED'
  })
  endpointDrawerVisible.value = true
}

function openEditEndpoint(ep: IntegrationEndpoint) {
  editingEndpointId.value = ep.id
  Object.assign(endpointForm, {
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
  endpointDrawerVisible.value = true
}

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
  endpointForm.bodyTemplate = buildDefaultSoapEnvelope(endpointForm.protocol)
}

async function submitEndpoint() {
  if (!endpointForm.systemId || !endpointForm.endpointCode.trim() || !endpointForm.endpointName.trim()) {
    return ElMessage.warning('请填写所属系统、接口编码和接口名称')
  }
  endpointSubmitting.value = true
  try {
    const payload = { ...endpointForm }
    if (editingEndpointId.value) {
      await integrationApi.updateEndpoint(editingEndpointId.value, payload)
      ElMessage.success('外部接口已更新')
    } else {
      await integrationApi.createEndpoint(payload)
      ElMessage.success('外部接口已创建')
    }
    endpointDrawerVisible.value = false
    await loadSystems()
    await endpointTableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, '保存外部接口失败')
  } finally {
    endpointSubmitting.value = false
  }
}

async function handleDeleteEndpoint(ep: IntegrationEndpoint) {
  try {
    await ElMessageBox.confirm(`确定删除外部接口「${ep.endpointName}」吗？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确定删除',
      cancelButtonText: '取消'
    })
    await integrationApi.deleteEndpoint(ep.id)
    ElMessage.success('外部接口已删除')
    await loadSystems()
    await endpointTableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除外部接口失败')
    }
  }
}

function openDebugDrawer(ep: IntegrationEndpoint) {
  debuggingEndpoint.value = ep
  debugResult.value = null
  debugDrawerVisible.value = true
}

async function runDebug() {
  if (!debuggingEndpoint.value) return
  let parsedParams: Record<string, any> = {}
  let parsedHeaders: Record<string, string> = {}
  try {
    parsedParams = debugParamsJson.value.trim() ? JSON.parse(debugParamsJson.value) : {}
  } catch {
    return ElMessage.warning('业务参数 JSON 格式不正确')
  }
  try {
    parsedHeaders = debugHeadersJson.value.trim() ? JSON.parse(debugHeadersJson.value) : {}
  } catch {
    return ElMessage.warning('附加请求头 JSON 格式不正确')
  }

  debugRunning.value = true
  try {
    debugResult.value = await integrationApi.debugEndpoint(debuggingEndpoint.value.id, {
      params: parsedParams,
      extraHeaders: parsedHeaders
    })
  } catch (err: any) {
    showApiError(err, '在线调试失败')
  } finally {
    debugRunning.value = false
  }
}

function formatJsonPreview(val: any): string {
  if (val === undefined || val === null) return '（空）'
  if (typeof val === 'string') {
    try {
      return JSON.stringify(JSON.parse(val), null, 2)
    } catch {
      return val
    }
  }
  return JSON.stringify(val, null, 2)
}

function getSystemName(systemId: string): string {
  return systems.value.find((s) => s.id === systemId)?.systemName || '-'
}

onMounted(() => {
  loadSystems()
})
</script>

<template>
  <CudxPage
    title="外部接口管理"
    subtitle="统一维护外部系统连接器（加密鉴权与令牌自动刷新）及多协议接口定义（REST / SOAP 1.1 / SOAP 1.2）"
  >
    <template #actions>
      <el-button :icon="Refresh" @click="loadSystems(); endpointTableRef?.reload()">刷新</el-button>
      <AuthPermission perm="integration:system:manage">
        <el-button :icon="Plus" @click="openCreateSystem">新建外部系统</el-button>
      </AuthPermission>
      <AuthPermission perm="integration:endpoint:manage">
        <el-button type="primary" :icon="Plus" @click="openCreateEndpoint">新建外部接口</el-button>
      </AuthPermission>
    </template>

    <div class="integration-split">
      <!-- 左侧：外部系统连接器 -->
      <aside class="system-panel">
        <div class="system-panel__header">
          <el-input
            v-model="systemKeyword"
            placeholder="搜索外部系统名称 / 编码"
            :prefix-icon="Search"
            clearable
            size="small"
          />
        </div>

        <div v-loading="systemsLoading" class="system-list">
          <div
            class="system-item"
            :class="{ 'is-active': selectedSystemId === '' }"
            @click="selectSystem('')"
          >
            <div class="system-item__top">
              <strong>全部外部系统</strong>
              <el-tag size="small" effect="plain" type="info">{{ systems.length }}</el-tag>
            </div>
            <div class="system-item__meta">查看所有已登记系统的外部接口</div>
          </div>

          <div
            v-for="sys in filteredSystems"
            :key="sys.id"
            class="system-item"
            :class="{ 'is-active': selectedSystemId === sys.id }"
            @click="selectSystem(sys.id)"
          >
            <div class="system-item__top">
              <strong class="system-item__name">{{ sys.systemName }}</strong>
              <el-tag
                size="small"
                :type="sys.status === 'ENABLED' ? 'success' : 'info'"
                effect="plain"
              >
                {{ sys.endpointCount }} 接口
              </el-tag>
            </div>
            <div class="system-item__code">{{ sys.systemCode }}</div>
            <div class="system-item__tags">
              <el-tag size="small" effect="plain">{{ AUTH_LABEL[sys.authType] || sys.authType }}</el-tag>
              <el-tag
                size="small"
                :type="sys.defaultProtocol === 'REST' ? 'primary' : 'warning'"
                effect="plain"
              >
                {{ sys.defaultProtocol }}
              </el-tag>
            </div>
            <div class="system-item__actions" @click.stop>
              <AuthPermission perm="integration:system:manage">
                <el-button
                  size="small"
                  type="primary"
                  link
                  :icon="Connection"
                  :loading="testingSystemId === sys.id"
                  @click="handleTestSystem(sys)"
                >
                  测试
                </el-button>
                <el-button size="small" type="primary" link :icon="Edit" @click="openEditSystem(sys)">
                  编辑
                </el-button>
                <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteSystem(sys)">
                  删除
                </el-button>
              </AuthPermission>
            </div>
          </div>

          <el-empty v-if="!systemsLoading && filteredSystems.length === 0" description="暂无外部系统" :image-size="56" />
        </div>
      </aside>

      <!-- 右侧：外部接口定义表格 -->
      <section class="endpoint-panel">
        <CudxTable
          ref="endpointTableRef"
          :request="fetchEndpoints"
          :query="endpointQuery"
          error-message="加载外部接口定义失败"
        >
          <template #search>
            <el-input
              v-model="endpointQuery.keyword"
              placeholder="搜索接口名称 / 编码 / 路径"
              clearable
              style="width: 240px"
            />
            <el-select v-model="endpointQuery.protocol" placeholder="全部协议" clearable style="width: 170px">
              <el-option label="REST" value="REST" />
              <el-option label="SOAP 1.1 (Axis/CXF)" value="SOAP_1_1" />
              <el-option label="SOAP 1.2 (CXF/.NET)" value="SOAP_1_2" />
            </el-select>
          </template>

          <el-table-column label="接口名称 / 编码" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="ep-cell">
                <strong>{{ row.endpointName }}</strong>
                <span class="ep-code">{{ row.endpointCode }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column v-if="!selectedSystemId" label="所属系统" width="140" show-overflow-tooltip>
            <template #default="{ row }">{{ getSystemName(row.systemId) }}</template>
          </el-table-column>
          <el-table-column label="协议类型" width="160" align="center">
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="row.protocol === 'REST' ? 'primary' : 'warning'"
                effect="plain"
              >
                {{ PROTOCOL_LABEL[row.protocol as IntegrationProtocol] || row.protocol }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="方法 / 路径" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">
              <el-tag size="small" effect="plain" type="info" style="margin-right: 6px">
                {{ row.httpMethod }}
              </el-tag>
              <span class="ep-code">{{ row.path || '/' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="84" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'ENABLED' ? 'success' : 'info'">
                {{ row.status === 'ENABLED' ? '启用' : '停用' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="210" fixed="right">
            <template #default="{ row }">
              <AuthPermission perm="integration:endpoint:debug">
                <el-button size="small" type="success" link :icon="VideoPlay" @click="openDebugDrawer(row)">
                  调试
                </el-button>
              </AuthPermission>
              <AuthPermission perm="integration:endpoint:manage">
                <el-button size="small" type="primary" link :icon="Edit" @click="openEditEndpoint(row)">
                  编辑
                </el-button>
                <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteEndpoint(row)">
                  删除
                </el-button>
              </AuthPermission>
            </template>
          </el-table-column>
        </CudxTable>
      </section>
    </div>

    <!-- 外部系统连接器弹窗 -->
    <CudxDialog
      v-model="systemDialogVisible"
      :title="editingSystemId ? '编辑外部系统连接器' : '新建外部系统连接器'"
      width="600px"
    >
      <el-form label-width="108px" size="small">
        <el-form-item label="系统编码" required>
          <el-input v-model="systemForm.systemCode" placeholder="如 erp-sap、oa-weaver" />
        </el-form-item>
        <el-form-item label="系统名称" required>
          <el-input v-model="systemForm.systemName" placeholder="如 企业 ERP 系统" />
        </el-form-item>
        <el-form-item label="基础地址" required>
          <el-input v-model="systemForm.baseUrl" placeholder="https://api.example.com" />
        </el-form-item>
        <el-form-item label="默认协议">
          <el-select v-model="systemForm.defaultProtocol" style="width: 100%">
            <el-option label="REST（HTTP / JSON）" value="REST" />
            <el-option label="SOAP 1.1（Axis1 / Axis2 / CXF 通用）" value="SOAP_1_1" />
            <el-option label="SOAP 1.2（CXF / .NET WCF / SAP）" value="SOAP_1_2" />
          </el-select>
        </el-form-item>
        <el-form-item label="鉴权方式">
          <el-select v-model="systemForm.authType" style="width: 100%">
            <el-option label="无鉴权（NONE）" value="NONE" />
            <el-option label="API Key（Header / Query）" value="API_KEY" />
            <el-option label="Bearer Token（静态令牌）" value="BEARER" />
            <el-option label="Basic Auth（用户名密码）" value="BASIC" />
            <el-option label="OAuth2 Client Credentials（自动刷新令牌）" value="OAUTH2_CLIENT" />
          </el-select>
        </el-form-item>

        <!-- 动态鉴权配置 -->
        <template v-if="systemForm.authType === 'API_KEY'">
          <el-form-item label="传递位置">
            <el-radio-group v-model="systemForm.location">
              <el-radio value="HEADER">请求头（Header）</el-radio>
              <el-radio value="QUERY">查询参数（Query）</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="参数名称">
            <el-input v-model="systemForm.keyName" placeholder="如 X-API-Key" />
          </el-form-item>
          <el-form-item label="密钥值">
            <el-input v-model="systemForm.apiKey" type="password" show-password placeholder="编辑时保持 ****** 则不修改原密钥" />
          </el-form-item>
        </template>

        <template v-else-if="systemForm.authType === 'BEARER'">
          <el-form-item label="令牌前缀">
            <el-input v-model="systemForm.prefix" placeholder="默认 Bearer" />
          </el-form-item>
          <el-form-item label="Token 值">
            <el-input v-model="systemForm.token" type="password" show-password placeholder="编辑时保持 ****** 则不修改原令牌" />
          </el-form-item>
        </template>

        <template v-else-if="systemForm.authType === 'BASIC'">
          <el-form-item label="用户名">
            <el-input v-model="systemForm.username" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="systemForm.password" type="password" show-password placeholder="编辑时保持 ****** 则不修改原密码" />
          </el-form-item>
        </template>

        <template v-else-if="systemForm.authType === 'OAUTH2_CLIENT'">
          <el-form-item label="Token 地址" required>
            <el-input v-model="systemForm.tokenUrl" placeholder="https://auth.example.com/oauth2/token" />
          </el-form-item>
          <el-form-item label="Client ID" required>
            <el-input v-model="systemForm.clientId" />
          </el-form-item>
          <el-form-item label="Client Secret" required>
            <el-input v-model="systemForm.clientSecret" type="password" show-password placeholder="编辑时保持 ****** 则不修改原密钥" />
          </el-form-item>
          <el-form-item label="Scope（选填）">
            <el-input v-model="systemForm.scope" placeholder="如 read write" />
          </el-form-item>
        </template>

        <el-form-item label="默认超时(ms)">
          <el-input-number v-model="systemForm.timeoutMs" :min="1000" :max="120000" :step="1000" />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="systemForm.status">
            <el-radio value="ENABLED">启用</el-radio>
            <el-radio value="DISABLED">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="说明描述">
          <el-input v-model="systemForm.description" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="systemDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="systemSubmitting" @click="submitSystem">保存</el-button>
      </template>
    </CudxDialog>

    <!-- 外部接口定义抽屉 -->
    <CudxDrawer
      v-model="endpointDrawerVisible"
      :title="editingEndpointId ? '编辑外部接口定义' : '新建外部接口定义'"
      size="720px"
    >
      <el-form label-width="116px" size="small">
        <el-form-item label="所属外部系统" required>
          <el-select v-model="endpointForm.systemId" style="width: 100%" placeholder="请选择外部系统">
            <el-option
              v-for="sys in systems"
              :key="sys.id"
              :label="`${sys.systemName}（${sys.systemCode}）`"
              :value="sys.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="接口编码" required>
          <el-input v-model="endpointForm.endpointCode" placeholder="全局唯一编码，如 erp.order.approve" />
        </el-form-item>
        <el-form-item label="接口名称" required>
          <el-input v-model="endpointForm.endpointName" placeholder="如 同步订单审批结果" />
        </el-form-item>
        <el-form-item label="通信协议" required>
          <el-select v-model="endpointForm.protocol" style="width: 100%">
            <el-option label="REST（HTTP / JSON）" value="REST" />
            <el-option label="SOAP 1.1（Axis1 / Axis2 / CXF 通用）" value="SOAP_1_1" />
            <el-option label="SOAP 1.2（CXF / .NET WCF / SAP）" value="SOAP_1_2" />
          </el-select>
        </el-form-item>

        <el-form-item v-if="!isSoapProtocol" label="HTTP 方法">
          <el-select v-model="endpointForm.httpMethod" style="width: 160px">
            <el-option label="POST" value="POST" />
            <el-option label="GET" value="GET" />
            <el-option label="PUT" value="PUT" />
            <el-option label="DELETE" value="DELETE" />
            <el-option label="PATCH" value="PATCH" />
          </el-select>
        </el-form-item>

        <el-form-item label="相对路径">
          <el-input
            v-model="endpointForm.path"
            :placeholder="isSoapProtocol ? '如 /services/OrderService（支持 {{变量}}）' : '如 /api/orders/{{bizKey}}/approve'"
          />
        </el-form-item>

        <el-form-item v-if="isSoapProtocol" label="SOAPAction">
          <el-input v-model="endpointForm.soapAction" placeholder="如 http://example.com/service/syncOrderStatus（可留空）" />
        </el-form-item>

        <el-form-item label="Content-Type">
          <el-input
            v-model="endpointForm.contentType"
            :placeholder="isSoapProtocol ? '留空按 SOAP 1.1/1.2 自动设置' : '留空默认 application/json'"
          />
        </el-form-item>

        <el-form-item label="请求头模板 JSON">
          <el-input v-model="endpointForm.headersTemplate" type="textarea" :rows="2" placeholder='{"X-Source": "cudx"}' />
        </el-form-item>

        <el-form-item v-if="!isSoapProtocol" label="Query 模板 JSON">
          <el-input v-model="endpointForm.queryTemplate" type="textarea" :rows="2" placeholder='{"bizKey": "{{bizKey}}"}' />
        </el-form-item>

        <el-form-item :label="isSoapProtocol ? 'SOAP XML 模板' : '请求体模板'">
          <div style="width: 100%">
            <div v-if="isSoapProtocol" style="margin-bottom: 6px">
              <el-button size="small" plain @click="fillSoapTemplate">生成标准 SOAP 信封模板</el-button>
            </div>
            <el-input
              v-model="endpointForm.bodyTemplate"
              type="textarea"
              :rows="7"
              :placeholder="isSoapProtocol ? '填写 SOAP XML 信封，支持 {{参数名}} 自动 XML 转义插值' : '填写 JSON 请求体模板，支持 {{参数名}} 插值'"
            />
          </div>
        </el-form-item>

        <el-form-item v-if="!isSoapProtocol" label="成功判定规则">
          <el-input
            v-model="endpointForm.successRule"
            placeholder='选填，如 {"path":"code","equals":"0"}，留空按 HTTP 2xx 判定'
          />
        </el-form-item>

        <el-form-item :label="isSoapProtocol ? 'XPath 提取规则' : '字段提取规则'">
          <el-input
            v-model="endpointForm.extractRules"
            type="textarea"
            :rows="2"
            :placeholder="isSoapProtocol ? '选填 JSON，如 {&quot;orderNo&quot;:&quot;//return/orderNo&quot;}，留空自动转 Map' : '选填 JSON，如 {&quot;orderNo&quot;:&quot;data.orderNo&quot;}，留空返回整个 JSON 对象'"
          />
        </el-form-item>

        <el-form-item label="接口超时(ms)">
          <el-input-number v-model="endpointForm.timeoutMs" :min="0" :max="120000" :step="1000" />
          <span class="field-hint">0 表示继承所属系统超时</span>
        </el-form-item>

        <el-form-item label="状态">
          <el-radio-group v-model="endpointForm.status">
            <el-radio value="ENABLED">启用</el-radio>
            <el-radio value="DISABLED">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="说明描述">
          <el-input v-model="endpointForm.description" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="endpointDrawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="endpointSubmitting" @click="submitEndpoint">保存接口</el-button>
      </template>
    </CudxDrawer>

    <!-- 在线调试抽屉 -->
    <CudxDrawer
      v-model="debugDrawerVisible"
      :title="`在线调试：${debuggingEndpoint?.endpointName || ''}`"
      size="720px"
    >
      <div v-if="debuggingEndpoint" class="debug-panel">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="接口编码">{{ debuggingEndpoint.endpointCode }}</el-descriptions-item>
          <el-descriptions-item label="通信协议">
            <el-tag size="small" :type="debuggingEndpoint.protocol === 'REST' ? 'primary' : 'warning'">
              {{ PROTOCOL_LABEL[debuggingEndpoint.protocol] || debuggingEndpoint.protocol }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="方法 / 路径" :span="2">
            {{ debuggingEndpoint.httpMethod }} {{ debuggingEndpoint.path || '/' }}
          </el-descriptions-item>
        </el-descriptions>

        <div class="debug-block">
          <div class="debug-title">调试业务参数（JSON，用于替换模板中的 &#123;&#123;变量&#125;&#125;）</div>
          <el-input v-model="debugParamsJson" type="textarea" :rows="5" />
        </div>

        <div class="debug-block">
          <div class="debug-title">附加请求头（选填 JSON）</div>
          <el-input v-model="debugHeadersJson" type="textarea" :rows="2" />
        </div>

        <div>
          <el-button type="primary" :icon="VideoPlay" :loading="debugRunning" @click="runDebug">
            发起真实调用
          </el-button>
        </div>

        <template v-if="debugResult">
          <el-alert
            :type="debugResult.success ? 'success' : 'error'"
            :closable="false"
            show-icon
            :title="
              debugResult.success
                ? `调用成功（HTTP ${debugResult.statusCode} · 耗时 ${debugResult.durationMs}ms）`
                : `调用失败（HTTP ${debugResult.statusCode} · 耗时 ${debugResult.durationMs}ms）：${debugResult.errorMessage}`
            "
          />

          <div class="debug-block">
            <div class="debug-title">提取后的结构化结果</div>
            <pre class="code-box">{{ formatJsonPreview(debugResult.extractedData) }}</pre>
          </div>

          <div class="debug-block">
            <div class="debug-title">原始响应报文</div>
            <pre class="code-box">{{ formatJsonPreview(debugResult.rawBody) }}</pre>
          </div>
        </template>
      </div>
    </CudxDrawer>
  </CudxPage>
</template>

<style scoped>
.integration-split {
  display: flex;
  gap: 14px;
  height: 100%;
  min-height: 0;
}

.system-panel {
  width: 290px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #ffffff;
  overflow: hidden;
}

.system-panel__header {
  padding: 12px;
  border-bottom: 1px solid #f1f5f9;
}

.system-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.system-item {
  padding: 10px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.15s ease;
  background: #ffffff;
}

.system-item:hover {
  border-color: #93c5fd;
  background: #f8fafc;
}

.system-item.is-active {
  border-color: #2563eb;
  background: #eff6ff;
}

.system-item__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.system-item__name {
  font-size: 13.5px;
  color: #0f172a;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.system-item__code {
  font-size: 12px;
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  margin-top: 2px;
}

.system-item__meta {
  font-size: 12px;
  color: #64748b;
  margin-top: 4px;
}

.system-item__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
}

.system-item__actions {
  display: flex;
  gap: 8px;
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed #e2e8f0;
}

.endpoint-panel {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.ep-cell {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}

.ep-code {
  font-size: 12px;
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.field-hint {
  margin-left: 10px;
  font-size: 12px;
  color: #64748b;
}

.debug-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.debug-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.debug-title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.code-box {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  font-size: 12px;
  line-height: 1.5;
  color: #334155;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 240px;
  overflow: auto;
}
</style>

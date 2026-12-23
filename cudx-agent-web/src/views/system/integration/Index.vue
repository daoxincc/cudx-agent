<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh, VideoPlay } from '@element-plus/icons-vue'
import {
  integrationApi,
  type IntegrationEndpoint,
  type IntegrationSystem
} from '../../../api/integration'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import BizDictTag from '../../../components/BizDictTag.vue'
import SystemSidebar from './SystemSidebar.vue'
import SystemFormDialog from './SystemFormDialog.vue'
import EndpointFormDrawer from './EndpointFormDrawer.vue'
import EndpointDebugDrawer from './EndpointDebugDrawer.vue'

const systems = ref<IntegrationSystem[]>([])
const systemsLoading = shallowRef(false)
const selectedSystemId = shallowRef('')
const testingSystemId = shallowRef<string | null>(null)

const endpointTableRef = ref<InstanceType<typeof CudxTable<IntegrationEndpoint>> | null>(null)
const systemFormRef = ref<InstanceType<typeof SystemFormDialog> | null>(null)
const endpointFormRef = ref<InstanceType<typeof EndpointFormDrawer> | null>(null)
const debugDrawerRef = ref<InstanceType<typeof EndpointDebugDrawer> | null>(null)

const endpointQuery = reactive({
  keyword: '',
  protocol: ''
})

const activeSystem = computed(
  () => systems.value.find((s) => s.id === selectedSystemId.value) || null
)

async function loadSystems() {
  systemsLoading.value = true
  try {
    systems.value = await integrationApi.listSystems()
    if (selectedSystemId.value && !systems.value.some((s) => s.id === selectedSystemId.value)) {
      selectedSystemId.value = ''
    }
  } catch (err: unknown) {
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

async function handleSystemSaved(createdSystemId?: string) {
  if (createdSystemId) {
    selectedSystemId.value = createdSystemId
  }
  await loadSystems()
  await endpointTableRef.value?.reload()
}

async function handleEndpointSaved() {
  await loadSystems()
  await endpointTableRef.value?.reload()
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
  } catch (err: unknown) {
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
  } catch (err: unknown) {
    showApiError(err, '连接测试失败')
  } finally {
    testingSystemId.value = null
  }
}

function openCreateEndpoint() {
  if (systems.value.length === 0) {
    ElMessage.warning('请先在左侧创建一个外部系统连接器')
    return
  }
  endpointFormRef.value?.openCreate(activeSystem.value || systems.value[0])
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
  } catch (err: unknown) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除外部接口失败')
    }
  }
}

function getSystemName(systemId: string): string {
  return systems.value.find((s) => s.id === systemId)?.systemName || '-'
}

function handleRefresh() {
  void loadSystems()
  endpointTableRef.value?.reload()
}

onMounted(() => {
  void loadSystems()
})
</script>

<template>
  <CudxPage
    title="外部接口管理"
    subtitle="统一维护外部系统连接器（加密鉴权与令牌自动刷新）及多协议接口定义（REST / SOAP 1.1 / SOAP 1.2）"
  >
    <template #actions>
      <el-button :icon="Refresh" @click="handleRefresh">刷新</el-button>
      <AuthPermission perm="integration:system:manage">
        <el-button :icon="Plus" @click="systemFormRef?.openCreate()">新建外部系统</el-button>
      </AuthPermission>
      <AuthPermission perm="integration:endpoint:manage">
        <el-button type="primary" :icon="Plus" @click="openCreateEndpoint">新建外部接口</el-button>
      </AuthPermission>
    </template>

    <div class="integration-split">
      <SystemSidebar
        :systems="systems"
        :loading="systemsLoading"
        :selected-system-id="selectedSystemId"
        :testing-system-id="testingSystemId"
        @select="selectSystem"
        @test="handleTestSystem"
        @edit="(sys) => systemFormRef?.openEdit(sys)"
        @delete="handleDeleteSystem"
      />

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
            <BizDictSelect
              v-model="endpointQuery.protocol"
              code="integration_protocol"
              placeholder="全部协议"
              style="width: 170px"
            />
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
              <BizDictTag code="integration_protocol" :value="row.protocol" effect="plain" />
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
                <el-button
                  size="small"
                  type="success"
                  link
                  :icon="VideoPlay"
                  @click="debugDrawerRef?.open(row)"
                >
                  调试
                </el-button>
              </AuthPermission>
              <AuthPermission perm="integration:endpoint:manage">
                <el-button
                  size="small"
                  type="primary"
                  link
                  :icon="Edit"
                  @click="endpointFormRef?.openEdit(row)"
                >
                  编辑
                </el-button>
                <el-button
                  size="small"
                  type="danger"
                  link
                  :icon="Delete"
                  @click="handleDeleteEndpoint(row)"
                >
                  删除
                </el-button>
              </AuthPermission>
            </template>
          </el-table-column>
        </CudxTable>
      </section>
    </div>

    <SystemFormDialog ref="systemFormRef" @saved="handleSystemSaved" />
    <EndpointFormDrawer ref="endpointFormRef" :systems="systems" @saved="handleEndpointSaved" />
    <EndpointDebugDrawer ref="debugDrawerRef" />
  </CudxPage>
</template>

<style scoped>
.integration-split {
  display: flex;
  gap: 14px;
  height: 100%;
  min-height: 0;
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
</style>

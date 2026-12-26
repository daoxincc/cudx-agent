<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh, VideoPlay } from '@element-plus/icons-vue'
import {
  integrationApi,
  type IntegrationEndpoint,
  type IntegrationSystem
} from '@/api/integration'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import CudxPage from '@/components/CudxPage.vue'
import CudxSplitLayout from '@/components/CudxSplitLayout.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import SystemSidebar from './SystemSidebar.vue'
import SystemFormDialog from './SystemFormDialog.vue'
import EndpointFormDrawer from './EndpointFormDrawer.vue'
import EndpointDebugDrawer from './EndpointDebugDrawer.vue'

const systems = ref<IntegrationSystem[]>([])
const systemsLoading = shallowRef(false)
const selectedSystemId = shallowRef('')
const testingSystemId = shallowRef<string | null>(null)

const endpointTableRef = ref<CudxTableInstance<IntegrationEndpoint> | null>(null)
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
    showApiError(err, t('system.integration.loadSystemsFailed'))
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
    await ElMessageBox.confirm(t('system.integration.deleteSystemConfirm', { name: sys.systemName }), t('system.integration.deleteConfirmTitle'), {
      type: 'warning',
      confirmButtonText: t('system.integration.confirmDelete'),
      cancelButtonText: t('common.cancel')
    })
    await integrationApi.deleteSystem(sys.id)
    ElMessage.success(t('system.integration.deleteSystemSuccess'))
    if (selectedSystemId.value === sys.id) {
      selectedSystemId.value = ''
    }
    await loadSystems()
    await endpointTableRef.value?.reload(true)
  } catch (err: unknown) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('system.integration.deleteSystemFailed'))
    }
  }
}

async function handleTestSystem(sys: IntegrationSystem) {
  testingSystemId.value = sys.id
  try {
    const res = await integrationApi.testSystem(sys.id)
    if (res.success) {
      ElMessage.success(t('system.integration.testSuccess', { message: res.message, durationMs: res.durationMs }))
    } else {
      ElMessage.error(res.message)
    }
  } catch (err: unknown) {
    showApiError(err, t('system.integration.testFailed'))
  } finally {
    testingSystemId.value = null
  }
}

function openCreateEndpoint() {
  if (systems.value.length === 0) {
    ElMessage.warning(t('system.integration.createSystemFirst'))
    return
  }
  endpointFormRef.value?.openCreate(activeSystem.value || systems.value[0])
}

async function handleDeleteEndpoint(ep: IntegrationEndpoint) {
  try {
    await ElMessageBox.confirm(t('system.integration.deleteEndpointConfirm', { name: ep.endpointName }), t('system.integration.deleteConfirmTitle'), {
      type: 'warning',
      confirmButtonText: t('system.integration.confirmDelete'),
      cancelButtonText: t('common.cancel')
    })
    await integrationApi.deleteEndpoint(ep.id)
    ElMessage.success(t('system.integration.deleteEndpointSuccess'))
    await loadSystems()
    await endpointTableRef.value?.reload()
  } catch (err: unknown) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('system.integration.deleteEndpointFailed'))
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
const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('system.integration.title')" :subtitle="t('system.integration.subtitle')">
    <template #actions>
      <el-button :icon="Refresh" @click="handleRefresh">{{ t('common.refresh') }}</el-button>
      <AuthPermission perm="integration:system:manage">
        <el-button :icon="Plus" @click="systemFormRef?.openCreate()">{{ t('system.integration.createSystem') }}</el-button>
      </AuthPermission>
      <AuthPermission perm="integration:endpoint:manage">
        <el-button type="primary" :icon="Plus" @click="openCreateEndpoint">{{ t('system.integration.createEndpoint') }}</el-button>
      </AuthPermission>
    </template>

    <CudxSplitLayout>
      <template #aside>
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
      </template>

      <CudxTable
          ref="endpointTableRef"
          :request="fetchEndpoints"
          :query="endpointQuery"
          :error-message="t('system.integration.loadEndpointsFailed')"
        >
          <template #search>
            <el-input
              v-model="endpointQuery.keyword"
              :placeholder="t('system.integration.searchPlaceholder')"
              clearable
              style="width: 240px"
            />
            <BizDictSelect
              v-model="endpointQuery.protocol"
              code="integration_protocol"
              :placeholder="t('system.integration.allProtocols')"
              style="width: 170px"
            />
          </template>

          <el-table-column :label="t('system.integration.endpointNameCode')" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="ep-cell">
                <strong>{{ row.endpointName }}</strong>
                <span class="ep-code">{{ row.endpointCode }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column v-if="!selectedSystemId" :label="t('system.integration.belongSystem')" width="140" show-overflow-tooltip>
            <template #default="{ row }">{{ getSystemName(row.systemId) }}</template>
          </el-table-column>
          <el-table-column :label="t('system.integration.protocolType')" width="160" align="center">
            <template #default="{ row }">
              <BizDictTag code="integration_protocol" :value="row.protocol" effect="plain" />
            </template>
          </el-table-column>
          <el-table-column :label="t('system.integration.methodPath')" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">
              <BizDictTag
                code="integration_http_method"
                :value="row.httpMethod"
                effect="plain"
                style="margin-right: 6px"
              />
              <span class="ep-code">{{ row.path || '/' }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('common.status')" width="84" align="center">
            <template #default="{ row }">
              <BizDictTag code="integration_status" :value="row.status" />
            </template>
          </el-table-column>
          <el-table-column :label="t('common.updatedAt')" width="170">
            <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column :label="t('common.actions')" width="210" fixed="right">
            <template #default="{ row }">
              <AuthPermission perm="integration:endpoint:debug">
                <el-button
                  size="small"
                  type="success"
                  link
                  :icon="VideoPlay"
                  @click="debugDrawerRef?.open(row)"
                >
                  {{ t('system.integration.debug') }}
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
                  {{ t('common.edit') }}
                </el-button>
                <el-button
                  size="small"
                  type="danger"
                  link
                  :icon="Delete"
                  @click="handleDeleteEndpoint(row)"
                >
                  {{ t('common.delete') }}
                </el-button>
              </AuthPermission>
            </template>
          </el-table-column>
        </CudxTable>
    </CudxSplitLayout>

    <SystemFormDialog ref="systemFormRef" @saved="handleSystemSaved" />
    <EndpointFormDrawer ref="endpointFormRef" :systems="systems" @saved="handleEndpointSaved" />
    <EndpointDebugDrawer ref="debugDrawerRef" />
  </CudxPage>
</template>

<style scoped>
.ep-cell {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}

.ep-code {
  font-size: 12px;
  color: var(--cudx-text-muted);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
</style>

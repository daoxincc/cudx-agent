<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Connection, Delete, Edit, Plus, Refresh, Star } from '@element-plus/icons-vue'
import { modelApi, type ModelDefinition, type ModelProvider } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import { useAuthStore } from '../../../stores/auth'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import ProviderForm from './ProviderForm.vue'
import ModelForm from './ModelForm.vue'
import SyncModelsDialog from './SyncModelsDialog.vue'

defineOptions({ name: 'ModelProviderView' })

const authStore = useAuthStore()
const loading = ref(false)
const testingId = ref<string | null>(null)
const providers = ref<ModelProvider[]>([])
const models = ref<ModelDefinition[]>([])
const providerFormRef = ref<InstanceType<typeof ProviderForm> | null>(null)
const modelFormRef = ref<InstanceType<typeof ModelForm> | null>(null)
const syncModelsDialogRef = ref<InstanceType<typeof SyncModelsDialog> | null>(null)

async function loadData() {
  loading.value = true
  try {
    const [mList, pList] = await Promise.all([modelApi.listModels(), modelApi.listProviders()])
    models.value = mList
    providers.value = pList
  } catch (e: any) {
    showApiError(e, '加载模型配置失败')
  } finally {
    loading.value = false
  }
}

function handleOpenSyncModels(row: ModelProvider) {
  syncModelsDialogRef.value?.open(row)
}

async function handleTestProvider(row: ModelProvider) {
  testingId.value = row.id
  try {
    const res = await modelApi.testProvider(row.id)
    if (res.reachable) {
      ElMessage.success(`「${row.name}」连通正常（${res.latencyMs}ms）`)
    } else {
      ElMessage.error(`「${row.name}」连通失败：${res.message}`)
    }
    await loadData()
  } catch (e: any) {
    showApiError(e, '连通性探测失败')
  } finally {
    testingId.value = null
  }
}

async function handleToggleProvider(row: ModelProvider, val: boolean) {
  try {
    await modelApi.toggleProviderEnabled(row.id, val)
    ElMessage.success(val ? '供应商已启用' : '供应商已停用')
    await loadData()
  } catch (e: any) {
    showApiError(e, '更新供应商状态失败')
    await loadData()
  }
}

async function handleDeleteProvider(row: ModelProvider) {
  try {
    await ElMessageBox.confirm(`确认删除供应商「${row.name}」及其关联的所有模型定义吗？`, '删除确认', {
      type: 'warning'
    })
    await modelApi.deleteProvider(row.id)
    ElMessage.success('模型供应商已删除')
    await loadData()
  } catch (e: any) {
    if (e !== 'cancel') {
      showApiError(e, '删除供应商失败')
    }
  }
}

async function handleToggleModel(row: ModelDefinition, val: boolean) {
  try {
    await modelApi.toggleModelEnabled(row.id, val)
    ElMessage.success(val ? '模型已启用' : '模型已停用')
    await loadData()
  } catch (e: any) {
    showApiError(e, '更新模型状态失败')
    await loadData()
  }
}

async function handleSetDefault(row: ModelDefinition) {
  try {
    await modelApi.setDefaultModel(row.id)
    ElMessage.success(`已将「${row.display_name}」设为默认 ${row.model_type} 模型`)
    await loadData()
  } catch (e: any) {
    showApiError(e, '设置默认模型失败')
  }
}

async function handleDeleteModel(row: ModelDefinition) {
  try {
    await ElMessageBox.confirm(`确认删除模型「${row.display_name}」吗？`, '删除确认', { type: 'warning' })
    await modelApi.deleteModel(row.id)
    ElMessage.success('模型配置已删除')
    await loadData()
  } catch (e: any) {
    if (e !== 'cancel') {
      showApiError(e, '删除模型失败')
    }
  }
}

function healthTagType(status?: string) {
  if (status === 'UP') return 'success'
  if (status === 'DOWN') return 'danger'
  return 'info'
}

function providerTypeLabel(type?: string) {
  if (type === 'OLLAMA') return 'Ollama 协议'
  if (type === 'TEI') return 'TEI 协议'
  return 'OpenAI 兼容'
}

function formatPrice(row: ModelDefinition) {
  const inP = Number(row.input_price_per_1k || 0)
  const outP = Number(row.output_price_per_1k || 0)
  if (inP === 0 && outP === 0) return '免费 / 未定价'
  return `${inP} / ${outP} ${row.currency || 'CNY'}`
}

onMounted(loadData)
</script>

<template>
  <CudxPage scrollable title="模型与供应商治理">
    <template #actions>
      <AuthPermission perm="model:manage">
        <el-button type="primary" :icon="Plus" @click="providerFormRef?.openCreate()">新增供应商</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="loading" @click="loadData">刷新</el-button>
    </template>

    <section class="model-section">
      <div class="page-header-bar">
        <h3 style="margin: 0">模型供应商</h3>
      </div>
      <CudxTable
        :data="providers"
        :loading="loading"
        :pagination="false"
        :show-search-actions="false"
        height="auto"
        row-key="id"
      >
        <el-table-column prop="name" label="名称" min-width="150" />
        <el-table-column prop="provider_type" label="协议类型" width="150">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ providerTypeLabel(row.provider_type) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="base_url" label="服务地址" min-width="220" show-overflow-tooltip />
        <el-table-column label="健康状态" width="110">
          <template #default="{ row }">
            <el-tag :type="healthTagType(row.health_status)" size="small">
              {{ row.health_status || 'UNKNOWN' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最近探活" width="165">
          <template #default="{ row }">{{ formatDateTime(row.last_checked_at) }}</template>
        </el-table-column>
        <el-table-column label="启用" width="80">
          <template #default="{ row }">
            <el-switch
              :model-value="Boolean(row.enabled)"
              :disabled="!authStore.hasPermission('model:manage')"
              @change="(val: string | number | boolean) => handleToggleProvider(row, Boolean(val))"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="290" fixed="right">
          <template #default="{ row }">
            <AuthPermission perm="model:manage">
              <el-button
                size="small"
                type="primary"
                link
                :icon="Connection"
                :loading="testingId === row.id"
                @click="handleTestProvider(row)"
              >
                连通测试
              </el-button>
              <el-button
                size="small"
                type="success"
                link
                :icon="Refresh"
                @click="handleOpenSyncModels(row)"
              >
                同步模型
              </el-button>
              <el-button size="small" type="primary" link :icon="Edit" @click="providerFormRef?.openEdit(row)">
                编辑
              </el-button>
              <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteProvider(row)">
                删除
              </el-button>
            </AuthPermission>
          </template>
        </el-table-column>
      </CudxTable>
    </section>

    <section class="model-section">
      <div class="page-header-bar">
        <h3 style="margin: 0">已配置模型清单</h3>
        <AuthPermission perm="model:manage">
          <el-button type="primary" :icon="Plus" @click="modelFormRef?.openCreate()">添加模型</el-button>
        </AuthPermission>
      </div>

      <CudxTable
        :data="models"
        :loading="loading"
        :pagination="false"
        :show-search-actions="false"
        height="auto"
        row-key="id"
      >
        <el-table-column prop="display_name" label="显示名称" min-width="160" />
        <el-table-column prop="model_name" label="Model ID" min-width="150" show-overflow-tooltip />
        <el-table-column prop="model_type" label="用途" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="row.model_type === 'CHAT' ? 'primary' : 'warning'">
              {{ row.model_type }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="provider_name" label="供应商" min-width="130" />
        <el-table-column label="能力" width="140">
          <template #default="{ row }">
            <el-tag v-if="row.supports_tool_calling" size="small" type="success" style="margin-right: 4px">工具</el-tag>
            <el-tag v-if="row.supports_thinking" size="small" type="info">思考</el-tag>
            <el-tag v-if="row.is_default" size="small" type="danger" style="margin-left: 4px">默认</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="context_window" label="上下文" width="95" />
        <el-table-column label="单价(入/出/1K)" min-width="145">
          <template #default="{ row }">{{ formatPrice(row) }}</template>
        </el-table-column>
        <el-table-column label="启用" width="80">
          <template #default="{ row }">
            <el-switch
              :model-value="Boolean(row.enabled)"
              :disabled="!authStore.hasPermission('model:manage')"
              @change="(val: string | number | boolean) => handleToggleModel(row, Boolean(val))"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <AuthPermission perm="model:manage">
              <el-button
                v-if="!row.is_default"
                size="small"
                type="warning"
                link
                :icon="Star"
                @click="handleSetDefault(row)"
              >
                设为默认
              </el-button>
              <el-button size="small" type="primary" link :icon="Edit" @click="modelFormRef?.openEdit(row)">
                编辑
              </el-button>
              <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteModel(row)">
                删除
              </el-button>
            </AuthPermission>
          </template>
        </el-table-column>
      </CudxTable>
    </section>

    <ProviderForm ref="providerFormRef" @submitted="loadData" />
    <ModelForm ref="modelFormRef" :providers="providers" @submitted="loadData" />
    <SyncModelsDialog ref="syncModelsDialogRef" @submitted="loadData" />
  </CudxPage>
</template>

<style scoped>
.model-section {
  flex-shrink: 0;
  margin-bottom: 16px;
}

.page-header-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10px;
}
</style>

<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Connection, Delete, Edit, Plus, Refresh, Star } from '@element-plus/icons-vue'
import { modelApi, type ModelDefinition, type ModelProvider } from '@/api/model'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import { useAuthStore } from '@/stores/auth'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable from '@/components/CudxTable.vue'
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
    // 加载模型配置失败
    showApiError(e, t('agent.model.loadFailed'))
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
      // 「{name}」连通正常（{latency}ms）
      ElMessage.success(t('agent.model.testSuccess', { name: row.name, latency: res.latencyMs }))
    } else {
      // 「{name}」连通失败：{message}
      ElMessage.error(t('agent.model.testFailedMsg', { name: row.name, message: res.message }))
    }
    await loadData()
  } catch (e: any) {
    // 连通性探测失败
    showApiError(e, t('agent.model.testFailed'))
  } finally {
    testingId.value = null
  }
}

async function handleToggleProvider(row: ModelProvider, val: boolean) {
  try {
    await modelApi.toggleProviderEnabled(row.id, val)
    // 供应商已启用 / 供应商已停用
    ElMessage.success(val ? t('agent.model.providerEnabled') : t('agent.model.providerDisabled'))
    await loadData()
  } catch (e: any) {
    // 更新供应商状态失败
    showApiError(e, t('agent.model.toggleProviderFailed'))
    await loadData()
  }
}

async function handleDeleteProvider(row: ModelProvider) {
  try {
    // 确认删除供应商「{name}」及其关联的所有模型定义吗？ / 删除确认
    await ElMessageBox.confirm(t('agent.model.deleteProviderConfirm', { name: row.name }), t('agent.model.deleteTitle'), {
      type: 'warning'
    })
    await modelApi.deleteProvider(row.id)
    // 模型供应商已删除
    ElMessage.success(t('agent.model.providerDeleted'))
    await loadData()
  } catch (e: any) {
    if (e !== 'cancel') {
      // 删除供应商失败
      showApiError(e, t('agent.model.deleteProviderFailed'))
    }
  }
}

async function handleToggleModel(row: ModelDefinition, val: boolean) {
  try {
    await modelApi.toggleModelEnabled(row.id, val)
    // 模型已启用 / 模型已停用
    ElMessage.success(val ? t('agent.model.modelEnabled') : t('agent.model.modelDisabled'))
    await loadData()
  } catch (e: any) {
    // 更新模型状态失败
    showApiError(e, t('agent.model.toggleModelFailed'))
    await loadData()
  }
}

async function handleSetDefault(row: ModelDefinition) {
  try {
    await modelApi.setDefaultModel(row.id)
    // 已将「{name}」设为默认 {type} 模型
    ElMessage.success(t('agent.model.setDefaultSuccess', { name: row.display_name, type: row.model_type }))
    await loadData()
  } catch (e: any) {
    // 设置默认模型失败
    showApiError(e, t('agent.model.setDefaultFailed'))
  }
}

async function handleDeleteModel(row: ModelDefinition) {
  try {
    // 确认删除模型「{name}」吗？ / 删除确认
    await ElMessageBox.confirm(t('agent.model.deleteModelConfirm', { name: row.display_name }), t('agent.model.deleteTitle'), { type: 'warning' })
    await modelApi.deleteModel(row.id)
    // 模型配置已删除
    ElMessage.success(t('agent.model.modelDeleted'))
    await loadData()
  } catch (e: any) {
    if (e !== 'cancel') {
      // 删除模型失败
      showApiError(e, t('agent.model.deleteModelFailed'))
    }
  }
}

function formatPrice(row: ModelDefinition) {
  const inP = Number(row.input_price_per_1k || 0)
  const outP = Number(row.output_price_per_1k || 0)
  // 免费 / 未定价
  if (inP === 0 && outP === 0) return t('agent.model.freeOrUnpriced')
  return `${inP} / ${outP} ${row.currency || 'CNY'}`
}

const { t } = useI18n()
onMounted(loadData)
</script>

<template>
  <!-- 模型与供应商管理 / 统一纳管对话、向量与精排模型供应商，支持远程清单导入、探活与单价计费 -->
  <CudxPage scrollable :title="t('pages.model.title')" :subtitle="t('pages.model.subtitle')">
    <template #actions>
      <AuthPermission perm="model:manage">
        <!-- 新增 -->
        <el-button type="primary" :icon="Plus" @click="providerFormRef?.openCreate()">{{ t('common.create') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="loading" @click="loadData">{{ t('common.refresh') }}</el-button>
    </template>

    <section class="model-section">
      <div class="page-header-bar">
        <!-- 模型供应商 -->
        <h3 style="margin: 0">{{ t('agent.model.sectionProviders') }}</h3>
      </div>
      <CudxTable
        :data="providers"
        :loading="loading"
        :pagination="false"
        :show-search-actions="false"
        height="auto"
        row-key="id"
      >
        <!-- 名称 -->
        <el-table-column prop="name" :label="t('agent.model.colName')" min-width="150" />
        <!-- 协议类型 -->
        <el-table-column prop="provider_type" :label="t('agent.model.colProtocolType')" width="160">
          <template #default="{ row }">
            <BizDictTag
              code="ai_provider_type"
              :value="row.provider_type || 'OPENAI_COMPATIBLE'"
              effect="plain"
            />
          </template>
        </el-table-column>
        <!-- 服务地址 -->
        <el-table-column prop="base_url" :label="t('agent.model.colBaseUrl')" min-width="220" show-overflow-tooltip />
        <!-- 健康状态 -->
        <el-table-column :label="t('agent.model.colHealthStatus')" width="110">
          <template #default="{ row }">
            <BizDictTag
              code="ai_provider_health_status"
              :value="row.health_status || 'UNKNOWN'"
            />
          </template>
        </el-table-column>
        <!-- 最近探活 -->
        <el-table-column :label="t('agent.model.colLastChecked')" width="165">
          <template #default="{ row }">{{ formatDateTime(row.last_checked_at) }}</template>
        </el-table-column>
        <!-- 启用 -->
        <el-table-column :label="t('agent.model.colEnabled')" width="80">
          <template #default="{ row }">
            <el-switch
              :model-value="Boolean(row.enabled)"
              :disabled="!authStore.hasPermission('model:manage')"
              @change="(val: string | number | boolean) => handleToggleProvider(row, Boolean(val))"
            />
          </template>
        </el-table-column>
        <!-- 操作 -->
        <el-table-column :label="t('common.actions')" width="290" fixed="right">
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
                <!-- 连通测试 -->
                {{ t('agent.model.testConnection') }}
              </el-button>
              <el-button
                size="small"
                type="success"
                link
                :icon="Refresh"
                @click="handleOpenSyncModels(row)"
              >
                <!-- 同步模型 -->
                {{ t('agent.model.syncModels') }}
              </el-button>
              <el-button size="small" type="primary" link :icon="Edit" @click="providerFormRef?.openEdit(row)">
                <!-- 编辑 -->
                {{ t('common.edit') }}
              </el-button>
              <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteProvider(row)">
                <!-- 删除 -->
                {{ t('common.delete') }}
              </el-button>
            </AuthPermission>
          </template>
        </el-table-column>
      </CudxTable>
    </section>

    <section class="model-section">
      <div class="page-header-bar">
        <!-- 已配置模型清单 -->
        <h3 style="margin: 0">{{ t('agent.model.sectionModels') }}</h3>
        <AuthPermission perm="model:manage">
          <!-- 添加模型 -->
          <el-button type="primary" :icon="Plus" @click="modelFormRef?.openCreate()">{{ t('agent.model.addModel') }}</el-button>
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
        <!-- 显示名称 -->
        <el-table-column prop="display_name" :label="t('agent.model.colDisplayName')" min-width="160" />
        <el-table-column prop="model_name" label="Model ID" min-width="150" show-overflow-tooltip />
        <!-- 用途 -->
        <el-table-column prop="model_type" :label="t('agent.model.colPurpose')" width="110">
          <template #default="{ row }">
            <BizDictTag code="ai_model_type" :value="row.model_type" />
          </template>
        </el-table-column>
        <!-- 供应商 -->
        <el-table-column prop="provider_name" :label="t('agent.model.colProvider')" min-width="130" />
        <!-- 能力 -->
        <el-table-column :label="t('agent.model.colCapabilities')" width="140">
          <template #default="{ row }">
            <!-- 工具 -->
            <el-tag v-if="row.supports_tool_calling" size="small" type="success" style="margin-right: 4px">{{ t('agent.model.capTool') }}</el-tag>
            <!-- 思考 -->
            <el-tag v-if="row.supports_thinking" size="small" type="info">{{ t('agent.model.capThinking') }}</el-tag>
            <!-- 默认 -->
            <el-tag v-if="row.is_default" size="small" type="danger" style="margin-left: 4px">{{ t('agent.model.capDefault') }}</el-tag>
          </template>
        </el-table-column>
        <!-- 上下文 -->
        <el-table-column prop="context_window" :label="t('agent.model.colContext')" width="95" />
        <!-- 单价(入/出/1K) -->
        <el-table-column :label="t('agent.model.colPrice')" min-width="145">
          <template #default="{ row }">{{ formatPrice(row) }}</template>
        </el-table-column>
        <!-- 启用 -->
        <el-table-column :label="t('agent.model.colEnabled')" width="80">
          <template #default="{ row }">
            <el-switch
              :model-value="Boolean(row.enabled)"
              :disabled="!authStore.hasPermission('model:manage')"
              @change="(val: string | number | boolean) => handleToggleModel(row, Boolean(val))"
            />
          </template>
        </el-table-column>
        <!-- 操作 -->
        <el-table-column :label="t('common.actions')" width="220" fixed="right">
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
                <!-- 设为默认 -->
                {{ t('agent.model.setDefault') }}
              </el-button>
              <el-button size="small" type="primary" link :icon="Edit" @click="modelFormRef?.openEdit(row)">
                <!-- 编辑 -->
                {{ t('common.edit') }}
              </el-button>
              <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteModel(row)">
                <!-- 删除 -->
                {{ t('common.delete') }}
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

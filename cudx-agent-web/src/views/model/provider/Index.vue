<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Plus, Refresh } from '@element-plus/icons-vue'
import { modelApi, type ModelDefinition, type ModelProvider } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import ProviderForm from './ProviderForm.vue'
import ModelForm from './ModelForm.vue'

defineOptions({ name: 'ModelProviderView' })

const loading = ref(false)
const providers = ref<ModelProvider[]>([])
const models = ref<ModelDefinition[]>([])
const providerFormRef = ref<InstanceType<typeof ProviderForm> | null>(null)
const modelFormRef = ref<InstanceType<typeof ModelForm> | null>(null)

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

async function handleSyncOllama(id: string) {
  try {
    const synced = await modelApi.syncOllama(id)
    ElMessage.success(`已同步 ${synced.length} 个本地 Ollama 模型`)
    await loadData()
  } catch (e: any) {
    showApiError(e, '同步本地模型失败')
  }
}

onMounted(loadData)
</script>

<template>
  <CudxPage scrollable title="模型供应商管理（OpenAI 兼容 / 本地 Ollama）">
    <template #actions>
      <AuthPermission perm="model:manage">
        <el-button type="primary" :icon="Plus" @click="providerFormRef?.openCreate()">新增供应商</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="loading" @click="loadData">刷新</el-button>
    </template>

    <section class="model-section">
      <CudxTable
        :data="providers"
        :loading="loading"
        :pagination="false"
        :show-search-actions="false"
        height="auto"
        row-key="id"
      >
        <el-table-column prop="name" label="名称" />
        <el-table-column prop="provider_type" label="类型" width="180" />
        <el-table-column prop="base_url" label="Base URL" />
        <el-table-column label="操作" width="220">
          <template #default="{ row }">
            <AuthPermission perm="model:manage">
              <el-button
                v-if="row.provider_type === 'OLLAMA'"
                size="small"
                type="success"
                link
                :icon="Refresh"
                @click="handleSyncOllama(row.id)"
              >
                同步本地模型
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
        <el-table-column prop="display_name" label="显示名" />
        <el-table-column prop="model_name" label="Model ID" />
        <el-table-column prop="model_type" label="用途" width="120" />
        <el-table-column prop="provider_name" label="供应商" />
        <el-table-column prop="provider_type" label="协议类型" width="180" />
      </CudxTable>
    </section>

    <ProviderForm ref="providerFormRef" @submitted="loadData" />
    <ModelForm ref="modelFormRef" :providers="providers" @submitted="loadData" />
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

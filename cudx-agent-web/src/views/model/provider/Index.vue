<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { modelApi, type ModelDefinition, type ModelProvider } from '../../../api/model'
import { showApiError } from '../../../api/http'
import ProviderForm from './ProviderForm.vue'
import ModelForm from './ModelForm.vue'

const providers = ref<ModelProvider[]>([])
const models = ref<ModelDefinition[]>([])
const providerFormRef = ref<InstanceType<typeof ProviderForm> | null>(null)
const modelFormRef = ref<InstanceType<typeof ModelForm> | null>(null)

async function loadData() {
  try {
    const [mList, pList] = await Promise.all([modelApi.listModels(), modelApi.listProviders()])
    models.value = mList
    providers.value = pList
  } catch (e: any) {
    showApiError(e, '加载模型配置失败')
  }
}

async function handleSyncOllama(id: string) {
  const synced = await modelApi.syncOllama(id)
  ElMessage.success(`已同步 ${synced.length} 个本地 Ollama 模型`)
  await loadData()
}

onMounted(loadData)
</script>

<template>
  <main class="models-main">
    <div class="page-header-bar">
      <h2 style="margin: 0">模型供应商管理（OpenAI 兼容 / 本地 Ollama）</h2>
      <AuthPermission perm="model:manage">
        <el-button type="primary" @click="providerFormRef?.openCreate()">+ 新增供应商</el-button>
      </AuthPermission>
    </div>

    <el-table :data="providers" border style="margin-bottom: 24px">
      <el-table-column prop="name" label="名称" />
      <el-table-column prop="provider_type" label="类型" width="180" />
      <el-table-column prop="base_url" label="Base URL" />
      <el-table-column label="操作" width="220">
        <template #default="{ row }">
          <AuthPermission perm="model:manage">
            <el-button v-if="row.provider_type === 'OLLAMA'" size="small" type="success" link @click="handleSyncOllama(row.id)">
              同步本地模型
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </el-table>

    <div class="page-header-bar">
      <h3 style="margin: 0">已配置模型清单</h3>
      <AuthPermission perm="model:manage">
        <el-button type="primary" @click="modelFormRef?.openCreate()">+ 添加模型</el-button>
      </AuthPermission>
    </div>

    <el-table :data="models" border>
      <el-table-column prop="display_name" label="显示名" />
      <el-table-column prop="model_name" label="Model ID" />
      <el-table-column prop="model_type" label="用途" width="120" />
      <el-table-column prop="provider_name" label="供应商" />
      <el-table-column prop="provider_type" label="协议类型" width="180" />
    </el-table>

    <ProviderForm ref="providerFormRef" @submitted="loadData" />
    <ModelForm ref="modelFormRef" :providers="providers" @submitted="loadData" />
  </main>
</template>

<style scoped>
.models-main { flex: 1; min-height: 0; max-height: calc(100% - 32px); margin: 16px; padding: 20px 24px; background: #ffffff; border-radius: 4px; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06); display: flex; flex-direction: column; overflow-y: auto; overflow-x: hidden; }
.page-header-bar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; flex-shrink: 0; }
</style>

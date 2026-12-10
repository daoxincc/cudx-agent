<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { modelApi, type ModelDefinition, type ModelProvider } from '../../api/model'

const providers = ref<ModelProvider[]>([])
const models = ref<ModelDefinition[]>([])
const providerDialogVisible = ref(false)
const modelDialogVisible = ref(false)

const providerForm = reactive({
  name: '',
  providerType: 'OPENAI_COMPATIBLE',
  baseUrl: 'https://api.openai.com',
  apiKey: ''
})

const modelForm = reactive({
  providerId: '',
  modelName: '',
  displayName: '',
  modelType: 'CHAT',
  supportsToolCalling: true,
  supportsThinking: false,
  isDefault: false
})

async function loadData() {
  try {
    const [mList, pList] = await Promise.all([modelApi.listModels(), modelApi.listProviders()])
    models.value = mList
    providers.value = pList
    if (!modelForm.providerId && pList.length > 0) {
      modelForm.providerId = pList[0].id
    }
  } catch (e: any) {
    ElMessage.warning(`加载模型配置失败: ${e.message}`)
  }
}

async function handleAddProvider() {
  if (!providerForm.name || !providerForm.baseUrl) return ElMessage.warning('请填写名称和 Base URL')
  await modelApi.createProvider({ ...providerForm })
  ElMessage.success('模型供应商已添加')
  providerForm.name = ''
  providerForm.apiKey = ''
  providerDialogVisible.value = false
  await loadData()
}

async function handleSyncOllama(id: string) {
  const synced = await modelApi.syncOllama(id)
  ElMessage.success(`已同步 ${synced.length} 个本地 Ollama 模型`)
  await loadData()
}

async function handleAddModel() {
  if (!modelForm.providerId || !modelForm.modelName) return ElMessage.warning('请选择供应商并填写模型名')
  await modelApi.createModel({ ...modelForm })
  ElMessage.success('模型已添加')
  modelForm.modelName = ''
  modelForm.displayName = ''
  modelDialogVisible.value = false
  await loadData()
}

onMounted(loadData)
</script>

<template>
  <main class="models-main">
    <div class="page-header-bar">
      <h2 style="margin: 0">模型供应商管理（OpenAI 兼容 / 本地 Ollama）</h2>
      <AuthPermission perm="model:manage">
        <el-button type="primary" @click="providerDialogVisible = true">+ 新增供应商</el-button>
      </AuthPermission>
    </div>

    <el-table :data="providers" border style="margin-bottom: 24px">
      <el-table-column prop="name" label="名称" />
      <el-table-column prop="provider_type" label="类型" width="180" />
      <el-table-column prop="base_url" label="Base URL" />
      <el-table-column label="操作" width="220">
        <template #default="{ row }">
          <AuthPermission perm="model:manage">
            <el-button v-if="row.provider_type === 'OLLAMA'" size="small" type="success" @click="handleSyncOllama(row.id)">
              同步本地模型
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </el-table>

    <div class="page-header-bar">
      <h3 style="margin: 0">已配置模型清单</h3>
      <AuthPermission perm="model:manage">
        <el-button type="primary" @click="modelDialogVisible = true">+ 添加模型</el-button>
      </AuthPermission>
    </div>

    <el-table :data="models" border>
      <el-table-column prop="display_name" label="显示名" />
      <el-table-column prop="model_name" label="Model ID" />
      <el-table-column prop="model_type" label="用途" width="120" />
      <el-table-column prop="provider_name" label="供应商" />
      <el-table-column prop="provider_type" label="协议类型" width="180" />
    </el-table>

    <el-dialog v-model="providerDialogVisible" title="新增模型供应商" width="480px">
      <el-form :model="providerForm" label-width="92px">
        <el-form-item label="名称" required>
          <el-input v-model="providerForm.name" placeholder="如 DeepSeek / Local Ollama" />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select v-model="providerForm.providerType" style="width: 100%">
            <el-option label="OpenAI 兼容" value="OPENAI_COMPATIBLE" />
            <el-option label="本地 Ollama" value="OLLAMA" />
          </el-select>
        </el-form-item>
        <el-form-item label="Base URL" required>
          <el-input v-model="providerForm.baseUrl" placeholder="https://api.openai.com" />
        </el-form-item>
        <el-form-item label="API Key">
          <el-input v-model="providerForm.apiKey" type="password" show-password placeholder="本地 Ollama 可留空" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="providerDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="handleAddProvider">确定</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="modelDialogVisible" title="添加模型" width="480px">
      <el-form :model="modelForm" label-width="92px">
        <el-form-item label="供应商" required>
          <el-select v-model="modelForm.providerId" style="width: 100%">
            <el-option v-for="p in providers" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="Model ID" required>
          <el-input v-model="modelForm.modelName" placeholder="如 gpt-4o / qwen2.5:7b" />
        </el-form-item>
        <el-form-item label="显示名">
          <el-input v-model="modelForm.displayName" placeholder="展示名称" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="modelDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="handleAddModel">确定</el-button>
      </template>
    </el-dialog>
  </main>
</template>

<style scoped>
.models-main { flex: 1; min-height: 0; max-height: calc(100% - 32px); margin: 16px; padding: 20px 24px; background: #ffffff; border-radius: 4px; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06); display: flex; flex-direction: column; overflow-y: auto; overflow-x: hidden; }
.page-header-bar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; flex-shrink: 0; }
</style>

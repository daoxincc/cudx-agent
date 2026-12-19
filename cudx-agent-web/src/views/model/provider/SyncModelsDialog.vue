<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ElMessage, type TableInstance } from 'element-plus'
import { Refresh, Search } from '@element-plus/icons-vue'
import {
  modelApi,
  type ImportModelItem,
  type ModelProvider,
  type RemoteModelItem
} from '../../../api/model'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const loading = ref(false)
const submitting = ref(false)
const currentProvider = ref<ModelProvider | null>(null)
const remoteModels = ref<RemoteModelItem[]>([])
const selectedMap = ref<Map<string, RemoteModelItem>>(new Map())
const keyword = ref('')
const filterType = ref<string>('ALL')
const onlyUnimported = ref(false)
const tableRef = ref<TableInstance | null>(null)

const dialogTitle = computed(() =>
  currentProvider.value ? `同步模型 - ${currentProvider.value.name}` : '同步远程模型'
)

const filteredModels = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return remoteModels.value.filter((item) => {
    if (onlyUnimported.value && item.imported) {
      return false
    }
    if (filterType.value !== 'ALL' && item.modelType !== filterType.value) {
      return false
    }
    if (kw) {
      const hitName = item.modelName.toLowerCase().includes(kw)
      const hitDisplay = (item.displayName || '').toLowerCase().includes(kw)
      const hitOwner = (item.ownedBy || '').toLowerCase().includes(kw)
      return hitName || hitDisplay || hitOwner
    }
    return true
  })
})

const importedCount = computed(() => remoteModels.value.filter((m) => m.imported).length)
const selectedCount = computed(() => selectedMap.value.size)

async function open(provider: ModelProvider) {
  currentProvider.value = provider
  keyword.value = ''
  filterType.value = 'ALL'
  onlyUnimported.value = false
  remoteModels.value = []
  selectedMap.value = new Map()
  visible.value = true
  await nextTick()
  tableRef.value?.clearSelection()
  await fetchModels()
}

async function fetchModels() {
  if (!currentProvider.value) {
    return
  }
  loading.value = true
  try {
    const list = await modelApi.fetchRemoteModels(currentProvider.value.id)
    remoteModels.value = list.map((item) => ({ ...item }))
    selectedMap.value = new Map()
    await nextTick()
    tableRef.value?.clearSelection()
  } catch (err: any) {
    showApiError(err, '拉取远程模型列表失败')
  } finally {
    loading.value = false
  }
}

function isRowSelectable(row: RemoteModelItem) {
  return !row.imported
}

function handleSelectionChange(rows: RemoteModelItem[]) {
  const next = new Map<string, RemoteModelItem>()
  for (const row of rows) {
    if (!row.imported) {
      next.set(row.modelName, row)
    }
  }
  selectedMap.value = next
}

async function handleImport() {
  if (!currentProvider.value) {
    return
  }
  if (selectedMap.value.size === 0) {
    return ElMessage.warning('请至少勾选一个未导入的模型')
  }
  submitting.value = true
  try {
    const payload: ImportModelItem[] = Array.from(selectedMap.value.values()).map((item) => ({
      modelName: item.modelName,
      displayName: (item.displayName || item.modelName).trim(),
      modelType: item.modelType || 'CHAT',
      supportsToolCalling: item.modelType === 'CHAT' ? Boolean(item.supportsToolCalling) : false,
      supportsThinking: item.modelType === 'CHAT' ? Boolean(item.supportsThinking) : false
    }))
    const imported = await modelApi.importModels(currentProvider.value.id, payload)
    ElMessage.success(`成功导入 ${imported.length} 个模型`)
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    showApiError(err, '批量导入模型失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="dialogTitle" width="920px">
    <div class="sync-toolbar">
      <div class="sync-filters">
        <el-input
          v-model="keyword"
          placeholder="搜索模型标识 / 归属方"
          clearable
          style="width: 240px"
          :prefix-icon="Search"
        />
        <el-select v-model="filterType" style="width: 130px">
          <el-option label="全部用途" value="ALL" />
          <el-option label="CHAT" value="CHAT" />
          <el-option label="EMBEDDING" value="EMBEDDING" />
          <el-option label="RERANK" value="RERANK" />
        </el-select>
        <el-checkbox v-model="onlyUnimported">仅看未导入</el-checkbox>
      </div>
      <div class="sync-actions">
        <span class="sync-summary">
          共 {{ remoteModels.length }} 个（已导入 {{ importedCount }}，已勾选 {{ selectedCount }}）
        </span>
        <el-button :icon="Refresh" :loading="loading" @click="fetchModels">重新拉取</el-button>
      </div>
    </div>

    <el-table
      ref="tableRef"
      v-loading="loading"
      :data="filteredModels"
      row-key="modelName"
      border
      height="420px"
      empty-text="未发现可同步的远程模型"
      @selection-change="handleSelectionChange"
    >
      <el-table-column type="selection" width="48" :selectable="isRowSelectable" :reserve-selection="true" />
      <el-table-column prop="modelName" label="模型标识" min-width="220" show-overflow-tooltip />
      <el-table-column label="展示名称" min-width="180">
        <template #default="{ row }">
          <el-input v-model="row.displayName" size="small" :disabled="row.imported" />
        </template>
      </el-table-column>
      <el-table-column label="用途" width="130">
        <template #default="{ row }">
          <el-select v-model="row.modelType" size="small" :disabled="row.imported">
            <el-option label="CHAT" value="CHAT" />
            <el-option label="EMBEDDING" value="EMBEDDING" />
            <el-option label="RERANK" value="RERANK" />
          </el-select>
        </template>
      </el-table-column>
      <el-table-column label="工具调用" width="84" align="center">
        <template #default="{ row }">
          <el-checkbox
            v-model="row.supportsToolCalling"
            :disabled="row.imported || row.modelType !== 'CHAT'"
          />
        </template>
      </el-table-column>
      <el-table-column label="深度思考" width="84" align="center">
        <template #default="{ row }">
          <el-checkbox
            v-model="row.supportsThinking"
            :disabled="row.imported || row.modelType !== 'CHAT'"
          />
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90" align="center">
        <template #default="{ row }">
          <el-tag :type="row.imported ? 'info' : 'success'" size="small">
            {{ row.imported ? '已导入' : '未导入' }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="submitting"
        :disabled="selectedCount === 0"
        @click="handleImport"
      >
        确认导入（{{ selectedCount }}）
      </el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.sync-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.sync-filters {
  display: flex;
  align-items: center;
  gap: 10px;
}

.sync-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.sync-summary {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
</style>

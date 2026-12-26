<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, type TableInstance } from 'element-plus'
import { Refresh, Search } from '@element-plus/icons-vue'
import {
  modelApi,
  type ImportModelItem,
  type ModelProvider,
  type RemoteModelItem
} from '@/api/model'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()
const visible = ref(false)
const loading = ref(false)
const submitting = ref(false)
const currentProvider = ref<ModelProvider | null>(null)
const remoteModels = ref<RemoteModelItem[]>([])
const selectedMap = ref<Map<string, RemoteModelItem>>(new Map())
const keyword = ref('')
const filterType = ref<string>('')
const onlyUnimported = ref(false)
const tableRef = ref<TableInstance | null>(null)

const dialogTitle = computed(() =>
  // 同步模型 - {name} / 同步远程模型
  currentProvider.value ? t('agent.model.syncDialogTitleWithName', { name: currentProvider.value.name }) : t('agent.model.syncDialogTitle')
)

const filteredModels = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return remoteModels.value.filter((item) => {
    if (onlyUnimported.value && item.imported) {
      return false
    }
    if (filterType.value && item.modelType !== filterType.value) {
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
  filterType.value = ''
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
    // 拉取远程模型列表失败
    showApiError(err, t('agent.model.fetchRemoteFailed'))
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
    // 请至少勾选一个未导入的模型
    return ElMessage.warning(t('agent.model.selectAtLeastOne'))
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
    // 成功导入 {count} 个模型
    ElMessage.success(t('agent.model.importSuccess', { count: imported.length }))
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    // 批量导入模型失败
    showApiError(err, t('agent.model.importFailed'))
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
        <!-- 搜索模型标识 / 归属方 -->
        <el-input
          v-model="keyword"
          :placeholder="t('agent.model.searchRemotePlaceholder')"
          clearable
          style="width: 240px"
          :prefix-icon="Search"
        />
        <!-- 全部用途 -->
        <BizDictSelect
          v-model="filterType"
          code="ai_model_type"
          :placeholder="t('agent.model.allPurposes')"
          style="width: 130px"
        />
        <!-- 仅看未导入 -->
        <el-checkbox v-model="onlyUnimported">{{ t('agent.model.onlyUnimported') }}</el-checkbox>
      </div>
      <div class="sync-actions">
        <span class="sync-summary">
          <!-- 共 {total} 个（已导入 {imported}，已勾选 {selected}） -->
          {{ t('agent.model.syncSummary', { total: remoteModels.length, imported: importedCount, selected: selectedCount }) }}
        </span>
        <!-- 重新拉取 -->
        <el-button :icon="Refresh" :loading="loading" @click="fetchModels">{{ t('agent.model.refetch') }}</el-button>
      </div>
    </div>

    <!-- 未发现可同步的远程模型 -->
    <el-table
      ref="tableRef"
      v-loading="loading"
      :data="filteredModels"
      row-key="modelName"
      border
      height="420px"
      :empty-text="t('agent.model.emptyRemoteModels')"
      @selection-change="handleSelectionChange"
    >
      <el-table-column type="selection" width="48" :selectable="isRowSelectable" :reserve-selection="true" />
      <!-- 模型标识 -->
      <el-table-column prop="modelName" :label="t('agent.model.colModelId')" min-width="220" show-overflow-tooltip />
      <!-- 展示名称 -->
      <el-table-column :label="t('agent.model.colDisplayLabel')" min-width="180">
        <template #default="{ row }">
          <el-input v-model="row.displayName" size="small" :disabled="row.imported" />
        </template>
      </el-table-column>
      <!-- 用途 -->
      <el-table-column :label="t('agent.model.colPurpose')" width="130">
        <template #default="{ row }">
          <BizDictSelect
            v-model="row.modelType"
            code="ai_model_type"
            size="small"
            :clearable="false"
            :disabled="row.imported"
          />
        </template>
      </el-table-column>
      <!-- 工具调用 -->
      <el-table-column :label="t('agent.model.colToolCalling')" width="84" align="center">
        <template #default="{ row }">
          <el-checkbox
            v-model="row.supportsToolCalling"
            :disabled="row.imported || row.modelType !== 'CHAT'"
          />
        </template>
      </el-table-column>
      <!-- 深度思考 -->
      <el-table-column :label="t('agent.model.colDeepThinking')" width="84" align="center">
        <template #default="{ row }">
          <el-checkbox
            v-model="row.supportsThinking"
            :disabled="row.imported || row.modelType !== 'CHAT'"
          />
        </template>
      </el-table-column>
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <el-tag :type="row.imported ? 'info' : 'success'" size="small">
            <!-- 已导入 / 未导入 -->
            {{ row.imported ? t('agent.model.imported') : t('agent.model.unimported') }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>

    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button
        type="primary"
        :loading="submitting"
        :disabled="selectedCount === 0"
        @click="handleImport"
      >
        <!-- 确认导入（{count}） -->
        {{ t('agent.model.confirmImport', { count: selectedCount }) }}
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

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { Delete, Edit, Plus, Search } from '@element-plus/icons-vue'
import { dictApi, type DictItemEntity, type DictTypeItem } from '../../../api/dict'
import CudxTable from '../../../components/CudxTable.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import BizDictTag from '../../../components/BizDictTag.vue'

const props = defineProps<{
  selectedType: DictTypeItem | null
}>()

const emit = defineEmits<{
  create: [nextSort: number]
  edit: [row: DictItemEntity]
  delete: [row: DictItemEntity]
}>()

const tableRef = ref<InstanceType<typeof CudxTable<DictItemEntity>> | null>(null)
const query = reactive({ keyword: '', status: '' })

const loading = computed(() => Boolean(tableRef.value?.loading))

async function fetchItems(params: { keyword?: string; status?: string }) {
  if (!props.selectedType) return []
  return dictApi.listItems(props.selectedType.dictCode, {
    keyword: params.keyword || undefined,
    status: params.status || undefined
  })
}

function handleCreate() {
  const currentItems = tableRef.value?.data || []
  const nextSort =
    currentItems.length > 0
      ? Math.max(...currentItems.map((i) => i.sortOrder || 0)) + 10
      : 10
  emit('create', nextSort)
}

function resolveTagType(val?: string) {
  if (val === 'primary' || val === 'success' || val === 'warning' || val === 'danger' || val === 'info') {
    return val
  }
  return undefined
}

function reload(resetFilter = false) {
  if (resetFilter) {
    query.keyword = ''
    query.status = ''
  }
  return tableRef.value?.reload()
}

defineExpose({ reload, loading })
</script>

<template>
  <section class="dict-right-pane">
    <div class="pane-header">
      <div class="right-title-group">
        <span class="pane-title">
          {{ selectedType ? `${selectedType.dictName} — 字典数据项` : '字典数据项' }}
        </span>
        <el-tag v-if="selectedType" size="small" type="info" effect="plain">
          {{ selectedType.dictCode }}
        </el-tag>
        <BizDictTag v-if="selectedType" code="sys_common_status" :value="selectedType.status" />
      </div>
      <AuthPermission perm="sys:dict:create">
        <el-button
          type="primary"
          size="small"
          :icon="Plus"
          :disabled="!selectedType"
          @click="handleCreate"
        >
          新增字典项
        </el-button>
      </AuthPermission>
    </div>

    <CudxTable
      ref="tableRef"
      :request="fetchItems"
      :query="query"
      :pagination="false"
      :auto-load="false"
      row-key="id"
      error-message="加载字典项列表失败"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          placeholder="搜索标签 / 键值"
          clearable
          style="width: 220px"
          :prefix-icon="Search"
          :disabled="!selectedType"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          placeholder="状态"
          style="width: 110px"
          :disabled="!selectedType"
          @change="search"
        />
      </template>

      <template #empty>
        <el-empty
          :description="selectedType ? '当前字典暂无数据项' : '请在左侧选择一个字典类型'"
          :image-size="72"
        />
      </template>

      <el-table-column prop="sortOrder" label="排序" width="75" align="center" />

      <el-table-column prop="itemLabel" label="字典标签" min-width="140">
        <template #default="{ row }">
          <el-tag
            v-if="row.tagType"
            :type="resolveTagType(row.tagType)"
            size="small"
            :class="row.cssClass"
          >
            {{ row.itemLabel }}
          </el-tag>
          <span v-else :class="row.cssClass">{{ row.itemLabel }}</span>
        </template>
      </el-table-column>

      <el-table-column prop="itemValue" label="字典键值" min-width="130">
        <template #default="{ row }">
          <code>{{ row.itemValue }}</code>
        </template>
      </el-table-column>

      <el-table-column prop="isDefault" label="默认项" width="85" align="center">
        <template #default="{ row }">
          <el-tag v-if="row.isDefault" size="small" type="primary" effect="plain">默认</el-tag>
          <span v-else style="color: var(--el-text-color-placeholder)">-</span>
        </template>
      </el-table-column>

      <el-table-column prop="status" label="状态" width="85" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>

      <el-table-column prop="remark" label="备注" min-width="160" show-overflow-tooltip>
        <template #default="{ row }">{{ row.remark || '-' }}</template>
      </el-table-column>

      <el-table-column label="操作" width="145" fixed="right" align="center">
        <template #default="{ row }">
          <AuthPermission perm="sys:dict:edit">
            <el-button link type="primary" :icon="Edit" @click="emit('edit', row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission perm="sys:dict:delete">
            <el-button link type="danger" :icon="Delete" @click="emit('delete', row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>
  </section>
</template>

<style scoped>
.dict-right-pane {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 12px;
  overflow: hidden;
}

.pane-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
  flex-shrink: 0;
}

.right-title-group {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.pane-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
</style>

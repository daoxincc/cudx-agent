<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { Delete, Edit, Plus, Search } from '@element-plus/icons-vue'
import { dictApi, type DictTypeItem } from '@/api/dict'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

defineProps<{
  selectedTypeId?: string
}>()

const emit = defineEmits<{
  loaded: [rows: DictTypeItem[]]
  select: [row: DictTypeItem | null]
  create: []
  edit: [row: DictTypeItem]
  delete: [row: DictTypeItem]
}>()

const { t } = useI18n()
const tableRef = ref<CudxTableInstance<DictTypeItem> | null>(null)
const query = reactive({ keyword: '', status: '' })

const loading = computed(() => Boolean(tableRef.value?.loading))
const hasActiveFilter = computed(() => Boolean(query.keyword.trim() || query.status))

function clearFilters() {
  query.keyword = ''
  query.status = ''
  void tableRef.value?.reload()
}

function reload() {
  return tableRef.value?.reload()
}

function removeAndReload() {
  return tableRef.value?.removeAndReload()
}

defineExpose({ reload, removeAndReload, loading })
</script>

<template>
  <section class="dict-left-pane cudx-pane-card">
    <div class="cudx-pane-header">
      <!-- 字典类型 -->
      <span class="cudx-pane-title">{{ t('system.dict.typeListTitle') }}</span>
      <AuthPermission perm="sys:dict:create">
        <el-button type="primary" :icon="Plus" @click="emit('create')">
          <!-- 新增字典 -->
          {{ t('system.dict.createType') }}
        </el-button>
      </AuthPermission>
    </div>

    <!-- i18n(error-message): 加载字典类型列表失败 -->
    <CudxTable
      ref="tableRef"
      :request="dictApi.pageTypes"
      :query="query"
      :default-page-size="20"
      :border="false"
      :show-search-actions="false"
      pagination-layout="total, prev, pager, next"
      row-key="id"
      highlight-current-row
      :current-row-key="selectedTypeId"
      size="small"
      :error-message="t('system.dict.loadTypesFailed')"
      @loaded="(rows) => emit('loaded', rows)"
      @current-change="(row: DictTypeItem | null) => emit('select', row)"
    >
      <template #search="{ search }">
        <!-- 名称 / 编码 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('system.dict.typeSearchPlaceholder')"
          clearable
          size="small"
          style="flex: 1; min-width: 120px"
          :prefix-icon="Search"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 状态 -->
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          :placeholder="t('common.status')"
          size="small"
          style="width: 96px; flex-shrink: 0"
          @change="search"
        />
      </template>

      <template #empty>
        <el-empty
          :description="hasActiveFilter ? '未找到匹配的字典类型' : '暂无字典类型'"
          :image-size="64"
        >
          <el-button v-if="hasActiveFilter" @click="clearFilters">清除筛选</el-button>
          <AuthPermission v-else perm="sys:dict:create">
            <el-button type="primary" :icon="Plus" @click="emit('create')">
              <!-- 新增类型 -->
              {{ t('system.dict.createType') }}
            </el-button>
          </AuthPermission>
        </el-empty>
      </template>

      <!-- 字典类型 -->
      <el-table-column :label="t('system.dict.typeListTitle')" min-width="170">
        <template #default="{ row }">
          <div class="dict-type-cell">
            <div class="dict-type-top">
              <span class="dict-type-name">{{ row.dictName }}</span>
              <el-tag v-if="row.systemBuiltIn" size="small" type="info" effect="plain">
                <!-- 内置 -->
                {{ t('system.dict.builtInTag') }}
              </el-tag>
              <el-tag v-if="row.status === 'DISABLED'" size="small" type="danger" effect="plain">
                <!-- 停用 -->
                {{ t('system.dict.disabledTag') }}
              </el-tag>
            </div>
            <div class="dict-type-sub">
              <code>{{ row.dictCode }}</code>
              <!-- {count} 项 -->
              <span class="item-count">{{ t('system.dict.itemCountSuffix', { count: row.itemCount }) }}</span>
            </div>
          </div>
        </template>
      </el-table-column>

      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="120" align="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:dict:edit">
            <el-button link type="primary" size="small" :icon="Edit" @click.stop="emit('edit', row)">
              <!-- 编辑 -->
              {{ t('common.edit') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:dict:delete">
            <el-button
              link
              type="danger"
              size="small"
              :icon="Delete"
              :disabled="row.systemBuiltIn"
              @click.stop="emit('delete', row)"
            >
              <!-- 删除 -->
              {{ t('common.delete') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>
  </section>
</template>

<style scoped>
.dict-left-pane {
  width: 348px;
  min-width: 320px;
  flex: 1;
  min-height: 0;
}

.dict-left-pane :deep(.el-table__row) {
  cursor: pointer;
}

.dict-left-pane :deep(tr.current-row > td.el-table__cell:first-child) {
  position: relative;
}

.dict-left-pane :deep(tr.current-row > td.el-table__cell:first-child::before) {
  content: '';
  position: absolute;
  left: 0;
  top: 6px;
  bottom: 6px;
  width: 3px;
  border-radius: 0 2px 2px 0;
  background-color: var(--el-color-primary);
}

.dict-left-pane :deep(tr.current-row .dict-type-name) {
  font-weight: 600;
  color: var(--el-color-primary);
}

.dict-type-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.dict-type-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dict-type-name {
  font-weight: 500;
  color: var(--el-text-color-primary);
}

.dict-type-sub {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.item-count {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

@media (max-width: 1024px) {
  .dict-left-pane {
    width: 100%;
    min-width: 0;
    height: 45%;
  }
}
</style>

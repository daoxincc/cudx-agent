<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh, Search } from '@element-plus/icons-vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import TypeForm from './TypeForm.vue'
import ItemForm from './ItemForm.vue'
import { dictApi, type DictItemEntity, type DictTypeItem } from '../../../api/dict'
import { useDictStore } from '../../../stores/dict'
import { showApiError } from '../../../utils/http'

defineOptions({ name: 'SystemDictsView' })

const dictStore = useDictStore()

const typeTableRef = ref<InstanceType<typeof CudxTable<DictTypeItem>> | null>(null)
const itemTableRef = ref<InstanceType<typeof CudxTable<DictItemEntity>> | null>(null)
const typeFormRef = ref<InstanceType<typeof TypeForm> | null>(null)
const itemFormRef = ref<InstanceType<typeof ItemForm> | null>(null)

const refreshingCache = ref(false)
const selectedType = ref<DictTypeItem | null>(null)
const pendingSelectCode = ref<string | undefined>(undefined)

const typeQuery = reactive({
  keyword: '',
  status: ''
})

const itemQuery = reactive({
  keyword: '',
  status: ''
})

async function fetchDictItems(params: { keyword?: string; status?: string }) {
  if (!selectedType.value) return []
  return dictApi.listItems(selectedType.value.dictCode, {
    keyword: params.keyword || undefined,
    status: params.status || undefined
  })
}

function handleTypesLoaded(rows: DictTypeItem[]) {
  const targetCode = pendingSelectCode.value ?? selectedType.value?.dictCode
  pendingSelectCode.value = undefined
  const matched = targetCode ? rows.find((t) => t.dictCode === targetCode) : undefined
  if (matched) {
    selectedType.value = matched
    void itemTableRef.value?.reload()
  } else if (rows.length > 0) {
    selectedType.value = rows[0]
    void itemTableRef.value?.reload()
  } else {
    selectedType.value = null
    void itemTableRef.value?.reload()
  }
}

function onSelectType(row: DictTypeItem | null) {
  if (!row || selectedType.value?.id === row.id) return
  selectedType.value = row
  itemQuery.keyword = ''
  itemQuery.status = ''
  void itemTableRef.value?.reload()
}

function onTypeSubmitted(dictCode: string) {
  pendingSelectCode.value = dictCode
  void typeTableRef.value?.reload()
}

function onItemSubmitted(dictCode: string) {
  pendingSelectCode.value = dictCode
  void typeTableRef.value?.reload()
}

function openCreateItem() {
  if (!selectedType.value) {
    ElMessage.warning('请先在左侧选择一个字典类型')
    return
  }
  const currentItems = itemTableRef.value?.data || []
  const nextSort =
    currentItems.length > 0
      ? Math.max(...currentItems.map((i) => i.sortOrder || 0)) + 10
      : 10
  itemFormRef.value?.openCreate(selectedType.value, nextSort)
}

function openEditItem(row: DictItemEntity) {
  if (!selectedType.value) return
  itemFormRef.value?.openEdit(selectedType.value, row)
}

async function onDeleteType(row: DictTypeItem) {
  if (row.systemBuiltIn) {
    ElMessage.warning('系统内置字典禁止删除')
    return
  }
  const hasItems = (row.itemCount || 0) > 0
  const message = hasItems
    ? `字典「${row.dictName} (${row.dictCode})」下共有 ${row.itemCount} 个字典项，删除该字典类型将同时级联逻辑删除其下全部 ${row.itemCount} 个字典项，确认继续吗？`
    : `确认删除字典类型「${row.dictName} (${row.dictCode})」吗？`
  try {
    await ElMessageBox.confirm(message, '级联删除确认', {
      type: 'warning',
      confirmButtonText: hasItems ? '确认级联删除' : '确认删除',
      cancelButtonText: '取消'
    })
    const deletedItems = await dictApi.deleteType(row.id)
    dictStore.invalidate(row.dictCode)
    ElMessage.success(
      deletedItems > 0
        ? `已删除字典「${row.dictName}」，并级联删除 ${deletedItems} 个字典项`
        : `已删除字典「${row.dictName}」`
    )
    if (selectedType.value?.id === row.id) {
      selectedType.value = null
    }
    await typeTableRef.value?.removeAndReload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') {
      showApiError(e, '删除字典类型失败')
    }
  }
}

async function onDeleteItem(row: DictItemEntity) {
  try {
    await ElMessageBox.confirm(`确认删除字典项「${row.itemLabel} (${row.itemValue})」吗？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    })
    await dictApi.deleteItem(row.id)
    dictStore.invalidate(row.dictCode)
    ElMessage.success('字典项删除成功')
    pendingSelectCode.value = selectedType.value?.dictCode
    await typeTableRef.value?.reload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') {
      showApiError(e, '删除字典项失败')
    }
  }
}

async function onRefreshCache() {
  refreshingCache.value = true
  try {
    const count = await dictApi.refreshCache()
    dictStore.invalidate()
    ElMessage.success(`字典缓存已刷新，共预热 ${count} 个启用字典类型`)
  } catch (e: any) {
    showApiError(e, '刷新字典缓存失败')
  } finally {
    refreshingCache.value = false
  }
}

function resolveTagType(val?: string) {
  if (val === 'primary' || val === 'success' || val === 'warning' || val === 'danger' || val === 'info') {
    return val
  }
  return undefined
}
</script>

<template>
  <CudxPage title="字典管理" subtitle="统一维护平台业务枚举字典与数据项，自动同步缓存并驱动全局字典组件">
    <template #actions>
      <AuthPermission perm="sys:dict:refresh">
        <el-button :icon="Refresh" :loading="refreshingCache" @click="onRefreshCache">刷新缓存</el-button>
      </AuthPermission>
      <el-button
        :icon="Refresh"
        :loading="typeTableRef?.loading || itemTableRef?.loading"
        @click="typeTableRef?.reload()"
      >
        刷新列表
      </el-button>
    </template>

    <div class="dict-split-container">
      <!-- 左侧：字典类型列表 -->
      <section class="dict-left-pane">
        <div class="pane-header">
          <span class="pane-title">字典类型</span>
          <AuthPermission perm="sys:dict:create">
            <el-button type="primary" size="small" :icon="Plus" @click="typeFormRef?.openCreate()">
              新增类型
            </el-button>
          </AuthPermission>
        </div>

        <CudxTable
          ref="typeTableRef"
          :request="dictApi.pageTypes"
          :query="typeQuery"
          :default-page-size="20"
          :border="false"
          :show-search-actions="false"
          pagination-layout="total, prev, pager, next"
          row-key="id"
          highlight-current-row
          :current-row-key="selectedType?.id"
          size="small"
          error-message="加载字典类型列表失败"
          @loaded="handleTypesLoaded"
          @current-change="onSelectType"
        >
          <template #search="{ search }">
            <el-input
              v-model="typeQuery.keyword"
              placeholder="名称 / 编码"
              clearable
              size="small"
              style="flex: 1; min-width: 120px"
              :prefix-icon="Search"
              @keyup.enter="search"
              @clear="search"
            />
            <el-select
              v-model="typeQuery.status"
              placeholder="状态"
              clearable
              size="small"
              style="width: 96px; flex-shrink: 0"
              @change="search"
            >
              <el-option label="启用" value="ACTIVE" />
              <el-option label="停用" value="DISABLED" />
            </el-select>
          </template>

          <el-table-column label="字典类型" min-width="170">
            <template #default="{ row }">
              <div class="dict-type-cell">
                <div class="dict-type-top">
                  <span class="dict-type-name">{{ row.dictName }}</span>
                  <el-tag v-if="row.systemBuiltIn" size="small" type="info" effect="plain">内置</el-tag>
                  <el-tag
                    v-if="row.status === 'DISABLED'"
                    size="small"
                    type="danger"
                    effect="plain"
                  >
                    停用
                  </el-tag>
                </div>
                <div class="dict-type-sub">
                  <code>{{ row.dictCode }}</code>
                  <span class="item-count">{{ row.itemCount }} 项</span>
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="120" align="right">
            <template #default="{ row }">
              <AuthPermission perm="sys:dict:edit">
                <el-button
                  link
                  type="primary"
                  size="small"
                  :icon="Edit"
                  @click.stop="typeFormRef?.openEdit(row)"
                >
                  编辑
                </el-button>
              </AuthPermission>
              <AuthPermission perm="sys:dict:delete">
                <el-button
                  link
                  type="danger"
                  size="small"
                  :icon="Delete"
                  :disabled="row.systemBuiltIn"
                  @click.stop="onDeleteType(row)"
                >
                  删除
                </el-button>
              </AuthPermission>
            </template>
          </el-table-column>
        </CudxTable>
      </section>

      <!-- 右侧：当前选中字典的数据项 -->
      <section class="dict-right-pane">
        <div class="pane-header">
          <div class="right-title-group">
            <span class="pane-title">
              {{ selectedType ? `${selectedType.dictName} — 字典数据项` : '字典数据项' }}
            </span>
            <el-tag v-if="selectedType" size="small" type="info" effect="plain">
              {{ selectedType.dictCode }}
            </el-tag>
            <el-tag
              v-if="selectedType"
              size="small"
              :type="selectedType.status === 'ACTIVE' ? 'success' : 'danger'"
            >
              {{ selectedType.status === 'ACTIVE' ? '启用' : '停用' }}
            </el-tag>
          </div>
          <AuthPermission perm="sys:dict:create">
            <el-button
              type="primary"
              size="small"
              :icon="Plus"
              :disabled="!selectedType"
              @click="openCreateItem"
            >
              新增字典项
            </el-button>
          </AuthPermission>
        </div>

        <CudxTable
          ref="itemTableRef"
          :request="fetchDictItems"
          :query="itemQuery"
          :pagination="false"
          :auto-load="false"
          row-key="id"
          error-message="加载字典项列表失败"
        >
          <template #search="{ search }">
            <el-input
              v-model="itemQuery.keyword"
              placeholder="搜索标签 / 键值"
              clearable
              style="width: 220px"
              :prefix-icon="Search"
              :disabled="!selectedType"
              @keyup.enter="search"
              @clear="search"
            />
            <el-select
              v-model="itemQuery.status"
              placeholder="状态"
              clearable
              style="width: 110px"
              :disabled="!selectedType"
              @change="search"
            >
              <el-option label="启用" value="ACTIVE" />
              <el-option label="停用" value="DISABLED" />
            </el-select>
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
              <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'danger'" size="small">
                {{ row.status === 'ACTIVE' ? '启用' : '停用' }}
              </el-tag>
            </template>
          </el-table-column>

          <el-table-column prop="remark" label="备注" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">
              {{ row.remark || '-' }}
            </template>
          </el-table-column>

          <el-table-column label="操作" width="145" fixed="right" align="center">
            <template #default="{ row }">
              <AuthPermission perm="sys:dict:edit">
                <el-button link type="primary" :icon="Edit" @click="openEditItem(row)">编辑</el-button>
              </AuthPermission>
              <AuthPermission perm="sys:dict:delete">
                <el-button link type="danger" :icon="Delete" @click="onDeleteItem(row)">删除</el-button>
              </AuthPermission>
            </template>
          </el-table-column>
        </CudxTable>
      </section>
    </div>

    <TypeForm ref="typeFormRef" @submitted="onTypeSubmitted" />
    <ItemForm ref="itemFormRef" @submitted="onItemSubmitted" />
  </CudxPage>
</template>

<style scoped>
.dict-split-container {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 16px;
  overflow: hidden;
}

.dict-left-pane {
  width: 400px;
  min-width: 340px;
  flex-shrink: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 12px;
  overflow: hidden;
}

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
  font-size: 11px;
  color: var(--el-text-color-placeholder);
}

@media (max-width: 1024px) {
  .dict-split-container {
    flex-direction: column;
  }

  .dict-left-pane {
    width: 100%;
    min-width: 0;
    height: 45%;
  }
}
</style>

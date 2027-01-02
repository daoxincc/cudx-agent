<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { Plus, Search } from '@element-plus/icons-vue'
import { dictApi, type DictItemEntity, type DictTypeItem } from '@/api/dict'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'

const props = defineProps<{
  selectedType: DictTypeItem | null
}>()

const emit = defineEmits<{
  create: [nextSort: number]
  createType: []
  edit: [row: DictItemEntity]
  delete: [row: DictItemEntity]
}>()

useDict('sys_common_status')
const { t } = useI18n()
const tableRef = ref<CudxTableInstance<DictItemEntity> | null>(null)
const query = reactive({ keyword: '', status: '' })

const loading = computed(() => Boolean(tableRef.value?.loading))
const hasActiveFilter = computed(() => Boolean(query.keyword.trim() || query.status))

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

function clearFilters() {
  query.keyword = ''
  query.status = ''
  void tableRef.value?.reload()
}

function resolveTagType(val?: string) {
  if (val === 'primary' || val === 'success' || val === 'warning' || val === 'danger' || val === 'info') {
    return val
  }
  return undefined
}

async function reload(resetFilter = false) {
  if (resetFilter) {
    query.keyword = ''
    query.status = ''
  }
  await nextTick()
  return tableRef.value?.reload()
}

// 监听选中字典类型变化：在 props 同步且 DOM 更新后自动加载对应字典项，避免父组件同步调用 reload 读到旧 props
watch(
  () => props.selectedType?.dictCode,
  (nextCode, prevCode) => {
    if (!nextCode && !prevCode) return
    void reload(Boolean(nextCode))
  },
  { flush: 'post', immediate: true }
)

defineExpose({ reload, loading })
</script>

<template>
  <section class="dict-right-pane cudx-pane-card">
    <div class="cudx-pane-header">
      <div class="right-title-group">
        <div class="cudx-row">
          <span class="cudx-pane-title">
            <!-- {name} · 字典项 / 字典数据项 -->
            {{
              selectedType
                ? `${selectedType.dictName} · 字典项`
                : t('system.dict.itemListTitle')
            }}
          </span>
          <BizDictTag v-if="selectedType" code="sys_common_status" :value="selectedType.status" />
          <el-tag v-if="selectedType?.systemBuiltIn" size="small" type="info" effect="plain">
            <!-- 内置 -->
            {{ t('system.dict.builtInTag') }}
          </el-tag>
        </div>
        <div v-if="selectedType" class="right-subtitle">
          <CudxCopyText :text="selectedType.dictCode" label="字典编码" :code-badge="true" />
          <span v-if="selectedType.systemBuiltIn" class="built-in-hint">内置类型编码不可修改或删除</span>
        </div>
      </div>
      <AuthPermission perm="sys:dict:create">
        <el-button
          type="primary"
          :icon="Plus"
          :disabled="!selectedType"
          @click="handleCreate"
        >
          <!-- 新增字典项 -->
          {{ t('system.dict.createItem') }}
        </el-button>
      </AuthPermission>
    </div>

    <!-- i18n(error-message): 加载字典项列表失败 -->
    <CudxTable
      ref="tableRef"
      class="dict-item-table"
      :request="fetchItems"
      :query="query"
      :pagination="false"
      :auto-load="false"
      row-key="id"
      :error-message="t('system.dict.loadItemsFailed')"
    >
      <template #search="{ search }">
        <!-- 搜索标签 / 键值 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('system.dict.itemSearchPlaceholder')"
          clearable
          style="width: 220px"
          :prefix-icon="Search"
          :disabled="!selectedType"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 状态 -->
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          :placeholder="t('common.status')"
          style="width: 110px"
          :disabled="!selectedType"
          @change="search"
        />
      </template>

      <template #empty>
        <el-empty
          v-if="!selectedType"
          :description="t('system.dict.itemEmptySelectHint')"
          :image-size="72"
        >
          <AuthPermission perm="sys:dict:create">
            <el-button type="primary" :icon="Plus" @click="emit('createType')">
              <!-- 新增类型 -->
              {{ t('system.dict.createType') }}
            </el-button>
          </AuthPermission>
        </el-empty>
        <el-empty
          v-else-if="hasActiveFilter"
          description="当前筛选条件下暂无匹配的字典项"
          :image-size="72"
        >
          <el-button @click="clearFilters">清除筛选</el-button>
        </el-empty>
        <el-empty
          v-else
          :description="t('system.dict.itemEmptyNoData')"
          :image-size="72"
        >
          <AuthPermission perm="sys:dict:create">
            <el-button type="primary" :icon="Plus" @click="handleCreate">
              <!-- 新增字典项 -->
              {{ t('system.dict.createItem') }}
            </el-button>
          </AuthPermission>
        </el-empty>
      </template>

      <!-- 字典标签 -->
      <el-table-column prop="itemLabel" :label="t('system.dict.itemLabel')" min-width="140">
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

      <!-- 字典键值 -->
      <el-table-column prop="itemValue" :label="t('system.dict.itemValue')" min-width="145">
        <template #default="{ row }">
          <CudxCopyText :text="row.itemValue" label="字典键值" :ellipsis="true" max-width="140px" />
        </template>
      </el-table-column>

      <!-- 状态 -->
      <el-table-column prop="status" :label="t('common.status')" width="88" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>

      <!-- 排序 -->
      <el-table-column prop="sortOrder" :label="t('system.menu.sortOrder')" width="75" align="right" />

      <!-- 默认项 -->
      <el-table-column prop="isDefault" :label="t('system.dict.isDefault')" width="85" align="center">
        <template #default="{ row }">
          <el-tag v-if="row.isDefault" size="small" type="primary" effect="plain">
            <!-- 默认 -->
            {{ t('system.dict.defaultTag') }}
          </el-tag>
          <span v-else style="color: var(--el-text-color-placeholder)">-</span>
        </template>
      </el-table-column>

      <!-- 备注 -->
      <el-table-column prop="remark" :label="t('common.remark')" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.remark || '-' }}</template>
      </el-table-column>

      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="145" fixed="right" align="center">
        <template #default="{ row }">
          <CudxLinkButton preset="edit" perm="sys:dict:edit" :disabled="loading" @click="emit('edit', row)">
            <!-- 编辑 -->
            {{ t('common.edit') }}
          </CudxLinkButton>
          <CudxLinkButton preset="delete" perm="sys:dict:delete" :disabled="loading" @click="emit('delete', row)">
            <!-- 删除 -->
            {{ t('common.delete') }}
          </CudxLinkButton>
        </template>
      </el-table-column>
    </CudxTable>
  </section>
</template>

<style scoped>
.dict-right-pane {
  flex: 1;
  min-width: 0;
}

.right-title-group {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.right-subtitle {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 12px;
  line-height: 18px;
  color: var(--el-text-color-secondary);
}

.built-in-hint {
  color: var(--el-text-color-secondary);
}

.dict-item-table :deep(.el-table__row) {
  height: 46px;
}

.dict-item-table :deep(.el-table__cell) {
  font-size: 14px;
}
</style>

<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, ref, shallowRef } from 'vue'
import { useWindowSize } from '@vueuse/core'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Refresh } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxSplitLayout from '@/components/CudxSplitLayout.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import TypeForm from './TypeForm.vue'
import ItemForm from './ItemForm.vue'
import DictTypePane from './DictTypePane.vue'
import DictItemPane from './DictItemPane.vue'
import { dictApi, type DictItemEntity, type DictTypeItem } from '@/api/dict'
import { useDictStore } from '@/stores/dict'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'SystemDictsView' })

const { t } = useI18n()
const dictStore = useDictStore()
const { width: viewportWidth } = useWindowSize()
const isNarrow = computed(() => viewportWidth.value <= 960)

const typePaneRef = ref<InstanceType<typeof DictTypePane> | null>(null)
const itemPaneRef = ref<InstanceType<typeof DictItemPane> | null>(null)
const typeFormRef = ref<InstanceType<typeof TypeForm> | null>(null)
const itemFormRef = ref<InstanceType<typeof ItemForm> | null>(null)

const refreshingCache = shallowRef(false)
const refreshingList = shallowRef(false)
const loadedTypes = ref<DictTypeItem[]>([])
const selectedType = ref<DictTypeItem | null>(null)
const pendingSelectCode = shallowRef<string | undefined>(undefined)

function handleTypesLoaded(rows: DictTypeItem[]) {
  loadedTypes.value = rows
  const prevCode = selectedType.value?.dictCode
  const targetCode = pendingSelectCode.value ?? prevCode
  pendingSelectCode.value = undefined
  const matched = targetCode ? rows.find((item) => item.dictCode === targetCode) : undefined
  const nextType = matched ?? (rows.length > 0 ? rows[0] : null)
  selectedType.value = nextType
  // 若选中字典类型编码未变（如原地刷新列表或增删改当前类型下的字典项），显式刷新右侧字典项并保留筛选条件；
  // 若选中类型发生变化（含初始化默认选中、切换类型或列表清空），由 DictItemPane 内部 watch 在 props 同步后自动刷新。
  if (nextType && prevCode === nextType.dictCode) {
    void itemPaneRef.value?.reload()
  }
}

function onSelectType(row: DictTypeItem | null) {
  if (!row || selectedType.value?.id === row.id) return
  selectedType.value = row
}

function onSelectTypeById(typeId: string) {
  const target = loadedTypes.value.find((item) => item.id === typeId) ?? null
  onSelectType(target)
}

function onSubmitted(dictCode: string) {
  pendingSelectCode.value = dictCode
  void typePaneRef.value?.reload()
}

function openCreateItem(nextSort: number) {
  if (!selectedType.value) {
    ElMessage.warning('请先在左侧选择一个字典类型')
    return
  }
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
  const itemCount = typeof row.itemCount === 'number' ? row.itemCount : null
  const hasKnownItems = itemCount !== null && itemCount > 0
  const title = `删除字典类型「${row.dictName}」？`
  const message = hasKnownItems
    ? `将同时删除此类型下的 ${itemCount} 个字典项，删除后不可恢复。`
    : itemCount === 0
      ? `确认删除字典类型「${row.dictName} (${row.dictCode})」？`
      : `将同时删除此类型下的关联字典项，删除后不可恢复。`
  const confirmText = hasKnownItems ? `删除类型及 ${itemCount} 个字典项` : '确认删除'
  try {
    await ElMessageBox.confirm(message, title, {
      type: 'warning',
      confirmButtonText: confirmText,
      cancelButtonText: '取消',
      confirmButtonClass: 'el-button--danger',
      autofocus: false
    })
    const deletedItems = await dictApi.deleteType(row.id)
    dictStore.invalidate(row.dictCode)
    ElMessage.success(
      deletedItems > 0
        ? `已删除字典类型「${row.dictName}」，并同步删除 ${deletedItems} 个字典项`
        : `已删除字典类型「${row.dictName}」`
    )
    if (selectedType.value?.id === row.id) {
      selectedType.value = null
    }
    await typePaneRef.value?.removeAndReload()
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') showApiError(e, '删除字典类型失败')
  }
}

async function onDeleteItem(row: DictItemEntity) {
  try {
    await ElMessageBox.confirm(
      `确认删除字典项「${row.itemLabel} (${row.itemValue})」？`,
      '删除字典项',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
        autofocus: false
      }
    )
    await dictApi.deleteItem(row.id)
    dictStore.invalidate(row.dictCode)
    ElMessage.success(`已删除字典项「${row.itemLabel}」`)
    pendingSelectCode.value = selectedType.value?.dictCode
    await typePaneRef.value?.reload()
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') showApiError(e, '删除字典项失败')
  }
}

async function onRefreshList() {
  refreshingList.value = true
  try {
    await typePaneRef.value?.reload()
    ElMessage.success('字典列表已刷新')
  } finally {
    refreshingList.value = false
  }
}

async function onRefreshCache() {
  refreshingCache.value = true
  try {
    const count = await dictApi.refreshCache()
    dictStore.invalidate()
    ElMessage.success(`字典缓存已刷新，共预热 ${count} 个启用字典类型`)
  } catch (e: unknown) {
    showApiError(e, '刷新字典缓存失败')
  } finally {
    refreshingCache.value = false
  }
}
</script>

<template>
  <!-- 数据字典管理 / 统一维护平台业务枚举字典与多语言展示标签 -->
  <CudxPage :title="t('system.dict.title')" :subtitle="t('system.dict.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:dict:refresh">
        <el-button :icon="Refresh" :loading="refreshingCache" @click="onRefreshCache">
          <!-- 刷新字典缓存 -->
          {{ t('system.dict.refreshCache') }}
        </el-button>
      </AuthPermission>
      <el-button
        :icon="Refresh"
        :loading="refreshingList || typePaneRef?.loading || itemPaneRef?.loading"
        @click="onRefreshList"
      >
        <!-- 刷新列表 -->
        {{ t('common.refresh') }}
      </el-button>
    </template>

    <!-- 窄屏下将左栏收为顶部字典类型选择器，优先保证右表关键列可读 -->
    <div v-if="isNarrow" class="dict-narrow-selector">
      <el-select
        :model-value="selectedType?.id"
        filterable
        placeholder="选择字典类型"
        style="flex: 1; min-width: 0"
        @update:model-value="onSelectTypeById"
      >
        <el-option
          v-for="item in loadedTypes"
          :key="item.id"
          :label="`${item.dictName} (${item.dictCode})`"
          :value="item.id"
        />
      </el-select>
      <AuthPermission perm="sys:dict:create">
        <el-button type="primary" :icon="Plus" @click="typeFormRef?.openCreate()">
          <!-- 新增类型 -->
          {{ t('system.dict.createType') }}
        </el-button>
      </AuthPermission>
    </div>

    <CudxSplitLayout gap="16px">
      <template #aside>
        <div v-show="!isNarrow" class="dict-aside-wrap">
          <DictTypePane
            ref="typePaneRef"
            :selected-type-id="selectedType?.id"
            @loaded="handleTypesLoaded"
            @select="onSelectType"
            @create="typeFormRef?.openCreate()"
            @edit="(row) => typeFormRef?.openEdit(row)"
            @delete="onDeleteType"
          />
        </div>
      </template>

      <DictItemPane
        ref="itemPaneRef"
        :selected-type="selectedType"
        @create="openCreateItem"
        @create-type="typeFormRef?.openCreate()"
        @edit="openEditItem"
        @delete="onDeleteItem"
      />
    </CudxSplitLayout>

    <TypeForm ref="typeFormRef" @submitted="onSubmitted" />
    <ItemForm ref="itemFormRef" @submitted="onSubmitted" />
  </CudxPage>
</template>

<style scoped>
.dict-aside-wrap {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.dict-narrow-selector {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
</style>

<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { ref, shallowRef } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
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

const dictStore = useDictStore()

const typePaneRef = ref<InstanceType<typeof DictTypePane> | null>(null)
const itemPaneRef = ref<InstanceType<typeof DictItemPane> | null>(null)
const typeFormRef = ref<InstanceType<typeof TypeForm> | null>(null)
const itemFormRef = ref<InstanceType<typeof ItemForm> | null>(null)

const refreshingCache = shallowRef(false)
const selectedType = ref<DictTypeItem | null>(null)
const pendingSelectCode = shallowRef<string | undefined>(undefined)

function handleTypesLoaded(rows: DictTypeItem[]) {
  const targetCode = pendingSelectCode.value ?? selectedType.value?.dictCode
  pendingSelectCode.value = undefined
  const matched = targetCode ? rows.find((t) => t.dictCode === targetCode) : undefined
  if (matched) {
    selectedType.value = matched
  } else if (rows.length > 0) {
    selectedType.value = rows[0]
  } else {
    selectedType.value = null
  }
  void itemPaneRef.value?.reload()
}

function onSelectType(row: DictTypeItem | null) {
  if (!row || selectedType.value?.id === row.id) return
  selectedType.value = row
  void itemPaneRef.value?.reload(true)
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
    await typePaneRef.value?.removeAndReload()
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') showApiError(e, '删除字典类型失败')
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
    await typePaneRef.value?.reload()
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') showApiError(e, '删除字典项失败')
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
const { t } = useI18n()
</script>

<template>
  <!-- 数据字典管理 / 统一维护平台业务枚举字典与多语言展示标签 -->
  <CudxPage :title="t('system.dict.title')" :subtitle="t('system.dict.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:dict:refresh">
        <el-button :icon="Refresh" :loading="refreshingCache" @click="onRefreshCache">
          <!-- 刷新缓存 -->
          {{ t('system.dict.refreshCache') }}
        </el-button>
      </AuthPermission>
      <el-button
        :icon="Refresh"
        :loading="typePaneRef?.loading || itemPaneRef?.loading"
        @click="typePaneRef?.reload()"
      >
        <!-- 刷新 -->
        {{ t('common.refresh') }}
      </el-button>
    </template>

    <CudxSplitLayout gap="16px">
      <template #aside>
        <DictTypePane
          ref="typePaneRef"
          :selected-type-id="selectedType?.id"
          @loaded="handleTypesLoaded"
          @select="onSelectType"
          @create="typeFormRef?.openCreate()"
          @edit="(row) => typeFormRef?.openEdit(row)"
          @delete="onDeleteType"
        />
      </template>

      <DictItemPane
        ref="itemPaneRef"
        :selected-type="selectedType"
        @create="openCreateItem"
        @edit="openEditItem"
        @delete="onDeleteItem"
      />
    </CudxSplitLayout>

    <TypeForm ref="typeFormRef" @submitted="onSubmitted" />
    <ItemForm ref="itemFormRef" @submitted="onSubmitted" />
  </CudxPage>
</template>

<script lang="ts">
import type { ComputedRef, Ref } from 'vue'
import type { TableInstance } from 'element-plus'
import type { PageResult } from '@/utils/http'

export interface CudxTableTreeProps {
  children?: string
  hasChildren?: string
  checkStrictly?: boolean
}

export type CudxTableRequest<R = any> = (params: any) => Promise<PageResult<R> | R[]>

/**
 * {@code CudxTable} 泛型组件暴露实例类型（替代 TypeScript 不支持的 {@code CudxTableInstance<T>}）。
 */
export interface CudxTableInstance<T extends Record<string, any> = Record<string, any>> {
  tableRef: Ref<TableInstance | null>
  loading: ComputedRef<boolean>
  data: ComputedRef<T[]>
  total: ComputedRef<number>
  reload: (resetPage?: boolean) => Promise<void>
  search: () => Promise<void>
  reset: () => Promise<void>
  removeAndReload: (deletedCount?: number) => Promise<void>
}
</script>

<script setup lang="ts" generic="T extends Record<string, any> = Record<string, any>">
import { computed, inject, onMounted, ref, useSlots, watch } from 'vue'
import { i18n } from '@/locales'
import { showApiError } from '@/utils/http'
import { DICT_READY_INJECTION_KEY } from '@/composables/useDict'
import { useDictStore } from '@/stores/dict'

defineOptions({
  name: 'CudxTable',
  inheritAttrs: false
})

const props = withDefaults(
  defineProps<{
    /** 受控模式直接传入数据（与 request 二选一） */
    data?: T[]
    /** 托管模式查询方法：组件自动拼接 query 与分页参数并管理 loading/分页状态 */
    request?: CudxTableRequest<T>
    /** 业务检索条件对象（仅需维护业务字段，无需包含 pageNum/pageSize） */
    query?: Record<string, any>
    /** 挂载时是否自动调用 request */
    autoLoad?: boolean
    /** 受控 loading（托管模式下组件内部自动管理） */
    loading?: boolean
    border?: boolean
    height?: string | number
    rowKey?: string | ((row: T) => string)
    /** 是否开启分页（tree 模式默认自动关闭分页） */
    pagination?: boolean
    /** 显式标记树形表格；若 pagination=false 且返回数据含 children 字段也会自动识别 */
    tree?: boolean
    treeProps?: CudxTableTreeProps
    defaultExpandAll?: boolean
    /** 分页受控参数（托管模式下无需传入） */
    total?: number
    pageNum?: number
    pageSize?: number
    defaultPageSize?: number
    pageSizes?: number[]
    paginationLayout?: string
    /** 检索栏右侧默认查询/重置按钮 */
    showSearchActions?: boolean
    searchText?: string
    resetText?: string
    /** 托管请求失败时自动弹窗提示 */
    autoToastError?: boolean
    errorMessage?: string
    /** 可选：本表格依赖的字典编码列表（也可由所在页面调用 useDict 自动注入），加载数据时并行等待就绪 */
    dictCodes?: string[]
  }>(),
  {
    data: undefined,
    request: undefined,
    query: undefined,
    autoLoad: true,
    loading: false,
    border: true,
    height: '100%',
    rowKey: undefined,
    pagination: true,
    tree: false,
    treeProps: undefined,
    defaultExpandAll: true,
    total: 0,
    pageNum: 1,
    pageSize: undefined,
    defaultPageSize: 10,
    pageSizes: () => [10, 20, 50, 100],
    paginationLayout: 'total, sizes, prev, pager, next, jumper',
    showSearchActions: true,
    searchText: '',
    resetText: '',
    autoToastError: true,
    errorMessage: '',
    dictCodes: undefined
  }
)

// 查询
const resolvedSearchText = computed(() => props.searchText || i18n.global.t('common.search'))
// 重置
const resolvedResetText = computed(() => props.resetText || i18n.global.t('common.reset'))
// 加载列表失败
const resolvedErrorMessage = computed(() => props.errorMessage || i18n.global.t('common.loadListFailed'))

const emit = defineEmits<{
  (e: 'update:pageNum', val: number): void
  (e: 'update:pageSize', val: number): void
  (e: 'search'): void
  (e: 'reset'): void
  (e: 'page-change', pageNum: number): void
  (e: 'size-change', pageSize: number): void
  (e: 'change', payload: { pageNum: number; pageSize: number }): void
  (e: 'loaded', data: T[], total: number): void
  (e: 'error', err: unknown): void
}>()

const slots = useSlots()
const tableRef = ref<TableInstance | null>(null)
const dictStore = useDictStore()
const injectedDictReady = inject(DICT_READY_INJECTION_KEY, null)

function waitDictReady(): Promise<void> {
  const tasks: Promise<unknown>[] = []
  if (injectedDictReady) {
    tasks.push(injectedDictReady().catch(() => undefined))
  }
  if (props.dictCodes && props.dictCodes.length > 0) {
    tasks.push(dictStore.ensureDicts(props.dictCodes).catch(() => undefined))
  }
  if (tasks.length === 0) return Promise.resolve()
  return Promise.all(tasks).then(() => undefined)
}

const isManaged = computed(() => typeof props.request === 'function')
const enablePagination = computed(() => props.pagination && !props.tree)

const innerLoading = ref(false)
const innerData = ref<T[]>([])
const innerTotal = ref(0)
const innerPageNum = ref(props.pageNum)
const innerPageSize = ref(props.pageSize ?? props.defaultPageSize)

// 挂载时记录 query 初始快照，用于重置时自动还原业务查询条件
let initialQuerySnapshot: Record<string, any> | null = null
let requestSeq = 0

function cloneValue<V>(val: V): V {
  if (val === null || val === undefined || typeof val !== 'object') return val
  if (val instanceof Date) return new Date(val.getTime()) as unknown as V
  if (Array.isArray(val)) return val.map((item) => cloneValue(item)) as unknown as V
  const out: Record<string, any> = {}
  for (const [k, v] of Object.entries(val)) {
    out[k] = cloneValue(v)
  }
  return out as V
}

watch(
  () => props.pageNum,
  (val) => {
    if (!isManaged.value) innerPageNum.value = val
  }
)

watch(
  () => props.pageSize,
  (val) => {
    if (!isManaged.value && val !== undefined) innerPageSize.value = val
  }
)

const resolvedLoading = computed(() => (isManaged.value ? innerLoading.value : props.loading))
const resolvedData = computed<T[]>(() => (isManaged.value ? (innerData.value as T[]) : props.data ?? []))
const resolvedTotal = computed(() => (isManaged.value ? innerTotal.value : props.total))
const resolvedPageNum = computed(() => (isManaged.value ? innerPageNum.value : props.pageNum))
const resolvedPageSize = computed(() =>
  isManaged.value ? innerPageSize.value : props.pageSize ?? props.defaultPageSize
)

const childrenField = computed(() => props.treeProps?.children || 'children')

const isTreeMode = computed(() => {
  if (props.tree) return true
  if (enablePagination.value) return false
  return resolvedData.value.some((row) => Array.isArray(row?.[childrenField.value]))
})

const resolvedRowKey = computed(() => {
  if (props.rowKey !== undefined) return props.rowKey
  return isTreeMode.value ? 'id' : undefined
})

const resolvedTreeProps = computed<CudxTableTreeProps | undefined>(() => {
  if (!isTreeMode.value) return props.treeProps
  return {
    children: 'children',
    hasChildren: 'hasChildren',
    ...props.treeProps
  }
})

const resolvedDefaultExpandAll = computed(() => (isTreeMode.value ? props.defaultExpandAll : false))

function isPageResult(res: unknown): res is PageResult<T> {
  return !!res && typeof res === 'object' && Array.isArray((res as PageResult<T>).records)
}

function buildRequestParams() {
  const baseParams: Record<string, any> = props.query ? { ...props.query } : {}
  if (enablePagination.value) {
    baseParams.pageNum = innerPageNum.value
    baseParams.pageSize = innerPageSize.value
  }
  return baseParams
}

async function fetchData() {
  if (!props.request) return
  const seq = ++requestSeq
  innerLoading.value = true
  try {
    const [res] = await Promise.all([props.request(buildRequestParams()), waitDictReady()])
    if (seq !== requestSeq) return
    if (isPageResult(res)) {
      innerData.value = res.records || []
      innerTotal.value = typeof res.total === 'number' ? res.total : innerData.value.length
    } else if (Array.isArray(res)) {
      innerData.value = res
      innerTotal.value = res.length
    } else {
      innerData.value = []
      innerTotal.value = 0
    }
    emit('loaded', innerData.value as T[], innerTotal.value)
  } catch (err: any) {
    if (seq !== requestSeq) return
    emit('error', err)
    if (props.autoToastError) {
      showApiError(err, resolvedErrorMessage.value)
    }
  } finally {
    if (seq === requestSeq) {
      innerLoading.value = false
    }
  }
}

async function reload(resetPage = false) {
  if (resetPage && enablePagination.value) {
    innerPageNum.value = 1
    emit('update:pageNum', 1)
  }
  if (isManaged.value) {
    await fetchData()
  }
}

let isEmittingSearch = false
let isEmittingReset = false

async function search() {
  if (isEmittingSearch) return
  if (enablePagination.value && resolvedPageNum.value !== 1) {
    innerPageNum.value = 1
    emit('update:pageNum', 1)
  }
  isEmittingSearch = true
  try {
    emit('search')
  } finally {
    isEmittingSearch = false
  }
  if (isManaged.value) {
    await fetchData()
  }
}

async function reset() {
  if (isEmittingReset) return
  if (props.query && initialQuerySnapshot) {
    for (const key of Object.keys(props.query)) {
      if (key in initialQuerySnapshot) {
        props.query[key] = cloneValue(initialQuerySnapshot[key])
      } else {
        delete props.query[key]
      }
    }
  }
  if (enablePagination.value) {
    innerPageNum.value = 1
    emit('update:pageNum', 1)
  }
  isEmittingReset = true
  try {
    emit('reset')
  } finally {
    isEmittingReset = false
  }
  if (isManaged.value) {
    await fetchData()
  }
}

/** 删除记录后智能刷新：若当前页数据已被删空且不是第一页，则自动回退一页 */
async function removeAndReload(deletedCount = 1) {
  if (
    enablePagination.value &&
    innerPageNum.value > 1 &&
    resolvedData.value.length <= deletedCount
  ) {
    innerPageNum.value -= 1
    emit('update:pageNum', innerPageNum.value)
  }
  await reload(false)
}

function handleCurrentChange(currentPage: number) {
  if (currentPage === resolvedPageNum.value) {
    return
  }
  innerPageNum.value = currentPage
  emit('update:pageNum', currentPage)
  emit('page-change', currentPage)
  emit('change', { pageNum: currentPage, pageSize: resolvedPageSize.value })
  if (isManaged.value) {
    void fetchData()
  }
}

function handleSizeChange(pageSize: number) {
  if (pageSize === resolvedPageSize.value) {
    return
  }
  innerPageSize.value = pageSize
  emit('update:pageSize', pageSize)
  emit('size-change', pageSize)
  if (resolvedPageNum.value !== 1) {
    innerPageNum.value = 1
    emit('update:pageNum', 1)
    emit('page-change', 1)
  }
  emit('change', { pageNum: 1, pageSize })
  if (isManaged.value) {
    void fetchData()
  }
}

onMounted(() => {
  if (props.query) {
    initialQuerySnapshot = cloneValue(props.query)
  }
  if (isManaged.value && props.autoLoad) {
    void fetchData()
  }
})

defineExpose({
  tableRef,
  loading: resolvedLoading,
  data: resolvedData,
  total: resolvedTotal,
  reload,
  search,
  reset,
  removeAndReload
})
</script>

<template>
  <div class="data-table">
    <!-- 检索条件插槽 -->
    <div v-if="slots.search" class="data-table-search">
      <div class="data-table-search-fields">
        <slot name="search" :search="search" :reset="reset" :loading="resolvedLoading" />
      </div>
      <div v-if="slots['search-actions'] || showSearchActions" class="data-table-search-actions">
        <slot name="search-actions" :search="search" :reset="reset" :loading="resolvedLoading">
          <el-button type="primary" :loading="resolvedLoading" @click="search">
            {{ resolvedSearchText }}
          </el-button>
          <el-button @click="reset">
            {{ resolvedResetText }}
          </el-button>
        </slot>
      </div>
    </div>

    <!-- 工具栏插槽（可选） -->
    <div v-if="slots.toolbar" class="data-table-toolbar">
      <slot name="toolbar" :reload="reload" :loading="resolvedLoading" />
    </div>

    <!-- 表格主体 -->
    <div class="data-table-body" :class="{ 'is-auto-height': height === '100%' }">
      <div :class="height === '100%' ? 'data-table-body-inner' : 'data-table-body-static'">
        <el-table
          ref="tableRef"
          v-loading="resolvedLoading"
          :data="resolvedData"
          :border="border"
          :height="height"
          :row-key="resolvedRowKey"
          :tree-props="resolvedTreeProps"
          :default-expand-all="resolvedDefaultExpandAll"
          v-bind="$attrs"
        >
          <slot />
          <template v-if="slots.empty" #empty>
            <slot name="empty" />
          </template>
        </el-table>
      </div>
    </div>

    <!-- 分页栏 -->
    <div v-if="enablePagination" class="data-table-pagination">
      <slot name="pagination">
        <el-pagination
          :current-page="resolvedPageNum"
          :page-size="resolvedPageSize"
          :total="resolvedTotal"
          :page-sizes="pageSizes"
          background
          :layout="paginationLayout"
          @current-change="handleCurrentChange"
          @size-change="handleSizeChange"
        />
      </slot>
    </div>
  </div>
</template>

<style scoped>
.data-table {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.data-table-search {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
  padding: 12px 14px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  flex-shrink: 0;
}

.data-table-search-fields {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  flex: 1;
  min-width: 0;
}

.data-table-search-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.data-table-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
  flex-shrink: 0;
}

.data-table-body {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.data-table-body.is-auto-height {
  position: relative;
  height: 0;
}

.data-table-body-inner {
  position: absolute;
  inset: 0;
}

.data-table-body-static {
  width: 100%;
}

.data-table-pagination {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
  flex-shrink: 0;
}
</style>

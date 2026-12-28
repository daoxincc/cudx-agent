<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { systemApi, type UserOptionItem } from '@/api/system'
import { logWarn } from '@/utils/errorLog'

defineOptions({
  name: 'BizUserSelector'
})

const props = withDefaults(
  defineProps<{
    modelValue: string | string[] | null | undefined
    multiple?: boolean
    placeholder?: string
    clearable?: boolean
    disabled?: boolean
    status?: 'ACTIVE' | 'DISABLED' | ''
    limit?: number
    /** 单选编辑回显时的初始显示名称，可避免首次渲染闪烁 UUID */
    initialLabel?: string
  }>(),
  {
    multiple: false,
    placeholder: '请选择用户（支持按姓名/账号搜索）',
    clearable: true,
    disabled: false,
    status: 'ACTIVE',
    limit: 20,
    initialLabel: ''
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: string | string[] | null): void
  (e: 'change', value: string | string[] | null, selected: UserOptionItem | UserOptionItem[] | null): void
}>()

const loading = ref(false)
const options = ref<UserOptionItem[]>([])
let debounceTimer: ReturnType<typeof setTimeout> | null = null
let requestSeq = 0

const innerValue = computed<string | string[]>({
  get() {
    if (props.multiple) {
      return Array.isArray(props.modelValue) ? props.modelValue : []
    }
    return typeof props.modelValue === 'string' ? props.modelValue : ''
  },
  set(val) {
    const normalized = props.multiple ? (Array.isArray(val) ? val : []) : val || null
    emit('update:modelValue', normalized)
    if (props.multiple) {
      const idSet = new Set(Array.isArray(normalized) ? normalized : [])
      const selectedList = options.value.filter((item) => idSet.has(item.id))
      emit('change', normalized, selectedList)
    } else {
      const selectedItem = options.value.find((item) => item.id === normalized) ?? null
      emit('change', normalized, selectedItem)
    }
  }
})

function mergeOptions(incoming: UserOptionItem[]) {
  const map = new Map<string, UserOptionItem>()
  for (const item of incoming) {
    map.set(item.id, item)
  }
  // 保留当前已选中项，防止远程搜索过滤后已选标签退化为 UUID
  const selectedIds = getSelectedIds()
  for (const existing of options.value) {
    if (selectedIds.includes(existing.id) && !map.has(existing.id)) {
      map.set(existing.id, existing)
    }
  }
  options.value = Array.from(map.values())
}

function getSelectedIds(): string[] {
  if (props.multiple) {
    return Array.isArray(props.modelValue) ? props.modelValue.filter(Boolean) : []
  }
  return typeof props.modelValue === 'string' && props.modelValue ? [props.modelValue] : []
}

async function fetchOptions(keyword = '') {
  const seq = ++requestSeq
  loading.value = true
  try {
    const list = await systemApi.listUserOptions({
      keyword,
      status: props.status,
      limit: props.limit
    })
    if (seq !== requestSeq) return
    mergeOptions(list || [])
  } catch (err: unknown) {
    logWarn('BizUserSelector', '远程检索用户选项失败', err)
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

/** 确保当前绑定的用户 ID 在 options 中有对应名称，避免回显为 UUID */
async function ensureSelectedLoaded() {
  const selectedIds = getSelectedIds()
  if (selectedIds.length === 0) return

  const existingIds = new Set(options.value.map((o) => o.id))
  const missingIds = selectedIds.filter((id) => !existingIds.has(id))
  if (missingIds.length === 0) return

  // 若单选且传入了 initialLabel，先占位避免闪烁
  if (!props.multiple && missingIds.length === 1 && props.initialLabel) {
    options.value = [
      ...options.value,
      {
        id: missingIds[0],
        username: '',
        nickname: props.initialLabel,
        status: 'ACTIVE'
      }
    ]
  }

  try {
    const fetched = await systemApi.listUserOptions({ ids: missingIds, status: '' })
    if (fetched && fetched.length > 0) {
      const map = new Map(options.value.map((item) => [item.id, item]))
      for (const item of fetched) {
        map.set(item.id, item)
      }
      options.value = Array.from(map.values())
    }
  } catch (err: unknown) {
    logWarn('BizUserSelector', '按 ID 回显已选用户信息失败，暂保留占位标签', err)
  }
}

function handleRemoteSearch(keyword: string) {
  if (debounceTimer) clearTimeout(debounceTimer)
  debounceTimer = setTimeout(() => {
    void fetchOptions(keyword)
  }, 250)
}

function handleVisibleChange(visible: boolean) {
  if (visible && options.value.length <= getSelectedIds().length) {
    void fetchOptions('')
  }
}

watch(
  () => [props.modelValue, props.initialLabel],
  () => {
    void ensureSelectedLoaded()
  },
  { immediate: true, deep: true }
)

onMounted(() => {
  void fetchOptions('')
})

onBeforeUnmount(() => {
  if (debounceTimer) clearTimeout(debounceTimer)
})
</script>

<template>
  <el-select
    v-model="innerValue"
    :multiple="multiple"
    :placeholder="placeholder"
    :clearable="clearable"
    :disabled="disabled"
    :loading="loading"
    filterable
    remote
    reserve-keyword
    :remote-method="handleRemoteSearch"
    style="width: 100%"
    @visible-change="handleVisibleChange"
  >
    <el-option
      v-for="u in options"
      :key="u.id"
      :label="u.nickname || u.username"
      :value="u.id"
    >
      <div class="user-option-row">
        <span class="user-option-name">{{ u.nickname || u.username }}</span>
        <span v-if="u.username" class="user-option-account">@{{ u.username }}</span>
      </div>
    </el-option>
  </el-select>
</template>

<style scoped>
.user-option-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.user-option-name {
  color: var(--cudx-text-heading);
  font-weight: 500;
}

.user-option-account {
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
</style>

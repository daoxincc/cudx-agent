<script setup lang="ts">
import { computed, watch } from 'vue'
import { useDictStore } from '@/stores/dict'
import type { DictOptionVO } from '@/api/dict'

defineOptions({
  name: 'BizDictSelect'
})

const props = withDefaults(
  defineProps<{
    /** 字典类型编码 */
    code: string
    /** 绑定值（单选为 string，多选为 string[]） */
    modelValue: string | string[] | null | undefined
    multiple?: boolean
    placeholder?: string
    clearable?: boolean
    filterable?: boolean
    disabled?: boolean
    /** 需单独禁用的选项值列表 */
    disabledValues?: string[]
    /** 需隐藏排除的选项值列表 */
    excludeValues?: string[]
    size?: 'large' | 'default' | 'small'
  }>(),
  {
    multiple: false,
    placeholder: '请选择',
    clearable: true,
    filterable: false,
    disabled: false,
    disabledValues: () => [],
    excludeValues: () => [],
    size: undefined
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: string | string[]): void
  (e: 'change', value: string | string[], selected: DictOptionVO | DictOptionVO[] | null): void
}>()

const dictStore = useDictStore()

watch(
  () => props.code,
  (code) => {
    if (code) {
      dictStore.ensureDict(code)
    }
  },
  { immediate: true }
)

const options = computed(() => {
  const list = dictStore.getItems(props.code)
  if (!props.excludeValues.length) return list
  const excluded = new Set(props.excludeValues)
  return list.filter((item) => !excluded.has(item.value))
})

const innerValue = computed<string | string[]>({
  get() {
    if (props.multiple) {
      return Array.isArray(props.modelValue) ? props.modelValue : []
    }
    return typeof props.modelValue === 'string' ? props.modelValue : ''
  },
  set(val) {
    const normalized = props.multiple ? (Array.isArray(val) ? val : []) : val || ''
    emit('update:modelValue', normalized)
    if (props.multiple) {
      const valSet = new Set(Array.isArray(normalized) ? normalized : [])
      emit(
        'change',
        normalized,
        options.value.filter((item) => valSet.has(item.value))
      )
    } else {
      const matched = options.value.find((item) => item.value === normalized) ?? null
      emit('change', normalized, matched)
    }
  }
})
</script>

<template>
  <el-select
    v-model="innerValue"
    class="biz-dict-select"
    :multiple="multiple"
    :placeholder="placeholder"
    :clearable="clearable"
    :filterable="filterable"
    :disabled="disabled"
    :size="size"
  >
    <el-option
      v-for="item in options"
      :key="item.value"
      :label="item.label"
      :value="item.value"
      :disabled="disabledValues.includes(item.value)"
    />
  </el-select>
</template>

<style scoped>
.biz-dict-select {
  width: 100%;
}
</style>

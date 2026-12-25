<script setup lang="ts">
import { computed, watch } from 'vue'
import { useDictStore } from '@/stores/dict'
import type { DictOptionVO } from '@/api/dict'

defineOptions({
  name: 'BizDictRadio'
})

const props = withDefaults(
  defineProps<{
    /** 字典类型编码 */
    code: string
    /** 绑定值 */
    modelValue: string | null | undefined
    /** 展示样式：default（单选框）/ button（按钮组） */
    optionType?: 'default' | 'button'
    /** 是否带边框（仅 optionType='default' 生效） */
    border?: boolean
    disabled?: boolean
    /** 需单独禁用的选项值列表 */
    disabledValues?: string[]
    /** 需隐藏排除的选项值列表 */
    excludeValues?: string[]
    size?: 'large' | 'default' | 'small'
  }>(),
  {
    optionType: 'default',
    border: false,
    disabled: false,
    disabledValues: () => [],
    excludeValues: () => [],
    size: undefined
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'change', value: string, selected: DictOptionVO | null): void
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

const innerValue = computed<string>({
  get() {
    return typeof props.modelValue === 'string' ? props.modelValue : ''
  },
  set(val) {
    const normalized = val ?? ''
    emit('update:modelValue', normalized)
    const matched = options.value.find((item) => item.value === normalized) ?? null
    emit('change', normalized, matched)
  }
})
</script>

<template>
  <el-radio-group
    v-model="innerValue"
    :disabled="disabled"
    :size="size"
  >
    <template v-if="optionType === 'button'">
      <el-radio-button
        v-for="item in options"
        :key="item.value"
        :value="item.value"
        :disabled="disabledValues.includes(item.value)"
      >
        {{ item.label }}
      </el-radio-button>
    </template>
    <template v-else>
      <el-radio
        v-for="item in options"
        :key="item.value"
        :value="item.value"
        :border="border"
        :disabled="disabledValues.includes(item.value)"
      >
        {{ item.label }}
      </el-radio>
    </template>
  </el-radio-group>
</template>

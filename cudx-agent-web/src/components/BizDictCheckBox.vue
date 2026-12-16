<script setup lang="ts">
import { computed, watch } from 'vue'
import { useDictStore } from '../stores/dict'
import type { DictOptionVO } from '../api/dict'

defineOptions({
  name: 'BizDictCheckBox'
})

const props = withDefaults(
  defineProps<{
    /** 字典类型编码 */
    code: string
    /** 绑定值数组 */
    modelValue: string[] | null | undefined
    /** 展示样式：default（复选框）/ button（按钮组） */
    optionType?: 'default' | 'button'
    /** 是否带边框（仅 optionType='default' 生效） */
    border?: boolean
    disabled?: boolean
    size?: 'large' | 'default' | 'small'
    min?: number
    max?: number
  }>(),
  {
    optionType: 'default',
    border: false,
    disabled: false,
    size: 'default',
    min: undefined,
    max: undefined
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: string[]): void
  (e: 'change', value: string[], selected: DictOptionVO[]): void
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

const options = computed(() => dictStore.getItems(props.code))

const innerValue = computed<string[]>({
  get() {
    return Array.isArray(props.modelValue) ? props.modelValue : []
  },
  set(val) {
    const normalized = Array.isArray(val) ? val : []
    emit('update:modelValue', normalized)
    const valSet = new Set(normalized)
    emit(
      'change',
      normalized,
      options.value.filter((item) => valSet.has(item.value))
    )
  }
})
</script>

<template>
  <el-checkbox-group
    v-model="innerValue"
    :disabled="disabled"
    :size="size"
    :min="min"
    :max="max"
  >
    <template v-if="optionType === 'button'">
      <el-checkbox-button
        v-for="item in options"
        :key="item.value"
        :value="item.value"
      >
        {{ item.label }}
      </el-checkbox-button>
    </template>
    <template v-else>
      <el-checkbox
        v-for="item in options"
        :key="item.value"
        :value="item.value"
        :border="border"
      >
        {{ item.label }}
      </el-checkbox>
    </template>
  </el-checkbox-group>
</template>

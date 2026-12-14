<script setup lang="ts">
import { computed } from 'vue'

defineOptions({
  name: 'CudxDialog',
  inheritAttrs: false
})

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    /** 默认禁用点击遮罩层关闭，防止表单误触丢失内容 */
    closeOnClickModal?: boolean
  }>(),
  {
    closeOnClickModal: false
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val)
})
</script>

<template>
  <el-dialog
    v-model="visible"
    :close-on-click-modal="closeOnClickModal"
    v-bind="$attrs"
  >
    <template v-for="(_, name) in $slots" #[name]="slotProps">
      <slot :name="name" v-bind="slotProps || {}" />
    </template>
  </el-dialog>
</template>

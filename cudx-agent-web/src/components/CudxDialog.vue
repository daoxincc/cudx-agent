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
    class="cudx-dialog"
    :close-on-click-modal="closeOnClickModal"
    v-bind="$attrs"
  >
    <template v-for="(_, name) in $slots" #[name]="slotProps">
      <slot :name="name" v-bind="slotProps || {}" />
    </template>
  </el-dialog>
</template>

<style>
.cudx-dialog {
  max-width: calc(100vw - 24px);
  display: flex;
  flex-direction: column;
  max-height: 85vh;
  overflow: hidden;
  border: 1px solid var(--el-border-color);
}

.cudx-dialog .el-dialog__header {
  flex-shrink: 0;
  padding: 16px 20px;
  margin-right: 0;
  border-bottom: 1px solid var(--el-border-color);
}

.cudx-dialog .el-dialog__title {
  color: var(--el-text-color-primary);
  font-size: 16px;
  line-height: 24px;
  font-weight: 600;
}

.cudx-dialog .el-dialog__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 18px 20px;
  color: var(--el-text-color-regular);
}

.cudx-dialog .el-dialog__footer {
  flex-shrink: 0;
  padding: 12px 20px;
  border-top: 1px solid var(--el-border-color);
}

@media (max-width: 640px) {
  .cudx-dialog {
    width: calc(100vw - 24px) !important;
    max-height: 90vh;
  }
}
</style>

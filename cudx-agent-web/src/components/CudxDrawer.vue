<script setup lang="ts">
import { computed, useSlots } from 'vue'

defineOptions({
  name: 'CudxDrawer',
  inheritAttrs: false
})

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    /** 抽屉标题 */
    title?: string
    /** 抽屉宽度或高度（默认 620px） */
    size?: string | number
    /** 抽屉打开方向（默认从右侧拉出） */
    direction?: 'rtl' | 'ltr' | 'ttb' | 'btt'
    /** 详情抽屉默认允许点击遮罩关闭；若用于编辑表单可传入 false 防止误触 */
    closeOnClickModal?: boolean
    /** 关闭时销毁内部子元素，避免旧数据残留 */
    destroyOnClose?: boolean
  }>(),
  {
    title: '',
    size: '620px',
    direction: 'rtl',
    closeOnClickModal: true,
    destroyOnClose: true
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
}>()

const slots = useSlots()

const visible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val)
})
</script>

<template>
  <el-drawer
    v-model="visible"
    class="cudx-drawer"
    :title="title"
    :size="size"
    :direction="direction"
    :close-on-click-modal="closeOnClickModal"
    :destroy-on-close="destroyOnClose"
    v-bind="$attrs"
  >
    <template v-if="slots.header" #header="headerProps">
      <slot name="header" v-bind="headerProps || {}" />
    </template>

    <slot />

    <template v-if="slots.footer" #footer>
      <div class="cudx-drawer__footer">
        <slot name="footer" />
      </div>
    </template>
  </el-drawer>
</template>

<style>
.cudx-drawer {
  max-width: 96vw;
  background-color: var(--el-bg-color-overlay);
}

.cudx-drawer .el-drawer__header {
  margin-bottom: 0;
  padding: 16px 20px;
  border-bottom: 1px solid var(--el-border-color);
  color: var(--el-text-color-primary);
  font-size: 16px;
  line-height: 24px;
  font-weight: 600;
}

.cudx-drawer .el-drawer__body {
  padding: 18px 20px;
  color: var(--el-text-color-regular);
  overflow-y: auto;
}

.cudx-drawer .el-descriptions__label {
  white-space: nowrap;
  word-break: keep-all;
  width: 1%;
}

.cudx-drawer .el-descriptions__content {
  word-break: break-word;
  overflow-wrap: anywhere;
}

.cudx-drawer .el-drawer__footer {
  padding: 12px 20px;
  border-top: 1px solid var(--el-border-color);
}

.cudx-drawer__footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 640px) {
  .cudx-drawer .el-form-item {
    display: flex;
    flex-direction: column;
    align-items: stretch;
  }

  .cudx-drawer .el-form-item__label {
    justify-content: flex-start;
    width: auto !important;
    text-align: left;
    margin-bottom: 4px;
  }
}
</style>
